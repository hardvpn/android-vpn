package com.v2ray.ang.ui.hardvpn.data

import kotlin.random.Random

/**
 * Order in which the automatic connection takes servers. Always taking the fastest one would send
 * everybody in a city to the same server, so those about as fast as the best are drawn at random.
 * The limit follows the best server, because during disruptions every ping is high. Every phone
 * decides by itself; no central service is involved.
 */
object ServerSpread {

    /** How much slower than the best server still counts as about as fast. */
    private const val MIN_SLACK_MS = 50L
    private const val MAX_SLACK_MS = 100L

    /** With a best ping of 100 ms, all servers up to 200 ms take part. */
    fun limitMs(bestPingMs: Long): Long = bestPingMs + bestPingMs.coerceIn(MIN_SLACK_MS, MAX_SLACK_MS)

    /** Servers near the best ping in random order, then the slower ones, then the untested ones. */
    fun <T> order(servers: List<T>, random: Random = Random.Default, ping: (T) -> Long?): List<T> {
        val (measured, untested) = servers.partition { (ping(it) ?: 0L) > 0L }
        val byPing = measured.sortedBy { ping(it) }
        val limit = byPing.firstOrNull()?.let { limitMs(ping(it)!!) } ?: 0L
        val near = byPing.takeWhile { ping(it)!! <= limit }
        return near.shuffled(random) + byPing.drop(near.size) + untested.shuffled(random)
    }
}
