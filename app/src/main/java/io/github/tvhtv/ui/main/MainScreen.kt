package io.github.tvhtv.ui.main

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Tab
import androidx.tv.material3.TabRow
import androidx.tv.material3.Text
import io.github.tvhtv.app
import io.github.tvhtv.ui.Accent
import io.github.tvhtv.ui.channels.ChannelsScreen
import io.github.tvhtv.ui.guide.GuideScreen
import io.github.tvhtv.ui.recordings.RecordingsScreen
import io.github.tvhtv.ui.search.SearchScreen
import io.github.tvhtv.update.UpdateState
import io.github.tvhtv.update.Updater
import kotlinx.coroutines.flow.first

private const val RECORDINGS = 3

@Composable
fun MainScreen(
    onWatch: (String) -> Unit,
    onPlayRecording: (uuid: String, title: String, resume: Boolean) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val tabs = listOf("Channels", "Guide", "Search", "Recordings")
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val tabFocus = remember { List(tabs.size) { FocusRequester() } }
    val settingsFocus = remember { FocusRequester() }
    // ▼ from the Recordings tab goes to its Recorded/Scheduled/Failed row; plain geometric
    // search would skip that (narrow, left-aligned) row and land in the list below it.
    val recordingsEntry = remember { FocusRequester() }

    Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 24.dp)) {
        val context = LocalContext.current
        val offline by context.app.repo.offline.collectAsState()
        val updateState by Updater.state.collectAsState()
        LaunchedEffect(Unit) {
            val url = context.app.settings.updateUrl.first()
            if (url.isNotBlank() && Updater.state.value is UpdateState.Idle) Updater.check(url)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TabRow(selectedTabIndex = selected) {
                tabs.forEachIndexed { i, title ->
                    Tab(
                        selected = i == selected,
                        onFocus = { selected = i },
                        modifier = Modifier
                            .focusRequester(tabFocus[i])
                            .focusProperties {
                                // Settings is deliberately out of the way: ▲ from the tab row,
                                // then OK. ▶ past the last tab doesn't reach it.
                                up = settingsFocus
                                if (i == tabs.lastIndex) right = FocusRequester.Cancel
                                if (i == RECORDINGS && !offline) down = recordingsEntry
                            },
                    ) {
                        Text(title, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            (updateState as? UpdateState.Available)?.let {
                Text(
                    "Update ${it.info.versionName} available — Settings → Updates",
                    style = MaterialTheme.typography.labelLarge, color = Accent,
                )
                Spacer(Modifier.width(16.dp))
            }
            OutlinedButton(
                onClick = onOpenSettings,
                modifier = Modifier
                    .focusRequester(settingsFocus)
                    .focusProperties {
                        left = FocusRequester.Cancel
                        right = FocusRequester.Cancel
                        up = FocusRequester.Cancel
                        down = tabFocus[selected]
                    },
            ) {
                Text("⚙ Settings", style = MaterialTheme.typography.labelMedium)
            }
        }
        if (offline) Text("Tvheadend offline • Cached guide • Recordings unavailable", color = Accent)
        Spacer(Modifier.height(16.dp))
        Box(Modifier.fillMaxSize()) {
            when (selected) {
                0 -> ChannelsScreen(onWatch)
                1 -> GuideScreen(onWatch)
                2 -> SearchScreen(onWatch)
                else -> if (offline) Text("Recordings require Tvheadend") else RecordingsScreen(onPlayRecording, recordingsEntry, upFocus = tabFocus[RECORDINGS])
            }
        }
    }
}
