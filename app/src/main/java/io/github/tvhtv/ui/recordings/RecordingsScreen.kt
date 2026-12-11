package io.github.tvhtv.ui.recordings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Button
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Surface
import androidx.tv.material3.Tab
import androidx.tv.material3.TabRow
import androidx.tv.material3.Text
import io.github.tvhtv.app
import io.github.tvhtv.data.DvrEntry
import io.github.tvhtv.tif.WatchNext
import io.github.tvhtv.ui.LoadingBox
import io.github.tvhtv.ui.MessageBox
import io.github.tvhtv.ui.RecordRed
import io.github.tvhtv.ui.fmtClock
import io.github.tvhtv.ui.fmtDay
import io.github.tvhtv.ui.fmtDuration
import io.github.tvhtv.ui.fmtRange
import io.github.tvhtv.ui.fmtSize
import kotlinx.coroutines.launch

private val KINDS = listOf("finished" to "Recorded", "upcoming" to "Scheduled", "failed" to "Failed")

@Composable
fun RecordingsScreen(
    onPlay: (uuid: String, title: String, resume: Boolean) -> Unit,
    /** Attached to the selected Recorded/Scheduled/Failed tab, so the main tab row can ▼ to it. */
    entryFocus: FocusRequester = remember { FocusRequester() },
    /** Where ▲ from the Recorded/Scheduled/Failed row goes (the main Recordings tab). */
    upFocus: FocusRequester = FocusRequester.Default,
) {
    val repo = LocalContext.current.app.repo
    var kind by rememberSaveable { mutableIntStateOf(0) }
    var entries by remember { mutableStateOf<List<DvrEntry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var action by remember { mutableStateOf<DvrEntry?>(null) }

    LaunchedEffect(kind, reload) {
        error = null
        entries = null
        try {
            entries = repo.requireApi().dvr(KINDS[kind].first)
        } catch (e: Exception) {
            error = e.message ?: e.toString()
        }
    }

    Column(Modifier.fillMaxSize()) {
        // Focus enters this row via explicit requesters (▼ from the main tab, ▲ from the first
        // list item): geometric search tends to skip it because it's narrow and left-aligned.
        val tabFocus = remember { List(KINDS.size) { FocusRequester() } }
        TabRow(selectedTabIndex = kind) {
            KINDS.forEachIndexed { i, (_, label) ->
                Tab(
                    selected = i == kind,
                    onFocus = { kind = i },
                    modifier = Modifier
                        .focusRequester(tabFocus[i])
                        .focusProperties { up = upFocus }
                        .then(if (i == kind) Modifier.focusRequester(entryFocus) else Modifier),
                ) {
                    Text(label, Modifier.padding(horizontal = 14.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        val list = entries
        Box(Modifier.fillMaxSize()) {
            when {
                error != null -> MessageBox("Couldn't load recordings:\n$error")
                list == null -> LoadingBox()
                list.isEmpty() -> MessageBox("Nothing here")
                else -> LazyColumn(
                    contentPadding = PaddingValues(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(list, key = { _, e -> e.uuid }) { index, e ->
                        ListItem(
                            modifier = if (index == 0) Modifier.focusProperties { up = tabFocus[kind] } else Modifier,
                            selected = false,
                            onClick = { action = e },
                            headlineContent = {
                                Row {
                                    if (e.isRecording) Text("● ", color = RecordRed)
                                    Text(e.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            },
                            supportingContent = {
                                Text(
                                    listOf(
                                        e.channelName, fmtDay(e.start), fmtRange(e.start, e.stop),
                                        fmtDuration(if (e.duration > 0) e.duration else e.stop - e.start),
                                        fmtSize(e.filesize),
                                        if (kind == 2) e.status else "",
                                    ).filter { it.isNotBlank() }.joinToString("  ·  "),
                                    maxLines = 1,
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    action?.let { e ->
        RecordingActionDialog(
            entry = e,
            kind = KINDS[kind].first,
            onPlay = { resume -> action = null; onPlay(e.uuid, e.title, resume) },
            onChanged = { action = null; reload++ },
            onDismiss = { action = null },
        )
    }
}

@Composable
private fun RecordingActionDialog(
    entry: DvrEntry,
    kind: String,
    onPlay: (resume: Boolean) -> Unit,
    onChanged: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.app
    val scope = rememberCoroutineScope()
    var resumeAt by remember { mutableLongStateOf(0L) }
    var confirmDelete by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        if (kind == "finished") resumeAt = app.settings.resumePosition(entry.uuid)
        runCatching { first.requestFocus() }
    }

    fun act(block: suspend () -> Unit) = scope.launch {
        try { block(); onChanged() } catch (e: Exception) { message = "Failed: ${e.message}" }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.width(720.dp)) {
            Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(entry.title, style = MaterialTheme.typography.headlineSmall)
                Text(
                    listOf(entry.channelName, fmtDay(entry.start), fmtRange(entry.start, entry.stop))
                        .filter { it.isNotBlank() }.joinToString("  ·  "),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (entry.status.isNotBlank()) Text(entry.status, style = MaterialTheme.typography.labelLarge)
                Text(entry.bestDescription, style = MaterialTheme.typography.bodyMedium, maxLines = 6, overflow = TextOverflow.Ellipsis)
                message?.let { Text(it) }

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
                    when (kind) {
                        "finished" -> {
                            if (resumeAt > 0) {
                                Button(onClick = { onPlay(true) }, Modifier.focusRequester(first)) { Text("Resume from ${fmtClock(resumeAt)}") }
                                OutlinedButton(onClick = { onPlay(false) }) { Text("Play from start") }
                            } else {
                                Button(onClick = { onPlay(false) }, Modifier.focusRequester(first)) { Text("Play") }
                            }
                            DeleteButton(confirmDelete, { confirmDelete = true }) {
                                act {
                                    app.repo.requireApi().removeRecording(entry.uuid)
                                    app.settings.setResumePosition(entry.uuid, 0)
                                    WatchNext.remove(context, entry.uuid)
                                }
                            }
                        }
                        "upcoming" -> {
                            if (entry.isRecording) {
                                Button(onClick = { act { app.repo.requireApi().stopRecording(entry.uuid) } }, Modifier.focusRequester(first)) {
                                    Text("Stop recording (keep)")
                                }
                                OutlinedButton(onClick = { act { app.repo.requireApi().cancelRecording(entry.uuid) } }) {
                                    Text("Stop & discard")
                                }
                            } else {
                                Button(onClick = { act { app.repo.requireApi().cancelRecording(entry.uuid) } }, Modifier.focusRequester(first)) {
                                    Text("Cancel recording")
                                }
                            }
                        }
                        else -> {
                            DeleteButton(confirmDelete, { confirmDelete = true }, Modifier.focusRequester(first)) {
                                act { app.repo.requireApi().removeRecording(entry.uuid) }
                            }
                        }
                    }
                    OutlinedButton(onClick = onDismiss) { Text("Close") }
                }
            }
        }
    }
}

@Composable
private fun DeleteButton(confirm: Boolean, onArm: () -> Unit, modifier: Modifier = Modifier, onDelete: () -> Unit) {
    OutlinedButton(onClick = { if (confirm) onDelete() else onArm() }, modifier = modifier) {
        Text(if (confirm) "Press again to delete" else "Delete")
    }
}
