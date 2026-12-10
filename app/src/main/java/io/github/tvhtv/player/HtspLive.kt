package io.github.tvhtv.player

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import io.github.tvhtv.data.Channel
import io.github.tvhtv.data.ServerConfig
import io.github.tvhtv.data.SettingsStore
import io.github.tvhtv.data.htsp.HtspConnection
import io.github.tvhtv.data.htsp.HtspException
import io.github.tvhtv.data.htsp.HtspSubscription
import io.github.tvhtv.data.htsp.TimeshiftStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Shares one HTSP connection across the app; reconnects when it drops or the server changes. */
class HtspManager(private val settings: SettingsStore) {
    private val mutex = Mutex()
    private var conn: HtspConnection? = null
    private var connConfig: ServerConfig? = null

    suspend fun connection(): HtspConnection = mutex.withLock {
        val cfg = settings.current()?.takeIf { it.isValid } ?: throw HtspException("No server configured")
        conn?.let { if (!it.isClosed && cfg.sameServer(connConfig)) return@withLock it }
        conn?.close()
        val c = HtspConnection(cfg.host.trim(), cfg.htspPort, cfg.username, cfg.password)
        try {
            c.connect()
        } catch (e: Exception) {
            c.close()
            throw e
        }
        conn = c
        connConfig = cfg
        c
    }

    /** Stream profile for HTSP: null = tvheadend's default HTSP pass-through. */
    suspend fun profile(): String? =
        settings.current()?.profile?.takeUnless { it.isBlank() || it in PASS_THROUGH }

    companion object {
        /** Profiles that mean "original broadcast"; HTTP uses "pass", HTSP uses its own default. */
        val PASS_THROUGH = setOf("pass", "htsp")
    }
}

/** UI-facing timeshift state. Positions in milliseconds. */
data class TimeshiftUi(
    val available: Boolean,
    val paused: Boolean,
    val behindLiveMs: Long,
    val bufferMs: Long,
    val positionInBufferMs: Long,
) {
    val isLive: Boolean get() = behindLiveMs < 8_000
}

/**
 * Live TV over HTSP with server-side timeshift (pause / rewind / return to live).
 * Must be used from the main thread.
 */
@OptIn(UnstableApi::class)
class HtspLive(private val manager: HtspManager, private val player: ExoPlayer) {
    private val main = Handler(Looper.getMainLooper())
    private val extractors = DefaultExtractorsFactory()
        .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES)

    private var sub: HtspSubscription? = null
    private var paused = false

    private val _notice = MutableStateFlow<String?>(null)
    /** One-off messages for the user (e.g. server timeshift not working). */
    val notice: StateFlow<String?> = _notice.asStateFlow()
    fun clearNotice() { _notice.value = null }

    private val _serverStatus = MutableStateFlow<String?>(null)
    val serverStatus: StateFlow<String?> = _serverStatus.asStateFlow()

    val subscription: HtspSubscription? get() = sub

    suspend fun tune(channel: Channel) {
        val conn = manager.connection()
        val channelId = conn.channelIdFor(channel.uuid, channel.name)
            ?: throw HtspException("Channel ${channel.name} not available over HTSP")
        stop()
        paused = false
        lateinit var s: HtspSubscription
        s = HtspSubscription(conn) { gen -> main.post { if (sub === s) play(s, gen) } }
        sub = s
        val t0 = System.currentTimeMillis()
        s.start(channelId, timeshiftSeconds = 2 * 3600, profile = manager.profile())
        if (sub !== s) throw kotlinx.coroutines.CancellationException("superseded by a newer tune")
        Log.i(TAG, "tuned ${channel.name} in ${System.currentTimeMillis() - t0}ms (timeshift ${s.timeshiftPeriod}s)")
        play(s, s.generation)
    }

    private fun play(s: HtspSubscription, generation: Int) {
        Log.i(TAG, "play generation $generation paused=$paused")
        val source = ProgressiveMediaSource.Factory(s.dataSourceFactory, extractors)
            .createMediaSource(MediaItem.fromUri(HtspSubscription.uri(generation)))
        player.setMediaSource(source)
        player.prepare()
        player.playWhenReady = !paused
    }

    fun stop() {
        sub?.stop()
        sub = null
    }

    val canTimeshift: Boolean get() = (sub?.timeshiftPeriod ?: 0) > 0

    fun pause() {
        val s = sub ?: return
        paused = true
        player.pause()
        if (canTimeshift) s.setSpeed(0)
    }

    fun resume() {
        val s = sub ?: return
        paused = false
        if (canTimeshift) {
            s.setSpeed(100)
            watchResume(s)
        }
        player.play()
    }

    /**
     * If tvheadend's timeshift buffer isn't actually storing anything (misconfigured storage),
     * it acknowledges "play" but never sends data. Don't spin forever: jump back to live.
     */
    private fun watchResume(s: HtspSubscription) {
        val requestedAt = System.currentTimeMillis()
        main.postDelayed({
            if (sub === s && !paused && s.lastPacketAt < requestedAt) {
                Log.w(TAG, "no data ${RESUME_TIMEOUT_MS}ms after resume; server timeshift not buffering, going live")
                _notice.value = "Couldn't resume: tvheadend's timeshift buffer isn't storing anything. " +
                    "Check Configuration → Recording → Timeshift (storage path / max size). Back to live."
                // The UI retunes the channel when it sees this notice (a fresh tune always works).
            }
        }, RESUME_TIMEOUT_MS)
    }

    fun togglePause() = if (paused) resume() else pause()

    /** Current playback position as a server PTS (90 kHz). */
    private fun displayedPts(): Long? {
        val s = sub ?: return null
        val base = s.generationStartPts ?: return null
        return base + player.currentPosition * 90
    }

    fun seekBy(seconds: Int) {
        val s = sub ?: return
        if (!canTimeshift) return
        val ts = s.timeshift.value ?: return
        val cur = displayedPts() ?: return
        var target = cur + seconds * 90_000L
        ts.start?.let { target = maxOf(target, it + 90_000) }
        val end = ts.end
        if (end != null && target >= end - 5 * 90_000L) {
            goLive()
            return
        }
        if (paused) { paused = false; s.setSpeed(100) }
        s.skipTo(target)
    }

    fun goLive() {
        val s = sub ?: return
        if (paused) { paused = false; s.setSpeed(100) }
        s.goLive()
    }

    fun ui(): TimeshiftUi? {
        val s = sub ?: return null
        val ts: TimeshiftStatus? = s.timeshift.value
        val cur = displayedPts()
        val end = ts?.end
        val start = ts?.start
        val behind = if (end != null && cur != null) ((end - cur) / 90).coerceAtLeast(0) else 0
        val buffer = if (end != null && start != null) ((end - start) / 90).coerceAtLeast(0) else 0
        val pos = if (start != null && cur != null) ((cur - start) / 90).coerceIn(0, buffer) else buffer
        return TimeshiftUi(canTimeshift, paused, behind, buffer, pos)
    }

    companion object {
        private const val TAG = "HtspLive"
        private const val RESUME_TIMEOUT_MS = 4000L
    }
}
