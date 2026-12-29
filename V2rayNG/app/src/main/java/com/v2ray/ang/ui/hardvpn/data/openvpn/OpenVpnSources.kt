package com.v2ray.ang.ui.hardvpn.data.openvpn

import com.v2ray.ang.ui.hardvpn.data.BuiltInSources
import com.v2ray.ang.ui.hardvpn.data.DonatedServers

/** Subscriptions of the OpenVPN section. */
object OpenVpnSources {

    val ALL: List<OpenVpnSource> = listOfNotNull(
        DonatedServers.openVpnFeedUrl?.let { OpenVpnSource("donated", "Donated servers", listOf(it)) },
    ) + BuiltInSources.openVpn
}
