package com.v2ray.ang.ui.hardvpn.openvpn

import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnConfig
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnSession
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnSessionState
import com.v2ray.ang.ui.hardvpn.data.openvpn.withAddresses
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.UnknownHostException

class OpenVpnFailoverTest {

    private val config = OpenVpnConfig(
        text = "client\nremote vpn.example.com 1194 udp\nverify-x509-name vpn.example.com\n",
        host = "vpn.example.com", port = 1194, protocol = "udp",
    )

    @Test
    fun `names are replaced only where the server is addressed`() {
        val resolved = config.withAddresses { InetAddress.getByAddress(byteArrayOf(10, 0, 0, 7)) }!!
        assertEquals("client\nremote 10.0.0.7 1194 udp\nverify-x509-name vpn.example.com\n", resolved.text)
        assertEquals("10.0.0.7", resolved.host)
        assertNull(config.withAddresses { throw UnknownHostException() })
    }

    @Test
    fun `a session survives the change of its server`() {
        val session = OpenVpnSession("a", config)
        session.onCoreEvent("CONNECTED", fatal = false)
        session.onCoreEvent("AUTH_FAILED", fatal = true)
        session.onServerLost()
        assertEquals(OpenVpnSessionState.Reconnecting, session.state.value)
        assertFalse(session.failed)
        session.onServerReplaced("b")
        session.onCoreEvent("CONNECTED", fatal = false)
        assertEquals(OpenVpnSessionState.Connected, session.state.value)
        assertEquals("b", session.serverId)
    }
}
