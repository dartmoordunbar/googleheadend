package io.github.tvhtv.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class SatelliteTest {
    @Test fun automaticRouting() {
        assertEquals(LiveSource.HTSP, nextSource(false, true, null))
        assertEquals(LiveSource.HTTP, nextSource(false, true, LiveSource.HTSP))
        assertEquals(LiveSource.SATELLITE, nextSource(false, true, LiveSource.HTTP))
        assertEquals(LiveSource.SATELLITE, nextSource(true, true, null))
        assertEquals(LiveSource.HTSP, nextSource(false, true, LiveSource.SATELLITE))
        for (failure in LiveSource.entries) {
            assertNotEquals(LiveSource.SATELLITE, nextSource(true, false, failure))
        }
    }

    @Test fun configuredAddressOnlyDefaultsForTheSpecifiedServer() {
        val config = ServerConfig("192.168.0.5")
        assertEquals("192.168.0.137:8080", config.satellite)
        assertTrue(ServerConfig("another-host").satellite.isEmpty())
        assertTrue(config.sameServer(config.copy(satellite = "")))
        assertFalse(config.sameServer(config.copy(username = "another-account")))
    }

    @Test fun endpointDisallowsCredentialsAndPaths() {
        assertEquals("http://box:8080/", Satellite.endpoint("box"))
        assertEquals("http://127.0.0.1:8090/", Satellite.endpoint("127.0.0.1:8090"))
        for (address in listOf("user:pass@host", "host/?fe=2", "host:99999", "")) {
            assertNull(Satellite.endpoint(address))
        }
    }

    @Test fun mapsOnlyFreeSatelliteServicesByUuid() {
        fun json(s: String) = Json.parseToJsonElement(s).jsonObject
        val mux = json("""{"uuid":"m","delsys":"DVB-S2","frequency":11914500,"symbolrate":27500000,"polarisation":"H"}""")
        val service = """{"multiplex_uuid":"m","channel":["a","b"],"sid":101,"encrypted":false}"""
        val channels = listOf(Channel("a"))
        val result = satelliteMap(channels, listOf(json(service)), listOf(mux))
        assertEquals(setOf("a"), result.keys)
        assertEquals(101, result.getValue("a").sid)
        assertEquals("src=1&freq=11914.5&pol=h&msys=dvbs2&sr=27500", result.getValue("a").tuning)
        assertTrue(satelliteMap(channels, listOf(json(service.replace("false", "true"))), listOf(mux)).isEmpty())
        assertTrue(satelliteMap(channels, listOf(json(service)), emptyList()).isEmpty())
    }

    @Test fun rejectsAmbiguousMuxNamesWhenUuidMissing() {
        val mux = Json.parseToJsonElement(
            """{"network":"Freesat","name":"a","delsys":"DVBS","frequency":11023000,"symbolrate":23000000,"polarisation":"V"}"""
        ).jsonObject
        val service = Json.parseToJsonElement(
            """{"network":"Freesat","multiplex":"a","sid":12,"encrypted":0,"channel":["a"]}"""
        ).jsonObject
        val channels = listOf(Channel("a"))
        assertEquals(12, satelliteMap(channels, listOf(service), listOf(mux))["a"]?.sid)
        assertTrue(satelliteMap(channels, listOf(service), listOf(mux, mux)).isEmpty())
    }

    private fun packet(pid: Int, start: Boolean, counter: Int, data: ByteArray): ByteArray {
        val p = ByteArray(188) { -1 }
        p[0] = 0x47
        p[1] = ((pid shr 8) or if (start) 64 else 0).toByte()
        p[2] = pid.toByte()
        p[3] = (48 + counter).toByte()
        p[4] = (183 - data.size).toByte()
        data.copyInto(p, 188 - data.size)
        return p
    }

    @Test fun reassemblesPatAcrossPacketsWithAdaptationFields() {
        val pat = byteArrayOf(0, 0, 17, 0, 1, 1, 0, 0, 0, 12, 1, 0, 0, 101, 16, 0, 0, 0, 0, 0)
        val input = Buffer()
            .write(packet(0, true, 15, byteArrayOf(0) + pat.take(10)))
            .write(packet(0, false, 0, pat.copyOfRange(10, pat.size)))
        assertEquals(4096, input.table(0) { patPid(it, 101) })
        assertNull(patPid(pat, 25))
    }

    @Test fun collectsAudioVideoAndSeparateClockPid() {
        val pmt = byteArrayOf(2, 0, 0, 0, 101, 1, 0, 0, 1, 2, 0, 0,
            27, 1, 0, 0, 0, 15, 1, 1, 0, 0)
        assertEquals(setOf(256, 257, 258), mediaPids(pmt, 101))
        assertNull(mediaPids(pmt, 102))
        assertNull(mediaPids(pmt.copyOf(20), 101))
    }
}
