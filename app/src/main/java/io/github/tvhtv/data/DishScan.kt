package io.github.tvhtv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

internal data class Mux(val mhz: Int, val pol: String, val rate: Int = 23000, val s2: Boolean = true) {
    val query get() = "src=1&freq=$mhz&sr=$rate&pol=$pol&msys=" + if (s2) "dvbs2" else "dvbs"
    val label get() = "$mhz${pol.uppercase()} / $rate"
}

private fun ByteArray.byteAt(i: Int) = get(i).toInt() and 255
private fun ByteArray.shortAt(i: Int) = byteAt(i) * 256 + byteAt(i + 1)
private fun ByteArray.lengthAt(i: Int) = shortAt(i) and 4095

// DVB satellite_delivery_system_descriptor, frequency in 10 kHz and rate in 100 symbols/s.
private fun ByteArray.bcd(start: Int, digits: Int): Int {
    var value = 0
    repeat(digits) { i ->
        val b = byteAt(start + i / 2)
        val digit = if (i % 2 == 0) b shr 4 else b and 15
        if (digit > 9) return -1
        value = value * 10 + digit
    }
    return value
}

internal fun ByteArray.networkMuxes(): Set<Mux> = buildSet {
    val a = this@networkMuxes
    if (a.size < 12 || a.byteAt(0) != 0x40) return@buildSet
    var pos = 10 + a.lengthAt(8)
    if (pos + 2 > a.size) return@buildSet
    val end = pos + 2 + a.lengthAt(pos)
    if (end > a.size) return@buildSet
    pos += 2
    while (pos + 6 <= end) {
        val stop = pos + 6 + a.lengthAt(pos + 4)
        if (stop > end) break
        pos += 6
        while (pos + 2 <= stop) {
            val tag = a.byteAt(pos)
            val len = a.byteAt(pos + 1)
            pos += 2
            if (pos + len > stop) break
            if (tag == 0x43 && len == 11) {
                val flags = a.byteAt(pos + 6)
                val freq = (a.bcd(pos, 8) + 50) / 100
                val rate = a.bcd(pos + 7, 7) / 10
                if (flags and 0xc0 == 0x80 && a.bcd(pos + 4, 4) in 280..285 &&
                    freq in 10700..12750 && rate in 1000..45000) {
                    add(Mux(freq, if (flags and 32 == 0) "h" else "v", rate, flags and 4 != 0))
                }
            }
            pos += len
        }
        pos = stop
    }
}

internal fun ByteArray.programmes(): Map<Int, Int> = buildMap {
    val a = this@programmes
    if (a.isEmpty() || a.byteAt(0) != 0) return@buildMap
    for (i in 8..a.size - 4 step 4) {
        val sid = a.shortAt(i)
        val pid = a.shortAt(i + 2) and 8191
        if (sid > 0 && pid in 1..8190) put(sid, pid)
    }
}

internal suspend fun sections(base: String, mux: Mux, network: Boolean) = withContext(Dispatchers.IO) {
    val pid = if (network) 16 else 0
    val parts = sortedMapOf<Int, ByteArray>()
    var version = -1
    try {
        Satellite.read("$base?${mux.query}&pids=" + if (network) "0,16" else "0") { source ->
            source.table(pid) { a ->
                if (a.byteAt(0) != (if (network) 64 else 0)) return@table null
                if (version != a.byteAt(5)) parts.clear()
                version = a.byteAt(5)
                parts[a.byteAt(6)] = a
                true.takeIf { parts.size == a.byteAt(7) + 1 }
            }
        }
    } catch (e: IOException) {
        if (parts.isEmpty()) throw e
    }
    parts.values.toList()
}

internal suspend fun previewUrl(base: String, mux: Mux, sid: Int, pmt: Int) = withContext(Dispatchers.IO) {
    val url = "$base?${mux.query}&pids=0,$pmt"
    val streams = Satellite.read(url) { source -> source.table(pmt) { mediaPids(it, sid) } }
    "$url,${streams.joinToString(",")}"
}
