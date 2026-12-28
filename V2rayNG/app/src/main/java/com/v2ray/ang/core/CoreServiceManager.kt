package com.v2ray.ang.core

import android.app.Activity
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.system.OsConstants
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.contracts.IDialerService
import com.v2ray.ang.contracts.ServiceControl
import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.dto.OutboundTrafficStat
import com.v2ray.ang.dto.TrafficTotals
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.BrowserDialerMode
import com.v2ray.ang.extension.delay
import com.v2ray.ang.extension.isNotNullEmpty
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SpeedtestManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.service.DialerNativeService
import com.v2ray.ang.service.DialerWebviewService
import com.v2ray.ang.service.NetworkMonitor
import com.v2ray.ang.service.TProxyService
import com.v2ray.ang.ui.hardvpn.data.XrayFailoverConnection
import com.v2ray.ang.ui.hardvpn.data.ServerFailover
import com.v2ray.ang.ui.hardvpn.data.ServerWatch
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.ProcessFinder
import java.lang.ref.SoftReference
import java.net.InetSocketAddress
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

object CoreServiceManager {

    private val coreController: CoreController = CoreNativeManager.newCoreController(CoreCallback())
    private val mMsgReceive = ReceiveMessageHandler()
    private var currentConfig: ProfileItem? = null
    private var processFinder: XrayProcessFinder? = null
    private var browserDialer: IDialerService? = null
    private var networkMonitor: NetworkMonitor? = null
    private val connectionTestScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var isReloading = false

    /** HardVPN: monotonic traffic totals for the current session, see [trafficTotals]. */
    private val trafficLock = Any()
    private var totalProxyUp = 0L
    private var totalProxyDown = 0L
    private var totalDirectUp = 0L
    private var totalDirectDown = 0L

    private const val CORE_STOP_WAIT_MS = 3_000L

    private const val WATCH_START_MS = 4_000L
    private const val WATCH_STEP_MS = 1_000L
    private const val WATCH_STEP_WAITING_MS = 300L

    /** Nobody waits for a page then, and the phone should sleep. */
    private const val WATCH_STEP_SCREEN_OFF_MS = 15_000L
    private const val OFFLINE_STEP_MS = 2_000L
    private const val ANSWER_LIMIT_MS = 10_000L

    /** Lives as long as the daemon, because closing the core must finish after its service is gone. */
    private val daemonScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var coreStopJob: Job? = null

    /** Held while the core of a running session is replaced, so a stop never meets half of it. */
    private val coreLock = ReentrantLock()

    /** Guards [session] together with the server selection, which the screen owns after a stop. */
    private val sessionLock = Any()

    /** Identifies the running session; null once it was told to stop. */
    @Volatile
    private var session: Any? = null
    private var watchJob: Job? = null

    @Volatile
    private var isOnline = true

    @Volatile
    private var isSearching = false

    /** Signalled after the network of the phone changed. */
    private val networkChanged = Channel<Unit>(Channel.CONFLATED)

    /** Tun descriptor the core was started with, null in the proxy only and root run modes. */
    private var currentVpnInterface: ParcelFileDescriptor? = null

    var serviceControl: SoftReference<ServiceControl>? = null
        set(value) {
            field = value
            val service = value?.get()?.getService()
            CoreNativeManager.initCoreEnv(service)
            if (service != null && processFinder == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                processFinder = XrayProcessFinder(service)
                coreController.registerProcessFinder(processFinder)
            }
        }

    /**
     * Checks if the V2Ray service is running.
     * @return True if the service is running, false otherwise.
     */
    fun isRunning() = coreController.isRunning

    /**
     * Gets the name of the currently running server.
     * @return The name of the running server.
     */
    fun getRunningServerName() = currentConfig?.remarks.orEmpty()

    /**
     * Lets a stop in progress finish before a start looks at [isRunning]. A stop is confirmed
     * before the core has closed its connections, so a connect right after a cancel can arrive
     * first. Bounded, because services call it on the main thread; waiting there keeps the new
     * core from starting while the old one still owns the ports.
     */
    fun awaitPreviousStop() {
        val job = coreStopJob ?: return
        runBlocking { withTimeoutOrNull(CORE_STOP_WAIT_MS) { job.join() } }
    }

    /**
     * Refer to the official documentation for [registerReceiver](https://developer.android.com/reference/androidx/core/content/ContextCompat#registerReceiver(android.content.Context,android.content.BroadcastReceiver,android.content.IntentFilter,int):
     * `registerReceiver(Context, BroadcastReceiver, IntentFilter, int)`.
     * Starts the V2Ray core service.
     */
    fun startCoreLoop(vpnInterface: ParcelFileDescriptor?): Boolean {
        val service = getService()
        if (service == null) {
            LogUtil.e(AppConfig.TAG, "StartCore-Manager: Service is null")
            return false
        }

        awaitPreviousStop()
        if (isRunning()) {
            LogUtil.w(AppConfig.TAG, "StartCore-Manager: Core already running")
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, "")
            return false
        }

        try {
            doStartCoreLoop(service, vpnInterface)
            return true
        } catch (e: Exception) {
            val message = e.message?.takeUnless { it.isBlank() } ?: e.javaClass.simpleName
            LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to start core", e)
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, message)
            NotificationManager.cancelNotification()
            return false
        }
    }

    @Throws(Exception::class)
    private fun doStartCoreLoop(service: Service, vpnInterface: ParcelFileDescriptor?) {
        val mFilter = IntentFilter(AppConfig.BROADCAST_ACTION_SERVICE)
        mFilter.addAction(Intent.ACTION_SCREEN_ON)
        mFilter.addAction(Intent.ACTION_SCREEN_OFF)
        mFilter.addAction(Intent.ACTION_USER_PRESENT)
        ContextCompat.registerReceiver(service, mMsgReceive, mFilter, Utils.receiverFlags())

        currentVpnInterface = vpnInterface
        launchCore(service, vpnInterface)
        isOnline = true
        val started = Any()
        synchronized(sessionLock) { session = started }
        startNetworkMonitor(service)
        // Only the VPN mode has a tunnel whose users cannot see that its server is gone.
        if (vpnInterface != null) watchServer(service, started)
    }

    @Throws(Exception::class)
    private fun launchCore(service: Service, vpnInterface: ParcelFileDescriptor?, isReload: Boolean = false) {
        val guid = MmkvManager.getSelectServer() ?: error("No server selected")
        val config = MmkvManager.decodeServerConfig(guid) ?: error("Failed to decode server config")

        // Remarks are remote, untrusted text and are deliberately not logged at all.
        LogUtil.i(AppConfig.TAG, "StartCore-Manager: Starting core loop")
        val result = CoreConfigManager.getV2rayConfig(service, guid)
        // Never log configuration contents: they carry server addresses, ports and
        // credentials. The length keeps the debug value without the data.
        LogUtil.d(AppConfig.TAG, "Core config built (${result.content.length} chars)")
        if (!result.status) {
            error(result.errorMessage.ifBlank { "Failed to get V2Ray config" })
        }

        currentConfig = config
        var tunFd = vpnInterface?.fd ?: 0
        val dialerMode = BrowserDialerMode.from(config.browserDialerMode)
        val dialerAddr = if (dialerMode != null) {
            "127.0.0.1:${Utils.findRandomFreePort()}"
        } else {
            ""
        }
        if (SettingsManager.isUsingHevTun()) {
            tunFd = 0
        }

        NotificationManager.showNotification(currentConfig)
        if (dialerAddr.isNotNullEmpty()) {
            CoreNativeManager.reconcileBrowserDialer(dialerAddr)
        }
        coreController.startLoop(result.content, tunFd)

        if (!isRunning()) {
            error("Core failed to start")
        }

        if (browserDialer != null) {
            browserDialer!!.stop()
            browserDialer = null
        }
        when (dialerMode) {
            BrowserDialerMode.OKHTTP -> {
                browserDialer = DialerNativeService()
                browserDialer!!.start(service, dialerAddr)
            }

            BrowserDialerMode.WEBVIEW -> {
                browserDialer = DialerWebviewService()
                browserDialer!!.start(service, dialerAddr)
            }

            else -> {}
        }

        if (!isReload) announceSession(service)
        NotificationManager.startSpeedNotification()
        LogUtil.i(AppConfig.TAG, "StartCore-Manager: Core started successfully")
    }

    /**
     * HardVPN: fresh session, so the UI can report real totals and a real duration.
     *
     * @param guid the server that was asked for while another one was in use
     */
    private fun announceSession(service: Service, guid: String = "") {
        resetTrafficTotals()
        MmkvManager.encodeSettings(AppConfig.CACHE_SESSION_STARTED_AT, System.currentTimeMillis())
        MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_SUCCESS, guid)
    }

    /**
     * Stops the V2Ray core service.
     * Unregisters broadcast receivers, stops notifications, and shuts down plugins.
     * @return True if the core was stopped successfully, false otherwise.
     */
    fun stopCoreLoop(): Boolean {
        connectionTestScope.coroutineContext.cancelChildren()
        synchronized(sessionLock) { session = null }
        watchJob?.cancel()
        watchJob = null
        isSearching = false
        val service = getService() ?: return false

        networkMonitor?.unregister()
        networkMonitor = null
        currentVpnInterface = null

        if (isRunning() || isReloading) {
            coreStopJob = daemonScope.launch {
                try {
                    coreLock.withLock { if (isRunning()) coreController.stopLoop() }
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to stop V2Ray loop", e)
                }
            }
        }

        // Close existing browser dialer
        CoreNativeManager.reconcileBrowserDialer("")
        if (browserDialer != null) {
            browserDialer!!.stop()
            browserDialer = null
        }

        MmkvManager.encodeSettings(AppConfig.CACHE_SESSION_STARTED_AT, 0L)
        MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_STOP_SUCCESS, "")
        NotificationManager.cancelNotification()

        try {
            service.unregisterReceiver(mMsgReceive)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to unregister receiver", e)
        }

        return true
    }

    /**
     * Subscribes to upstream network changes for whichever run mode is active.
     * All three services share this manager, so the tunnel recovers from a handover in proxy only
     * and root mode as well, not just behind the VPN interface.
     */
    private fun startNetworkMonitor(service: Service) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        if (networkMonitor != null) return

        val connectivity = service.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        networkMonitor = NetworkMonitor(
            connectivity = connectivity,
            onUnderlyingNetworksChanged = { networks ->
                isOnline = networks != null
                serviceControl?.get()?.setUnderlyingNetworks(networks)
            },
            onHandover = {
                session?.let { reloadCore(it) }
                networkChanged.trySend(Unit)
            },
        ).also { it.register() }
    }

    /**
     * Restarts the core in place after the upstream network changed or its server was replaced: the
     * service, the notification and the VPN interface all stay up, so nothing of this is visible and
     * no traffic can leave outside the tunnel meanwhile.
     *
     * The config is rebuilt on purpose, outbound server domains are resolved while building it and
     * an address resolved on a network that is gone can be unusable on the new one.
     *
     * @param running the session this belongs to; nothing happens once that one ended
     * @param guid the server to use from now on, null to keep the selected one
     * @return True if the core is running again.
     */
    private fun reloadCore(running: Any, guid: String? = null): Boolean = coreLock.withLock {
        val service = getService() ?: return false
        val tunFd = currentVpnInterface
        isReloading = true
        try {
            synchronized(sessionLock) {
                if (session !== running) return false
                if (guid != null) XrayFailoverConnection.select(service, guid)
            }
            connectionTestScope.coroutineContext.cancelChildren()
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: Core reload start...")

            if (isRunning()) coreController.stopLoop()
            launchCore(service, tunFd, isReload = true)

            // Stopped meanwhile: the stop still waits for the core, but has removed the notification.
            if (session == null) NotificationManager.cancelNotification()
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: Core reload finished")
            true
        } catch (e: Exception) {
            val message = e.message?.takeUnless { it.isBlank() } ?: e.javaClass.simpleName
            LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to reload core", e)
            // With a watched session another server is tried next.
            if (watchJob == null) MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, message)
            false
        } finally {
            isReloading = false
        }
    }

    /**
     * Moves the running connection to the server the user chose. Stopping the service for that
     * would close the VPN interface, and Android sends all traffic past the VPN until the next one.
     *
     * The newest request wins: each one is a session of its own, so the work of an older request
     * or of the watcher can no longer choose a server or report anything.
     *
     * @return False when no connection is running, so an ordinary start is needed.
     */
    private fun switchServer(control: ServiceControl, guid: String): Boolean {
        val switched = Any()
        synchronized(sessionLock) {
            if (session == null) return false
            session = switched
        }
        watchJob?.cancel()
        isSearching = false
        val service = control.getService()
        daemonScope.launch {
            val started = reloadCore(switched, guid)
            synchronized(sessionLock) {
                if (session !== switched) return@launch
                if (started) {
                    announceSession(service, guid)
                    if (currentVpnInterface != null) watchServer(service, switched)
                    return@launch
                }
            }
            LogUtil.e(AppConfig.TAG, "StartCore-Manager: The chosen server could not be started")
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, "")
            control.stopService()
        }
        return true
    }

    /**
     * Follows the server of [running] for as long as the session lasts and replaces it once it is
     * dead, also while no screen of the app is open.
     */
    private fun watchServer(service: Service, running: Any) {
        watchJob?.cancel()
        val power = service.getSystemService(PowerManager::class.java)
        val connection = XrayFailoverConnection(
            context = service,
            probe = ::carriesTraffic,
            reload = { guid -> reloadCore(running, guid) },
            onSearching = {
                if (session === running) {
                    isSearching = true
                    MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_RECONNECTING, "")
                }
            },
            wait = ::awaitNetwork,
        )
        watchJob = daemonScope.launch {
            val watch = ServerWatch()
            val failover = ServerFailover(connection, SystemClock::elapsedRealtime)
            // The first requests need a moment, and an automatic connection tests the server itself.
            delay(WATCH_START_MS)
            while (true) {
                val step = when {
                    power?.isInteractive == false -> WATCH_STEP_SCREEN_OFF_MS
                    watch.isWaiting -> WATCH_STEP_WAITING_MS
                    else -> WATCH_STEP_MS
                }
                val moved = withTimeoutOrNull(step) {
                    networkChanged.receive()
                } != null
                if (!isOnline || isReloading) continue
                if (!moved && isRunning()) {
                    queryAllOutboundTrafficStats()
                    val sent = if (SettingsManager.isUsingHevTun()) TProxyService.sentBytes() else null
                    val totals = trafficTotals()
                    if (!watch.onSample(sent, totals.proxyDown, SystemClock.elapsedRealtime(), totals.directDown)) continue
                }
                val previous = MmkvManager.getSelectServer()
                val result = failover.check()
                ensureActive()
                if (result == ServerFailover.Result.Replaced) {
                    watch.onReplaced()
                    val key = if (MmkvManager.getSelectServer() != previous) AppConfig.MSG_SERVER_REPLACED else AppConfig.MSG_STATE_RUNNING
                    MessageHelper.sendMsg2UI(service, key, "")
                } else {
                    watch.onConfirmed(SystemClock.elapsedRealtime())
                    if (isSearching) MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_RUNNING, "")
                }
                isSearching = false
            }
        }
    }

    /** Waits [ms], less after a network change, and in any case until the phone has a network. */
    private suspend fun awaitNetwork(ms: Long) {
        withTimeoutOrNull(ms) { networkChanged.receive() }
        while (!isOnline) withTimeoutOrNull(OFFLINE_STEP_MS) { networkChanged.receive() }
    }

    /** Sends one small request through the running core. The native call cannot be interrupted. */
    private suspend fun carriesTraffic(): Boolean {
        val startedAt = SystemClock.elapsedRealtime()
        val request = daemonScope.async {
            val answered = listOf(false, true).any { alternative ->
                isRunning() && try {
                    coreController.measureDelay(SettingsManager.getDelayTestUrl(alternative)) >= 0L
                } catch (e: Exception) {
                    LogUtil.w(AppConfig.TAG, "StartCore-Manager: The server in use did not answer", e)
                    false
                }
            }
            // Release builds keep warnings only, and a test build must show how long a server took.
            if (BuildConfig.TEST_SERVERS) {
                LogUtil.w(AppConfig.TAG, "Failover: answered=$answered after ${SystemClock.elapsedRealtime() - startedAt} ms")
            }
            answered
        }
        return withTimeoutOrNull(ANSWER_LIMIT_MS) { request.await() } ?: false
    }

    /**
     * Queries and resets all outbound traffic counters in one core call.
     * Go side format: tag,direction,value;tag,direction,value;
     */
    fun queryAllOutboundTrafficStats(): List<OutboundTrafficStat> {
        // The stats manager is gone once the core stops, querying it then reaches into freed state.
        if (!isRunning()) return emptyList()

        val payload = coreController.queryAllOutboundTrafficStats()

        val result = ArrayList<OutboundTrafficStat>()

        payload.split(';').forEach { entry ->
            if (entry.isBlank()) return@forEach

            val parts = entry.split(',', limit = 3)
            if (parts.size != 3) return@forEach

            val value = parts[2].toLongOrNull() ?: return@forEach

            result.add(
                OutboundTrafficStat(
                    tag = parts[0],
                    direction = parts[1],
                    value = value,
                )
            )
        }
        synchronized(trafficLock) {
            result.forEach { stat ->
                when {
                    stat.tag == AppConfig.TAG_DIRECT -> when (stat.direction) {
                        AppConfig.UPLINK -> totalDirectUp += stat.value
                        AppConfig.DOWNLINK -> totalDirectDown += stat.value
                    }

                    stat.tag != AppConfig.TAG_BLOCKED -> when (stat.direction) {
                        AppConfig.UPLINK -> totalProxyUp += stat.value
                        AppConfig.DOWNLINK -> totalProxyDown += stat.value
                    }
                }
            }
        }
//        LogUtil.d(AppConfig.TAG, "Queried outbound traffic stats: $result")
        return result
    }

    /**
     * HardVPN: accumulated traffic of the current tunnelling session.
     *
     * The core counters are drained by [queryAllOutboundTrafficStats], which both the speed
     * notification and the UI query for. Summing into monotonic totals here means either
     * consumer can compute an exact rate and session total without touching the other.
     */
    fun trafficTotals(): TrafficTotals = synchronized(trafficLock) {
        TrafficTotals(
            proxyUp = totalProxyUp,
            proxyDown = totalProxyDown,
            directUp = totalDirectUp,
            directDown = totalDirectDown,
        )
    }

    private fun resetTrafficTotals() = synchronized(trafficLock) {
        totalProxyUp = 0L
        totalProxyDown = 0L
        totalDirectUp = 0L
        totalDirectDown = 0L
    }

    /**
     * Measures the connection delay for the current V2Ray configuration.
     * Tests with primary URL first, then falls back to alternative URL if needed.
     * Also fetches remote IP information if the delay test was successful.
     */
    private fun measureV2rayDelay(requestId: String) {
        val service = getService() ?: return
        if (!isRunning() || isReloading) {
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_CANCEL, "", requestId)
            return
        }

        connectionTestScope.coroutineContext.cancelChildren()
        connectionTestScope.launch {
            var time = -1L
            var errorStr = ""

            try {
                time = coreController.measureDelay(SettingsManager.getDelayTestUrl())
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to measure delay", e)
                errorStr = e.message?.substringAfter("\":").orEmpty()
            }
            if (time == -1L) {
                ensureActive()
                try {
                    time = coreController.measureDelay(SettingsManager.getDelayTestUrl(true))
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to measure delay", e)
                    errorStr = e.message?.substringAfter("\":").orEmpty()
                }
            }

            ensureActive()
            val initialResult = ConnectionTestResult(
                delayMillis = time,
                errorMessage = errorStr,
                country = null,
                ipAddress = null,
            )
            withContext(Dispatchers.Main.immediate) {
                if (isRunning()) {
                    MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_RESULT, initialResult, requestId)
                } else {
                    MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_CANCEL, "", requestId)
                    return@withContext
                }
            }

            if (time >= 0) {
                val endpoint = SpeedtestManager.getRemoteIPInfo()
                if (endpoint != null && (endpoint.country != null || endpoint.ipAddress != null)) {
                    ensureActive()
                    val fullResult = ConnectionTestResult(
                        delayMillis = time,
                        errorMessage = errorStr,
                        country = endpoint.country,
                        ipAddress = endpoint.ipAddress,
                    )
                    withContext(Dispatchers.Main.immediate) {
                        if (isRunning()) {
                            MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_RESULT, fullResult, requestId)
                        }
                    }
                }
            }
        }.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_CANCEL, "", requestId)
            }
        }
    }

    /**
     * Gets the current service instance.
     * @return The current service instance, or null if not available.
     */
    private fun getService(): Service? {
        return serviceControl?.get()?.getService()
    }

    /**
     * Core callback handler implementation for handling V2Ray core events.
     * Handles startup, shutdown, socket protection, and status emission.
     */
    private class CoreCallback : CoreCallbackHandler {
        /**
         * Called when V2Ray core starts up.
         * @return 0 for success, any other value for failure.
         */
        override fun startup(): Long {
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: CoreCallback startup")
            return 0
        }

        /**
         * Called when V2Ray core shuts down.
         * @return 0 for success, any other value for failure.
         */
        override fun shutdown(): Long {
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: CoreCallback shutdown")
            return 0
        }

        /**
         * Called when V2Ray core emits status information.
         * @param l Status code.
         * @param s Status message.
         * @return Always returns 0.
         */
        override fun onEmitStatus(l: Long, s: String?): Long {
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: CoreCallback onEmitStatus $s")
            return 0
        }
    }

    /**
     * Process finder implementation for Xray core.
     * Uses ConnectivityManager to find the owning UID of a connection based on network parameters.
     */
    private class XrayProcessFinder(context: Context) : ProcessFinder {
        private val cm: ConnectivityManager? = context.getSystemService(ConnectivityManager::class.java)

        override fun findProcessByConnection(network: String, srcIP: String, srcPort: Long, destIP: String, destPort: Long): Long {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return -1L
            if (cm == null) return -1L
            val proto = when (network) {
                "tcp" -> OsConstants.IPPROTO_TCP
                "udp" -> OsConstants.IPPROTO_UDP
                else -> return -1L
            }

            if (destIP.isBlank() || destPort == 0L) {
                LogUtil.d(AppConfig.TAG, "ProcessFinder: $network connection without destination")
                return -1L
            }

            return try {
                val uid = cm.getConnectionOwnerUid(
                    proto,
                    InetSocketAddress(srcIP, srcPort.toInt()),
                    InetSocketAddress(destIP, destPort.toInt())
                ).toLong()
                LogUtil.d(AppConfig.TAG, "ProcessFinder: $network connection resolved, uid=$uid")
                //LogUtil.d(AppConfig.TAG, "ProcessFinder: Find $network connection from $srcIP:$srcPort to $destIP:$destPort, uid=$uid,${PackageUidResolver.uidToPackageName(uid.toString())}")

                uid
            } catch (_: Exception) {
                -1L
            }
        }
    }

    /**
     * Broadcast receiver for handling messages sent to the service.
     * Handles registration, service control, and screen events.
     */
    private class ReceiveMessageHandler : BroadcastReceiver() {
        /**
         * Handles received broadcast messages.
         * Processes service control messages and screen state changes.
         * @param ctx The context in which the receiver is running.
         * @param intent The intent being received.
         */
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val serviceControl = serviceControl?.get() ?: return
            when (intent?.getIntExtra("key", 0)) {
                AppConfig.MSG_REGISTER_CLIENT -> {
                    if (isOrderedBroadcast) resultCode = Activity.RESULT_OK
                    if (isRunning() || session != null) {
                        MessageHelper.sendMsg2UI(serviceControl.getService(), AppConfig.MSG_STATE_RUNNING, "")
                        if (isSearching) {
                            MessageHelper.sendMsg2UI(serviceControl.getService(), AppConfig.MSG_STATE_RECONNECTING, "")
                        }
                    } else {
                        MessageHelper.sendMsg2UI(serviceControl.getService(), AppConfig.MSG_STATE_NOT_RUNNING, "")
                    }
                }

                AppConfig.MSG_UNREGISTER_CLIENT -> {
                    // nothing to do
                }

                AppConfig.MSG_STATE_START -> {
                    // nothing to do
                }

                AppConfig.MSG_STATE_STOP -> {
                    LogUtil.i(AppConfig.TAG, "StartCore-Manager: Stop service")
                    if (isOrderedBroadcast) resultCode = Activity.RESULT_OK
                    serviceControl.stopService()
                }

                AppConfig.MSG_SWITCH_SERVER -> {
                    val guid = intent.getStringExtra("content").orEmpty()
                    if (guid.isNotEmpty() && switchServer(serviceControl, guid) && isOrderedBroadcast) {
                        resultCode = Activity.RESULT_OK
                    }
                }

                AppConfig.MSG_STATE_RESTART -> {
                    LogUtil.i(AppConfig.TAG, "StartCore-Manager: Restart service")
                    // The UI and daemon run in separate processes, so acknowledge the active
                    // daemon before stopping it instead of relying on possibly stale UI state.
                    if (isOrderedBroadcast) resultCode = Activity.RESULT_OK

                    val pendingResult = goAsync()
                    CoroutineScope(Dispatchers.Default).launch {
                        try {
                            serviceControl.stopService()
                            delay(500L)
                            LauncherManager.startService(serviceControl.getService())
                        } finally {
                            pendingResult.finish()
                        }
                    }
                }

                AppConfig.MSG_MEASURE_DELAY -> {
                    if (isOrderedBroadcast) resultCode = Activity.RESULT_OK
                    measureV2rayDelay(intent.getStringExtra("content").orEmpty())
                }

                AppConfig.MSG_QUERY_TRAFFIC -> {
                    // HardVPN: reply with this session's totals, never with configuration data.
                    val service = serviceControl.getService()
                    daemonScope.launch {
                        // The totals only grow when somebody reads the core's counters.
                        queryAllOutboundTrafficStats()
                        if (!isRunning()) return@launch
                        val totals = trafficTotals()
                        MessageHelper.sendMsg2UI(
                            service,
                            AppConfig.MSG_TRAFFIC_RESULT,
                            "${totals.proxyUp},${totals.proxyDown}"
                        )
                    }
                }
            }

            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    LogUtil.i(AppConfig.TAG, "StartCore-Manager: Screen off")
                    NotificationManager.stopSpeedNotification()
                }

                Intent.ACTION_SCREEN_ON -> {
                    LogUtil.i(AppConfig.TAG, "StartCore-Manager: Screen on")
                    NotificationManager.startSpeedNotification()
                }
            }
        }
    }
}
