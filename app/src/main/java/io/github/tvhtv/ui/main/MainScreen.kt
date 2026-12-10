package io.github.tvhtv.ui.main

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.tv.material3.MaterialTheme
import io.github.tvhtv.app
import io.github.tvhtv.ui.Accent
import io.github.tvhtv.update.UpdateState
import io.github.tvhtv.update.Updater
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Tab
import androidx.tv.material3.TabRow
import androidx.tv.material3.Text
import io.github.tvhtv.ui.channels.ChannelsScreen
import io.github.tvhtv.ui.guide.GuideScreen
import io.github.tvhtv.ui.recordings.RecordingsScreen
import io.github.tvhtv.ui.search.SearchScreen
import io.github.tvhtv.ui.settings.SettingsScreen

@Composable
fun MainScreen(
    onWatch: (String) -> Unit,
    onPlayRecording: (uuid: String, title: String, resume: Boolean) -> Unit,
    onEditServer: () -> Unit,
) {
    val tabs = listOf("Channels", "Guide", "Search", "Recordings", "Settings")
    var selected by rememberSaveable { mutableIntStateOf(0) }

    Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 24.dp)) {
        val context = LocalContext.current
        val updateState by Updater.state.collectAsState()
        LaunchedEffect(Unit) {
            val url = context.app.settings.updateUrl.first()
            if (url.isNotBlank() && Updater.state.value is UpdateState.Idle) Updater.check(url)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TabRow(selectedTabIndex = selected) {
                tabs.forEachIndexed { i, title ->
                    Tab(selected = i == selected, onFocus = { selected = i }) {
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
            }
        }
        Spacer(Modifier.height(16.dp))
        Box(Modifier.fillMaxSize()) {
            when (selected) {
                0 -> ChannelsScreen(onWatch)
                1 -> GuideScreen(onWatch)
                2 -> SearchScreen(onWatch)
                3 -> RecordingsScreen(onPlayRecording)
                else -> SettingsScreen(onEditServer)
            }
        }
    }
}
