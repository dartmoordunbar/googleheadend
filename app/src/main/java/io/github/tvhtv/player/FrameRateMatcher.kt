package io.github.tvhtv.player

import android.os.Build
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener

/**
 * Switches the display refresh rate to match the broadcast (e.g. 50 Hz for UK/EU TV).
 *
 * ExoPlayer's built-in handling only requests *seamless* switches, and 60 Hz -> 50 Hz is never
 * seamless, so 25/50 fps broadcasts judder on a 59.94 Hz output. Here we ask for the switch
 * unconditionally; Android still honours the user's "Match content frame rate" setting
 * (Never / Seamless only / Always).
 */
@OptIn(UnstableApi::class)
object FrameRateMatcher {
    private const val TAG = "FrameRateMatcher"

    /** Broadcast video is usually interlaced 25 fps (50 fields/s): ask for the field rate. */
    fun targetRate(format: Format?): Float {
        val fps = format?.frameRate?.takeIf { it > 0f } ?: 25f
        return if (fps < 31f) fps * 2 else fps
    }

    fun attach(player: ExoPlayer, surface: () -> Surface?) {
        if (Build.VERSION.SDK_INT < 31) return
        // Stop ExoPlayer from overriding our request with its own "seamless only" vote.
        player.videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) {
                apply(surface(), format)
            }

            override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                Log.i(TAG, "video decoder $decoderName")
            }

            override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
                Log.i(TAG, "audio ${format.sampleMimeType} ${format.channelCount}ch ${format.sampleRate}Hz")
            }

            override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                Log.i(TAG, "audio decoder $decoderName")
            }

            override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
                Log.i(TAG, "audio underrun (buffer ${bufferSizeMs}ms, last feed ${elapsedSinceLastFeedMs}ms ago)")
            }

            override fun onVideoFrameProcessingOffset(eventTime: AnalyticsListener.EventTime, totalProcessingOffsetUs: Long, frameCount: Int) {
                Log.i(TAG, "rendered $frameCount frames, avg early by ${totalProcessingOffsetUs / frameCount.coerceAtLeast(1) / 1000}ms")
            }

            override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
                Log.i(TAG, "state=$state pos=${eventTime.currentPlaybackPositionMs} buffered=${eventTime.totalBufferedDurationMs}ms")
            }

            override fun onTracksChanged(eventTime: AnalyticsListener.EventTime, tracks: androidx.media3.common.Tracks) {
                for (g in tracks.groups) for (i in 0 until g.length) {
                    val f = g.getTrackFormat(i)
                    Log.i(TAG, "track type=${g.type} ${f.sampleMimeType} lang=${f.language} supported=${g.isTrackSupported(i)} selected=${g.isTrackSelected(i)}")
                }
            }

            override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                Log.i(TAG, "dropped $droppedFrames video frames in ${elapsedMs}ms")
            }
        })
    }

    fun apply(surface: Surface?, format: Format?) {
        if (Build.VERSION.SDK_INT < 31 || surface == null || !surface.isValid) return
        val rate = targetRate(format)
        Log.i(TAG, "video ${format?.width}x${format?.height} fps=${format?.frameRate} -> requesting ${rate}Hz")
        runCatching {
            surface.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ALWAYS)
        }.onFailure { Log.w(TAG, "setFrameRate failed", it) }
    }
}
