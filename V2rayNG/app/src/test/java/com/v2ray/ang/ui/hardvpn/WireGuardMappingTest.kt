package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.WireGuardConfigSupport
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnInterface
import org.amnezia.awg.config.Config
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class WireGuardMappingTest {

    private val shared = OpenVpnInterface(hasPublicDns = true).also {
        it.addresses += OpenVpnInterface.Subnet("10.10.14.1", 30)
        it.dns += "1.1.1.1"
        it.mtu = 1500
    }

    private fun mapping(settings: String, allowed: String = "0.0.0.0/0, ::/0"): String? {
        val key = "A".repeat(42) + "E="
        val text = "[Interface]\nPrivateKey = $key\n$settings\n[Peer]\nPublicKey = $key\nAllowedIPs = $allowed\nEndpoint = 192.0.2.7:51820\n"
        val config = Config.parse(WireGuardConfigSupport.withoutApp(text, APP).byteInputStream())
        return WireGuardConfigSupport.mappingFor(config, APP, shared)
    }

    @Test
    fun `an ordinary configuration uses the shared interface`() {
        assertEquals(
            "10.10.14.1 10.8.0.5 1420 1.1.1.1 10.8.0.1",
            mapping("Address = 10.8.0.5/24, fd00::5/64\nDNS = 10.8.0.1\nMTU = 1420"),
        )
        assertEquals("10.10.14.1 10.8.0.5 1280 1.1.1.1 1.1.1.1", mapping("Address = 10.8.0.5/32", "0.0.0.0/1, 128.0.0.0/1"))
    }

    @Test
    fun `a configuration with rules of its own gets its own interface`() {
        assertNull(mapping("Address = fd00::5/64"))
        assertNull(mapping("Address = 10.8.0.5/32", "10.8.0.0/24"))
        assertNull(mapping("Address = 10.8.0.5/32\nExcludedApplications = com.example.bank"))
        assertNull(mapping("Address = 10.8.0.5/32\nIncludedApplications = com.example.browser"))
    }

    private companion object {
        const val APP = "net.hardvpn.app"
    }
}
