package io.github.tvhtv.ui.settings

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.FilterChip
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Switch
import androidx.tv.material3.Text
import io.github.tvhtv.data.Satellite
import io.github.tvhtv.BuildConfig
import io.github.tvhtv.app
import io.github.tvhtv.ui.dpadFocusEscape
import io.github.tvhtv.update.UpdateState
import io.github.tvhtv.update.Updater
import androidx.compose.foundation.layout.width
import kotlinx.coroutines.launch

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SettingsScreen(diagnostics: () -> Unit, onEditServer: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val scope = rememberCoroutineScope()
    val config by app.settings.config.collectAsState(initial = null)
    var profiles by remember { mutableStateOf<List<String>>(emptyList()) }
    var profileError by remember { mutableStateOf<String?>(null) }

    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { firstFocus.requestFocus() }
        try {
            profiles = app.repo.requireApi().profiles()
        } catch (e: Exception) {
            profileError = e.message
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(4.dp))
        Section("Server")
        Text(config?.let { it.baseUrl + if (it.username.isNotBlank()) "  (user: ${it.username})" else "" } ?: "Not configured")
        Button(onClick = onEditServer, modifier = Modifier.focusRequester(firstFocus)) { Text("Change server") }

        Spacer(Modifier.height(8.dp))
        Section("Start-up")
        val startInLive by app.settings.startInLive.collectAsState(initial = false)
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Switch(checked = startInLive, onCheckedChange = { v -> scope.launch { app.settings.setStartInLive(v) } })
            Text("Open straight into live TV on the last channel (Back goes to the menus)")
        }

        Spacer(Modifier.height(8.dp))
        Section("Stream profile")
        Text(
            "Used for live TV. “pass” (or “htsp”) sends the broadcast unchanged — best on the TV. " +
                "Pick a transcoding profile (e.g. 720p H.264/AAC) for slow links such as Tailscale, " +
                "or if some channels won't play on this device. Applies from the next channel change.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (profileError != null) Text("Couldn't load profiles: $profileError")
        // Scrollable: tvheadend ships several profiles and custom ones add more.
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val current = config?.profile ?: "pass"
            items(profiles.ifEmpty { listOf(current) }) { p ->
                FilterChip(selected = p == current, onClick = { scope.launch { app.settings.setProfile(p) } }) {
                    Text(p)
                }
            }
        }


        Spacer(Modifier.height(8.dp))
        Button(onClick = diagnostics) { Text("Satellite diagnostics") }
        SatelliteSettings(config?.satellite.orEmpty())
        Spacer(Modifier.height(8.dp))
        Section("Updates")
        val savedUrl by app.settings.updateUrl.collectAsState(initial = "")
        var urlField by remember(savedUrl) { mutableStateOf(savedUrl) }
        val updateState by Updater.state.collectAsState()
        Text(
            "Address of update.json — a GitHub release (…/releases/latest/download/update.json) or a file server, e.g. http://fileserver:8099/update.json",
            style = MaterialTheme.typography.bodySmall,
        )
        // Button below the field: on a remote, ◀/▶ inside a text field move the cursor.
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingsField(
                value = urlField, onValueChange = { urlField = it },
                label = "Update URL",
                modifier = Modifier.width(560.dp),
            )
            Button(onClick = {
                scope.launch { app.settings.setUpdateUrl(urlField); Updater.check(urlField.trim()) }
            }) { Text("Save & check") }
        }
        when (val st = updateState) {
            UpdateState.Idle -> {}
            UpdateState.Checking -> Text("Checking…")
            UpdateState.UpToDate -> Text("Live TV is up to date (${BuildConfig.VERSION_NAME})")
            is UpdateState.Available -> {
                Text("Version ${st.info.versionName} is available" + st.info.notes.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty())
                Button(onClick = { scope.launch { Updater.install(context, st) } }) { Text("Download & install") }
            }
            is UpdateState.Downloading -> Text("Downloading… ${st.percent}%")
            UpdateState.Installing -> Text("Installing — confirm on screen if asked. The app restarts afterwards.")
            is UpdateState.Failed -> Text(st.message)
        }

        Spacer(Modifier.height(8.dp))
        Section("About")
        Text("Live TV ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun SatelliteSettings(saved: String) {
    val app = LocalContext.current.app
    val scope = rememberCoroutineScope()
    val status by app.repo.backupStatus.collectAsState()
    var address by remember(saved) { mutableStateOf(saved) }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val valid = Satellite.endpoint(address.trim()) != null
    val enabled = saved.isNotEmpty()
    Section("Satellite backup")
    Text(if (enabled) "Automatic fallback • $status" else "Off • Enter a minisatip host to enable fallback")
    Text("Uses a free tuner on source 1. Live channels only, without recording or rewind.", style = MaterialTheme.typography.bodySmall)
    SettingsField(
        value = address, onValueChange = { address = it; result = "" },
        label = "DIGIBIT host or host:port (default 8080)",
        modifier = Modifier.width(520.dp),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(enabled = valid && !busy, onClick = {
            scope.launch {
                app.settings.setSatellite(address)
                result = "Saved. Channel sync requires Tvheadend service access."
            }
        }) { Text("Save & enable") }
        Button(enabled = enabled && !busy, onClick = {
            scope.launch { app.settings.setSatellite(""); result = "" }
        }) { Text("Disable") }
        Button(enabled = enabled && !busy, onClick = {
            scope.launch {
                busy = true
                result = "Refreshing channels…"
                try {
                    app.repo.sync(app.repo.requireApi())
                    result = ""
                } catch (e: Exception) {
                    result = "Could not sync. ${e.message}"
                } finally { busy = false }
            }
        }) { Text("Sync channels") }
        Button(enabled = valid && !busy, onClick = {
            scope.launch {
                busy = true
                try {
                    val ch = app.repo.channels.value.firstOrNull { app.repo.service(it.uuid) != null }
                        ?: error("Sync channels with Tvheadend first.")
                    result = "Testing ${ch.name}…"
                    Satellite.test(address.trim(), checkNotNull(app.repo.service(ch.uuid)))
                    result = "Received ${ch.name} directly from the tuner."
                } catch (e: Exception) {
                    result = "Test failed. ${e.message ?: "No satellite data"}"
                } finally { busy = false }
            }
        }) { Text("Test satellite backup") }
    }
    if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun SettingsField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier,
) {
    var editing by remember { mutableStateOf(false) }
    val interactions = remember { MutableInteractionSource() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(interactions) {
        interactions.interactions.collect {
            if (it is PressInteraction.Release) editing = true
        }
    }
    androidx.compose.material3.OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { androidx.compose.material3.Text(label) },
        singleLine = true,
        readOnly = !editing,
        interactionSource = interactions,
        modifier = modifier.dpadFocusEscape()
            .onFocusChanged { if (!it.isFocused) editing = false }
            .onPreviewKeyEvent { event ->
                when (event.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        if (event.type == KeyEventType.KeyUp) {
                            if (editing) keyboard?.show() else editing = true
                        }
                        true
                    }
                    else -> false
                }
            },
    )
}
