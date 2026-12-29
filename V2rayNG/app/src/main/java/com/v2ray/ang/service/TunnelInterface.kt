package com.v2ray.ang.service

import android.net.VpnService
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Parcelable
import android.os.RemoteException
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnInterface
import com.v2ray.ang.util.LogUtil

/**
 * The settings of the VPN interface that Xray, WireGuard and OpenVPN share, see [InterfaceHolder].
 * Xray uses it as it is; the other two rewrite the addresses their server expects.
 */
object TunnelInterface {

    /** Extra of a start intent: the binder that hands over the interface that is open already. */
    const val EXTRA_BINDER = "com.v2ray.ang.extra.INTERFACE"

    /** Binds to a service of this app that owns a VPN interface, to get a copy of it. */
    const val ACTION_BIND = "com.v2ray.ang.action.INTERFACE"

    /** What an engine that shares the interface has to know about it. */
    fun settings() = OpenVpnInterface(hasPublicDns = true).also {
        it.addresses += OpenVpnInterface.Subnet(AppConfig.VPN_ADDRESS, IPV4_PREFIX)
        // The local network stays outside, whatever the server asks for.
        it.routes += OpenVpnInterface.Subnet("0.0.0.0", 0)
        it.dns += AppConfig.DNS_VPN
        it.mtu = AppConfig.VPN_MTU
    }

    /** Null when the VPN permission is gone or Android refused the interface. */
    fun establish(builder: VpnService.Builder): ParcelFileDescriptor? = try {
        builder.setMtu(AppConfig.VPN_MTU)
        builder.addAddress(AppConfig.VPN_ADDRESS, IPV4_PREFIX)
        builder.addDnsServer(AppConfig.DNS_VPN)
        // Everything except the local network.
        AppConfig.ROUTED_IP_LIST.forEach {
            val (address, prefix) = it.split('/')
            builder.addRoute(address, prefix.toInt())
        }
        builder.addDisallowedApplication(BuildConfig.APPLICATION_ID)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        builder.establish()
    } catch (e: Exception) {
        LogUtil.e(AppConfig.TAG, "Failed to establish VPN interface", e)
        null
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
