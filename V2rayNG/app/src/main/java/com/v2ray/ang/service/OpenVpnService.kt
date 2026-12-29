package com.v2ray.ang.service

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.hardvpn.openvpn.OpenVpnClient
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.helper.NotificationHelper
import com.v2ray.ang.ui.hardvpn.HardVpnActivity
import com.v2ray.ang.ui.hardvpn.data.ServerFailover
import com.v2ray.ang.ui.hardvpn.data.ServerWatch
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnConfig
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnEngine
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnFailoverConnection
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnInterface
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnLatencyProbe
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnSession
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnSessionState
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Android side of one OpenVPN session: the VPN interface, the foreground notification and the
 * thread the OpenVPN 3 core runs on.
 *
 * Runs in the app process, like the AmneziaWG service, because [OpenVpnEngine] owns the session
 * there. It is started only by that engine and never restarts itself: without the engine's
 * session there is no profile to run.
 */
class OpenVpnService : VpnService() {

    private var worker: Worker? = null
    private var networkMonitor: NetworkMonitor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())
        val session = OpenVpnEngine.get(this).currentSession()
        if (worker == null && session != null && !session.stopRequested) {
            startWorker(session)
        } else if (worker == null) {
            // Withdrawn before Android delivered the start.
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startWorker(session: OpenVpnSession) {
        val started = Worker(session)
        worker = started
        running = started
        started.start()
        started.watch()
        // Without it the core notices a Wi-Fi to mobile change only after its ping timeout.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val connectivity = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
            networkMonitor = NetworkMonitor(
                connectivity = connectivity,
                onUnderlyingNetworksChanged = { networks -> onUnderlyingNetworks(started, networks) },
                onHandover = { started.onHandover() },
            ).also { it.register() }
        }
    }

    private fun onUnderlyingNetworks(target: Worker, networks: Array<Network>?) {
        setUnderlyingNetworks(networks)
        target.underlying = networks?.firstOrNull()
        target.setOnline(networks != null)
    }

    /** Another VPN took over, or the user turned this one off in the system settings. */
    override fun onRevoke() {
        LogUtil.i(AppConfig.TAG, "OpenVPN service revoked")
        worker?.stopCore() ?: stopSelf()
    }

    override fun onDestroy() {
        networkMonitor?.unregister()
        networkMonitor = null
        val ending = worker
        worker = null
        val engine = OpenVpnEngine.get(this)
        if (ending != null) {
            ending.stopCore()
            thread(name = "OpenVPN-end") {
                ending.awaitStopped()
                if (running === ending) running = null
                engine.onSessionEnded(ending.session)
            }
        } else {
            engine.currentSession()?.takeIf { it.stopRequested }?.let { engine.onSessionEnded(it) }
        }
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        NotificationHelper.ensureNotificationChannel(
            context = this,
            channelId = AppConfig.RAY_NG_CHANNEL_ID,
            channelNameRes = R.string.notification_channel_service,
            importance = android.app.NotificationManager.IMPORTANCE_LOW,
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            }
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, HardVpnActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Generic text only: no server name, address or configuration data.
        val texts = AppLocaleManager.localizedContext(this)
        return NotificationCompat.Builder(this, AppConfig.RAY_NG_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(texts.getString(R.string.hardvpn_ovpn_name))
            .setContentText(texts.getString(R.string.hardvpn_ovpn_notification))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent)
            .build()
    }

    /** The network below the tunnel, asked only where [NetworkMonitor] does not report it. */
    private fun findUnderlyingNetwork(): Network? {
        val connectivity = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        // Android 8.1 and older have no monitor here; remove this once minSdk is 28.
        @Suppress("DEPRECATION")
        return connectivity.allNetworks.firstOrNull { network ->
            connectivity.getNetworkCapabilities(network)?.let {
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            } == true
        }
    }

    /** A server the user chose while another one was in use. */
    private class ServerRequest(val id: String) {
        val connected = CompletableDeferred<Boolean>()
    }

    /**
     * Runs the core for one [session] on its own thread, because the core blocks until the end.
     * When the server dies the core is started again with another one, while the VPN interface
     * stays up, so no traffic leaves outside the tunnel.
     */
    private inner class Worker(val session: OpenVpnSession) : OpenVpnClient.Callback {

        @Volatile
        var client: OpenVpnClient? = null
            private set

        private var builder: Builder? = null
        private var thread: Thread? = null

        @Volatile
        private var paused = false
        private val stopping = AtomicBoolean(false)

        @Volatile
        var underlying: Network? = null

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val networkChanged = Channel<Unit>(Channel.CONFLATED)
        private val nextServer = LinkedBlockingQueue<Pair<String, OpenVpnConfig>>()

        /** Counts the starts of the core. */
        @Volatile
        private var runs = 0

        /** Keeps the interface up between two servers; the core closes only its own copy. */
        private var heldInterface: ParcelFileDescriptor? = null
        private var heldSettings = OpenVpnInterface()
        private var settings = OpenVpnInterface()

        @Volatile
        private var resumedAt = 0L

        @Volatile
        private var permissionLost = false

        @Volatile
        private var connectedAt = 0L

        fun start() {
            thread = thread(name = "OpenVPN") {
                try {
                    runCore(session.config)
                    // A server that never accepted the session is reported and not replaced here.
                    while (session.state.value != OpenVpnSessionState.Starting && !permissionLost) {
                        session.onServerLost()
                        val (id, config) = awaitNextServer() ?: break
                        session.onServerReplaced(id)
                        runCore(config)
                    }
                } catch (e: Throwable) {
                    // Throwable: a missing native library is an Error, not an Exception.
                    LogUtil.e(AppConfig.TAG, "OpenVPN core could not run", e)
                } finally {
                    scope.cancel()
                    heldInterface?.close()
                    heldInterface = null
                    SwitchGuardService.release()
                    Handler(Looper.getMainLooper()).post { stopSelf() }
                }
            }
        }

        private fun runCore(config: OpenVpnConfig) {
            // Loads the native library, so it must not run on the main thread.
            val created = OpenVpnClient(this)
            client = created
            runs++
            try {
                if (session.stopRequested) return
                created.run(
                    config.text.toByteArray(),
                    config.username.orEmpty().toByteArray(),
                    config.password.orEmpty().toByteArray(),
                )
            } finally {
                client = null
                created.close()
            }
        }

        private fun awaitNextServer(): Pair<String, OpenVpnConfig>? {
            while (!session.stopRequested) {
                nextServer.poll(STOP_REPEAT_MS, TimeUnit.MILLISECONDS)?.let { return it }
            }
            return null
        }

        private val requests = Channel<ServerRequest>(Channel.CONFLATED) { it.connected.complete(false) }

        /** The newest request wins, also while the core still connects to an earlier one. */
        suspend fun switchTo(id: String): Boolean {
            val request = ServerRequest(id)
            requests.send(request)
            // The session can end before the request is read.
            while (scope.isActive) withTimeoutOrNull(STOP_REPEAT_MS) { request.connected.await() }?.let { return it }
            return false
        }

        /** Follows the server for as long as the session lasts and serves requests for another one. */
        fun watch() = scope.launch {
            session.state.first { it == OpenVpnSessionState.Connected }
            val connection = OpenVpnFailoverConnection(
                this@OpenVpnService, session, wayOutsideTunnel(), { client?.answers(it) ?: 0L }, { connectedAt }, ::changeServer, ::awaitNetwork,
            )
            val failover = ServerFailover(connection, SystemClock::elapsedRealtime)
            var work = launch { replaceWhenDead(failover) }
            var served: ServerRequest? = null
            for (request in requests) {
                work.cancelAndJoin()
                served?.connected?.complete(false)
                served = request
                work = launch {
                    val connected = connection.switchTo(request.id)
                    request.connected.complete(connected)
                    if (!connected) failover.check()
                    replaceWhenDead(failover)
                }
            }
        }

        private suspend fun replaceWhenDead(failover: ServerFailover) {
            val power = getSystemService(PowerManager::class.java)
            val watch = ServerWatch()
            var interruptedAt: Long? = null
            while (true) {
                val step = when {
                    power?.isInteractive == false -> WATCH_STEP_SCREEN_OFF_MS
                    watch.isWaiting -> WATCH_STEP_WAITING_MS
                    else -> WATCH_STEP_MS
                }
                delay(step)
                if (paused) continue
                val now = SystemClock.elapsedRealtime()
                if (session.state.value == OpenVpnSessionState.Connected) {
                    interruptedAt = null
                    val (received, sent) = client?.traffic()?.let { it[0] to it[1] } ?: continue
                    if (!watch.onSample(sent, received, now)) continue
                } else {
                    // The core tries the same server again by itself; most often that is enough.
                    val since = interruptedAt ?: now.also { interruptedAt = it }
                    if (client != null && now - since < SAME_SERVER_MS) continue
                }
                when (failover.check()) {
                    ServerFailover.Result.Replaced -> watch.onReplaced()
                    ServerFailover.Result.StillWorking -> watch.onConfirmed(SystemClock.elapsedRealtime())
                }
                interruptedAt = null
            }
        }

        private suspend fun changeServer(id: String, config: OpenVpnConfig): Boolean {
            // The core came back to the same server by itself while others were being tested.
            if (id == session.serverId && client != null && session.state.value == OpenVpnSessionState.Connected &&
                SystemClock.elapsedRealtime() - connectedAt < JUST_CONNECTED_MS
            ) return true
            val earlier = runs
            nextServer.clear()
            nextServer.put(id to config)
            // Repeated, because the core drops a stop that arrives before it is running.
            while (runs == earlier) {
                client?.stop()
                delay(STEP_MS)
            }
            val mine = runs
            val startedAt = SystemClock.elapsedRealtime()
            while (runs == mine && client != null) {
                if (session.state.value == OpenVpnSessionState.Connected) return true
                if (SystemClock.elapsedRealtime() - startedAt > CONNECT_LIMIT_MS) break
                delay(STEP_MS)
            }
            return false
        }

        private suspend fun awaitNetwork(ms: Long) {
            withTimeoutOrNull(ms) { networkChanged.receive() }
            while (paused) withTimeoutOrNull(OFFLINE_STEP_MS) { networkChanged.receive() }
        }

        private fun wayOutsideTunnel() = OpenVpnLatencyProbe.Way(
            resolve = { host ->
                val network = underlying ?: findUnderlyingNetwork()
                val addresses = network?.getAllByName(host) ?: arrayOf(InetAddress.getByName(host))
                addresses.firstOrNull { it.address.size == IPV4_BYTES } ?: addresses.firstOrNull() ?: throw UnknownHostException()
            },
            prepareTcp = { socket ->
                // Android can only protect a socket that has a descriptor, which bind creates.
                socket.bind(InetSocketAddress(0))
                this@OpenVpnService.protect(socket)
            },
            prepareUdp = { socket -> this@OpenVpnService.protect(socket) },
        )

        /**
         * Ends the core's connect call, after which the worker stops the service. The request is
         * repeated, because the core drops a stop that arrives before that call is running.
         */
        fun stopCore() {
            session.requestStop()
            if (!stopping.compareAndSet(false, true)) return
            scope.cancel()
            // Tells a stop by this app from an end by the core, which looks the same in its events.
            if (BuildConfig.TEST_LOG) LogUtil.w(AppConfig.TAG, "OpenVPN: stop requested")
            thread(name = "OpenVPN-stop") {
                while (thread?.isAlive == true) {
                    client?.stop()
                    thread?.join(STOP_REPEAT_MS)
                }
            }
        }

        /** Blocks until the core released the VPN interface. */
        fun awaitStopped() {
            thread?.join()
        }

        /** A resume connects again by itself, and a second attempt would only interrupt it. */
        fun onHandover() {
            if (SystemClock.elapsedRealtime() - resumedAt > RESUME_LIMIT_MS) client?.reconnect()
        }

        @Synchronized
        fun setOnline(online: Boolean) {
            networkChanged.trySend(Unit)
            if (online == !paused) return
            paused = !online
            if (online) {
                resumedAt = SystemClock.elapsedRealtime()
                client?.resume()
            } else {
                client?.pause()
            }
        }

        override fun onEvent(name: String, fatal: Boolean) {
            // Release builds keep warnings only, and a test build must show where a server fails.
            if (BuildConfig.TEST_LOG) LogUtil.w(AppConfig.TAG, "OpenVPN event: $name")
            else LogUtil.i(AppConfig.TAG, "OpenVPN event: $name")
            if (name == "CONNECTED") connectedAt = SystemClock.elapsedRealtime()
            session.onCoreEvent(name, fatal)
        }

        override fun protect(fd: Int): Boolean = this@OpenVpnService.protect(fd)

        override fun tunNew(): Boolean {
            settings = OpenVpnInterface()
            builder = Builder().setSession(getString(R.string.app_name)).apply {
                // Otherwise Android treats every connection as metered while the VPN is on.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setMetered(false)
                // As in every VPN of this app: Android hands the place over without a pause only
                // between tunnels for the same apps, and servers are tested while one is up.
                addDisallowedApplication(BuildConfig.APPLICATION_ID)
            }
            return true
        }

        override fun tunAddress(address: String, prefix: Int): Boolean =
            configure { addAddress(address, prefix) }.also { settings.addresses += OpenVpnInterface.Subnet(address, prefix) }

        override fun tunRoute(address: String, prefix: Int): Boolean =
            configure { addRoute(address, prefix) }.also { settings.routes += OpenVpnInterface.Subnet(address, prefix) }

        /** The core emulates exclusions with plain routes, so it never asks for one. */
        override fun tunExcludeRoute(address: String, prefix: Int): Boolean = false

        override fun tunDns(address: String, unused: Int): Boolean =
            configure { addDnsServer(address) }.also { settings.dns += address }

        override fun tunSearchDomain(domain: String, unused: Int): Boolean =
            configure { addSearchDomain(domain) }

        override fun tunMtu(mtu: Int): Boolean = configure { setMtu(mtu) }.also { settings.mtu = mtu }

        override fun tunEstablish(): Int = reuseInterface() ?: createInterface()

        /** Prevents the moment in which Android routes past the VPN while an interface is replaced. */
        private fun reuseInterface(): Int? {
            if (heldInterface == null) takeSharedInterface()
            val held = heldInterface ?: return null
            // Closed by Android when another VPN took over, but then the session ends as well.
            val mapping = heldSettings.mappingTo(settings) ?: return null
            val pairs = mapping.flatMap { (own, assigned) -> listOf(own, assigned) }
            if (client?.mapAddresses(*pairs.toTypedArray()) != true) return null
            return try {
                held.dup().detachFd()
            } catch (e: IOException) {
                LogUtil.e(AppConfig.TAG, "OpenVPN interface could not be used again", e)
                null
            }
        }

        /** Most servers can use the interface all engines share, so a switch never replaces it. */
        private fun takeSharedInterface() {
            val shared = TunnelInterface.settings()
            if (shared.mappingTo(settings) == null) return
            heldInterface = SwitchGuardService.take() ?: return
            heldSettings = shared
        }

        private fun createInterface(): Int = try {
            // Null means the VPN permission is gone; the core then ends the session.
            val created = builder?.setBlocking(false)?.establish()
            if (created == null) {
                permissionLost = true
                -1
            } else {
                val held = created.dup()
                heldInterface?.close()
                heldInterface = held
                heldSettings = settings
                client?.mapAddresses()
                created.detachFd()
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "OpenVPN interface could not be created", e)
            -1
        }

        private fun configure(block: Builder.() -> Builder): Boolean = try {
            builder?.block() != null
        } catch (e: IllegalArgumentException) {
            // The message can hold the pushed address, so only the kind of failure is logged.
            LogUtil.w(AppConfig.TAG, "OpenVPN server pushed an invalid interface setting")
            false
        }
    }

    companion object {
        /** Distinct from the Xray (1) and WireGuard (11) session notifications. */
        private const val NOTIFICATION_ID = 12
        private const val STOP_REPEAT_MS = 200L

        private const val STEP_MS = 50L
        private const val WATCH_STEP_MS = 1_000L
        private const val WATCH_STEP_WAITING_MS = 300L

        /** Nobody waits for a page then, and the phone should sleep. */
        private const val WATCH_STEP_SCREEN_OFF_MS = 15_000L
        private const val SAME_SERVER_MS = 2_000L
        private const val CONNECT_LIMIT_MS = 8_000L
        private const val JUST_CONNECTED_MS = 10_000L
        private const val OFFLINE_STEP_MS = 2_000L
        private const val RESUME_LIMIT_MS = 5_000L
        private const val IPV4_BYTES = 4

        @Volatile
        private var running: Worker? = null

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, OpenVpnService::class.java))
        }

        /**
         * Android keeps a VpnService bound while its interface is open, so `stopService` alone
         * would never destroy it: the core has to close the interface first. A start that
         * Android has not delivered yet is left to onStartCommand, because stopping a service
         * before it entered the foreground crashes the app.
         */
        fun stop() {
            running?.stopCore()
        }

        /** False when no session is running or the server did not accept it. */
        suspend fun switchTo(serverId: String): Boolean = running?.switchTo(serverId) ?: false

        fun traffic(): Pair<Long, Long>? = running?.client?.traffic()?.let { it[0] to it[1] }
    }
}
