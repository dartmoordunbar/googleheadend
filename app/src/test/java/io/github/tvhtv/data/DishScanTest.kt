package io.github.tvhtv.data

import org.junit.Assert.*
import org.junit.Test

class DishScanTest {
    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun patSkipsNetworkAndNullPid() {
        val section = bytes("00b0150001c100000000e0100012e0640013ffff")
        assertEquals(mapOf(18 to 100), section.programmes())
    }

    @Test fun satelliteDescriptorAndTruncation() {
        val nit = bytes("40f0200001c10000f000f01300010002f00d430b010847000282a602300003")
        assertEquals(setOf(Mux(10847, "v")), nit.networkMuxes())
        for (n in nit.indices) assertTrue(nit.copyOf(n).networkMuxes().isEmpty())
        nit[24] = 0x19
        assertTrue(nit.networkMuxes().isEmpty())
    }

    @Test fun originalHttp() {
        assertEquals("http://192.168.0.137/", Satellite.endpoint("192.168.0.137:80"))
        assertEquals("src=1&freq=10773&sr=23000&pol=h&msys=dvbs2", Mux(10773, "h").query)
    }
}
