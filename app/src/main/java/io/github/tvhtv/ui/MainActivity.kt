package io.github.tvhtv.ui

import android.content.Intent
import android.net.Uri
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import kotlinx.coroutines.flow.first
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.tv.material3.Surface
import io.github.tvhtv.app
import io.github.tvhtv.ui.main.MainScreen
import io.github.tvhtv.ui.player.LivePlayerScreen
import io.github.tvhtv.ui.player.RecordingPlayerScreen
import io.github.tvhtv.ui.settings.SettingsScreen
import io.github.tvhtv.ui.setup.SetupScreen

class MainActivity : ComponentActivity() {
    /** Deep link waiting to be handled (e.g. a recording opened from Continue watching). */
    private val pendingLink = mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferBroadcastRefreshRate()
        if (savedInstanceState == null) pendingLink.value = intent?.data
        setContent {
            TvhTheme {
                Surface(Modifier.fillMaxSize(), shape = RectangleShape) {
                    AppNav(
                        pendingLink = pendingLink.value,
                        onLinkHandled = { pendingLink.value = null },
                        coldStart = savedInstanceState == null,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.data?.let { pendingLink.value = it }
    }
}

/**
 * Switch the display to 50 Hz (UK/EU broadcast rate) as soon as the app opens, so the HDMI
 * re-sync happens during the launch animation instead of blanking the first channel tuned.
 * Respects the system "Match content frame rate: Never" setting.
 */
private fun ComponentActivity.preferBroadcastRefreshRate() {
    if (Build.VERSION.SDK_INT < 31) return
    val dm = getSystemService(DisplayManager::class.java)
    if (dm.matchContentFrameRateUserPreference == DisplayManager.MATCH_CONTENT_FRAMERATE_NEVER) return
    val display = display ?: return
    val current = display.mode
    val target = display.supportedModes.firstOrNull {
        it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight &&
            kotlin.math.abs(it.refreshRate - 50f) < 0.1f
    } ?: return
    window.attributes = window.attributes.apply { preferredDisplayModeId = target.modeId }
}

private object Routes {
    const val SETUP = "setup"
    const val MAIN = "main"
    const val SETTINGS = "settings"
    const val LIVE = "live/{uuid}"
    const val REC = "rec/{uuid}?title={title}&resume={resume}"
}

@Composable
private fun AppNav(pendingLink: Uri?, onLinkHandled: () -> Unit, coldStart: Boolean) {
    val app = LocalContext.current.app
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            app.repo.api.collectLatest { api ->
                if (api == null) return@collectLatest
                if (api.config.satellite.isNotBlank()) {
                    app.repo.monitor(api)
                } else if (app.repo.channels.value.isNotEmpty()) {
                    // A cached lineup is immediately usable, but still needs a refresh.
                    runCatching { app.repo.sync(api) }
                }
            }
        }
    }
    var start by remember { mutableStateOf<String?>(null) }
    var autoLiveChannel by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val configured = app.settings.current()?.isValid == true
        start = if (configured) Routes.MAIN else Routes.SETUP
        // "Open straight into live TV": jump to the last channel (Back returns to the menus).
        if (configured && coldStart && pendingLink == null && app.settings.startInLive.first()) {
            autoLiveChannel = app.settings.lastChannel()
        }
    }
    val startRoute = start ?: return
    val nav = rememberNavController()

    LaunchedEffect(autoLiveChannel) {
        autoLiveChannel?.let { nav.navigate("live/$it"); autoLiveChannel = null }
    }
    LaunchedEffect(pendingLink, startRoute) {
        val link = pendingLink ?: return@LaunchedEffect
        if (startRoute == Routes.MAIN && link.scheme == "tvhtv" && link.host == "channel") {
            // From a reminder's "Watch now": replace any player already open.
            link.lastPathSegment?.takeIf { it.isNotBlank() }?.let { uuid ->
                nav.navigate("live/$uuid") { popUpTo(Routes.MAIN) }
            }
        } else if (startRoute == Routes.MAIN && link.scheme == "tvhtv" && link.host == "recording") {
            val uuid = link.lastPathSegment
            if (!uuid.isNullOrBlank()) {
                val title = link.getQueryParameter("title").orEmpty()
                nav.navigate("rec/$uuid?title=${Uri.encode(title)}&resume=true")
            }
        }
        onLinkHandled()
    }

    NavHost(nav, startDestination = startRoute) {
        composable("diagnostics") { io.github.tvhtv.ui.settings.Diagnostics() }
        composable(Routes.SETUP) {
            SetupScreen(diagnostics = { nav.navigate("diagnostics") }, onDone = {
                nav.navigate(Routes.MAIN) { popUpTo(nav.graph.id) { inclusive = true } }
            })
        }
        composable(Routes.MAIN) {
            MainScreen(
                onWatch = { uuid -> nav.navigate("live/$uuid") },
                onPlayRecording = { uuid, title, resume ->
                    nav.navigate("rec/$uuid?title=${Uri.encode(title)}&resume=$resume")
                },
                onOpenSettings = { nav.navigate(Routes.SETTINGS) },
            )
        }
        composable(Routes.SETTINGS) {
            Box(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 24.dp)) {
                SettingsScreen(diagnostics = { nav.navigate("diagnostics") }, onEditServer = { nav.navigate(Routes.SETUP) })
            }
        }
        composable(Routes.LIVE) { entry ->
            LivePlayerScreen(
                startUuid = entry.arguments?.getString("uuid").orEmpty(),
                onExit = { nav.popBackStack() },
            )
        }
        composable(
            Routes.REC,
            arguments = listOf(
                navArgument("title") { type = NavType.StringType; defaultValue = "" },
                navArgument("resume") { type = NavType.BoolType; defaultValue = true },
            ),
        ) { entry ->
            RecordingPlayerScreen(
                uuid = entry.arguments?.getString("uuid").orEmpty(),
                title = entry.arguments?.getString("title").orEmpty(),
                resume = entry.arguments?.getBoolean("resume") ?: true,
                onExit = { nav.popBackStack() },
            )
        }
    }
}
