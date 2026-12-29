package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnConfigSanitizer
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnSanitizeResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EncryptedServersTest {
    private fun encrypted(type: EConfigType, method: String?, security: String?) =
        AngConfigManager.isEncrypted(ProfileItem(configType = type, method = method, security = security))

    @Test
    fun `only servers that encrypt the traffic are taken`() {
        assertEquals(true, encrypted(EConfigType.VLESS, "none", "reality"))
        assertEquals(true, encrypted(EConfigType.VLESS, "mlkem768x25519plus.native", null))
        assertEquals(false, encrypted(EConfigType.VLESS, "none", null))
        assertEquals(true, encrypted(EConfigType.VMESS, "auto", ""))
        assertEquals(false, encrypted(EConfigType.VMESS, "zero", ""))
        assertEquals(true, encrypted(EConfigType.VMESS, "zero", "tls"))
        assertEquals(false, encrypted(EConfigType.TROJAN, null, null))
        assertEquals(true, encrypted(EConfigType.SHADOWSOCKS, "aes-256-gcm", null))
        assertEquals(false, encrypted(EConfigType.SHADOWSOCKS, "none", null))
        assertEquals(false, encrypted(EConfigType.SOCKS, null, null))
        assertEquals(true, encrypted(EConfigType.HYSTERIA2, null, "tls"))
    }

    @Test
    fun `an OpenVPN profile that allows no cipher is rejected`() {
        fun accepted(cipher: String) = OpenVpnConfigSanitizer.sanitize(
            "client\ndev tun\nremote 203.0.113.1 1194\n$cipher\n<ca>\nabc\n</ca>",
        ) is OpenVpnSanitizeResult.Accepted
        assertEquals(true, accepted("cipher AES-128-CBC"))
        assertEquals(false, accepted("cipher none"))
        assertEquals(false, accepted("data-ciphers AES-256-GCM:none"))
    }
}
