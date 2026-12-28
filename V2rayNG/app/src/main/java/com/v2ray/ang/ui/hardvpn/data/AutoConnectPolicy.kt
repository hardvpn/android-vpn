package com.v2ray.ang.ui.hardvpn.data

import com.v2ray.ang.ui.hardvpn.SafeServer
import kotlin.random.Random

/** Which servers the automatic connection tests and in what order it tries them. */
object AutoConnectPolicy {

    /** Enough for a good choice in about a second; the second group only follows when none answers. */
    const val FIRST_GROUP = 12
    const val SECOND_GROUP = 48

    /** Attempts per kind of server. A server that just answered a test rarely refuses. */
    const val MAX_XRAY_ATTEMPTS = 3

    /** Attempts without a new test. When one fails, testing many at once is faster than guessing. */
    const val MAX_MEASURED_ATTEMPTS = 1
    const val MAX_WIREGUARD_ATTEMPTS = 3
    const val MAX_OPENVPN_ATTEMPTS = 3
    const val MAX_SILENT_OPENVPN_ATTEMPTS = 1

    /** Extra time for a faster server to answer after the first one did. */
    const val SETTLE_MS = 600L

    /**
     * Known servers near the fastest first, with some untested ones from every list. Drawn at
     * random, because phones that test the same servers also end up on the same ones.
     */
    fun testGroup(
        servers: List<SafeServer>,
        limit: Int,
        random: Random = Random.Default,
    ): List<SafeServer> {
        val (measured, unknown) = servers.partition { it.hasMeasuredPing }
        val known = ServerSpread.order(measured, random) { it.pingMs }
            .take(maxOf(limit * 2 / 3, limit - unknown.size))
        return known + AutoSelectPolicy.pickCandidates(unknown.shuffled(random), limit - known.size)
    }

    /** Servers that answered, in the order of [ServerSpread]. */
    fun answered(
        servers: List<SafeServer>,
        delays: Map<String, Long>,
        random: Random = Random.Default,
    ): List<SafeServer> = ServerSpread.order(
        servers.filter { (delays[it.guid] ?: 0L) > 0L }.map { it.copy(pingMs = delays.getValue(it.guid)) },
        random,
    ) { it.pingMs }
}
