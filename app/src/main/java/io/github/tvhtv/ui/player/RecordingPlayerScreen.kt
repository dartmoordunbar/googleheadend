package io.github.tvhtv.ui.player

import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import android.view.KeyEvent.KEYCODE_ENTER
import android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
import android.view.KeyEvent.KEYCODE_MEDIA_NEXT
import android.view.KeyEvent.KEYCODE_MEDIA_PAUSE
import android.view.KeyEvent.KEYCODE_MEDIA_PLAY
import android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
import android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS
import android.view.KeyEvent.KEYCODE_MEDIA_REWIND
import android.view.KeyEvent.KEYCODE_MENU
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.tvhtv.app
import io.github.tvhtv.data.TvhApi
import io.github.tvhtv.player.PlayerFactory
import io.github.tvhtv.tif.WatchNext
import io.github.tvhtv.ui.LoadingBox
import io.github.tvhtv.ui.fmtClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun RecordingPlayerScreen(uuid: String, title: String, resume: Boolean, onExit: () -> Unit) {
    val api by LocalContext.current.app.repo.api.collectAsState()
    val a = api
    if (a == null) {
        LoadingBox()
        return
    }
    key(a) { RecordingPlayer(a, uuid, title, resume, onExit) }
}

@Composable
private fun RecordingPlayer(api: TvhApi, uuid: String, title: String, resume: Boolean, onExit: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val player = remember { PlayerFactory.create(context, api.streamClient, live = false) }
    var channelName by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(uuid) { channelName = api.idnode(uuid)["channelname"] }
    var showControls by remember { mutableStateOf(true) }
    var controlsNonce by remember { mutableIntStateOf(0) }
    var showTracks by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    val keyCatcher = remember { FocusRequester() }

    fun savePosition() {
        val pos = player.currentPosition
        val dur = player.duration
        val nearEnd = ended || (dur != C.TIME_UNSET && dur > 0 && pos > dur - 60_000)
        val value = if (nearEnd || pos < 30_000) 0L else pos
        val durationMs = if (dur != C.TIME_UNSET && dur > 0) dur else 0L
        app.appScope.launch {
            app.settings.setResumePosition(uuid, value)
            val icon = app.repo.channels.value.firstOrNull { it.name == channelName }?.icon
            WatchNext.update(context.applicationContext, api, uuid, title, value, durationMs, icon)
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                errorText = "Playback error: ${error.errorCodeName}" + (error.cause?.message?.let { " — $it" } ?: "")
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onTracksChanged(t: Tracks) { tracks = t }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) { ended = true; showControls = true }
            }
        }
        player.addListener(listener)
        onDispose {
            savePosition()
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(Unit) {
        val start = if (resume) app.settings.resumePosition(uuid) else 0L
        player.setMediaItem(MediaItem.fromUri(api.recordingUrl(uuid)), start)
        player.prepare()
        player.playWhenReady = true
    }

    // Position polling + periodic resume-point save.
    LaunchedEffect(Unit) {
        var ticks = 0
        while (true) {
            position = player.currentPosition
            duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
            if (++ticks % 20 == 0 && player.isPlaying) savePosition()
            delay(500)
        }
    }

    LaunchedEffect(showControls, controlsNonce, playing) {
        if (showControls && playing) {
            delay(4000)
            showControls = false
        }
    }

    LaunchedEffect(showTracks) { if (!showTracks) runCatching { keyCatcher.requestFocus() } }

    fun poke() { showControls = true; controlsNonce++ }
    fun seekBy(ms: Long) {
        val target = (player.currentPosition + ms).coerceAtLeast(0)
        player.seekTo(if (duration > 0) target.coerceAtMost(duration - 1000) else target)
        poke()
    }

    BackHandler {
        when {
            showTracks -> showTracks = false
            showControls && playing -> showControls = false
            else -> onExit()
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        PlayerVideo(player)
        Box(
            Modifier
                .fillMaxSize()
                .focusRequester(keyCatcher)
                .focusProperties { canFocus = !showTracks }
                .onKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown || showTracks) return@onKeyEvent false
                    when (ev.key.nativeKeyCode) {
                        KEYCODE_DPAD_CENTER, KEYCODE_ENTER, KEYCODE_MEDIA_PLAY_PAUSE -> {
                            if (ended) { ended = false; player.seekTo(0) }
                            if (player.isPlaying) player.pause() else player.play()
                            poke(); true
                        }
                        KEYCODE_MEDIA_PLAY -> { player.play(); poke(); true }
                        KEYCODE_MEDIA_PAUSE -> { player.pause(); poke(); true }
                        KEYCODE_DPAD_LEFT, KEYCODE_MEDIA_REWIND -> { seekBy(-10_000); true }
                        KEYCODE_DPAD_RIGHT, KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(30_000); true }
                        KEYCODE_MEDIA_PREVIOUS -> { seekBy(-5 * 60_000); true }
                        KEYCODE_MEDIA_NEXT -> { seekBy(5 * 60_000); true }
                        KEYCODE_DPAD_UP -> { poke(); true }
                        KEYCODE_DPAD_DOWN, KEYCODE_MENU -> { showTracks = true; true }
                        else -> false
                    }
                }
                .focusable()
        )

        if (showControls || errorText != null) {
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.9f))))
                    .padding(start = 56.dp, end = 56.dp, top = 64.dp, bottom = 36.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                ProgressBar(if (duration > 0) position.toFloat() / duration else 0f)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        (if (playing) "▶  " else "❚❚  ") + fmtClock(position),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text("◀ −10s   ▶ +30s   ▼ audio/subtitles", style = MaterialTheme.typography.labelMedium)
                    Text(if (duration > 0) fmtClock(duration) else "", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        errorText?.let { ErrorBanner(it, Modifier.align(Alignment.Center)) }
        if (showTracks) {
            TracksPanel(player, tracks, onDone = { showTracks = false }, modifier = Modifier.align(Alignment.CenterEnd))
        }
    }
}
