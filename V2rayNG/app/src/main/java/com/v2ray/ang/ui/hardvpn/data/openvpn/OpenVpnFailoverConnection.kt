package com.v2ray.ang.ui.hardvpn.data.openvpn

import android.content.Context
import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.ui.hardvpn.RecentEntry
import com.v2ray.ang.ui.hardvpn.RecentKind
import com.v2ray.ang.ui.hardvpn.addRecent
import com.v2ray.ang.ui.hardvpn.data.HardVpnRepository
import com.v2ray.ang.ui.hardvpn.data.ServerFailover
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/**
 * The running OpenVPN session for [ServerFailover]. Works in the service, so it needs no screen.
 *
 * @param scope outlives one question, because a request on the network cannot be interrupted
 * @param way reaches servers outside the running tunnel
 * @param connectedAt time of the last completed handshake
 * @param start runs the core on a server and returns true once it is connected
 */
class OpenVpnFailoverConnection(
    context: Context,
    private val session: OpenVpnSession,
    private val scope: CoroutineScope,
    private val way: OpenVpnLatencyProbe.Way,
    private val connectedAt: () -> Long,
    private val start: suspend (id: String, config: OpenVpnConfig) -> Boolean,
    private val wait: suspend (ms: Long) -> Unit,
) : ServerFailover.Connection {

    private val servers = OpenVpnRepository(context.applicationContext as AngApplication)
    private val repository = HardVpnRepository(context.applicationContext as AngApplication)
    private val latencyProbe = OpenVpnLatencyProbe(way = way)

    /** This app uses its own OpenVPN tunnel, so an ordinary request goes through the server. */
    override suspend fun answers(): Boolean {
        val before = connectedAt()
        val request = scope.async { listOf(false, true).any { requestThroughTunnel(SettingsManager.getDelayTestUrl(it)) } }
        return withTimeoutOrNull(ANSWER_LIMIT_MS) {
            // A new handshake proves the server as well; the core often returns by itself.
            while (request.isActive && connectedAt() == before) delay(STEP_MS)
            connectedAt() != before || request.await()
        } ?: false
    }

    private fun requestThroughTunnel(url: String): Boolean = try {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = REQUEST_LIMIT_MS
            connection.readTimeout = REQUEST_LIMIT_MS
            // A kept connection could belong to the time before the server was lost.
            connection.setRequestProperty("Connection", "close")
            connection.responseCode > 0
        } finally {
            connection.disconnect()
        }
    } catch (_: IOException) {
        false
    }

    override fun currentId(): String = session.serverId

    override suspend fun servers(): List<ServerFailover.Candidate> {
        val pings = servers.storedPings()
        val failing = servers.failedServerIds()
        return servers.servers().map { ServerFailover.Candidate(it.id, pings[it.id].takeIf { _ -> it.id !in failing }) }
    }

    override suspend fun test(ids: List<String>): Map<String, Long> = coroutineScope {
        val targets = servers.probeTargets().filter { it.id in ids }
        val results = HashMap<String, Long>()
        val run = launch { latencyProbe.measure(targets) { true }.collect { (id, delay) -> results[id] = delay } }
        withTimeoutOrNull(TEST_LIMIT_MS) {
            while (run.isActive && results.isEmpty()) delay(STEP_MS)
            withTimeoutOrNull(SETTLE_MS) { run.join() }
        }
        run.cancel()
        log("${results.size} of ${targets.size} answered")
        HashMap(results)
    }

    override suspend fun switchTo(id: String): Boolean {
        val previous = session.serverId
        val config = servers.config(id)?.withAddresses(way.resolve) ?: return false
        val connected = start(id, config)
        log("${if (id != previous) "next server" else "same server"}, connected=$connected")
        servers.recordConnectResult(id, connected)
        if (connected && id != previous) {
            servers.setActiveServerId(id)
            servers.selectServer(id)
            // The screen that lists the last servers may be closed.
            servers.servers().firstOrNull { it.id == id }?.let {
                val entry = RecentEntry(RecentKind.OpenVpn, id, it.name)
                repository.storeRecentServers(addRecent(repository.recentServers(), entry))
            }
        }
        return connected
    }

    override fun onLost() = session.onServerLost()

    override suspend fun pause(ms: Long) = wait(ms)

    private fun log(message: String) {
        if (BuildConfig.TEST_SERVERS) LogUtil.w(AppConfig.TAG, "Failover OpenVPN: $message")
        else LogUtil.i(AppConfig.TAG, "Failover OpenVPN: $message")
    }

    private companion object {
        const val ANSWER_LIMIT_MS = 10_000L
        const val REQUEST_LIMIT_MS = 5_000
        const val TEST_LIMIT_MS = 5_000L
        const val SETTLE_MS = 400L
        const val STEP_MS = 50L
    }
}

/**
 * The same profile with addresses in place of server names. While a server is replaced the old
 * interface still takes all traffic, so the core could not look a name up itself.
 */
internal fun OpenVpnConfig.withAddresses(resolve: (String) -> InetAddress): OpenVpnConfig? = try {
    var first: String? = null
    val lines = text.lines().map { line ->
        val parts = line.split(' ')
        if (parts.size < 2 || parts[0] != "remote") return@map line
        val address = resolve(parts[1]).hostAddress ?: return@map line
        if (first == null) first = address
        (listOf("remote", address) + parts.drop(2)).joinToString(" ")
    }
    copy(text = lines.joinToString("\n"), host = first ?: host)
} catch (_: IOException) {
    null
}
