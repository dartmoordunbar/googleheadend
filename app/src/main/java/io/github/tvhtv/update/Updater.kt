package io.github.tvhtv.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import io.github.tvhtv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * update.json, next to the APK:
 * {"versionCode": 3, "versionName": "0.3.0", "apk": "live-tv-0.3.0.apk", "notes": "…"}
 */
@Serializable
data class UpdateInfo(
    val versionCode: Int,
    val versionName: String = "",
    val apk: String,
    val notes: String = "",
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val info: UpdateInfo, val apkUrl: String) : UpdateState
    data class Downloading(val percent: Int) : UpdateState
    data object Installing : UpdateState
    data class Failed(val message: String) : UpdateState
}

/** Self-update from a URL you host (e.g. on the tvheadend box). */
object Updater {
    private const val TAG = "Updater"
    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    suspend fun check(updateUrl: String): UpdateState = withContext(Dispatchers.IO) {
        if (updateUrl.isBlank()) return@withContext UpdateState.Idle.also { _state.value = it }
        _state.value = UpdateState.Checking
        val result = try {
            val body = client.newCall(Request.Builder().url(updateUrl).build()).execute().use { r ->
                if (!r.isSuccessful) throw Exception("HTTP ${r.code}")
                r.body.string()
            }
            val info = json.decodeFromString(UpdateInfo.serializer(), body)
            val apkUrl = updateUrl.toHttpUrl().resolve(info.apk)?.toString() ?: throw Exception("bad apk path")
            if (info.versionCode > BuildConfig.VERSION_CODE) UpdateState.Available(info, apkUrl) else UpdateState.UpToDate
        } catch (e: Exception) {
            Log.w(TAG, "check failed: ${e.message}")
            UpdateState.Failed("Couldn't check for updates: ${e.message}")
        }
        _state.value = result
        result
    }

    /** Downloads and starts installation; Android shows its own "Install" confirmation. */
    suspend fun install(context: Context, available: UpdateState.Available) = withContext(Dispatchers.IO) {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
                _state.value = UpdateState.Failed(
                    "Allow Live TV to install updates: Settings → Apps → Security & restrictions → Unknown sources → Live TV"
                )
                return@withContext
            }
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                client.newCall(Request.Builder().url(available.apkUrl).build()).execute().use { r ->
                    if (!r.isSuccessful) throw Exception("download failed: HTTP ${r.code}")
                    val total = r.body.contentLength()
                    session.openWrite("base.apk", 0, total).use { out ->
                        r.body.byteStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            var lastPct = -1
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                val pct = if (total > 0) (done * 100 / total).toInt() else 0
                                if (pct != lastPct) { lastPct = pct; _state.value = UpdateState.Downloading(pct) }
                            }
                        }
                        session.fsync(out)
                    }
                }
                _state.value = UpdateState.Installing
                val callback = PendingIntent.getBroadcast(
                    context, sessionId,
                    Intent(context, InstallResultReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(callback.intentSender)
            }
        } catch (e: Exception) {
            Log.w(TAG, "install failed", e)
            _state.value = UpdateState.Failed("Update failed: ${e.message}")
        }
    }

    internal fun onResult(message: String?) {
        _state.value = UpdateState.Failed(message ?: "Update was not installed")
    }
}

/** Receives the installer's result; shows Android's confirmation screen when required. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Log.i("Updater", "update installed") // app restarts
            else -> Updater.onResult(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }
}
