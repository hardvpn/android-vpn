package com.v2ray.ang.ui.hardvpn.openvpn

import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnInterface
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnInterface.Subnet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class OpenVpnInterfaceTest {

    private fun settings(
        address: String,
        dns: List<String> = listOf("10.9.1.1"),
        routes: List<Subnet> = listOf(Subnet("0.0.0.0", 0)),
        mtu: Int = 1500,
    ) = OpenVpnInterface().also {
        it.addresses += Subnet(address, 24)
        it.dns += dns
        it.routes += routes
        it.mtu = mtu
    }

    @Test
    fun `the same settings need no mapping`() {
        assertEquals(emptyList<Pair<String, String>>(), settings("10.9.1.2").mappingTo(settings("10.9.1.2")))
    }

    @Test
    fun `another address after a reconnect keeps the interface`() {
        assertEquals(
            listOf("10.9.1.2" to "10.9.1.3"),
            settings("10.9.1.2").mappingTo(settings("10.9.1.3")),
        )
    }

    @Test
    fun `another server also brings its own DNS servers`() {
        val open = settings("10.9.1.2", dns = listOf("10.9.1.1", "8.8.8.8"))
        assertEquals(
            listOf("10.9.1.2" to "10.8.0.6", "10.9.1.1" to "10.8.0.1", "8.8.8.8" to "10.8.0.1"),
            open.mappingTo(settings("10.8.0.6", dns = listOf("10.8.0.1"))),
        )
        assertEquals(
            listOf("10.9.1.2" to "10.8.0.6", "10.9.1.1" to "10.8.0.1"),
            open.mappingTo(settings("10.8.0.6", dns = listOf("10.8.0.1", "8.8.8.8"))),
        )
    }

    @Test
    fun `both spellings of the default route are equal and hide smaller routes`() {
        val halves = listOf(Subnet("0.0.0.0", 1), Subnet("128.0.0.0", 1), Subnet("10.8.0.0", 24))
        assertEquals(
            listOf("10.9.1.2" to "10.8.0.6"),
            settings("10.9.1.2").mappingTo(settings("10.8.0.6", routes = halves)),
        )
    }

    @Test
    fun `a server with other needs gets its own interface`() {
        val open = settings("10.9.1.2")
        assertNull(open.mappingTo(settings("10.8.0.6", routes = listOf(Subnet("10.0.0.0", 8)))))
        assertNull(open.mappingTo(settings("10.8.0.6", mtu = 1400)))
        assertNull(open.mappingTo(settings("10.8.0.6", dns = emptyList())))
        assertNull(open.mappingTo(settings("fd00::6")))
    }

    @Test
    fun `a server that offers IPv6 too keeps an interface without it`() {
        val both = settings("10.8.0.6", routes = listOf(Subnet("0.0.0.0", 0), Subnet("::", 0), Subnet("2000::", 3)))
            .also { it.addresses += Subnet("fd00::6", 64) }
        assertEquals(listOf("10.9.1.2" to "10.8.0.6"), settings("10.9.1.2").mappingTo(both))
        // The other way round the interface would promise IPv6 that the next server does not carry.
        assertNull(both.mappingTo(settings("10.9.1.2")))
    }

    @Test
    fun `a server without DNS keeps servers that can be asked everywhere`() {
        val shared = OpenVpnInterface(hasPublicDns = true).also {
            it.addresses += Subnet("10.10.14.1", 30)
            it.routes += Subnet("0.0.0.0", 0)
            it.dns += "1.1.1.1"
        }
        val halves = listOf(Subnet("0.0.0.0", 1), Subnet("128.0.0.0", 1))
        assertEquals(
            listOf("10.10.14.1" to "10.9.1.3"),
            shared.mappingTo(settings("10.9.1.3", dns = emptyList(), routes = halves)),
        )
        assertEquals(null, settings("10.9.1.2").mappingTo(settings("10.9.1.3", dns = emptyList())))
    }
}
