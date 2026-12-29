package com.v2ray.ang.ui.hardvpn.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.v2ray.ang.AppConfig
import com.v2ray.ang.service.CoreVpnService
import com.v2ray.ang.service.SwitchGuardService
import com.v2ray.ang.service.TunnelInterface
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Keeps the phone behind [SwitchGuardService] between two tunnels. Main thread only. */
class SwitchGuard(private val context: Context) {

    private class Connection : ServiceConnection {
        val bound = CompletableDeferred<IBinder?>()

        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            bound.complete(binder)
        }

        override fun onServiceDisconnected(name: ComponentName?) = Unit
    }

    private var connection: Connection? = null

    var isBlocking = false
        private set

    /** Call before the first tunnel: neither a start nor a switch should have to wait for the service. */
    fun prepare() {
        if (connection != null) return
        // Bound and not started, because a search may go on after the app left the screen.
        val next = Connection()
        if (context.bindService(Intent(context, SwitchGuardService::class.java), next, Context.BIND_AUTO_CREATE)) connection = next
        else LogUtil.w(AppConfig.TAG, "Switch guard is not available")
    }

    /**
     * Call before a running tunnel is stopped for another one.
     *
     * @param fromXray the tunnel belongs to the Xray service, whose interface is kept open
     */
    suspend fun block(fromXray: Boolean) {
        isBlocking = true
        prepare()
        val current = connection
        val control = withTimeoutOrNull(BIND_LIMIT_MS) { current?.bound?.await() } as? SwitchGuardService.Control
        val running = if (fromXray && control != null) interfaceOfXray() else null
        val blocked = control?.let { withContext(Dispatchers.IO) { it.block(running) } } ?: false
        // The switch was over in the meantime.
        if (!isBlocking) control?.open()
        if (!blocked) LogUtil.w(AppConfig.TAG, "Switch without a guard")
        isBlocking = isBlocking && blocked
    }

    private suspend fun interfaceOfXray(): ParcelFileDescriptor? {
        if (!TunnelInterface.isShareable()) return null
        val service = Connection()
        val intent = Intent(context, CoreVpnService::class.java).setAction(TunnelInterface.ACTION_BIND)
        return try {
            // Without BIND_AUTO_CREATE: a service that is not running has no interface to give.
            if (!context.bindService(intent, service, 0)) return null
            val binder = withTimeoutOrNull(XRAY_LIMIT_MS) { service.bound.await() } ?: return null
            withContext(Dispatchers.IO) { TunnelInterface.takeFrom(binder) }
        } finally {
            context.unbindService(service)
        }
    }

    /** Call once the switch is over, whatever came of it. */
    fun open() {
        if (!isBlocking) return
        isBlocking = false
        control()?.open()
    }

    /** Ends the service together with the screen, unless a tunnel still uses its interface. */
    fun close() {
        open()
        connection?.let(context::unbindService)
        connection = null
    }

    private fun control(): SwitchGuardService.Control? =
        connection?.bound?.takeIf { it.isCompleted }?.getCompleted() as? SwitchGuardService.Control

    private companion object {
        /** Longer than a busy phone needs to create a service. */
        const val BIND_LIMIT_MS = 5_000L
        const val XRAY_LIMIT_MS = 1_000L
    }
}
