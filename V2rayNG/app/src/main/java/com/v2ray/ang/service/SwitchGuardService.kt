package com.v2ray.ang.service

import android.annotation.SuppressLint
import android.content.Intent
import android.net.VpnService
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.util.LogUtil
import java.io.IOException

/**
 * A VPN that leads nowhere. It takes the place of a tunnel that is about to end, so the phone never
 * goes around the VPN with its real address while the next tunnel is being built. Android hands the
 * place over from one VPN of this app to the next by itself, so the engines need not know about it.
 *
 * It lives in the app process like the switch that needs it: when that ends early, so does this.
 */
@SuppressLint("VpnServicePolicy")
class SwitchGuardService : VpnService() {

    private var blocked: ParcelFileDescriptor? = null

    inner class Control : Binder() {
        /** Blocks the network for every other app. Slow enough to stay off the main thread. */
        fun block(): Boolean = this@SwitchGuardService.block()

        /** Lets go of the VPN place, unless the next tunnel has taken it already. */
        fun open() = this@SwitchGuardService.open()
    }

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == SERVICE_INTERFACE) super.onBind(intent) else Control()

    @Synchronized
    private fun block(): Boolean {
        val next = try {
            Builder()
                .setSession(getString(R.string.app_name))
                .addAddress(ADDRESS, 32)
                .addRoute("0.0.0.0", 0)
                // Servers are tested and connected to meanwhile.
                .addDisallowedApplication(BuildConfig.APPLICATION_ID)
                .establish()
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Switch guard could not be started", e)
            null
        }
        open()
        blocked = next
        return next != null
    }

    @Synchronized
    private fun open() {
        try {
            blocked?.close()
        } catch (e: IOException) {
            LogUtil.w(AppConfig.TAG, "Switch guard could not be closed", e)
        }
        blocked = null
    }

    override fun onRevoke() = open()

    override fun onDestroy() {
        open()
        super.onDestroy()
    }

    private companion object {
        /** From the range for documentation; nothing ever leaves with it. */
        const val ADDRESS = "192.0.2.1"
    }
}
