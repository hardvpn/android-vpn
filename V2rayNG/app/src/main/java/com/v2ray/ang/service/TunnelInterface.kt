package com.v2ray.ang.service

import android.content.pm.PackageManager
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Parcelable
import android.os.RemoteException
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.LOOPBACK
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnInterface
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils

/**
 * The settings of the VPN interface that Xray, WireGuard and OpenVPN share, see [InterfaceHolder].
 * Xray uses it as it is; the other two rewrite the addresses their server expects.
 */
object TunnelInterface {

    /** Extra of a start intent: the binder that hands over the interface that is open already. */
    const val EXTRA_BINDER = "com.v2ray.ang.extra.INTERFACE"

    /** Binds to a service of this app that owns a VPN interface, to get a copy of it. */
    const val ACTION_BIND = "com.v2ray.ang.action.INTERFACE"

    /** The rewriting covers IPv4 only, and settings for single apps belong to Xray. */
    fun isShareable(): Boolean =
        !MmkvManager.decodeSettingsBool(AppConfig.PREF_IPV6_ENABLED) && !MmkvManager.decodeSettingsBool(AppConfig.PREF_PER_APP_PROXY)

    /** What an engine that shares the interface has to know about it. */
    fun settings() = OpenVpnInterface(hasPublicDns = true).also {
        it.addresses += OpenVpnInterface.Subnet(SettingsManager.getCurrentVpnInterfaceAddressConfig().ipv4Client, IPV4_PREFIX)
        // The local network stays outside, whatever the server asks for.
        it.routes += OpenVpnInterface.Subnet("0.0.0.0", 0)
        it.dns += SettingsManager.getVpnDnsServers()
        it.mtu = SettingsManager.getVpnMtu()
    }

    /** Null when the VPN permission is gone or Android refused the interface. */
    fun establish(builder: VpnService.Builder): ParcelFileDescriptor? = try {
        configureNetworkSettings(builder)
        configurePerAppProxy(builder)
        configurePlatformFeatures(builder)
        builder.establish()
    } catch (e: Exception) {
        LogUtil.e(AppConfig.TAG, "Failed to establish VPN interface", e)
        null
    }

    /**
     * Configures the basic network settings for the VPN.
     * This includes IP addresses, routing rules, and DNS servers.
     *
     * @param builder The VPN Builder to configure
     */
    private fun configureNetworkSettings(builder: VpnService.Builder) {
        val vpnConfig = SettingsManager.getCurrentVpnInterfaceAddressConfig()
        val bypassLan = SettingsManager.routingRulesetsBypassLan()

        // Configure IPv4 settings
        builder.setMtu(SettingsManager.getVpnMtu())
        builder.addAddress(vpnConfig.ipv4Client, IPV4_PREFIX)

        // Configure routing rules
        if (bypassLan) {
            AppConfig.ROUTED_IP_LIST.forEach {
                val addr = it.split('/')
                builder.addRoute(addr[0], addr[1].toInt())
            }
        } else {
            builder.addRoute("0.0.0.0", 0)
        }

        // Configure IPv6 if enabled
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_IPV6_ENABLED) == true) {
            builder.addAddress(vpnConfig.ipv6Client, 126)
            if (bypassLan) {
                builder.addRoute("2000::", 3) // Currently only 1/8 of total IPv6 is in use
                builder.addRoute("fc00::", 18) // Xray-core default FakeIPv6 Pool
            } else {
                builder.addRoute("::", 0)
            }
        }

        SettingsManager.getVpnDnsServers().forEach {
            if (Utils.isPureIpAddress(it)) {
                builder.addDnsServer(it)
            }
        }
    }

    /**
     * Configures platform-specific VPN features for different Android versions.
     *
     * @param builder The VPN Builder to configure
     */
    private fun configurePlatformFeatures(builder: VpnService.Builder) {
        // Android Q (API 29) and above: Configure metering and HTTP proxy
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
            if (MmkvManager.decodeSettingsBool(AppConfig.PREF_APPEND_HTTP_PROXY)) {
                builder.setHttpProxy(ProxyInfo.buildDirectProxy(LOOPBACK, SettingsManager.getHttpPort()))
            }
        }
    }

    /**
     * Configures per-app proxy rules for the VPN builder.
     *
     * - If per-app proxy is not enabled, disallow the VPN service's own package.
     * - If no apps are selected, disallow the VPN service's own package.
     * - If bypass mode is enabled, disallow all selected apps (including self).
     * - If proxy mode is enabled, only allow the selected apps (excluding self).
     *
     * @param builder The VPN Builder to configure.
     */
    private fun configurePerAppProxy(builder: VpnService.Builder) {
        val selfPackageName = BuildConfig.APPLICATION_ID

        // If per-app proxy is not enabled, disallow the VPN service's own package and return
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_PER_APP_PROXY) == false) {
            builder.addDisallowedApplication(selfPackageName)
            return
        }

        // If no apps are selected, disallow the VPN service's own package and return
        val apps = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_PER_APP_PROXY_SET)
        if (apps.isNullOrEmpty()) {
            builder.addDisallowedApplication(selfPackageName)
            return
        }

        val bypassApps = MmkvManager.decodeSettingsBool(AppConfig.PREF_BYPASS_APPS)
        // Handle the VPN service's own package according to the mode
        if (bypassApps) apps.add(selfPackageName) else apps.remove(selfPackageName)

        apps.forEach {
            try {
                if (bypassApps) {
                    // In bypass mode, disallow the selected apps
                    builder.addDisallowedApplication(it)
                } else {
                    // In proxy mode, only allow the selected apps
                    builder.addAllowedApplication(it)
                }
            } catch (e: PackageManager.NameNotFoundException) {
                LogUtil.e(AppConfig.TAG, "StartCore-VPN: Failed to configure app", e)
            }
        }
    }

    private const val IPV4_PREFIX = 30

    /** Hands a copy of the interface to the other process of this app. */
    class HandOver(private val copy: () -> ParcelFileDescriptor?) : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            // Writing it closes this process's own copy.
            reply?.writeTypedObject(copy(), Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
            return true
        }
    }

    /** Asks a [HandOver] of the other process. Null when it has no interface. */
    fun takeFrom(binder: IBinder): ParcelFileDescriptor? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            binder.transact(IBinder.FIRST_CALL_TRANSACTION, data, reply, 0)
            reply.readTypedObject(ParcelFileDescriptor.CREATOR)
        } catch (e: RemoteException) {
            LogUtil.w(AppConfig.TAG, "VPN interface could not be handed over", e)
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}
