package io.github.tvhtv.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import okhttp3.OkHttpClient
import java.util.Locale

@OptIn(UnstableApi::class)
object PlayerFactory {

    fun create(context: Context, client: OkHttpClient, live: Boolean): ExoPlayer {
        val dataSourceFactory = OkHttpDataSource.Factory(client)
        val extractors = DefaultExtractorsFactory()
            // Note: FLAG_DETECT_ACCESS_UNITS is deliberately NOT set: it mis-times field-coded
            // (interlaced) H.264 from DVB, causing heavy frame dropping.
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES)
        val renderers = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
            // Hardware decoders first; FFmpeg (software) for formats the device lacks, e.g. MP2 audio.
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

        val builder = ExoPlayer.Builder(context, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory, extractors))

        if (live) {
            // Start quickly on a channel change, but keep a reasonable cushion afterwards.
            builder.setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        /* minBufferMs = */ 4_000,
                        /* maxBufferMs = */ 30_000,
                        /* bufferForPlaybackMs = */ 1_000,
                        /* bufferForPlaybackAfterRebufferMs = */ 2_500,
                    )
                    .build()
            )
        }
        return builder.build().apply {
            // Prefer the device language: in the UK the audio-description track is tagged "nar",
            // so this keeps the main soundtrack ("eng") as the default.
            val locale = Locale.getDefault()
            val langs = listOfNotNull(runCatching { locale.isO3Language }.getOrNull(), locale.language)
                .filter { it.isNotBlank() }.distinct()
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setPreferredAudioLanguages(*langs.toTypedArray())
                .build()
            addListener(AudioDescriptionGuard(this))
            setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
        }
    }
}

/** Audio description / narration tracks (UK broadcasters tag these "nar"). */
fun Format.isAudioDescription(): Boolean =
    language?.lowercase() in AD_LANGUAGES ||
        (roleFlags and C.ROLE_FLAG_DESCRIBES_VIDEO) != 0 ||
        label?.contains("description", ignoreCase = true) == true

private val AD_LANGUAGES = setOf("nar", "qad", "ad")

/**
 * Never *default* to an audio-description track when a normal, playable one exists.
 * Doesn't interfere once someone has chosen a track themselves.
 */
@OptIn(UnstableApi::class)
private class AudioDescriptionGuard(private val player: ExoPlayer) : Player.Listener {
    override fun onTracksChanged(tracks: Tracks) {
        val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (audio.isEmpty()) return
        val current = audio.map { it.mediaTrackGroup }.toSet()
        // An explicit choice for these tracks (by the user or by us) wins.
        if (player.trackSelectionParameters.overrides.keys.any { it.type == C.TRACK_TYPE_AUDIO && it in current }) return

        val selected = audio.firstNotNullOfOrNull { g ->
            (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) }
        } ?: return
        if (!selected.isAudioDescription()) return

        val main = audio.firstNotNullOfOrNull { g ->
            (0 until g.length).firstOrNull { g.isTrackSupported(it) && !g.getTrackFormat(it).isAudioDescription() }
                ?.let { g to it }
        } ?: return // only audio description is playable here: keep it rather than silence
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(main.first.mediaTrackGroup, main.second))
            .build()
    }
}

fun Format.describe(): String {
    val lang = if (isAudioDescription()) "Audio description" else language?.takeIf { it.isNotBlank() && it != "und" }?.let {
        Locale.forLanguageTag(it).displayLanguage.ifBlank { it }
    }
    val codec = when (sampleMimeType) {
        MimeTypes.AUDIO_AC3 -> "Dolby Digital"
        MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital+"
        MimeTypes.AUDIO_AAC -> "AAC"
        MimeTypes.AUDIO_MPEG, MimeTypes.AUDIO_MPEG_L2 -> "MPEG"
        MimeTypes.APPLICATION_DVBSUBS -> "DVB"
        MimeTypes.TEXT_VTT -> "WebVTT"
        null -> null
        else -> sampleMimeType!!.substringAfter('/').uppercase()
    }
    val ch = when (channelCount) {
        Format.NO_VALUE, 0 -> null
        1 -> "mono"
        2 -> "stereo"
        6 -> "5.1"
        8 -> "7.1"
        else -> "${channelCount}ch"
    }
    return listOfNotNull(label, lang, codec, ch).distinct().joinToString(" · ").ifBlank { "Track" }
}
