package io.github.tvhtv.ui.channels

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import io.github.tvhtv.app
import io.github.tvhtv.data.Channel
import io.github.tvhtv.data.EpgEvent
import io.github.tvhtv.data.TvhApi
import io.github.tvhtv.data.nowNext
import io.github.tvhtv.data.nowSec
import io.github.tvhtv.ui.Accent
import io.github.tvhtv.ui.LoadingBox
import io.github.tvhtv.ui.MessageBox
import io.github.tvhtv.ui.fmtRange
import io.github.tvhtv.ui.fmtTime
import kotlinx.coroutines.delay

private val Muted = Color(0xFFB0BEC5)

@Composable
fun ChannelsScreen(onWatch: (String) -> Unit) {
    val repo = LocalContext.current.app.repo
    val channels by repo.channels.collectAsState()
    val epg by repo.epg.collectAsState()
    val api by repo.api.collectAsState()
    var error by remember { mutableStateOf<String?>(null) }
    var focusedUuid by remember { mutableStateOf<String?>(null) }
    var heroUuid by remember { mutableStateOf<String?>(null) }
    var now by remember { mutableLongStateOf(nowSec()) }

    LaunchedEffect(Unit) {
        try {
            repo.ensureChannels()
            repo.ensureEpg()
        } catch (e: Exception) {
            error = e.message ?: e.toString()
        }
    }
    // Keep progress bars and "now" programmes current.
    LaunchedEffect(Unit) {
        while (true) { delay(30_000); now = nowSec() }
    }
    // The detail panel follows focus once it rests (text layout is costly on TV CPUs).
    LaunchedEffect(focusedUuid) {
        delay(120)
        heroUuid = focusedUuid
    }

    when {
        channels.isEmpty() && error != null -> MessageBox("Couldn't load channels:\n$error")
        channels.isEmpty() -> LoadingBox()
        else -> Column(Modifier.fillMaxSize()) {
            val hero = channels.firstOrNull { it.uuid == heroUuid } ?: channels.first()
            HeroPanel(api, hero, epg[hero.uuid], now)
            Spacer(Modifier.height(12.dp))
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(channels, key = { it.uuid }) { ch ->
                    ChannelCard(
                        api = api,
                        channel = ch,
                        events = epg[ch.uuid],
                        now = now,
                        onClick = { onWatch(ch.uuid) },
                        modifier = Modifier.onFocusChanged { if (it.isFocused) focusedUuid = ch.uuid },
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroPanel(api: TvhApi?, channel: Channel, events: List<EpgEvent>?, now: Long) {
    val (cur, next) = nowNext(events, now)
    Row(
        Modifier
            .fillMaxWidth()
            .height(176.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF1B2328))
            .padding(horizontal = 24.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Logo(api, channel, width = 168.dp, height = 96.dp)
        Spacer(Modifier.width(28.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                listOf(channel.displayNumber, channel.name).filter { it.isNotBlank() }.joinToString("  ·  "),
                style = MaterialTheme.typography.titleSmall, color = Muted, maxLines = 1,
            )
            if (cur == null) {
                Text("No programme information", style = MaterialTheme.typography.headlineSmall)
            } else {
                Text(
                    cur.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(fmtRange(cur.start, cur.stop), style = MaterialTheme.typography.titleSmall)
                    Progress(cur, now, Modifier.width(260.dp), height = 5.dp)
                    Text("${((cur.stop - now) / 60).coerceAtLeast(0)} min left", style = MaterialTheme.typography.titleSmall, color = Muted)
                }
                if (cur.bestDescription.isNotBlank()) {
                    Text(cur.bestDescription, style = MaterialTheme.typography.bodyMedium, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (next != null) {
                Text(
                    "Next  ${fmtTime(next.start)}  ${next.title}",
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ChannelCard(
    api: TvhApi?,
    channel: Channel,
    events: List<EpgEvent>?,
    now: Long,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val (cur, next) = nowNext(events, now)
    Card(
        onClick = onClick,
        modifier = modifier.height(150.dp),
        scale = CardDefaults.scale(focusedScale = 1.04f),
        colors = CardDefaults.colors(containerColor = Color(0xFF232C31), focusedContainerColor = Color(0xFF37474F)),
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Logo(api, channel, width = 64.dp, height = 36.dp)
                Spacer(Modifier.width(12.dp))
                Text(channel.displayNumber, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Text(channel.name, style = MaterialTheme.typography.bodyMedium, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                cur?.title ?: "No programme information",
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (cur != null) {
                Progress(cur, now, Modifier.fillMaxWidth(), height = 3.dp)
                Spacer(Modifier.height(6.dp))
                Text(
                    fmtRange(cur.start, cur.stop) + (next?.let { "   ·   Next ${it.title}" } ?: ""),
                    style = MaterialTheme.typography.labelMedium, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun Progress(e: EpgEvent, now: Long, modifier: Modifier, height: Dp) {
    val frac = ((now - e.start).toFloat() / (e.stop - e.start).coerceAtLeast(1)).coerceIn(0f, 1f)
    Box(modifier.height(height).clip(RoundedCornerShape(height)).background(Color.White.copy(alpha = 0.18f))) {
        Box(Modifier.fillMaxWidth(frac).height(height).background(Accent))
    }
}

/** Channel logo fitted into a wide slot (logos are mostly landscape). */
@Composable
private fun Logo(api: TvhApi?, channel: Channel, width: Dp, height: Dp) {
    val url = api?.iconUrl(channel.icon)
    Box(Modifier.size(width, height), contentAlignment = Alignment.Center) {
        if (url != null) {
            AsyncImage(model = url, contentDescription = channel.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        } else {
            Text(channel.name.take(4).uppercase(), style = MaterialTheme.typography.titleSmall, color = Muted, maxLines = 1)
        }
    }
}
