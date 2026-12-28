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

    /** Call before a running tunnel is stopped for another one. */
    suspend fun block() {
        // Bound and not started, because a search may go on after the app left the screen.
        val current = connection ?: Connection().also {
            connection = it
            context.bindService(Intent(context, SwitchGuardService::class.java), it, Context.BIND_AUTO_CREATE)
        }
        withTimeoutOrNull(BIND_LIMIT_MS) { current.bound.await() }
        val blocked = current.service?.let { withContext(Dispatchers.IO) { it.block() } } ?: false
        // The switch was over in the meantime.
        if (connection !== current) current.service?.open()
        else isBlocking = blocked
        if (!blocked) LogUtil.w(AppConfig.TAG, "Switch without a guard")
    }

    /** Call once the switch is over, whatever came of it. */
    fun open() {
        isBlocking = false
        val ended = connection ?: return
        connection = null
        // Ending the service would do the same, but Android keeps it as long as its VPN is up.
        ended.service?.open()
        context.unbindService(ended)
    }

    private companion object {
        const val BIND_LIMIT_MS = 1_000L
    }
}
