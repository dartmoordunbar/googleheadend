package io.github.tvhtv.data.htsp

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit

/** Server timeshift buffer, all values in 90 kHz ticks. */
data class TimeshiftStatus(val start: Long?, val end: Long?, val shift: Long, val full: Boolean)

/**
 * A live channel subscription over HTSP. Packets are repackaged to MPEG-TS and handed to
 * ExoPlayer through [dataSourceFactory]. Every seek starts a new "generation": ExoPlayer is
 * re-prepared on a fresh TS stream that begins at the new position.
 */
@OptIn(UnstableApi::class)
class HtspSubscription(
    private val conn: HtspConnection,
    private val onGeneration: (Int) -> Unit,
) {
    val id: Int = conn.newSubscriptionId()

    private val started = CompletableDeferred<Unit>()
    @Volatile private var muxer: TsMuxer? = null
    @Volatile private var queue = PacketQueue(0)
    @Volatile private var awaitingSkip = false
    /** Wall-clock time of the last received media packet. */
    @Volatile var lastPacketAt = 0L
        private set

    /** First PTS (90 kHz) of the current generation; ExoPlayer position 0 corresponds to it. */
    @Volatile var generationStartPts: Long? = null
        private set

    private val _timeshift = MutableStateFlow<TimeshiftStatus?>(null)
    val timeshift: StateFlow<TimeshiftStatus?> = _timeshift.asStateFlow()

    private val _status = MutableStateFlow<String?>(null)
    /** tvheadend's error text (e.g. "No free adapter"), null when fine. */
    val status: StateFlow<String?> = _status.asStateFlow()

    var timeshiftPeriod = 0
        private set

    val generation: Int get() = queue.generation

    val dataSourceFactory = DataSource.Factory { HtspDataSource(this) }

    suspend fun start(channelId: Int, timeshiftSeconds: Int, profile: String? = null) {
        conn.registerSubscription(id, ::onMessage)
        val request = HtsMsg.of(
            "method" to "subscribe",
            "channelId" to channelId.toLong(),
            "subscriptionId" to id.toLong(),
            "90khz" to 1L,
            "normts" to 1L,
            "queueDepth" to 2_000_000L,
            "timeshiftPeriod" to timeshiftSeconds.toLong(),
        )
        if (!profile.isNullOrBlank()) request["profile"] = profile
        val reply = conn.call(request)
        timeshiftPeriod = reply.int("timeshiftPeriod") ?: 0
        Log.i(TAG, "subscribed #$id to channel $channelId, timeshift ${timeshiftPeriod}s, profile ${profile ?: "default"}")
        withTimeoutOrNull(15_000) { started.await() }
            ?: throw HtspException("HTSP subscription start timed out")
    }

    fun stop() {
        if (!started.isCompleted) started.completeExceptionally(kotlinx.coroutines.CancellationException("subscription replaced"))
        queue.finish()
        conn.unregisterSubscription(id)
        if (!conn.isClosed) conn.send(HtsMsg.of("method" to "unsubscribe", "subscriptionId" to id.toLong()))
    }

    fun setSpeed(percent: Int) {
        Log.i(TAG, "send speed=$percent")
        conn.send(HtsMsg.of("method" to "subscriptionSpeed", "subscriptionId" to id.toLong(), "speed" to percent.toLong()))
    }

    /** Jump to an absolute position (90 kHz PTS) within the timeshift buffer. */
    fun skipTo(pts: Long) {
        awaitingSkip = true
        conn.send(HtsMsg.of("method" to "subscriptionSkip", "subscriptionId" to id.toLong(), "absolute" to 1L, "time" to pts))
    }

    fun goLive() {
        awaitingSkip = true
        conn.send(HtsMsg.of("method" to "subscriptionLive", "subscriptionId" to id.toLong()))
    }

    internal fun queueFor(@Suppress("UNUSED_PARAMETER") generation: Int): PacketQueue = queue

    private var pktCount = 0
    private var pktBytes = 0L
    private var pktWindowStart = 0L
    private var tsLogCount = 0

    private fun onMessage(m: HtsMsg) {
        if (m.method == "muxpkt") {
            lastPacketAt = System.currentTimeMillis()
            pktCount++; pktBytes += m.bin("payload")?.size ?: 0
            val now = System.currentTimeMillis()
            if (now - pktWindowStart >= 2000) {
                if (pktWindowStart > 0) Log.i(TAG, "rx: $pktCount pkts, ${pktBytes / 1024}KB in ${now - pktWindowStart}ms (awaitingSkip=$awaitingSkip gen=${queue.generation} queued=${queue.bytesQueued / 1024}KB)")
                pktCount = 0; pktBytes = 0; pktWindowStart = now
            }
        } else if (m.method == "timeshiftStatus") {
            if (tsLogCount++ % 5 == 0) Log.i(TAG, "msg $m")
        } else if (m.method != "queueStatus" && m.method != "signalStatus" && m.method != "descrambleInfo") {
            Log.i(TAG, "msg $m")
        }
        when (m.method) {
            "muxpkt" -> {
                if (awaitingSkip) return
                val mx = muxer ?: return
                val payload = m.bin("payload") ?: return
                val pts = m.long("pts")
                val bytes = mx.packet(m.int("stream") ?: return, pts, m.long("dts"), payload, m.int("frametype") == 'I'.code) ?: return
                if (generationStartPts == null) generationStartPts = pts ?: m.long("dts")
                queue.put(bytes)
            }
            "subscriptionStart" -> {
                @Suppress("UNCHECKED_CAST")
                val streams = (m.list("streams") as? List<HtsMsg>).orEmpty()
                val mx = TsMuxer(streams)
                streams.forEach { Log.i(TAG, "stream $it") }
                Log.i(TAG, "subscriptionStart #$id streams: ${mx.description}")
                val restart = muxer != null
                muxer = mx
                if (restart) newGeneration() else {
                    queue.put(mx.psi())
                    started.complete(Unit)
                }
            }
            "subscriptionSkip" -> {
                if (m.int("error") == 1) Log.w(TAG, "skip failed")
                awaitingSkip = false
                newGeneration()
            }
            "timeshiftStatus" -> _timeshift.value = TimeshiftStatus(
                start = m.long("start"), end = m.long("end"), shift = m.long("shift") ?: 0L, full = m.int("full") == 1,
            )
            "subscriptionStatus" -> {
                _status.value = m.str("status")
                m.str("status")?.let { Log.w(TAG, "status: $it") }
            }
            "queueStatus" -> {
                val drops = (m.int("Bdrops") ?: 0) + (m.int("Pdrops") ?: 0) + (m.int("Idrops") ?: 0)
                if (drops > 0) Log.w(TAG, "server dropped $drops frames (B=${m.int("Bdrops")} P=${m.int("Pdrops")} I=${m.int("Idrops")})")
            }
            "subscriptionStop" -> {
                m.str("status")?.let { _status.value = it }
                queue.finish()
                if (!started.isCompleted) started.completeExceptionally(HtspException(m.str("status") ?: "Subscription stopped"))
            }
        }
    }

    private fun newGeneration() {
        val mx = muxer ?: return
        Log.i(TAG, "new generation ${queue.generation + 1}")
        val old = queue
        mx.resetForNewGeneration()
        generationStartPts = null
        queue = PacketQueue(old.generation + 1).also { it.put(mx.psi()) }
        old.finish()
        onGeneration(queue.generation)
    }

    companion object {
        private const val TAG = "HtspSub"
        fun uri(generation: Int): Uri = Uri.parse("htsp://live/$generation")
    }
}

/** Bounded-ish blocking byte queue between the HTSP reader thread and ExoPlayer's loader. */
@OptIn(UnstableApi::class)
internal class PacketQueue(val generation: Int) {
    private val chunks = LinkedBlockingDeque<ByteArray>()
    @Volatile private var finished = false
    private var current: ByteArray? = null
    private var currentPos = 0
    @Volatile var bytesQueued = 0L
        private set

    fun put(bytes: ByteArray) {
        if (finished) return
        if (bytesQueued > MAX_BYTES) {
            // Player isn't consuming (shouldn't happen while paused: the server is paused too).
            Log.w("HtspSub", "queue overflow, dropping data")
            chunks.clear(); bytesQueued = 0
        }
        bytesQueued += bytes.size
        chunks.put(bytes)
    }

    fun finish() { finished = true }

    /** Blocks until data is available. Returns -1 at end of stream, 0 if [cancelled] became true. */
    fun read(buffer: ByteArray, offset: Int, length: Int, cancelled: () -> Boolean): Int {
        while (true) {
            val cur = current
            if (cur != null && currentPos < cur.size) {
                val n = minOf(length, cur.size - currentPos)
                System.arraycopy(cur, currentPos, buffer, offset, n)
                currentPos += n
                return n
            }
            val next = try {
                chunks.poll(100, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw java.io.InterruptedIOException("HTSP read cancelled")
            }
            if (next != null) {
                bytesQueued -= next.size
                current = next
                currentPos = 0
                continue
            }
            if (finished && chunks.isEmpty()) return C.RESULT_END_OF_INPUT
            if (cancelled()) return C.RESULT_END_OF_INPUT
        }
    }

    companion object {
        private const val MAX_BYTES = 24L * 1024 * 1024
    }
}

@OptIn(UnstableApi::class)
private class HtspDataSource(private val sub: HtspSubscription) : BaseDataSource(/* isNetwork = */ true) {
    private var queue: PacketQueue? = null
    private var uri: Uri? = null
    @Volatile private var closed = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val gen = dataSpec.uri.lastPathSegment?.toIntOrNull() ?: sub.generation
        uri = dataSpec.uri
        queue = sub.queueFor(gen)
        closed = false
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val q = queue ?: return C.RESULT_END_OF_INPUT
        val n = q.read(buffer, offset, length) { closed }
        if (n > 0) bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        if (queue != null) {
            closed = true
            queue = null
            transferEnded()
        }
    }
}
