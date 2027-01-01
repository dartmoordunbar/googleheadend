package io.github.tvhtv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSource
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

@Serializable
data class SatelliteService(val sid: Int, val tuning: String)

private fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

// Tvheadend reports satellite frequencies in kHz and symbol rates in symbols/s.
internal fun satelliteMap(
    channels: List<Channel>,
    services: List<JsonObject>,
    muxes: List<JsonObject>,
): Map<String, SatelliteService> {
    val byMux = muxes.associateBy { it.field("uuid") }
    val byName = muxes.groupBy { it.field("network") to it.field("name") }
    val byChannel = mutableMapOf<String, SatelliteService>()
    val valid = channels.map { it.uuid }.toSet()
    for (service in services.sortedByDescending { it.field("priority")?.toIntOrNull() ?: 0 }) {
        if (service.field("enabled") in listOf("false", "0") ||
            service.field("encrypted") !in listOf("false", "0")) continue
        val sid = service.field("sid")?.toIntOrNull()?.takeIf { it in 1..65535 } ?: continue
        // Older Tvheadend versions can omit multiplex_uuid. Never guess between two muxes.
        val muxId = service.field("multiplex_uuid")
        val mux = if (!muxId.isNullOrBlank()) byMux[muxId] else {
            val key = (service.field("network") ?: continue) to (service.field("multiplex") ?: continue)
            byName[key]?.singleOrNull()
        } ?: continue
        if (mux.field("enabled") in listOf("false", "0")) continue
        val system = mux.field("delsys")?.lowercase()?.replace("-", "")
        if (system != "dvbs" && system != "dvbs2") continue
        val pol = mux.field("polarisation")?.lowercase()
        if (pol != "h" && pol != "v") continue
        val freq = mux.field("frequency")?.toLongOrNull()?.takeIf { it in 10700000..12750000 } ?: continue
        val rate = mux.field("symbolrate")?.toLongOrNull()?.takeIf { it in 1000000..60000000 } ?: continue
        val query = "src=1&freq=${freq / 1000.0}&pol=$pol&msys=$system&sr=${rate / 1000}"
        val ids = service["channel"] as? kotlinx.serialization.json.JsonArray ?: continue
        for (id in ids) {
            val uuid = (id as? JsonPrimitive)?.contentOrNull ?: continue
            if (uuid in valid) byChannel.putIfAbsent(uuid, SatelliteService(sid, query))
        }
    }
    return byChannel
}

object Satellite {
    // A separate client keeps Tvheadend credentials out of satellite requests.
    val client = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS).followRedirects(false).build()
    private val probe = client.newBuilder().callTimeout(6, TimeUnit.SECONDS).build()

    fun endpoint(address: String): String? {
        if (!address.matches(Regex("[a-zA-Z0-9.-]+(:[0-9]{1,5})?"))) return null
        val authority = if (':' in address) address else "$address:8080"
        return "http://$authority/".toHttpUrlOrNull()?.toString()
    }

    // Request only the tables, then only the selected service. Never reserve a specific frontend.
    suspend fun resolve(address: String, service: SatelliteService): String = withContext(Dispatchers.IO) {
        val base = requireNotNull(endpoint(address)) { "Invalid satellite address" } + "?${service.tuning}&pids=0"
        val pmt = read(base) { it.table(0) { patPid(it, service.sid) } }
        coroutineContext.ensureActive()
        val pids = read("$base,$pmt") { it.table(pmt) { mediaPids(it, service.sid) } }
        "$base,$pmt,${pids.joinToString(",")}"
    }

    suspend fun test(address: String, service: SatelliteService) = withContext(Dispatchers.IO) {
        val url = resolve(address, service)
        coroutineContext.ensureActive()
        val wanted = url.substringAfter("pids=").split(',').drop(2).map { it.toInt() }
        read(url) { source ->
            for (i in 1..2048) {
                val packet = source.readByteArray(188)
                if (packet.u(0) == 0x47 && packet.pid(1) in wanted && packet.u(3) and 16 != 0)
                    return@read
            }
            throw IOException("No programme packets received")
        }
    }

    internal fun <T> read(url: String, parse: (BufferedSource) -> T): T =
        probe.newCall(Request.Builder().url(url).build()).execute().use {
            if (!it.isSuccessful) throw IOException("Satellite HTTP ${it.code} — check tuner availability")
            parse(it.body.source())
        }
}

private fun ByteArray.u(i: Int) = this[i].toInt() and 255
private fun ByteArray.word(i: Int) = (u(i) shl 8) or u(i + 1)
private fun ByteArray.pid(i: Int) = word(i) and 0x1fff

// Reassemble PSI sections across TS packet boundaries, including adaptation and pointer fields.
internal fun <T : Any> BufferedSource.table(pid: Int, parse: (ByteArray) -> T?): T {
    val section = ByteArray(1024)
    var size = 0
    var next = -1
    repeat(4096) {
        val p = readByteArray(188)
        if (p.u(0) != 0x47) throw IOException("Expected MPEG-TS from tuner, check HTTP port")
        if (p.pid(1) != pid || p.u(3) and 16 == 0) return@repeat
        var offset = if (p.u(3) and 32 != 0) 5 + p.u(4) else 4
        if (offset >= 188) return@repeat
        val counter = p.u(3) and 15
        if (counter != next) size = 0
        if (p.u(1) and 128 != 0) {
            size = 0
            return@repeat
        }
        next = (counter + 1) and 15
        val start = if (p.u(1) and 64 != 0) {
            val pointer = p.u(offset++)
            offset + pointer
        } else -1
        if (size == 0 && start == -1) return@repeat
        if (size == 0) offset = start
        while (offset < 188) {
            if (offset == start) size = 0
            if (size == 0 && p.u(offset) == 255) break
            section[size++] = p[offset++]
            if (size < 3) continue
            val length = 3 + (section.word(1) and 4095)
            if (length !in 12..1024) { size = 0; break }
            if (size == length) {
                if (section.u(5) and 1 != 0) parse(section.copyOf(size - 4))?.let { return it }
                size = 0
            }
        }
    }
    throw IOException("Service unavailable on this multiplex")
}

internal fun patPid(section: ByteArray, sid: Int): Int? {
    if (section.u(0) != 0) return null
    for (i in 8..section.size - 4 step 4) {
        if (section.word(i) == sid) return section.pid(i + 2).takeIf { it in 1..8190 }
    }
    return null
}

internal fun mediaPids(section: ByteArray, sid: Int): Set<Int>? {
    if (section.size < 12 || section.u(0) != 2 || section.word(3) != sid) return null
    var i = 12 + (section.word(10) and 4095)
    val pids = linkedSetOf<Int>()
    while (i + 5 <= section.size) {
        val pid = section.pid(i + 1)
        if (pid in 1..8190) pids.add(pid)
        i += 5 + (section.word(i + 3) and 4095)
    }
    if (i != section.size || pids.isEmpty()) return null
    section.pid(8).takeIf { it in 1..8190 }?.let { pids.add(it) }
    return pids
}

internal enum class LiveSource { HTSP, HTTP, SATELLITE }

internal fun nextSource(offline: Boolean, enabled: Boolean, failed: LiveSource?): LiveSource = when {
    enabled && offline -> LiveSource.SATELLITE
    enabled && failed == LiveSource.HTSP -> LiveSource.HTTP
    failed == LiveSource.HTTP && enabled -> LiveSource.SATELLITE
    else -> LiveSource.HTSP
}
