package io.github.tvhtv.ui.guide

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.activity.compose.BackHandler
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.tvhtv.app
import io.github.tvhtv.data.Channel
import io.github.tvhtv.data.EpgEvent
import io.github.tvhtv.data.TvhApi
import io.github.tvhtv.data.nowSec
import io.github.tvhtv.ui.Accent
import io.github.tvhtv.ui.ChannelLogo
import io.github.tvhtv.ui.LoadingBox
import io.github.tvhtv.ui.MessageBox
import io.github.tvhtv.ui.RecordRed
import io.github.tvhtv.ui.fmtDay
import io.github.tvhtv.ui.fmtRange
import io.github.tvhtv.ui.fmtTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val SLOT = 1800L          // 30 minutes
private const val WINDOW = 4 * SLOT     // 2 hours visible
private val HEADER_W = 220.dp
private val ROW_H = 60.dp

private fun floorSlot(t: Long) = t / SLOT * SLOT

/**
 * TV guide grid. The whole grid is a single focus target: the D-pad moves a "cursor"
 * (row + point in time) rather than moving Compose focus between hundreds of cells,
 * which keeps navigation predictable and fast on TV hardware.
 */
@Composable
fun GuideScreen(
    onWatch: (String) -> Unit,
    /** Overlay mode (inside the player): opens on this channel, grabs focus, Back calls [onClose]. */
    initialChannelUuid: String? = null,
    onClose: (() -> Unit)? = null,
) {
    val isOverlay = onClose != null
    val repo = LocalContext.current.app.repo
    val channels by repo.channels.collectAsState()
    val epg by repo.epg.collectAsState()
    val api by repo.api.collectAsState()
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        try {
            repo.ensureChannels()
            repo.ensureEpg()
        } catch (e: Exception) {
            error = e.message ?: e.toString()
        }
        loading = false
    }

    if (channels.isEmpty()) {
        if (loading) LoadingBox("Loading guide…") else MessageBox(error ?: "No channels")
        return
    }

    val horizon = if (api?.config?.satellite.isNullOrBlank()) 36 * 3600L else 7 * 86400L
    val nowFloor = remember { floorSlot(nowSec()) }
    var windowStart by remember { mutableLongStateOf(nowFloor) }
    val initialRow = remember { channels.indexOfFirst { it.uuid == initialChannelUuid }.coerceAtLeast(0) }
    var row by remember { mutableIntStateOf(initialRow) }
    var cursor by remember { mutableLongStateOf(nowSec()) }
    var hasFocus by remember { mutableStateOf(false) }
    var dialogEvent by remember { mutableStateOf<EpgEvent?>(null) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (initialRow - 3).coerceAtLeast(0))
    val gridFocus = remember { FocusRequester() }
    if (isOverlay) {
        LaunchedEffect(Unit) { runCatching { gridFocus.requestFocus() } }
        BackHandler(enabled = dialogEvent == null) { onClose() }
    }
    val scope = rememberCoroutineScope()

    val safeRow = row.coerceIn(0, channels.lastIndex)
    val rowChannel = channels[safeRow]
    val rowEvents = epg[rowChannel.uuid].orEmpty()
    val selected = rowEvents.firstOrNull { it.start <= cursor && cursor < it.stop }

    fun moveCursorTo(t: Long) {
        cursor = t
        if (t < windowStart) windowStart = maxOf(nowFloor, floorSlot(t))
        else if (t >= windowStart + WINDOW) windowStart = floorSlot(t)
    }

    fun bringRowIntoView(r: Int) = scope.launch {
        val visible = listState.layoutInfo.visibleItemsInfo
        val first = listState.firstVisibleItemIndex
        val fullyVisible = (visible.size - 1).coerceAtLeast(1)
        if (r < first) listState.scrollToItem(r)
        else if (r >= first + fullyVisible) listState.scrollToItem(r - fullyVisible + 1)
    }

    fun setRow(r: Int) {
        row = r.coerceIn(0, channels.lastIndex)
        bringRowIntoView(row)
    }

    fun onKey(ev: KeyEvent): Boolean {
        if (ev.type != KeyEventType.KeyDown) return false
        return when (ev.key) {
            Key.DirectionUp -> if (safeRow > 0) { setRow(safeRow - 1); true } else isOverlay // main screen: let focus go to tabs
            Key.DirectionDown -> { setRow(safeRow + 1); true }
            Key.ChannelUp, Key.PageUp -> { setRow(safeRow - 8); true }
            Key.ChannelDown, Key.PageDown -> { setRow(safeRow + 8); true }
            Key.DirectionLeft -> {
                val anchor = selected?.start ?: cursor
                val prev = rowEvents.lastOrNull { it.start < anchor }
                if (prev != null && prev.stop > nowFloor) moveCursorTo(maxOf(prev.start, nowFloor))
                else if (windowStart > nowFloor) { windowStart -= SLOT; cursor = windowStart }
                true
            }
            Key.DirectionRight -> {
                val anchor = selected?.start ?: cursor
                val next = rowEvents.firstOrNull { it.start > anchor }
                if (next != null) moveCursorTo(next.start)
                else if (windowStart + WINDOW < nowFloor + horizon) { windowStart += SLOT; cursor = maxOf(cursor, windowStart) }
                true
            }
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                // Ignore auto-repeat, e.g. from the long-press of OK that opened the overlay guide.
                if (ev.nativeKeyEvent.repeatCount > 0) return true
                val onNow = selected != null && selected.start <= nowSec() && nowSec() < selected.stop
                when {
                    selected == null -> onWatch(rowChannel.uuid)
                    isOverlay && onNow -> onWatch(rowChannel.uuid) // switch channel straight away
                    else -> dialogEvent = selected
                }
                true
            }
            Key.MediaPlay, Key.MediaPlayPause -> { onWatch(rowChannel.uuid); true }
            else -> false
        }
    }

    // The details panel (text layout is expensive on TV CPUs) only updates once the cursor rests.
    var detailsEvent by remember { mutableStateOf<EpgEvent?>(null) }
    var detailsChannel by remember { mutableStateOf(rowChannel) }
    LaunchedEffect(selected, rowChannel) {
        delay(110)
        detailsEvent = selected
        detailsChannel = rowChannel
    }

    Column(Modifier.fillMaxSize()) {
        GuideDetails(detailsEvent, detailsChannel)
        TimeHeader(windowStart)
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .focusRequester(gridFocus)
                .onFocusChanged { hasFocus = it.hasFocus }
                .onKeyEvent(::onKey)
                .focusable()
        ) {
            // Rows don't depend on the selection, so moving the cursor never recomposes them.
            LazyColumn(state = listState, userScrollEnabled = false, modifier = Modifier.fillMaxSize()) {
                items(channels, key = { it.uuid }) { ch ->
                    GuideRow(channel = ch, events = epg[ch.uuid].orEmpty(), windowStart = windowStart, api = api)
                }
            }
            // Selection highlight: a single overlay drawn on top of the rows.
            if (hasFocus) {
                val sel = selected
                Spacer(
                    Modifier.matchParentSize().drawBehind {
                        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == safeRow } ?: return@drawBehind
                        val vpad = 2.dp.toPx()
                        val top = item.offset + vpad
                        val h = item.size - 2 * vpad
                        val radius = CornerRadius(4.dp.toPx())
                        val headerW = HEADER_W.toPx()
                        drawRoundRect(Accent.copy(alpha = 0.30f), Offset(0f, top), Size(headerW, h), radius)
                        if (sel != null) {
                            val gridX = headerW + 4.dp.toPx()
                            val perSec = (size.width - gridX) / WINDOW
                            val s = maxOf(sel.start, windowStart)
                            val e = minOf(sel.stop, windowStart + WINDOW)
                            if (e > s) {
                                val x = gridX + (s - windowStart) * perSec
                                val w = (e - s) * perSec - 2.dp.toPx()
                                drawRoundRect(Accent.copy(alpha = 0.35f), Offset(x, top), Size(w, h), radius)
                                drawRoundRect(Color.White, Offset(x, top), Size(w, h), radius, style = Stroke(2.dp.toPx()))
                            }
                        }
                    }
                )
            }
        }
    }

    dialogEvent?.let { ev ->
        ProgrammeDialog(
            event = ev,
            channelName = channels.firstOrNull { it.uuid == ev.channelUuid }?.name ?: ev.channelName,
            onWatch = { uuid -> dialogEvent = null; onWatch(uuid) },
            onDismiss = { dialogEvent = null },
        )
    }
}

@Composable
private fun GuideDetails(event: EpgEvent?, channel: Channel) {
    Column(Modifier.fillMaxWidth().height(116.dp).padding(bottom = 8.dp)) {
        if (event == null) {
            Text(channel.name, style = MaterialTheme.typography.titleLarge)
            Text("No programme information", style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(event.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (event.isRecordingScheduled) Text("  ● REC", color = RecordRed, style = MaterialTheme.typography.labelLarge)
        }
        Text(
            listOf(channel.name, fmtDay(event.start), fmtRange(event.start, event.stop), event.episodeOnscreen)
                .filter { it.isNotBlank() }.joinToString("  ·  "),
            style = MaterialTheme.typography.labelLarge,
        )
        Text(event.bestDescription, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TimeHeader(windowStart: Long) {
    Row(Modifier.fillMaxWidth().height(28.dp)) {
        Text(fmtDay(windowStart), Modifier.width(HEADER_W + 4.dp), style = MaterialTheme.typography.labelLarge)
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
            val slotW = maxWidth / 4f
            for (k in 0 until 4) {
                Text(
                    fmtTime(windowStart + k * SLOT),
                    Modifier.offset(x = slotW * k.toFloat()).padding(start = 4.dp),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun GuideRow(
    channel: Channel,
    events: List<EpgEvent>,
    windowStart: Long,
    api: TvhApi?,
) {
    val shape = RoundedCornerShape(4.dp)
    val headerBg = Color(0xFF1E272C)
    val textMeasurer = rememberTextMeasurer(cacheSize = 64)
    val titleStyle = MaterialTheme.typography.bodyMedium.copy(color = Color.White)
    val timeStyle = MaterialTheme.typography.labelSmall.copy(color = Color(0xFFB0BEC5))

    Row(Modifier.fillMaxWidth().height(ROW_H).padding(vertical = 2.dp)) {
        Row(
            Modifier.width(HEADER_W).fillMaxHeight().background(headerBg, shape).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChannelLogo(api, channel, 40.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                listOf(channel.displayNumber, channel.name).filter { it.isNotBlank() }.joinToString(" "),
                style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(4.dp))
        // All programme blocks of a row are drawn on one canvas: far cheaper than one
        // composable per programme when the grid scrolls on low-end TV hardware.
        Spacer(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .clipToBounds()
                .drawWithCache {
                    val windowEnd = windowStart + WINDOW
                    val perSec = size.width / WINDOW
                    val gap = 2.dp.toPx()
                    val pad = 8.dp.toPx()
                    val radius = CornerRadius(4.dp.toPx())
                    val dot = 4.dp.toPx()
                    val blockBg = Color(0xFF263238)

                    class Block(val x: Float, val w: Float, val rec: Boolean,
                                val title: TextLayoutResult?, val time: TextLayoutResult?)

                    val blocks = events.filter { it.stop > windowStart && it.start < windowEnd }.map { e ->
                        val s = maxOf(e.start, windowStart)
                        val en = minOf(e.stop, windowEnd)
                        val x = (s - windowStart) * perSec
                        val w = ((en - s) * perSec - gap).coerceAtLeast(0f)
                        val textW = (w - 2 * pad - if (e.isRecordingScheduled) 3 * dot else 0f).toInt()
                        val title = if (textW > 8) textMeasurer.measure(
                            e.title, titleStyle, overflow = TextOverflow.Ellipsis, maxLines = 1,
                            constraints = Constraints(maxWidth = textW),
                        ) else null
                        val time = if (textW > 8) textMeasurer.measure(
                            fmtTime(e.start), timeStyle, maxLines = 1, overflow = TextOverflow.Clip,
                            constraints = Constraints(maxWidth = textW),
                        ) else null
                        Block(x, w, e.isRecordingScheduled, title, time)
                    }
                    val now = nowSec()
                    val nowX = if (now in windowStart until windowEnd) (now - windowStart) * perSec else null

                    onDrawBehind {
                        for (b in blocks) {
                            drawRoundRect(blockBg, Offset(b.x, 0f), Size(b.w, size.height), radius)
                            var tx = b.x + pad
                            val textH = (b.title?.size?.height ?: 0) + (b.time?.size?.height ?: 0)
                            val ty = (size.height - textH) / 2f
                            if (b.rec) {
                                drawCircle(RecordRed, dot, Offset(tx + dot, ty + (b.title?.size?.height ?: 0) / 2f))
                                tx += 3 * dot
                            }
                            b.title?.let { drawText(it, topLeft = Offset(tx, ty)) }
                            b.time?.let { drawText(it, topLeft = Offset(b.x + pad, ty + (b.title?.size?.height ?: 0))) }
                        }
                        nowX?.let { drawRect(RecordRed.copy(alpha = 0.8f), Offset(it, 0f), Size(2.dp.toPx(), size.height)) }
                    }
                }
        )
    }
}
