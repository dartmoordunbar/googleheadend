package io.github.tvhtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import coil3.compose.AsyncImage
import io.github.tvhtv.data.Channel
import io.github.tvhtv.data.TvhApi
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.material3.MaterialTheme as M3Theme
import androidx.compose.material3.darkColorScheme as m3DarkColorScheme

/**
 * Text fields swallow ▲/▼ on TV remotes, trapping focus. Move focus out instead.
 * (◀/▶ still move the cursor within the text.)
 */
fun Modifier.dpadFocusEscape(): Modifier = composed {
    val focus = LocalFocusManager.current
    onPreviewKeyEvent { ev ->
        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (ev.key) {
            Key.DirectionDown -> focus.moveFocus(FocusDirection.Down)
            Key.DirectionUp -> focus.moveFocus(FocusDirection.Up)
            else -> false
        }
    }
}

val Accent = Color(0xFF4FC3F7)
val RecordRed = Color(0xFFE53935)

@Composable
fun TvhTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Accent)) {
        M3Theme(colorScheme = m3DarkColorScheme(primary = Accent)) {
            content()
        }
    }
}

@Composable
fun LoadingBox(text: String = "Loading…") = MessageBox(text)

@Composable
fun MessageBox(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    }
}

@Composable
fun ChannelLogo(api: TvhApi?, channel: Channel, size: Dp, modifier: Modifier = Modifier) {
    val url = api?.iconUrl(channel.icon)
    if (url != null) {
        AsyncImage(
            model = url,
            contentDescription = channel.name,
            contentScale = ContentScale.Fit,
            modifier = modifier.size(size),
        )
    } else {
        Box(
            modifier
                .size(size)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xFF263238))
                .padding(2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                channel.name.take(3).uppercase(),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        }
    }
}

private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
private val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())

private fun zoned(sec: Long) = Instant.ofEpochSecond(sec).atZone(ZoneId.systemDefault())

fun fmtTime(sec: Long): String = timeFmt.format(zoned(sec))
fun fmtDay(sec: Long): String = dayFmt.format(zoned(sec))
fun fmtRange(start: Long, stop: Long) = "${fmtTime(start)}–${fmtTime(stop)}"

fun fmtDuration(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    return if (h > 0) "${h}h ${m}m" else "${m}m"
}

fun fmtClock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

fun fmtSize(bytes: Long): String = when {
    bytes <= 0 -> ""
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    else -> "%d MB".format(bytes / (1L shl 20))
}
