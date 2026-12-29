package com.v2ray.ang.service

import android.content.Context
import android.os.ParcelFileDescriptor
import com.v2ray.ang.AppConfig
import com.v2ray.ang.contracts.Tun2SocksControl
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.LogUtil
import java.io.File

/**
 * Manages the tun2socks process that handles VPN traffic
 */
class TProxyService(
    private val context: Context,
    private val vpnInterface: ParcelFileDescriptor,
    private val isRunningProvider: () -> Boolean,
    private val restartCallback: () -> Unit
) : Tun2SocksControl {
    companion object {
        @JvmStatic
        @Suppress("FunctionName")
        private external fun TProxyStartService(configPath: String, fd: Int): Boolean

        @JvmStatic
        @Suppress("FunctionName")
        private external fun TProxyStopService(): Boolean

        @JvmStatic
        @Suppress("FunctionName")
        private external fun TProxyIsRunning(): Boolean

        @JvmStatic
        @Suppress("FunctionName")
        private external fun TProxyGetStats(): LongArray?

        init {
            System.loadLibrary("hev-socks5-tunnel")
        }

        /** Bytes the apps of this phone sent into the tunnel, or null when it is not known. */
        fun sentBytes(): Long? = try {
            if (TProxyIsRunning()) TProxyGetStats()?.getOrNull(1) else null
        } catch (e: UnsatisfiedLinkError) {
            LogUtil.e(AppConfig.TAG, "HevSocks5Tunnel statistics are not available", e)
            null
        }
    }

    /**
     * Starts the tun2socks process with the appropriate parameters.
     */
    override fun startTun2Socks() {

        val configContent = buildConfig()
        val configFile = File(context.filesDir, "hev-socks5-tunnel.yaml").apply {
            writeText(configContent)
        }
        // The tunnel config carries local/remote addresses: log only its size.
        LogUtil.d(AppConfig.TAG, "HevSocks5Tunnel config written (${configContent.length} chars)")

        try {
            TProxyStartService(configFile.absolutePath, vpnInterface.fd)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "HevSocks5Tunnel exception", e)
        }
    }

    private fun buildConfig(): String {
        val socksUsername = SettingsManager.getSocksUsername()
        val socksPassword = SettingsManager.getSocksPassword()
        val escapedSocksUsername = socksUsername?.replace("'", "''")
        val escapedSocksPassword = socksPassword?.replace("'", "''")
        return buildString {
            appendLine("tunnel:")
            appendLine("  mtu: ${AppConfig.VPN_MTU}")
            appendLine("  ipv4: ${AppConfig.VPN_ADDRESS}")

            appendLine("socks5:")
            appendLine("  port: ${AppConfig.PORT_SOCKS}")
            appendLine("  address: ${AppConfig.LOOPBACK}")
            appendLine("  udp: 'udp'")
            if (escapedSocksUsername != null && escapedSocksPassword != null) {
                appendLine("  username: '${escapedSocksUsername}'")
                appendLine("  password: '${escapedSocksPassword}'")
            }

            appendLine("misc:")
            appendLine("  tcp-read-write-timeout: ${AppConfig.HEVTUN_TCP_TIMEOUT_MS}")
            appendLine("  udp-read-write-timeout: ${AppConfig.HEVTUN_UDP_TIMEOUT_MS}")
            appendLine("  log-level: ${AppConfig.DEFAULT_HEV_TUNNEL_LOGLEVEL}")
        }
    }

    /**
     * Stops the tun2socks process
     */
    override fun stopTun2Socks() {
        try {
            LogUtil.i(AppConfig.TAG, "TProxyStopService...")
            TProxyStopService()
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to stop hev-socks5-tunnel", e)
        }
    }
}
