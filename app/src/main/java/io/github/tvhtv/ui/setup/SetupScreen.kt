package io.github.tvhtv.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Switch
import androidx.tv.material3.Text
import io.github.tvhtv.app
import io.github.tvhtv.ui.dpadFocusEscape
import io.github.tvhtv.data.ServerConfig
import io.github.tvhtv.data.TvhApi
import kotlinx.coroutines.launch

@Composable
fun SetupScreen(diagnostics: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val scope = rememberCoroutineScope()

    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("9981") }
    var https by remember { mutableStateOf(false) }
    var webroot by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var profile by remember { mutableStateOf("pass") }
    var htspPort by remember { mutableStateOf("9982") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        app.settings.current()?.let {
            host = it.host; port = it.port.toString(); https = it.https; webroot = it.webroot
            user = it.username; pass = it.password; profile = it.profile; htspPort = it.htspPort.toString()
        }
    }

    fun testAndSave() {
        val cfg = ServerConfig(
            host = host.trim(),
            port = port.trim().toIntOrNull() ?: 0,
            https = https,
            webroot = webroot,
            username = user,
            password = pass,
            profile = profile,
            htspPort = htspPort.trim().toIntOrNull() ?: 9982,
        )
        if (!cfg.isValid) {
            status = "Enter a host name/IP and a valid port"
            return
        }
        busy = true
        status = "Connecting to ${cfg.baseUrl} …"
        scope.launch {
            try {
                val api = TvhApi(cfg)
                val info = api.serverInfo()
                val channels = api.channels()
                app.settings.save(cfg)
                status = "Connected to ${info.name.ifBlank { "tvheadend" }} ${info.swVersion} — ${channels.size} channels"
                onDone()
            } catch (e: Exception) {
                status = "Connection failed: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 96.dp, vertical = 40.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Connect to tvheadend", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Enter your tvheadend server details. The user needs streaming and DVR access rights.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedTextField(host, { host = it }, label = { androidx.compose.material3.Text("Host or IP") },
                singleLine = true, modifier = Modifier.width(400.dp).dpadFocusEscape(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            OutlinedTextField(port, { port = it.filter(Char::isDigit) }, label = { androidx.compose.material3.Text("Port") },
                singleLine = true, modifier = Modifier.width(140.dp).dpadFocusEscape(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedTextField(htspPort, { htspPort = it.filter(Char::isDigit) }, label = { androidx.compose.material3.Text("HTSP port") },
                singleLine = true, modifier = Modifier.width(160.dp).dpadFocusEscape(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedTextField(webroot, { webroot = it }, label = { androidx.compose.material3.Text("Webroot (optional)") },
                singleLine = true, modifier = Modifier.width(200.dp).dpadFocusEscape())
            OutlinedTextField(user, { user = it }, label = { androidx.compose.material3.Text("Username") },
                singleLine = true, modifier = Modifier.width(260.dp).dpadFocusEscape())
            OutlinedTextField(pass, { pass = it }, label = { androidx.compose.material3.Text("Password") },
                singleLine = true, modifier = Modifier.width(260.dp).dpadFocusEscape(),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Switch(checked = https, onCheckedChange = { https = it })
            Text("Use HTTPS")
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Button(onClick = diagnostics, enabled = !busy) { Text("Satellite diagnostics") }
            Button(onClick = { if (!busy) testAndSave() }, enabled = !busy) {
                Text(if (busy) "Connecting…" else "Test & save")
            }
        }
        status?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
    }
}
