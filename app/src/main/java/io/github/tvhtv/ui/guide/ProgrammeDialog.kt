package io.github.tvhtv.ui.guide

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.collectAsState
import androidx.tv.material3.Button
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import io.github.tvhtv.app
import io.github.tvhtv.data.EpgEvent
import io.github.tvhtv.data.nowSec
import io.github.tvhtv.reminders.Reminders
import io.github.tvhtv.ui.RecordRed
import io.github.tvhtv.ui.fmtDay
import io.github.tvhtv.ui.fmtRange
import kotlinx.coroutines.launch

@Composable
fun ProgrammeDialog(
    event: EpgEvent,
    channelName: String,
    /** Called with the channel uuid of the programme being shown. */
    onWatch: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val repo = context.app.repo
    val offline by repo.offline.collectAsState()
    val channels by repo.channels.collectAsState()
    val reminders by Reminders.all(context).collectAsState()
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf(event) }
    var others by remember { mutableStateOf<List<EpgEvent>?>(null) }
    var showOthers by remember { mutableStateOf(false) }
    val hasReminder = reminders.any { it.eventId == current.eventId }
    val currentChannelName = channels.firstOrNull { it.uuid == current.channelUuid }?.name ?: current.channelName.ifBlank { channelName }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val firstButton = remember { FocusRequester() }
    val isOnNow = current.start <= nowSec() && nowSec() < current.stop

    fun act(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() } catch (e: Exception) { message = "Failed: ${e.message}" } finally { busy = false }
        }
    }

    LaunchedEffect(Unit) { runCatching { firstButton.requestFocus() } }

    // The platform default dialog width is narrower than 720dp on a TV, which squeezed the
    // last button in the row below; let the dialog take the width we ask for.
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.width(720.dp)) {
            Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(current.title, style = MaterialTheme.typography.headlineSmall)
                if (current.subtitle.isNotBlank() && current.subtitle != current.bestDescription) {
                    Text(current.subtitle, style = MaterialTheme.typography.titleSmall)
                }
                Text(
                    listOf(currentChannelName, fmtDay(current.start), fmtRange(current.start, current.stop), current.episodeOnscreen)
                        .filter { it.isNotBlank() }.joinToString("  ·  "),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (current.isRecordingScheduled) {
                    Text("● Recording scheduled", color = RecordRed, style = MaterialTheme.typography.labelLarge)
                }
                if (hasReminder) {
                    Text("🔔 Reminder set", style = MaterialTheme.typography.labelLarge)
                }
                Text(current.bestDescription, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 8, overflow = TextOverflow.Ellipsis)
                message?.let { Text(it, style = MaterialTheme.typography.labelLarge) }

                // FlowRow, not Row: with five buttons a Row squeezes the last one until its label
                // wraps; a FlowRow moves it to a second line instead.
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    if (isOnNow) {
                        Button(onClick = { onWatch(current.channelUuid) }, modifier = Modifier.focusRequester(firstButton)) { Text("Watch") }
                    }
                    val recModifier = if (isOnNow) Modifier else Modifier.focusRequester(firstButton)
                    if (offline) {
                        Text("DVR offline")
                    } else if (!current.isRecordingScheduled) {
                        Button(onClick = {
                            act {
                                val uuid = repo.requireApi().recordEvent(current.eventId)
                                current = current.copy(dvrUuid = uuid ?: "pending", dvrState = "scheduled")
                                repo.updateEvent(current)
                                message = "Recording scheduled"
                            }
                        }, modifier = recModifier, enabled = !busy) { Text("Record") }
                        OutlinedButton(onClick = {
                            act {
                                repo.requireApi().recordSeries(current.eventId)
                                message = "Series recording added — refreshing guide…"
                                repo.ensureEpg(force = true)
                                repo.epg.value[current.channelUuid]?.firstOrNull { it.eventId == current.eventId }?.let { current = it }
                                message = "Series recording added"
                            }
                        }, enabled = !busy) { Text("Record series") }
                    } else {
                        Button(onClick = {
                            act {
                                val uuid = current.dvrUuid
                                if (uuid != null && uuid != "pending") repo.requireApi().cancelRecording(uuid)
                                current = current.copy(dvrUuid = null, dvrState = null)
                                repo.updateEvent(current)
                                message = "Recording cancelled"
                            }
                        }, modifier = recModifier, enabled = !busy) { Text("Cancel recording") }
                    }
                    if (!isOnNow) {
                        OutlinedButton(onClick = {
                            if (hasReminder) {
                                Reminders.remove(context, current.eventId)
                                message = "Reminder cancelled"
                            } else {
                                Reminders.add(context, current, currentChannelName)
                                message = "We'll remind you a minute before it starts"
                            }
                        }, modifier = if (offline) recModifier else Modifier) { Text(if (hasReminder) "Cancel reminder" else "Remind me") }
                    }
                    OutlinedButton(enabled = !offline, onClick = {
                        showOthers = !showOthers
                        if (showOthers && others == null) act {
                            others = repo.requireApi().searchEpg(current.title, limit = 50)
                                .filter { it.title.equals(current.title, ignoreCase = true) && it.eventId != current.eventId && it.stop > nowSec() }
                        }
                    }) { Text(if (showOthers) "Hide showings" else "Other showings") }
                    OutlinedButton(onClick = onDismiss) { Text("Close") }
                }
                if (showOthers) {
                    val list = others
                    when {
                        list == null -> Text("Looking…", style = MaterialTheme.typography.bodyMedium)
                        list.isEmpty() -> Text("No other showings in the guide", style = MaterialTheme.typography.bodyMedium)
                        else -> LazyColumn(Modifier.heightIn(max = 220.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(list.take(12), key = { it.eventId }) { o ->
                                val ch = channels.firstOrNull { it.uuid == o.channelUuid }?.name ?: o.channelName
                                ListItem(
                                    selected = false,
                                    onClick = { current = o; message = null; showOthers = false; others = null },
                                    headlineContent = {
                                        Text(
                                            listOf(fmtDay(o.start), fmtRange(o.start, o.stop), ch, o.subtitle.takeIf { it != o.bestDescription }.orEmpty())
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
        }
    }
}
