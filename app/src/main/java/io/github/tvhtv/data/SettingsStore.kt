package io.github.tvhtv.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private fun defaultSatellite(host: String) =
    if (host == "192.168.0.5") "192.168.0.137:8080" else ""

data class ServerConfig(
    val host: String,
    val port: Int = 9981,
    val https: Boolean = false,
    val webroot: String = "",
    val username: String = "",
    val password: String = "",
    val profile: String = "pass",
    val htspPort: Int = 9982,
    val satellite: String = defaultSatellite(host),
) {
    val isValid: Boolean get() = host.isNotBlank() && port in 1..65535

    val baseUrl: String
        get() {
            val scheme = if (https) "https" else "http"
            val root = webroot.trim().trim('/').let { if (it.isEmpty()) "" else "/$it" }
            return "$scheme://${host.trim()}:$port$root/"
        }

    /** Same server + credentials (ignores profile and fallback preferences). */
    fun sameServer(other: ServerConfig?): Boolean =
        other != null && copy(profile = "", satellite = "") == other.copy(profile = "", satellite = "")
}

private val Context.dataStore by preferencesDataStore(name = "settings")

const val DEFAULT_UPDATE_URL = "https://github.com/dartmoordunbar/googleheadend/releases/latest/download/update.json"

class SettingsStore(private val context: Context) {
    private object K {
        val SATELLITE = stringPreferencesKey("satellite")
        val HOST = stringPreferencesKey("host")
        val PORT = intPreferencesKey("port")
        val HTTPS = booleanPreferencesKey("https")
        val WEBROOT = stringPreferencesKey("webroot")
        val USER = stringPreferencesKey("username")
        val PASS = stringPreferencesKey("password")
        val PROFILE = stringPreferencesKey("profile")
        val LAST_CHANNEL = stringPreferencesKey("last_channel")
        val HTSP_PORT = intPreferencesKey("htsp_port")
        val START_IN_LIVE = booleanPreferencesKey("start_in_live")
        val UPDATE_URL = stringPreferencesKey("update_url")
    }

    val config: Flow<ServerConfig?> = context.dataStore.data.map { p -> p.toConfig() }.distinctUntilChanged()

    suspend fun current(): ServerConfig? = config.first()

    suspend fun save(c: ServerConfig) {
        context.dataStore.edit { p ->
            if (p[K.HOST] != c.host.trim()) p.remove(K.SATELLITE)
            p[K.HOST] = c.host.trim()
            p[K.PORT] = c.port
            p[K.HTTPS] = c.https
            p[K.WEBROOT] = c.webroot.trim()
            p[K.USER] = c.username
            p[K.PASS] = c.password
            p[K.PROFILE] = c.profile
            p[K.HTSP_PORT] = c.htspPort
        }
    }

    suspend fun setSatellite(address: String) {
        context.dataStore.edit { it[K.SATELLITE] = address.trim() }
    }

    suspend fun setProfile(profile: String) {
        context.dataStore.edit { it[K.PROFILE] = profile }
    }

    val startInLive: Flow<Boolean> = context.dataStore.data.map { it[K.START_IN_LIVE] ?: false }.distinctUntilChanged()
    suspend fun setStartInLive(enabled: Boolean) {
        context.dataStore.edit { it[K.START_IN_LIVE] = enabled }
    }

    /** Where the app looks for updates; defaults to the latest GitHub release. */
    val updateUrl: Flow<String> = context.dataStore.data
        .map { it[K.UPDATE_URL]?.takeIf { url -> url.isNotBlank() } ?: DEFAULT_UPDATE_URL }
        .distinctUntilChanged()
    suspend fun setUpdateUrl(url: String) {
        context.dataStore.edit { it[K.UPDATE_URL] = url.trim() }
    }

    suspend fun lastChannel(): String? = context.dataStore.data.first()[K.LAST_CHANNEL]
    suspend fun setLastChannel(uuid: String) {
        context.dataStore.edit { it[K.LAST_CHANNEL] = uuid }
    }

    private fun resumeKey(uuid: String) = longPreferencesKey("resume_$uuid")

    suspend fun resumePosition(uuid: String): Long =
        context.dataStore.data.first()[resumeKey(uuid)] ?: 0L

    suspend fun setResumePosition(uuid: String, positionMs: Long) {
        context.dataStore.edit {
            if (positionMs <= 0) it.remove(resumeKey(uuid)) else it[resumeKey(uuid)] = positionMs
        }
    }

    private fun Preferences.toConfig(): ServerConfig? {
        val host = this[K.HOST] ?: return null
        return ServerConfig(
            host = host,
            satellite = this[K.SATELLITE] ?: defaultSatellite(host),
            port = this[K.PORT] ?: 9981,
            https = this[K.HTTPS] ?: false,
            webroot = this[K.WEBROOT] ?: "",
            username = this[K.USER] ?: "",
            password = this[K.PASS] ?: "",
            profile = this[K.PROFILE] ?: "pass",
            htspPort = this[K.HTSP_PORT] ?: 9982,
        )
    }
}
