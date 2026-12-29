package com.v2ray.ang.service

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.net.VpnService
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.ui.hardvpn.data.WireGuardEngine
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlin.concurrent.thread

/**
 * Owns the VPN interface of the app process: the one WireGuard and OpenVPN use, and the one that
 * leads nowhere while one tunnel ends and the next is being built. As it stays the same interface,
 * the phone never goes around the VPN with its real address during a switch. See [InterfaceHolder].
 *
 * The Xray service owns the interface when it was the first to connect; it is borrowed from there.
 */
@SuppressLint("VpnServicePolicy")
class SwitchGuardService : VpnService() {

    private val holder = InterfaceHolder<ParcelFileDescriptor> { it.dup() }

    @Volatile
    private var heldSince = 0L

    private val handOver = TunnelInterface.HandOver {
        val takenOver = holder.isTakenOver
        // Xray was started from outside the app, for example with the quick settings tile.
        holder.handOver().also { if (takenOver && it != null) endEngines() }
    }

    inner class Control : Binder() {
        /**
         * Blocks the network for every other app. Slow enough to stay off the main thread.
         *
         * @param running the interface of the Xray service, when that is the running tunnel
         */
        fun block(running: ParcelFileDescriptor?): Boolean {
            var used = false
            val blocked = holder.block { hold(running.also { used = true } ?: TunnelInterface.establish(Builder())) }
            if (!used) running?.close()
            return blocked
        }

        /** Lets go of the VPN place, unless the next tunnel has taken it already. */
        fun open() = holder.open()
    }

    private val replaced = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.getIntExtra("key", 0) != AppConfig.MSG_INTERFACE_REPLACED) return
            // A message about the interface that was borrowed afterwards says nothing new.
            val at = intent.getStringExtra("content")?.toLongOrNull() ?: return
            if (at > heldSince) lose()
        }
    }

    override fun onCreate() {
        super.onCreate()
        ContextCompat.registerReceiver(this, replaced, IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY), Utils.receiverFlags())
        instance = this
    }

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == SERVICE_INTERFACE) super.onBind(intent) else Control()

    /** Another VPN took over, or the user turned this one off in the system settings. */
    override fun onRevoke() {
        LogUtil.i(AppConfig.TAG, "VPN interface revoked")
        lose()
        // Xray may use the interface as well, in its own process.
        MessageHelper.sendMsg2Service(this, AppConfig.MSG_STATE_STOP, "")
    }

    override fun onDestroy() {
        instance = null
        unregisterReceiver(replaced)
        lose()
        super.onDestroy()
    }

    private fun hold(next: ParcelFileDescriptor?) = next.also { heldSince = SystemClock.elapsedRealtime() }

    private fun lose() {
        if (holder.drop()) endEngines()
    }

    private fun endEngines() {
        val context = applicationContext
        OpenVpnService.stop()
        thread(name = "WireGuard-stop") { WireGuardEngine.get(context).disconnect() }
    }

    companion object {
        private const val SERVICE_LIMIT_MS = 2_000L
        private const val STEP_MS = 20L

        @Volatile
        private var instance: SwitchGuardService? = null

        /**
         * A copy of the shared interface for an engine of this process, which calls [release] once
         * it has ended. Null when the engine has to open its own. Not for the main thread.
         */
        fun take(): ParcelFileDescriptor? {
            if (!TunnelInterface.isShareable()) return null
            // Bound when the screen opens, so it is missing only for a tap right after that.
            val deadline = SystemClock.elapsedRealtime() + SERVICE_LIMIT_MS
            while (instance == null && SystemClock.elapsedRealtime() < deadline) Thread.sleep(STEP_MS)
            val service = instance ?: return null
            val taken = service.holder.take { service.hold(TunnelInterface.establish(service.Builder())) } ?: return null
            // Android binds only to the owner of an interface, and this one can be a borrowed one.
            val context = service.applicationContext
            context.bindService(Intent(context, SwitchGuardService::class.java), inUse, Context.BIND_AUTO_CREATE)
            return taken
        }

        /** Harmless when nothing was taken. */
        fun release() {
            val service = instance ?: return
            service.holder.release()
            try {
                service.applicationContext.unbindService(inUse)
            } catch (_: IllegalArgumentException) {
                // Not bound.
            }
        }

        /** Keeps the service while an engine uses the interface, also after the screen closed. */
        private val inUse = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) = Unit
            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }

        /** For the start intent of the Xray service. */
        fun handOver(): IBinder? = instance?.handOver
    }
}
