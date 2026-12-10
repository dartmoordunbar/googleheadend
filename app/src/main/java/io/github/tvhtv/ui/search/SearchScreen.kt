package io.github.tvhtv.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Switch
import androidx.tv.material3.Text
import io.github.tvhtv.app
import io.github.tvhtv.ui.dpadFocusEscape
import io.github.tvhtv.data.EpgEvent
import io.github.tvhtv.data.nowSec
import io.github.tvhtv.reminders.Reminders
import io.github.tvhtv.ui.Accent
import io.github.tvhtv.ui.ChannelLogo
import io.github.tvhtv.ui.MessageBox
import io.github.tvhtv.ui.RecordRed
import io.github.tvhtv.ui.fmtDay
import io.github.tvhtv.ui.fmtRange
import io.github.tvhtv.ui.guide.ProgrammeDialog
import kotlinx.coroutines.delay

/** Search the TV guide by title (optionally descriptions too). */
@Composable
fun SearchScreen(onWatch: (String) -> Unit) {
    val context = LocalContext.current
    val repo = context.app.repo
    val channels by repo.channels.collectAsState()
    val api by repo.api.collectAsState()
    val reminders by Reminders.all(context).collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var fulltext by rememberSaveable { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<EpgEvent>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<EpgEvent?>(null) }
    var refresh by remember { mutableStateOf(0) }

    LaunchedEffect(Unit) { runCatching { repo.ensureChannels() } }
    LaunchedEffect(query, fulltext, refresh) {
        val q = query.trim()
        if (q.length < 2) { results = null; error = null; return@LaunchedEffect }
        delay(400) // wait for typing to pause
        try {
            results = repo.requireApi().searchEpg(q, fulltext).filter { it.stop > nowSec() }
            error = null
        } catch (e: Exception) {
            error = e.message ?: e.toString()
        }
    }

    Column(Modifier.fillMaxSize()) {
        // Toggle below the field: on a remote, ◀/▶ inside a text field move the cursor.
        OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { androidx.compose.material3.Text("Search programmes") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { refresh++ }),
                modifier = Modifier.width(640.dp).dpadFocusEscape(),
            )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Switch(checked = fulltext, onCheckedChange = { fulltext = it })
            Text("Also search descriptions", style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(16.dp))
        val list = results
        Box(Modifier.fillMaxSize()) {
            when {
                error != null -> MessageBox("Search failed:\n$error")
                query.trim().length < 2 -> MessageBox("Type at least two letters — e.g. a programme or film name")
                list == null -> MessageBox("Searching…")
                list.isEmpty() -> MessageBox("Nothing found in the next few days")
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(list, key = { it.eventId }) { e ->
                        val ch = channels.firstOrNull { it.uuid == e.channelUuid }
                        val onNow = e.start <= nowSec()
                        ListItem(
                            selected = false,
                            onClick = { selected = e },
                            leadingContent = { if (ch != null) ChannelLogo(api, ch, 48.dp) },
                            headlineContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (onNow) Text("ON NOW  ", color = Accent, style = MaterialTheme.typography.labelLarge)
                                    Text(e.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (e.isRecordingScheduled) Text("  ● REC", color = RecordRed, style = MaterialTheme.typography.labelLarge)
                                    if (reminders.any { it.eventId == e.eventId }) Text("  🔔", style = MaterialTheme.typography.labelLarge)
                                }
                            },
                            supportingContent = {
                                Text(
                                    listOf(ch?.name ?: e.channelName, fmtDay(e.start), fmtRange(e.start, e.stop), e.subtitle.takeIf { it != e.bestDescription }.orEmpty())
                                        .filter { it.isNotBlank() }.joinToString("  ·  "),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    selected?.let { e ->
        ProgrammeDialog(
            event = e,
            channelName = channels.firstOrNull { it.uuid == e.channelUuid }?.name ?: e.channelName,
            onWatch = { uuid -> selected = null; onWatch(uuid) },
            onDismiss = { selected = null },
        )
    }
}
