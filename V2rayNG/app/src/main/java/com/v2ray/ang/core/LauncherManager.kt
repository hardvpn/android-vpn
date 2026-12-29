package com.v2ray.ang.core

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.extension.toast
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.service.CoreVpnService
import com.v2ray.ang.service.SwitchGuardService
import com.v2ray.ang.service.TunnelInterface
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils

object LauncherManager {

    /** `android:process` of the core services in the manifest. */
    private const val DAEMON_PROCESS_SUFFIX = ":daemon"

    fun startServiceFromToggle(context: Context): Boolean {
        if (MmkvManager.getSelectServer().isNullOrEmpty()) {
            context.toast(R.string.app_tile_first_use)
            return false
        }
        try {
            startContextService(context)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "LauncherManager: Failed to start service", e)
            context.toast(e.message ?: e.javaClass.simpleName)
            return false
        }
        return true
    }

    /** Returns false when the start was refused, in which case the daemon sends no report. */
    fun startService(context: Context, guid: String? = null): Boolean {
        LogUtil.i(AppConfig.TAG, "LauncherManager: startService from ${context::class.java.simpleName}")

        if (guid != null) {
            MmkvManager.setSelectServer(guid)
        }

        return try {
            startContextService(context)
            true
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "LauncherManager: Failed to start service", e)
            context.toast(e.message ?: e.javaClass.simpleName)
            false
        }
    }

    fun stopService(context: Context) {
        //context.toast(R.string.toast_services_stop)
        MessageHelper.sendMsg2Service(context, AppConfig.MSG_STATE_STOP, "")
    }

    /** Stops the active daemon and reports whether one was there to handle the request. */
    fun stopServiceForResult(context: Context, onResult: (handled: Boolean) -> Unit) {
        MessageHelper.sendMsg2ServiceForResult(context, AppConfig.MSG_STATE_STOP, "", onResult)
    }

    /**
     * Ends the daemon process after it stopped answering stop requests; without this only a force
     * stop of the whole app would help. The process owns the tunnel descriptor, so Android takes
     * the VPN down with it. The services are stopped first, otherwise Android would restart a
     * sticky one and connect again.
     */
    fun forceStopDaemon(context: Context) {
        LogUtil.w(AppConfig.TAG, "LauncherManager: daemon does not answer, ending its process")
        context.stopService(Intent(context, CoreVpnService::class.java))
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        manager.runningAppProcesses.orEmpty()
            .filter { it.processName == context.packageName + DAEMON_PROCESS_SUFFIX }
            .forEach { Process.killProcess(it.pid) }
    }

    @Throws(Exception::class)
    private fun startContextService(context: Context) {
        // Note: isRunning check is removed here to avoid loading Native libraries in the UI process.
        // The check is performed in CoreServiceManager when the service starts in the daemon process.

        val guid = MmkvManager.getSelectServer()
            ?: run {
                LogUtil.e(AppConfig.TAG, "LauncherManager: No server selected")
                error(context.getString(R.string.app_tile_first_use))
            }

        val config = MmkvManager.decodeServerConfig(guid)
            ?: run {
                LogUtil.e(AppConfig.TAG, "LauncherManager: Failed to decode server config")
                error(context.getString(R.string.toast_config_file_invalid))
            }

        if (!config.configType.isComplexType()
            && !Utils.isValidUrl(config.server)
            && !Utils.isPureIpAddress(config.server.orEmpty())
        ) {
            LogUtil.e(AppConfig.TAG, "LauncherManager: Invalid server configuration")
            error(context.getString(R.string.toast_config_file_invalid))
        }

        SettingsManager.refreshRuntimeSocksPort()

        if (config.insecure == true && config.pinnedCA256.isNullOrEmpty()) {
            context.toastError(R.string.toast_allow_insecure_deprecated)
            Utils.setClipboard(context, context.getString(R.string.toast_allow_insecure_deprecated))
        }

        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_PROXY_SHARING)) {
            context.toast(R.string.toast_warning_pref_proxysharing_short)
        } else {
            context.toast(R.string.toast_services_start)
        }

        LogUtil.i(AppConfig.TAG, "LauncherManager: Starting VPN service")
        val intent = Intent(context.applicationContext, CoreVpnService::class.java)
        SwitchGuardService.handOver()?.let { binder ->
            intent.putExtras(Bundle().apply { putBinder(TunnelInterface.EXTRA_BINDER, binder) })
        }

        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (e: SecurityException) {
            LogUtil.e(AppConfig.TAG, "LauncherManager: Missing permission to start foreground service", e)
            throw IllegalStateException(e.message ?: e.javaClass.simpleName, e)
        } catch (e: RuntimeException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e.javaClass.name == "android.app.ForegroundServiceStartNotAllowedException"
            ) {
                LogUtil.e(AppConfig.TAG, "LauncherManager: Foreground service start not allowed", e)
                throw IllegalStateException(e.message ?: e.javaClass.simpleName, e)
            }
            throw e
        }
    }
}
