package io.github.tvhtv.data.htsp

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class HtspException(message: String) : Exception(message)

/**
 * One persistent HTSP session with tvheadend: login, channel id lookup and the
 * request/reply + async message plumbing used by live subscriptions.
 */
class HtspConnection(
    private val host: String,
    private val port: Int,
    private val username: String,
    private val password: String,
) {
    private val socket = Socket()
    private lateinit var input: DataInputStream
    private lateinit var output: BufferedOutputStream
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "htsp-writer").apply { isDaemon = true } }
    private val seq = AtomicLong(1)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<HtsMsg>>()
    private val subscriptions = ConcurrentHashMap<Int, (HtsMsg) -> Unit>()
    private val nextSubscriptionId = AtomicInteger(1)
    private val syncComplete = CompletableDeferred<Unit>()
    private var challenge = ByteArray(0)

    /** tvheadend channel UUID -> HTSP channel id. */
    private val channelIds = ConcurrentHashMap<String, Int>()
    private val channelIdsByName = ConcurrentHashMap<String, Int>()

    @Volatile var isClosed = false
        private set
    var serverVersion = ""
        private set
    var htspVersion = 0
        private set
    var timeshiftSupported = false
        private set

    suspend fun connect() = withContext(Dispatchers.IO) {
        socket.tcpNoDelay = true
        socket.receiveBufferSize = 2 shl 20
        socket.connect(InetSocketAddress(host, port), 8000)
        input = DataInputStream(BufferedInputStream(socket.getInputStream(), 256 * 1024))
        output = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)
        Thread(::readLoop, "htsp-reader").apply { isDaemon = true }.start()

        val hello = call(HtsMsg.of(
            "method" to "hello", "htspversion" to 46L, "clientname" to "Live TV (Android)", "clientversion" to "0.1",
        ), authenticate = false)
        htspVersion = hello.int("htspversion") ?: 0
        serverVersion = hello.str("serverversion").orEmpty()
        challenge = hello.bin("challenge") ?: ByteArray(0)
        timeshiftSupported = hello.list("servercapability")?.contains("timeshift") == true
        Log.i(TAG, "connected to tvheadend $serverVersion, HTSP v$htspVersion, timeshift=$timeshiftSupported")

        val auth = call(HtsMsg.of("method" to "authenticate"))
        if (auth.int("noaccess") == 1) {
            throw HtspException("HTSP login refused: check the username/password and that the user has HTSP streaming rights")
        }
        call(HtsMsg.of("method" to "enableAsyncMetadata"))
        withTimeoutOrNull(20_000) { syncComplete.await() }
            ?: throw HtspException("HTSP channel sync timed out")
        Log.i(TAG, "channel map ready: ${channelIds.size} channels")
    }

    fun channelIdFor(uuid: String, name: String): Int? = channelIds[uuid] ?: channelIdsByName[name]

    fun newSubscriptionId(): Int = nextSubscriptionId.getAndIncrement()

    fun registerSubscription(id: Int, handler: (HtsMsg) -> Unit) { subscriptions[id] = handler }
    fun unregisterSubscription(id: Int) { subscriptions.remove(id) }

    /** Request/reply. Throws on error, no access, or timeout. */
    suspend fun call(msg: HtsMsg, authenticate: Boolean = true, timeoutMs: Long = 10_000): HtsMsg {
        if (isClosed) throw HtspException("HTSP connection closed")
        val s = seq.getAndIncrement()
        msg["seq"] = s
        if (authenticate && username.isNotEmpty()) {
            msg["username"] = username
            msg["digest"] = MessageDigest.getInstance("SHA-1").run {
                update(password.toByteArray(Charsets.UTF_8))
                update(challenge)
                digest()
            }
        }
        val reply = CompletableDeferred<HtsMsg>()
        pending[s] = reply
        send(msg)
        val r = try {
            withTimeoutOrNull(timeoutMs) { reply.await() }
                ?: throw HtspException("HTSP request timed out")
        } finally {
            pending.remove(s)
        }
        r.str("error")?.let { throw HtspException("tvheadend: $it") }
        if (r.int("noaccess") == 1) throw HtspException("tvheadend refused ${msg.method}: no access")
        return r
    }

    /** Fire-and-forget (e.g. speed/skip, whose real answer arrives asynchronously). */
    fun send(msg: HtsMsg) {
        val bytes = HtsCodec.encode(msg)
        writer.execute {
            try {
                output.write(bytes)
                output.flush()
            } catch (e: Exception) {
                Log.w(TAG, "write failed: ${e.message}")
                close()
            }
        }
    }

    fun close() {
        if (isClosed) return
        isClosed = true
        runCatching { socket.close() }
        writer.shutdown()
        syncComplete.completeExceptionally(HtspException("HTSP connection closed"))
        pending.values.forEach { it.completeExceptionally(HtspException("HTSP connection closed")) }
        subscriptions.values.forEach { it(HtsMsg.of("method" to "subscriptionStop", "status" to "Connection closed")) }
    }

    private fun readLoop() {
        try {
            while (!isClosed) {
                val len = input.readInt()
                if (len < 0 || len > 64 * 1024 * 1024) throw HtspException("bad message length $len")
                val buf = ByteArray(len)
                input.readFully(buf)
                dispatch(HtsCodec.decode(buf))
            }
        } catch (e: Exception) {
            if (!isClosed) Log.w(TAG, "connection lost: ${e.message}")
        } finally {
            close()
        }
    }

    private fun dispatch(m: HtsMsg) {
        val method = m.method
        if (method == null) {
            m.long("seq")?.let { pending[it]?.complete(m) }
            return
        }
        when (method) {
            "channelAdd", "channelUpdate" -> {
                val id = m.int("channelId") ?: return
                m.str("channelIdStr")?.let { channelIds[it] = id }
                m.str("channelName")?.let { channelIdsByName[it] = id }
            }
            "initialSyncCompleted", "initialSyncComplete" -> syncComplete.complete(Unit)
            else -> m.int("subscriptionId")?.let { subscriptions[it]?.invoke(m) }
        }
    }

    companion object {
        private const val TAG = "Htsp"
    }
}
