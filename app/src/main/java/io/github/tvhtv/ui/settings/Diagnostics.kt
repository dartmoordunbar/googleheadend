package io.github.tvhtv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import io.github.tvhtv.data.*
import kotlinx.coroutines.*
import java.io.IOException

private data class ServiceRow(val mux: Mux, val sid: Int, val pid: Int)

@OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun Diagnostics() {
    val context = LocalContext.current
    var host by remember { mutableStateOf("192.168.0.137:80") }
    var status by remember { mutableStateOf("Original DIGIBIT R1 • HTTP port 80 • Source 1") }
    val results = remember { mutableStateListOf<ServiceRow>() }
    val failures = remember { mutableStateListOf<String>() }
    var job by remember { mutableStateOf<Job?>(null) }
    var playing by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val address = host.trim().let { if (':' in it) it else "$it:80" }
    val base = Satellite.endpoint(address)
    fun stop() {
        job?.cancel()
        job = null
        playing = null
        status = "Stopped • ${results.size} services"
    }
    LifecycleStartEffect(Unit) { onStopOrDispose { stop() } }
    BackHandler(playing != null || job != null) { stop() }

    val url = playing
    if (url != null) {
        val player = remember(url) { ExoPlayer.Builder(context).build() }
        DisposableEffect(player) {
            player.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    status = "Playback failed • ${error.errorCodeName}"
                    playing = null
                }
            })
            val factory = OkHttpDataSource.Factory(Satellite.client)
            player.setMediaSource(ProgressiveMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(url)))
            player.prepare()
            player.play()
            onDispose { player.release() }
        }
        AndroidView(factory = { PlayerView(it).also { v -> v.useController = false; v.player = player } },
            modifier = Modifier.fillMaxSize())
        return
    }

    fun scan(full: Boolean) {
        val endpoint = base ?: return
        results.clear()
        failures.clear()
        job = scope.launch {
            val queue = mutableListOf(Mux(10773, "h"), Mux(10847, "v"), Mux(10818, "v"),
                Mux(10788, "v"), Mux(10803, "h"), Mux(10832, "h"), Mux(11023, "h"))
            var networkFound = false
            var locks = 0
            var i = 0
            while (i < queue.size) {
                ensureActive()
                val mux = queue[i++]
                status = "$i/${queue.size} • ${mux.label} • Reading PAT • ${results.size} services"
                try {
                    val services = sections(endpoint, mux, false).flatMap { it.programmes().entries }
                    if (services.isEmpty()) throw IOException("Empty programme table")
                    locks++
                    results.addAll(services.map { ServiceRow(mux, it.key, it.value) })
                    if (!full) break
                    if (!networkFound) {
                        status = "${mux.label} • Reading network table"
                        val extra = sections(endpoint, mux, true).flatMap { it.networkMuxes() }.distinct()
                        networkFound = extra.isNotEmpty()
                        queue.addAll(extra.filter { it !in queue }.take(160 - queue.size))
                        if (!networkFound) failures.add("${mux.label} • No Astra frequencies in NIT")
                    }
                } catch (e: IOException) {
                    val stage = if (results.lastOrNull()?.mux == mux) "NIT" else "HTTP / PAT"
                    failures.add("${mux.label} • $stage • ${e.message ?: e.javaClass.simpleName}")
                }
            }
            status = "$locks/$i transponders • ${results.size} services • " +
                (if (full && !networkFound) "Seed scan only" else "Select a service to play")
            job = null
        }
    }

    Column(Modifier.fillMaxSize().padding(36.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Satellite diagnostics   /   Astra 28.2°E")
        SettingsField(host, { if (job == null && it != host) {
            host = it
            results.clear()
            failures.clear()
            status = "Ready"
        } }, "DIGIBIT host or host:port", Modifier.width(450.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Button(onClick = { if (job != null) stop() else scan(false) }, enabled = base != null) {
                Text(if (job != null) "Stop" else "Quick test")
            }
            Button(onClick = { scan(true) }, enabled = base != null && job == null) { Text("Auto scan") }
        }
        Text(if (base == null) "Enter a valid tuner address" else status)
        failures.lastOrNull()?.let { Text("Last warning • $it", maxLines = 2) }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(8.dp)) {
            items(results) { row ->
                Button(enabled = job == null, onClick = {
                    val endpoint = base ?: return@Button
                    job = scope.launch {
                        status = "SID ${row.sid} • Reading PMT ${row.pid}"
                        try {
                            playing = previewUrl(endpoint, row.mux, row.sid, row.pid)
                            status = "Back returns to the scan"
                        } catch (e: IOException) {
                            status = "PMT failed • ${e.message ?: e.javaClass.simpleName}"
                        }
                        job = null
                    }
                }) { Text("Play   •   ${row.mux.label}   •   SID ${row.sid}   •   PMT ${row.pid}") }
            }
            items(failures) { warning -> Button(onClick = { status = warning }) { Text(warning) } }
        }
    }
}
