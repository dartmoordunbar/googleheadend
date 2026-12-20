package io.github.tvhtv.data

import com.burgstaller.okhttp.AuthenticationCacheInterceptor
import com.burgstaller.okhttp.CachingAuthenticatorDecorator
import com.burgstaller.okhttp.DispatchingAuthenticator
import com.burgstaller.okhttp.basic.BasicAuthenticator
import com.burgstaller.okhttp.digest.CachingAuthenticator
import com.burgstaller.okhttp.digest.Credentials
import com.burgstaller.okhttp.digest.DigestAuthenticator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Thin client for tvheadend's HTTP/JSON API (the same API the web UI uses).
 */
class TvhApi(val config: ServerConfig) {

    val client: OkHttpClient = buildClient(config)

    /** Client for media streams: longer read timeout so slow tuning doesn't error out. */
    val streamClient: OkHttpClient = client.newBuilder()
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    // ---- URLs -------------------------------------------------------------------------------

    fun liveUrl(channelUuid: String): String {
        // "htsp" profiles can't be streamed over HTTP; use the MPEG-TS pass-through instead.
        val profile = config.profile.takeUnless { it.isBlank() || it == "htsp" } ?: "pass"
        return config.baseUrl + "stream/channel/$channelUuid?profile=" + URLEncoder.encode(profile, "UTF-8")
    }

    fun recordingUrl(dvrUuid: String): String = config.baseUrl + "dvrfile/$dvrUuid"

    fun iconUrl(path: String?): String? = when {
        path.isNullOrBlank() -> null
        path.startsWith("http://") || path.startsWith("https://") -> path
        else -> config.baseUrl + path.trimStart('/')
    }

    // ---- API --------------------------------------------------------------------------------

    suspend fun serverInfo(): ServerInfo = json.decodeFromString(post("api/serverinfo"))

    suspend fun satelliteServices(channels: List<Channel>): Map<String, SatelliteService> =
        withContext(Dispatchers.IO) {
            val params = mapOf("limit" to "100000", "start" to "0")
            val services = grid<JsonObject>("api/mpegts/service/grid", params)
            val muxes = grid<JsonObject>("api/mpegts/mux/grid", params)
            satelliteMap(channels, services.entries, muxes.entries)
        }

    private val healthClient = client.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()

    suspend fun reachable(): Boolean = withContext(Dispatchers.IO) {
        try {
            healthClient.newCall(Request.Builder().url(config.baseUrl + "api/serverinfo").build())
                .execute().use { response ->
                    // A restricted API account can still be allowed to stream over HTSP.
                    response.code == 401 || response.code == 403 ||
                        (response.isSuccessful && json.decodeFromString<ServerInfo>(response.body.string()).apiVersion > 0)
                }
        } catch (_: java.io.IOException) {
            false
        } catch (_: kotlinx.serialization.SerializationException) {
            false
        }
    }

    suspend fun channels(): List<Channel> =
        grid<Channel>("api/channel/grid", mapOf("start" to "0", "limit" to "100000")).entries
            .filter { it.enabled }
            .sortedWith(compareBy<Channel> { it.sortKey }.thenBy { it.name.lowercase() })

    /** EPG events overlapping [from, to) (epoch seconds), paged. */
    suspend fun epg(from: Long, to: Long, channelUuid: String? = null): List<EpgEvent> {
        val filter = """[{"field":"start","type":"numeric","value":$to,"comparison":"lt"}]"""
        val page = 5000
        val out = ArrayList<EpgEvent>()
        var start = 0
        while (true) {
            val params = buildMap {
                put("start", start.toString())
                put("limit", page.toString())
                put("filter", filter)
                put("sort", "start")
                put("dir", "ASC")
                if (channelUuid != null) put("channel", channelUuid)
            }
            val r = grid<EpgEvent>("api/epg/events/grid", params)
            out += r.entries
            start += r.entries.size
            if (r.entries.size < page || (r.count in 1..start)) break
        }
        return out.filter { it.stop > from && it.start < to }
    }

    /** Upcoming/current programmes whose title (or, with [fulltext], description) matches [query]. */
    suspend fun searchEpg(query: String, fulltext: Boolean = false, limit: Int = 200): List<EpgEvent> {
        val params = buildMap {
            put("start", "0")
            put("limit", limit.toString())
            put("title", query)
            put("sort", "start")
            put("dir", "ASC")
            if (fulltext) put("fulltext", "1")
        }
        return grid<EpgEvent>("api/epg/events/grid", params).entries
    }

    /** kind = finished | upcoming | failed */
    suspend fun dvr(kind: String): List<DvrEntry> {
        val params = mapOf("start" to "0", "limit" to "100000", "sort" to "start", "dir" to if (kind == "upcoming") "ASC" else "DESC")
        return grid<DvrEntry>("api/dvr/entry/grid_$kind", params).entries
    }

    /** Returns the new DVR entry uuid if tvheadend reports one. */
    suspend fun recordEvent(eventId: Long): String? =
        firstUuid(post("api/dvr/entry/create_by_event", mapOf("event_id" to eventId.toString(), "config_uuid" to "")))

    suspend fun recordSeries(eventId: Long) {
        post("api/dvr/autorec/create_by_series", mapOf("event_id" to eventId.toString(), "config_uuid" to ""))
    }

    /** Cancels a scheduled entry, or stops-and-cancels one that is recording. */
    suspend fun cancelRecording(uuid: String) {
        post("api/dvr/entry/cancel", mapOf("uuid" to uuid))
    }

    /** Stops a running recording but keeps what was recorded. */
    suspend fun stopRecording(uuid: String) {
        post("api/dvr/entry/stop", mapOf("uuid" to uuid))
    }

    /** Deletes a finished/failed recording including its file. */
    suspend fun removeRecording(uuid: String) {
        post("api/dvr/entry/remove", mapOf("uuid" to uuid))
    }

    /** Field values of any tvheadend object (e.g. a DVR entry) by uuid. */
    suspend fun idnode(uuid: String): Map<String, String> = runCatching {
        val root = json.parseToJsonElement(post("api/idnode/load", mapOf("uuid" to uuid)))
        val entry = ((root as JsonObject)["entries"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return@runCatching emptyMap()
        val params = entry["params"] as? JsonArray ?: return@runCatching emptyMap()
        params.mapNotNull { p ->
            val o = p as? JsonObject ?: return@mapNotNull null
            val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val v = (o["value"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            id to v
        }.toMap()
    }.getOrDefault(emptyMap())

    suspend fun profiles(): List<String> =
        grid<ProfileEntry>("api/profile/list", emptyMap()).entries.map { it.name }.filter { it.isNotBlank() }

    suspend fun download(url: String): ByteArray? = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (r.isSuccessful) r.body.bytes() else null
        }
    }

    // ---- plumbing ---------------------------------------------------------------------------

    private suspend inline fun <reified T> grid(path: String, params: Map<String, String>): GridResponse<T> =
        json.decodeFromString(post(path, params))

    private suspend fun post(path: String, params: Map<String, String> = emptyMap()): String =
        withContext(Dispatchers.IO) {
            val body = FormBody.Builder().apply { params.forEach { (k, v) -> add(k, v) } }.build()
            val request = Request.Builder().url(config.baseUrl + path).post(body).build()
            client.newCall(request).execute().use { r ->
                if (!r.isSuccessful) {
                    val msg = when (r.code) {
                        401 -> "Authentication failed (401): check username and password"
                        403 -> "Access denied (403): check the tvheadend user's permissions"
                        404 -> "Not found (404): check host, port and webroot"
                        else -> "HTTP ${r.code} ${r.message}"
                    }
                    throw TvhException(r.code, msg)
                }
                r.body.string()
            }
        }

    private fun firstUuid(body: String): String? = runCatching {
        fun find(e: JsonElement): String? = when (e) {
            is JsonPrimitive -> e.contentOrNull
            is JsonArray -> e.firstNotNullOfOrNull { find(it) }
            is JsonObject -> e["uuid"]?.let { find(it) }
        }
        find(json.parseToJsonElement(body))
    }.getOrNull()

    companion object {
        fun buildClient(config: ServerConfig): OkHttpClient {
            val b = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
            if (config.username.isNotEmpty()) {
                val creds = Credentials(config.username, config.password)
                val cache = ConcurrentHashMap<String, CachingAuthenticator>()
                val auth = DispatchingAuthenticator.Builder()
                    .with("digest", DigestAuthenticator(creds))
                    .with("basic", BasicAuthenticator(creds))
                    .build()
                b.authenticator(CachingAuthenticatorDecorator(auth, cache))
                b.addInterceptor(AuthenticationCacheInterceptor(cache))
            }
            return b.build()
        }
    }
}
