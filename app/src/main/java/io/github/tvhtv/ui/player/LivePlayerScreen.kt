package io.github.tvhtv.ui.player

import android.util.Log
import android.view.KeyEvent.KEYCODE_0
import android.view.KeyEvent.KEYCODE_9
import android.view.KeyEvent.KEYCODE_CAPTIONS
import android.view.KeyEvent.KEYCODE_CHANNEL_DOWN
import android.view.KeyEvent.KEYCODE_CHANNEL_UP
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import android.view.KeyEvent.KEYCODE_ENTER
import android.view.KeyEvent.KEYCODE_GUIDE
import android.view.KeyEvent.KEYCODE_INFO
import android.view.KeyEvent.KEYCODE_LAST_CHANNEL
import android.view.KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK
import android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
import android.view.KeyEvent.KEYCODE_MEDIA_PAUSE
import android.view.KeyEvent.KEYCODE_MEDIA_PLAY
import android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
import android.view.KeyEvent.KEYCODE_MEDIA_REWIND
import android.view.KeyEvent.KEYCODE_MENU
import android.view.KeyEvent.KEYCODE_NUMPAD_0
import android.view.KeyEvent.KEYCODE_NUMPAD_9
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.tv.material3.Button
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text
import io.github.tvhtv.app
import io.github.tvhtv.data.Channel
import io.github.tvhtv.data.EpgEvent
import io.github.tvhtv.data.TvhApi
import io.github.tvhtv.data.nowNext
import io.github.tvhtv.data.nowSec
import io.github.tvhtv.player.HtspLive
import io.github.tvhtv.player.PlayerFactory
import io.github.tvhtv.player.TimeshiftUi
import io.github.tvhtv.ui.ChannelLogo
import io.github.tvhtv.ui.guide.GuideScreen
import io.github.tvhtv.ui.LoadingBox
import io.github.tvhtv.ui.RecordRed
import io.github.tvhtv.ui.fmtClock
import io.github.tvhtv.ui.fmtRange
import io.github.tvhtv.data.Satellite
import io.github.tvhtv.data.LiveSource
import io.github.tvhtv.data.nextSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Overlay { None, Info, Controls, Channels, Tracks, Guide }

@Composable
fun LivePlayerScreen(startUuid: String, onExit: () -> Unit) {
    val api by LocalContext.current.app.repo.api.collectAsState()
    val a = api
    if (a == null) {
        LoadingBox()
        return
    }
    key(a) { LivePlayer(a, startUuid, onExit) }
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun LivePlayer(api: TvhApi, startUuid: String, onExit: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val repo = app.repo
    val scope = rememberCoroutineScope()
    val channels by repo.channels.collectAsState()
    val epg by repo.epg.collectAsState()

    var currentUuid by rememberSaveable { mutableStateOf(startUuid) }
    var previousUuid by remember { mutableStateOf<String?>(null) }
    var overlay by remember { mutableStateOf(Overlay.Info) }
    var overlayNonce by remember { mutableIntStateOf(0) }
    var numberBuffer by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var errorCount by remember { mutableIntStateOf(0) }
    var retries by remember { mutableIntStateOf(0) }
    var stopped by remember { mutableStateOf(false) }
    var channelsReady by remember { mutableStateOf(false) }
    var tuneNonce by remember { mutableIntStateOf(0) }

    var htspNotice by remember { mutableStateOf<String?>(null) }
    var timeshift by remember { mutableStateOf<TimeshiftUi?>(null) }

    val player = remember { PlayerFactory.create(context, api.streamClient, live = true) }
    val htsp = remember { HtspLive(app.htsp, player) }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    val keyCatcher = remember { FocusRequester() }

    var okDown by remember { mutableStateOf(false) }
    var tuneJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    val offline by repo.offline.collectAsState()
    var source by remember { mutableStateOf(LiveSource.HTSP) }
    var buffering by remember { mutableStateOf(false) }

    fun tune(uuid: String, retry: Boolean = false) {
        if (stopped) return
        val ch = channels.firstOrNull { it.uuid == uuid } ?: Channel(uuid = uuid)
        val address = api.config.satellite
        val service = repo.service(uuid)?.takeIf { address.isNotBlank() }
        val previous = source
        tuneJob?.cancel()
        htsp.stop()
        player.stop()
        player.clearMediaItems()
        htspNotice = null
        tuneJob = scope.launch {
            try {
                if (address.isNotBlank() && repo.offline.value && service == null) {
                    error("No satellite mapping for this channel. Sync in Settings when Tvheadend returns.")
                }
                source = nextSource(repo.offline.value, service != null, previous.takeIf { retry })
                if (source == LiveSource.HTSP) {
                    try {
                        htsp.tune(ch)
                        return@launch
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("LivePlayer", "HTSP unavailable: ${e.message}")
                        htsp.stop()
                        source = if (service != null && repo.offline.value) LiveSource.SATELLITE else LiveSource.HTTP
                    }
                }
                if (source == LiveSource.SATELLITE) {
                    val url = Satellite.resolve(address, checkNotNull(service))
                    val factory = OkHttpDataSource.Factory(Satellite.client)
                    val media = ProgressiveMediaSource.Factory(factory)
                        .createMediaSource(MediaItem.fromUri(url))
                    player.setMediaSource(media)
                } else {
                    htspNotice = "Playing over HTTP. Pause and rewind unavailable."
                    player.setMediaItem(MediaItem.fromUri(api.liveUrl(uuid)))
                }
                player.prepare()
                player.playWhenReady = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorText = e.message ?: "Could not tune channel"
                if (service == null) retries = 3
                errorCount++
            }
        }
    }

    // During cold start the health check may finish while an HTSP socket is still connecting.
    LaunchedEffect(offline) {
        if (offline && !stopped && channelsReady && source != LiveSource.SATELLITE &&
            repo.service(currentUuid) != null && tuneJob?.isActive == true
        ) tune(currentUuid)
    }

    // A silent socket can remain open after network loss. Leave normal channel startup alone.
    LaunchedEffect(buffering, source, currentUuid, stopped, offline, tuneNonce) {
        if (!buffering || stopped || api.config.satellite.isBlank()) return@LaunchedEffect
        delay(if (offline) 5000 else 15_000)
        if (player.playbackState == Player.STATE_BUFFERING && repo.service(currentUuid) != null) {
            errorText = "Live stream stalled"
            errorCount++
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                errorText = "Playback error: ${error.errorCodeName}" + (error.cause?.message?.let { " — $it" } ?: "")
                errorCount++
            }
            override fun onTracksChanged(t: Tracks) { tracks = t }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                when (state) {
                    Player.STATE_IDLE, Player.STATE_BUFFERING -> Unit
                    Player.STATE_READY -> { errorText = null; retries = 0 }
                    Player.STATE_ENDED -> if (!stopped && tuneJob?.isActive != true) {
                        // A closed HTSP socket drains the queue as EOF, without a player error.
                        errorText = "Live stream ended"
                        errorCount++
                    }
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            htsp.stop()
            player.release()
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_STOP -> {
                    stopped = true
                    tuneJob?.cancel()
                    htsp.stop()
                    player.stop()
                }
                Lifecycle.Event.ON_START -> if (stopped) { stopped = false; tuneNonce++ }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(Unit) {
        runCatching { repo.ensureChannels() }
        channelsReady = true
        runCatching { repo.ensureEpg() }
    }

    LaunchedEffect(currentUuid, channelsReady, tuneNonce) {
        if (!channelsReady) return@LaunchedEffect
        errorText = null
        retries = 0
        tune(currentUuid)
        app.settings.setLastChannel(currentUuid)
    }

    LaunchedEffect(errorCount, currentUuid, tuneNonce, stopped, errorText) {
        if (!stopped && errorText != null && retries < 3) {
            delay(2500)
            if (player.playbackState == Player.STATE_READY) return@LaunchedEffect
            retries++
            tune(currentUuid, retry = true)
        }
    }

    // Server-side subscription problems ("No free adapter", ...).
    val serverStatus by (htsp.subscription?.status ?: htsp.serverStatus).collectAsState()

    // Refresh timeshift position while it's on screen (or we're behind live).
    LaunchedEffect(Unit) {
        while (true) {
            val u = htsp.ui()
            // Only drive recomposition when the position is actually on screen.
            val visible = overlay == Overlay.Controls || overlay == Overlay.Info ||
                u?.paused == true || u?.isLive == false || timeshift?.isLive == false
            if (visible || (u == null) != (timeshift == null)) timeshift = u
            delay(500)
        }
    }

    LaunchedEffect(overlay, overlayNonce) {
        when (overlay) {
            Overlay.Info -> { delay(5000); overlay = Overlay.None }
            Overlay.Controls -> {
                delay(7000)
                if (timeshift?.paused != true) overlay = Overlay.None
            }
            else -> {}
        }
        if (overlay == Overlay.None || overlay == Overlay.Info) runCatching { keyCatcher.requestFocus() }
    }

    val liveNotice by htsp.notice.collectAsState()
    LaunchedEffect(liveNotice) {
        if (liveNotice != null) {
            htspNotice = liveNotice
            htsp.clearNotice()
            tuneNonce++ // retune: back to live
        }
    }

    LaunchedEffect(htspNotice) {
        if (htspNotice != null) { delay(8000); htspNotice = null }
    }

    fun switchTo(uuid: String) {
        if (uuid == currentUuid) return
        previousUuid = currentUuid
        currentUuid = uuid
        overlay = Overlay.Info
        overlayNonce++
    }

    fun zap(delta: Int) {
        if (channels.isEmpty()) return
        val idx = channels.indexOfFirst { it.uuid == currentUuid }.coerceAtLeast(0)
        switchTo(channels[(idx + delta).mod(channels.size)].uuid)
    }

    fun showControls() { overlay = Overlay.Controls; overlayNonce++ }

    LaunchedEffect(numberBuffer) {
        if (numberBuffer.isEmpty()) return@LaunchedEffect
        delay(1500)
        val target = channels.firstOrNull { it.displayNumber == numberBuffer }
            ?: channels.firstOrNull { it.displayNumber.substringBefore('.') == numberBuffer }
        target?.let { switchTo(it.uuid) }
        numberBuffer = ""
    }

    BackHandler {
        if (overlay == Overlay.None) onExit() else overlay = Overlay.None
    }

    val current = channels.firstOrNull { it.uuid == currentUuid }
    val (now, next) = nowNext(epg[currentUuid])
    val panelOpen = overlay == Overlay.Channels || overlay == Overlay.Tracks || overlay == Overlay.Controls || overlay == Overlay.Guide
    val ts = timeshift

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        PlayerVideo(player)

        Box(
            Modifier
                .fillMaxSize()
                .focusRequester(keyCatcher)
                .focusProperties { canFocus = !panelOpen }
                .onKeyEvent { ev ->
                    if (panelOpen) return@onKeyEvent false
                    val code = ev.key.nativeKeyCode
                    // OK: short press = controls (on release), hold = guide.
                    if (code == KEYCODE_DPAD_CENTER || code == KEYCODE_ENTER) {
                        val repeat = ev.nativeKeyEvent.repeatCount
                        when {
                            ev.type == KeyEventType.KeyDown && repeat == 0 -> okDown = true
                            ev.type == KeyEventType.KeyDown && okDown -> { okDown = false; overlay = Overlay.Guide }
                            ev.type == KeyEventType.KeyUp && okDown -> { okDown = false; showControls() }
                        }
                        return@onKeyEvent true
                    }
                    if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (code) {
                        in KEYCODE_0..KEYCODE_9, in KEYCODE_NUMPAD_0..KEYCODE_NUMPAD_9 -> {
                            val digit = if (code <= KEYCODE_9) code - KEYCODE_0 else code - KEYCODE_NUMPAD_0
                            if (numberBuffer.length < 5) numberBuffer += digit
                            true
                        }
                        KEYCODE_DPAD_UP, KEYCODE_CHANNEL_UP -> { zap(+1); true }
                        KEYCODE_DPAD_DOWN, KEYCODE_CHANNEL_DOWN -> { zap(-1); true }
                        KEYCODE_GUIDE -> { overlay = Overlay.Guide; true }
                        KEYCODE_INFO -> { overlay = Overlay.Info; overlayNonce++; true }
                        KEYCODE_MEDIA_PLAY_PAUSE, KEYCODE_MEDIA_PLAY, KEYCODE_MEDIA_PAUSE -> {
                            htsp.togglePause(); showControls(); true
                        }
                        KEYCODE_MEDIA_REWIND -> { htsp.seekBy(-30); showControls(); true }
                        KEYCODE_MEDIA_FAST_FORWARD -> { htsp.seekBy(30); showControls(); true }
                        KEYCODE_DPAD_LEFT -> { overlay = Overlay.Channels; true }
                        KEYCODE_DPAD_RIGHT, KEYCODE_MENU, KEYCODE_CAPTIONS, KEYCODE_MEDIA_AUDIO_TRACK -> {
                            overlay = Overlay.Tracks; true
                        }
                        KEYCODE_LAST_CHANNEL -> { previousUuid?.let { switchTo(it) }; true }
                        else -> false
                    }
                }
                .focusable()
        )

        // Small badge while paused / behind live and nothing else is on screen.
        if (overlay == Overlay.None && ts != null && (ts.paused || !ts.isLive)) {
            TimeshiftBadge(ts, Modifier.align(Alignment.TopEnd).padding(40.dp))
        }

        if (overlay == Overlay.Info || overlay == Overlay.Controls || errorText != null) {
            Column(Modifier.align(Alignment.BottomCenter)) {
                InfoBar(api, current, now, next, ts, showTimeshift = overlay == Overlay.Controls)
                if (overlay == Overlay.Controls) {
                    ControlsRow(
                        ts = ts,
                        onGuide = { overlay = Overlay.Guide },
                        onRewind = { htsp.seekBy(-30); overlayNonce++ },
                        onPlayPause = { htsp.togglePause(); overlayNonce++ },
                        onForward = { htsp.seekBy(30); overlayNonce++ },
                        onLive = { htsp.goLive(); overlayNonce++ },
                        onChannels = { overlay = Overlay.Channels },
                        onTracks = { overlay = Overlay.Tracks },
                        onInteraction = { overlayNonce++ },
                    )
                }
            }
        }
        if (source == LiveSource.SATELLITE && errorText == null) {
            Box(
                Modifier.align(Alignment.TopStart).padding(24.dp)
                    .size(6.dp).background(Color.Yellow, CircleShape)
                    .semantics { contentDescription = "Direct satellite" },
            )
        }
        val problem = errorText ?: serverStatus.takeIf { source == LiveSource.HTSP }
        problem?.let {
            ErrorBanner(it + if (errorText != null && retries < 3) "\nRetrying…" else "", Modifier.align(Alignment.Center))
        }
        htspNotice?.let { ErrorBanner(it, Modifier.align(Alignment.TopCenter).padding(top = 32.dp)) }
        if (numberBuffer.isNotEmpty()) {
            Text(
                numberBuffer,
                style = MaterialTheme.typography.displayMedium,
                modifier = Modifier.align(Alignment.TopEnd).padding(48.dp),
            )
        }
        if (overlay == Overlay.Channels) {
            ChannelListPanel(
                api = api,
                channels = channels,
                epg = epg,
                currentUuid = currentUuid,
                onPick = { switchTo(it); overlay = Overlay.Info; overlayNonce++ },
                modifier = Modifier.align(Alignment.CenterStart),
            )
        }
        if (overlay == Overlay.Guide) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.82f))
                    .padding(horizontal = 48.dp, vertical = 28.dp)
            ) {
                GuideScreen(
                    onWatch = { uuid -> switchTo(uuid); overlay = Overlay.Info; overlayNonce++ },
                    initialChannelUuid = currentUuid,
                    onClose = { overlay = Overlay.None },
                )
            }
        }
        if (overlay == Overlay.Tracks) {
            TracksPanel(
                player = player,
                tracks = tracks,
                onDone = { overlay = Overlay.None },
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
    }
}

@Composable
private fun TimeshiftBadge(ts: TimeshiftUi, modifier: Modifier) {
    Text(
        (if (ts.paused) "❚❚  " else "") + if (ts.isLive) "LIVE" else "−" + fmtClock(ts.behindLiveMs),
        style = MaterialTheme.typography.titleMedium,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color.Black.copy(alpha = 0.7f))
            .padding(horizontal = 14.dp, vertical = 6.dp),
    )
}

@Composable
private fun ControlsRow(
    ts: TimeshiftUi?,
    onGuide: () -> Unit,
    onRewind: () -> Unit,
    onPlayPause: () -> Unit,
    onForward: () -> Unit,
    onLive: () -> Unit,
    onChannels: () -> Unit,
    onTracks: () -> Unit,
    onInteraction: () -> Unit,
) {
    val playPause = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { playPause.requestFocus() } }
    val canShift = ts?.available == true
    Row(
        Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.9f))
            .padding(start = 56.dp, end = 56.dp, bottom = 32.dp)
            .onPreviewKeyEvent { onInteraction(); false },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedButton(onClick = onGuide) { Text("Guide") }
        OutlinedButton(onClick = onRewind, enabled = canShift) { Text("⏪ 30s") }
        Button(onClick = onPlayPause, enabled = canShift, modifier = Modifier.focusRequester(playPause)) {
            Text(if (ts?.paused == true) "▶  Play" else "❚❚  Pause")
        }
        OutlinedButton(onClick = onForward, enabled = canShift && ts?.isLive == false) { Text("30s ⏩") }
        OutlinedButton(onClick = onLive, enabled = canShift && ts?.isLive == false) {
            Text("● LIVE", color = if (ts?.isLive != false) RecordRed else Color.Unspecified)
        }
        Spacer(Modifier.weight(1f))
        OutlinedButton(onClick = onChannels) { Text("Channels") }
        OutlinedButton(onClick = onTracks) { Text("Audio & subtitles") }
    }
}

@Composable
private fun InfoBar(
    api: TvhApi,
    channel: Channel?,
    now: EpgEvent?,
    next: EpgEvent?,
    ts: TimeshiftUi?,
    showTimeshift: Boolean,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.9f))))
            .padding(start = 56.dp, end = 56.dp, top = 64.dp, bottom = if (showTimeshift) 16.dp else 36.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (channel != null) ChannelLogo(api, channel, 96.dp)
                Spacer(Modifier.width(24.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        listOf(channel?.displayNumber.orEmpty(), channel?.name ?: "Tuning…").filter { it.isNotBlank() }.joinToString("  "),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    if (now != null) {
                        Text("${fmtRange(now.start, now.stop)}  ${now.title}", style = MaterialTheme.typography.titleMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val frac = (nowSec() - now.start).toFloat() / (now.stop - now.start).coerceAtLeast(1)
                        ProgressBar(frac, Modifier.width(560.dp))
                        if (now.bestDescription.isNotBlank()) {
                            Text(now.bestDescription, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    } else {
                        Text("No programme information", style = MaterialTheme.typography.bodyMedium)
                    }
                    if (next != null) {
                        Text("Next: ${fmtRange(next.start, next.stop)}  ${next.title}", style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (showTimeshift) {
                when {
                    ts == null -> {}
                    !ts.available -> Text(
                        "Pause/rewind needs Timeshift enabled in tvheadend (Configuration → Recording → Timeshift)",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("Buffer ${fmtClock(ts.bufferMs)}", style = MaterialTheme.typography.labelLarge)
                        ProgressBar(
                            if (ts.bufferMs > 0) ts.positionInBufferMs.toFloat() / ts.bufferMs else 1f,
                            Modifier.weight(1f),
                        )
                        Text(
                            if (ts.isLive) "LIVE" else "−" + fmtClock(ts.behindLiveMs),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (ts.isLive) RecordRed else Color.Unspecified,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelListPanel(
    api: TvhApi,
    channels: List<Channel>,
    epg: Map<String, List<EpgEvent>>,
    currentUuid: String,
    onPick: (String) -> Unit,
    modifier: Modifier,
) {
    val startIndex = channels.indexOfFirst { it.uuid == currentUuid }.coerceAtLeast(0)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (startIndex - 3).coerceAtLeast(0))
    val currentItem = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { currentItem.requestFocus() } }
    // The details panel follows the highlighted channel, but waits for scrolling to pause
    // so holding ▼ through the list doesn't make it flicker.
    var highlighted by remember { mutableStateOf(currentUuid) }
    var shown by remember { mutableStateOf(currentUuid) }
    LaunchedEffect(highlighted) {
        if (highlighted != shown) { delay(300); shown = highlighted }
    }

    Row(modifier.fillMaxHeight()) {
    Box(
        Modifier
            .fillMaxHeight()
            .width(480.dp)
            .background(Color.Black.copy(alpha = 0.85f))
            .padding(vertical = 24.dp, horizontal = 16.dp)
    ) {
        LazyColumn(state = listState) {
            itemsIndexed(channels, key = { _, c -> c.uuid }) { i, ch ->
                val now = nowNext(epg[ch.uuid]).first
                ListItem(
                    selected = ch.uuid == currentUuid,
                    onClick = { onPick(ch.uuid) },
                    leadingContent = { ChannelLogo(api, ch, 40.dp) },
                    headlineContent = {
                        Text(listOf(ch.displayNumber, ch.name).filter { it.isNotBlank() }.joinToString("  "),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    supportingContent = now?.let { { Text(it.title, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                    modifier = (if (i == startIndex) Modifier.focusRequester(currentItem) else Modifier)
                        .onFocusChanged { if (it.isFocused) highlighted = ch.uuid },
                )
            }
        }
    }
    channels.firstOrNull { it.uuid == shown }?.let { ch ->
        ChannelDetails(api, ch, epg[ch.uuid])
    }
    }
}

/** Now/next for the channel highlighted in the channel list, shown beside it. */
@Composable
private fun ChannelDetails(api: TvhApi, channel: Channel, events: List<EpgEvent>?) {
    val (now, next) = nowNext(events)
    Column(
        Modifier
            .fillMaxHeight()
            .width(640.dp)
            .background(Color.Black.copy(alpha = 0.75f))
            .padding(horizontal = 32.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ChannelLogo(api, channel, 56.dp)
            Spacer(Modifier.width(16.dp))
            Text(
                listOf(channel.displayNumber, channel.name).filter { it.isNotBlank() }.joinToString("  "),
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (now == null) {
            Text("No programme information", style = MaterialTheme.typography.bodyMedium)
        } else {
            Text(now.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(fmtRange(now.start, now.stop), style = MaterialTheme.typography.labelLarge)
                val frac = (nowSec() - now.start).toFloat() / (now.stop - now.start).coerceAtLeast(1)
                ProgressBar(frac, Modifier.weight(1f))
                val minsLeft = ((now.stop - nowSec()) / 60).coerceAtLeast(0)
                Text("$minsLeft min left", style = MaterialTheme.typography.labelLarge)
            }
            if (now.bestDescription.isNotBlank()) {
                Text(now.bestDescription, style = MaterialTheme.typography.bodyMedium, maxLines = 9, overflow = TextOverflow.Ellipsis)
            }
        }
        if (next != null) {
            Spacer(Modifier.weight(1f))
            Text(
                "Next  ${fmtRange(next.start, next.stop)}  ${next.title}",
                style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
