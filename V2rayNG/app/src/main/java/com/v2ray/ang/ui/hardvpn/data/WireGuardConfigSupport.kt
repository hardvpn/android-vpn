package com.v2ray.ang.ui.hardvpn.data

import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnInterface
import org.amnezia.awg.config.Config
import java.net.Inet4Address

/**
 * Pure, Android-free structural summary of a WireGuard / AmneziaWG
 * configuration text (wg-quick format).
 *
 * This is only a pre-import sanity check and metadata extractor (peer count,
 * AmneziaWG obfuscation parameter presence). The authoritative validation is
 * always the genuine AmneziaWG parser ([org.amnezia.awg.config.Config.parse])
 * inside [WireGuardEngine] at import and at connect time; nothing here
 * reimplements the engine, keys are never logged or shown by the UI layer,
 * and the raw text is stored exactly as the user provided it.
 */
object WireGuardConfigSupport {

    /** Of the engine, for a configuration that names none. */
    private const val DEFAULT_MTU = 1280

    /** What every IPv4 network must carry. */
    private const val MIN_MTU = 576

    data class Summary(
        val peerCount: Int,
        val isAmnezia: Boolean,
        val error: String?,
        /** Servers of the peers, to show the user what an import would add. */
        val endpoints: List<String> = emptyList(),
    )

    private val AMNEZIA_KEYS = setOf(
        "jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4",
        "i1", "i2", "i3", "i4", "i5", "headerprotectionkey", "contentpaddingaddition",
        "maxhandshakeattempts", "keepalivetimeout", "rejectaftertime", "rekeyaftertime",
        "rekeytimeout", "randomtrailers", "disablecookies",
    )

    /**
     * [text] with the app [packageName] left out of the tunnel, as in every VPN of this app: Android
     * hands the place over without a pause only between tunnels for the same apps. A configuration
     * that names its apps stays as the user wrote it.
     */
    fun withoutApp(text: String, packageName: String): String {
        val lines = text.lines()
        fun String.content() = substringBefore('#').trim()
        val named = lines.any { it.content().substringBefore('=').trim().lowercase() in setOf("includedapplications", "excludedapplications") }
        val at = lines.indexOfFirst { it.content().equals("[Interface]", ignoreCase = true) }
        if (named || at < 0) return text
        return (lines.take(at + 1) + "ExcludedApplications = $packageName" + lines.drop(at + 1)).joinToString("\n")
    }

    /**
     * What the engine has to rewrite so that [config] can use the open interface [shared]: "address
     * of the interface, address of the tunnel, MTU of the tunnel, DNS server of the interface, DNS
     * server of the tunnel". Null when it needs an interface of its own.
     */
    fun mappingFor(config: Config, packageName: String, shared: OpenVpnInterface): String? {
        val settings = config.`interface`
        val address = settings.addresses.firstOrNull { it.address is Inet4Address }?.address?.hostAddress ?: return null
        if (settings.includedApplications.isNotEmpty() || (settings.excludedApplications - packageName).isNotEmpty()) return null
        val routes = config.peers.flatMap { it.allowedIps }.filter { it.address is Inet4Address }
        if (routes.none { it.mask == 0 } && routes.count { it.mask == 1 } != 2) return null
        val own = shared.addresses.first().address
        val dns = shared.dns.singleOrNull() ?: return null
        val asked = settings.dnsServers.firstOrNull { it is Inet4Address }?.hostAddress ?: dns
        val mtu = settings.mtu.orElse(DEFAULT_MTU).coerceAtMost(shared.mtu)
        if (mtu < MIN_MTU) return null
        return listOf(own, address, mtu, dns, asked).joinToString(" ")
    }

    fun summarize(text: String): Summary {
        if (text.isBlank()) return Summary(0, false, "Configuration is empty")
        var inInterface = false
        var inPeer = false
        var seenInterface = false
        var peers = 0
        var hasPrivateKey = false
        var peerHasPublicKey = false
        var everyPeerHasPublicKey = true
        val endpoints = mutableListOf<String>()
        var amnezia = false

        // A [Peer] section that never showed a PublicKey is invalid — for every
        // peer, not just the last one (the engine rejects such a config too, and
        // the pre-check exists to say which part is wrong).
        fun closePeer() {
            if (inPeer && !peerHasPublicKey) everyPeerHasPublicKey = false
        }

        for (rawLine in text.lineSequence()) {
            // Match Config.parse: '#' comments may follow section headers too.
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            when {
                line.equals("[Interface]", ignoreCase = true) -> {
                    closePeer()
                    inInterface = true; inPeer = false; seenInterface = true
                }
                line.equals("[Peer]", ignoreCase = true) -> {
                    closePeer()
                    inPeer = true; inInterface = false; peers++
                    peerHasPublicKey = false
                }
                else -> {
                    val key = line.substringBefore('=').trim().lowercase()
                    val value = line.substringAfter('=', "").trim()
                    if (value.isEmpty()) continue
                    when {
                        inInterface && key == "privatekey" -> hasPrivateKey = true
                        inInterface && key in AMNEZIA_KEYS -> amnezia = true
                        inPeer && key == "publickey" -> peerHasPublicKey = true
                        inPeer && key == "endpoint" -> endpoints.add(value)
                    }
                }
            }
        }
        closePeer()

        val error = when {
            !seenInterface -> "Missing [Interface] section"
            !hasPrivateKey -> "Missing PrivateKey in [Interface]"
            peers == 0 -> "Missing [Peer] section"
            !everyPeerHasPublicKey -> "Missing PublicKey in [Peer]"
            // The engine allows a peer without an Endpoint (e.g. a LAN peer behind
            // the server), but a client configuration with no Endpoint anywhere can
            // never connect, so at least one peer must name its server.
            endpoints.isEmpty() -> "Missing Endpoint in [Peer]"
            else -> null
        }
        return Summary(peers, amnezia, error, endpoints)
    }
}
