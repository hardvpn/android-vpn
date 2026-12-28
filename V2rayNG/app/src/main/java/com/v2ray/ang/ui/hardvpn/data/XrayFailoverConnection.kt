package com.v2ray.ang.ui.hardvpn.data

import android.content.Context
import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.service.ServerTestService
import com.v2ray.ang.ui.hardvpn.ConfigDomain
import com.v2ray.ang.ui.hardvpn.RecentEntry
import com.v2ray.ang.ui.hardvpn.RecentKind
import com.v2ray.ang.ui.hardvpn.addRecent
import com.v2ray.ang.util.LogUtil

/**
 * The running Xray tunnel for [ServerFailover]. Works in the daemon process, so it needs no screen.
 *
 * @param probe sends a request through the running core
 * @param reload restarts the core on a server while the VPN interface stays up
 */
class XrayFailoverConnection(
    private val context: Context,
    private val probe: suspend () -> Boolean,
    private val reload: (guid: String) -> Boolean,
    private val onSearching: () -> Unit,
    private val wait: suspend (ms: Long) -> Unit,
) : ServerFailover.Connection {

    private val repository = HardVpnRepository(context.applicationContext as AngApplication)

    override suspend fun answers(): Boolean = probe()

    override fun currentId(): String? = MmkvManager.getSelectServer()

    /** Servers of the app's own lists. A server the user added by hand is never replaced. */
    override suspend fun servers(): List<ServerFailover.Candidate> {
        if (repository.domainOfProfile(currentId()) == ConfigDomain.Manual) return emptyList()
        return listOf(ConfigDomain.Home, ConfigDomain.Explore)
            .flatMap { repository.load(it).servers }
            .map { ServerFailover.Candidate(it.guid, it.pingMs) }
    }

    override suspend fun test(ids: List<String>): Map<String, Long> {
        val delays = ServerTestService.test(context, ids)
        log("${delays.values.count { it > 0L }} of ${ids.size} answered")
        return delays
    }

    override suspend fun switchTo(id: String): Boolean {
        val replaced = id != currentId()
        return reload(id).also { log("${if (replaced) "next server" else "same server"}, started=$it") }
    }

    override fun onLost() = onSearching()

    override suspend fun pause(ms: Long) = wait(ms)

    /** Release builds keep warnings only, and a test build must show how a change went. */
    private fun log(message: String) {
        if (BuildConfig.TEST_SERVERS) LogUtil.w(AppConfig.TAG, "Failover: $message")
        else LogUtil.i(AppConfig.TAG, "Failover: $message")
    }

    companion object {
        /** Makes [guid] the server of its list and of the engine, as a tap on it would. */
        fun select(context: Context, guid: String) {
            if (guid == MmkvManager.getSelectServer()) return
            val repository = HardVpnRepository(context.applicationContext as AngApplication)
            val domain = repository.domainOfProfile(guid) ?: return
            repository.selectServer(guid, domain)
            val kind = when (domain) {
                ConfigDomain.Home -> RecentKind.Home
                ConfigDomain.Explore -> RecentKind.Explore
                ConfigDomain.Manual -> return
            }
            // The screen that lists the last servers may be closed.
            val entry = RecentEntry(kind, guid, repository.activeServerLabel())
            repository.storeRecentServers(addRecent(repository.recentServers(), entry))
        }
    }
}
