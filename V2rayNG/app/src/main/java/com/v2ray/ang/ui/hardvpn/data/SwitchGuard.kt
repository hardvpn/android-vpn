package com.v2ray.ang.ui.hardvpn.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.v2ray.ang.AppConfig
import com.v2ray.ang.service.SwitchGuardService
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Keeps the phone behind [SwitchGuardService] between two tunnels. Main thread only. */
class SwitchGuard(private val context: Context) {

    private class Connection : ServiceConnection {
        val bound = CompletableDeferred<Unit>()
        var service: SwitchGuardService.Control? = null

        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = binder as? SwitchGuardService.Control
            bound.complete(Unit)
        }

        override fun onServiceDisconnected(name: ComponentName?) = Unit
    }

    private var connection: Connection? = null

    var isBlocking = false
        private set

    /** Call once a tunnel is up: a switch must not have to wait for the service, or go without it. */
    fun prepare() {
        if (connection != null) return
        // Bound and not started, because a search may go on after the app left the screen.
        val next = Connection()
        if (context.bindService(Intent(context, SwitchGuardService::class.java), next, Context.BIND_AUTO_CREATE)) connection = next
        else LogUtil.w(AppConfig.TAG, "Switch guard is not available")
    }

    /** Call before a running tunnel is stopped for another one. */
    suspend fun block() {
        isBlocking = true
        prepare()
        val current = connection
        withTimeoutOrNull(BIND_LIMIT_MS) { current?.bound?.await() }
        val blocked = current?.service?.let { withContext(Dispatchers.IO) { it.block() } } ?: false
        // The switch was over in the meantime.
        if (!isBlocking) current?.service?.open()
        if (!blocked) LogUtil.w(AppConfig.TAG, "Switch without a guard")
        isBlocking = isBlocking && blocked
    }

    /** Call once the switch is over, whatever came of it. */
    fun open() {
        if (!isBlocking) return
        isBlocking = false
        connection?.service?.open()
    }

    /** Ends the service together with the screen. */
    fun close() {
        open()
        connection?.let(context::unbindService)
        connection = null
    }

    private companion object {
        /** Longer than a busy phone needs to create a service. */
        const val BIND_LIMIT_MS = 5_000L
    }
}
