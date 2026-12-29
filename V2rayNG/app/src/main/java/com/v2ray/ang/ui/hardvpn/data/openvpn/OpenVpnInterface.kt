package com.v2ray.ang.ui.hardvpn.data.openvpn

/**
 * Settings of a VPN interface, as an OpenVPN server asks for them.
 *
 * @param hasPublicDns its DNS servers can be asked through every server
 */
class OpenVpnInterface(private val hasPublicDns: Boolean = false) {

    data class Subnet(val address: String, val prefix: Int)

    val addresses = mutableListOf<Subnet>()
    val routes = mutableSetOf<Subnet>()
    val dns = mutableListOf<String>()
    var mtu = DEFAULT_MTU

    /**
     * What has to be mapped so that a server that asked for [next] can use this open interface:
     * pairs of an address of this interface and the one of the server, first the phone's own and
     * then DNS servers. Null when it needs an interface of its own.
     *
     * Android lets traffic past the VPN for a moment whenever the interface is replaced, so that
     * is avoided wherever it is possible. For the same reason a server that also offers IPv6 is used
     * without it on an interface that has none: Android then blocks IPv6, so it does not leak either.
     */
    fun mappingTo(next: OpenVpnInterface): List<Pair<String, String>>? {
        val own = addresses.singleOrNull()?.address ?: return null
        val families = if (isIpv4(own)) next.addresses.filter { isIpv4(it.address) } else next.addresses
        val assigned = families.singleOrNull()?.address ?: return null
        if (own != assigned && (!isIpv4(own) || !isIpv4(assigned))) return null
        // Larger packets than the server takes would be lost.
        if (mtu > next.mtu || reach() != next.reach(ipv4Only = isIpv4(own))) return null
        val servers = next.dns.filter(::isIpv4)
        if (dns.any { !isIpv4(it) } || (dns.isEmpty() && servers.isNotEmpty())) return null
        if (servers.isEmpty() && dns.isNotEmpty() && !hasPublicDns) return null
        val changed = if (servers.isEmpty()) emptyList() else dns.withIndex()
            .filter { (_, address) -> address !in servers }
            .map { (index, address) -> address to servers[index.coerceAtMost(servers.lastIndex)] }
        return if (own == assigned && changed.isEmpty()) emptyList() else listOf(own to assigned) + changed
    }

    /** With a default route the other ones change nothing, as there is only one way out. */
    private fun reach(ipv4Only: Boolean = false): Set<Subnet> = routes.groupBy { isIpv4(it.address) }.filterKeys { it || !ipv4Only }.flatMapTo(mutableSetOf()) { (ipv4, subnets) ->
        val everything = subnets.any { it.prefix == 0 } || subnets.count { it.prefix == 1 } == 2
        if (everything) listOf(Subnet(if (ipv4) "0.0.0.0" else "::", 0)) else subnets
    }

    private fun isIpv4(address: String) = ':' !in address

    private companion object {
        const val DEFAULT_MTU = 1500
    }
}
