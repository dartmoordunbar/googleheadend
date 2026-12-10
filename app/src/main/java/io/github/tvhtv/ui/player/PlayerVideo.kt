package io.github.tvhtv.ui.player

import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import androidx.media3.exoplayer.ExoPlayer
import io.github.tvhtv.player.FrameRateMatcher
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.tvhtv.player.describe

@OptIn(UnstableApi::class)
@Composable
fun PlayerVideo(player: ExoPlayer, modifier: Modifier = Modifier) {
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                keepScreenOn = true
                isFocusable = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                this.player = player

                val holder = (videoSurfaceView as? SurfaceView)?.holder
                FrameRateMatcher.attach(player) { holder?.surface }
                holder?.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(h: SurfaceHolder) = FrameRateMatcher.apply(h.surface, player.videoFormat)
                    override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) {}
                    override fun surfaceDestroyed(h: SurfaceHolder) {}
                })
            }
        },
        onRelease = { it.player = null },
        modifier = modifier.fillMaxSize().background(Color.Black),
    )
}

/** Side panel for choosing audio and subtitle tracks. */
@Composable
fun TracksPanel(player: Player, tracks: Tracks, onDone: () -> Unit, modifier: Modifier = Modifier) {
    val first = remember { FocusRequester() }
    val audio = options(tracks, C.TRACK_TYPE_AUDIO)
    val subs = options(tracks, C.TRACK_TYPE_TEXT)
    val textDisabled = C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes
    val anySubSelected = subs.any { it.selected } && !textDisabled

    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    fun select(o: TrackOption) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(o.type, false)
            .setOverrideForType(TrackSelectionOverride(o.group.mediaTrackGroup, o.index))
            .build()
        onDone()
    }

    Box(
        modifier
            .fillMaxHeight()
            .width(440.dp)
            .background(Color.Black.copy(alpha = 0.85f))
            .padding(24.dp)
    ) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item { Text("Audio", style = MaterialTheme.typography.titleMedium) }
            if (audio.isEmpty()) item { Text("No audio tracks", style = MaterialTheme.typography.bodySmall) }
            items(audio.withIndex().toList()) { (i, o) ->
                ListItem(
                    selected = o.selected,
                    enabled = o.supported,
                    onClick = { select(o) },
                    headlineContent = { Text(o.label + if (!o.supported) " (unsupported)" else "") },
                    modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
                )
            }
            item { Text("Subtitles", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp)) }
            item {
                ListItem(
                    selected = !anySubSelected,
                    onClick = {
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                        onDone()
                    },
                    headlineContent = { Text("Off") },
                    modifier = if (audio.isEmpty()) Modifier.focusRequester(first) else Modifier,
                )
            }
            items(subs) { o ->
                ListItem(
                    selected = o.selected && !textDisabled,
                    enabled = o.supported,
                    onClick = { select(o) },
                    headlineContent = { Text(o.label + if (!o.supported) " (unsupported)" else "") },
                )
            }
        }
    }
}

data class TrackOption(
    val group: Tracks.Group,
    val index: Int,
    val type: Int,
    val label: String,
    val selected: Boolean,
    val supported: Boolean,
)

fun options(tracks: Tracks, type: Int): List<TrackOption> =
    tracks.groups.filter { it.type == type }.flatMap { g ->
        (0 until g.length).map { i ->
            TrackOption(g, i, type, g.getTrackFormat(i).describe(), g.isTrackSelected(i), g.isTrackSupported(i))
        }
    }

@Composable
fun ProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.25f))) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(6.dp).background(io.github.tvhtv.ui.Accent))
    }
}

@Composable
fun ErrorBanner(text: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xCC000000))
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}
