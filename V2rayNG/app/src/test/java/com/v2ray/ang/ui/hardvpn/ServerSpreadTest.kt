package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.AutoConnectPolicy
import com.v2ray.ang.ui.hardvpn.data.ServerSpread
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class ServerSpreadTest {

    private fun server(id: String, ping: Long? = null) =
        SafeServer(id, id, "", null, ping, ConfigDomain.Home, "home", "home")

    @Test
    fun theLimitFollowsTheBestServer() {
        assertEquals(listOf(70L, 120L, 200L, 500L), listOf(20L, 60L, 100L, 400L).map(ServerSpread::limitMs))
    }

    @Test
    fun goodServersShareTheUsersAndSlowOnesGetNone() {
        val servers = listOf(100L, 130, 150, 180, 200, 201, 600).map { server("$it", it) }
        val random = Random(7)
        val choices = List(10_000) { ServerSpread.order(servers, random) { it.pingMs }.first().guid }
            .groupingBy { it }.eachCount()
        assertEquals(setOf("100", "130", "150", "180", "200"), choices.keys)
        assertTrue(choices.values.all { it in 1_800..2_200 }, "$choices")
    }

    @Test
    fun slowerAndUntestedServersFollowForWhenTheGoodOnesFail() {
        val order = ServerSpread.order(listOf(server("new"), server("slow", 900), server("medium", 300), server("best", 90))) { it.pingMs }
        assertEquals(listOf("best", "medium", "slow", "new"), order.map { it.guid })
        assertEquals(emptyList<SafeServer>(), ServerSpread.order(emptyList<SafeServer>()) { it.pingMs })
    }

    /** A new install knows no ping and tests a part of the list; both steps together must spread. */
    @Test
    fun newUsersSpreadOverThirtyServers() {
        val random = Random(11)
        val servers = List(30) { server("s$it") }
        val load = HashMap<String, Int>()
        repeat(20_000) {
            val group = AutoConnectPolicy.testGroup(servers, AutoConnectPolicy.FIRST_GROUP, random)
            val delays = group.associate { it.guid to 90L + it.guid.drop(1).toLong() + random.nextLong(0, 20) }
            load.merge(AutoConnectPolicy.answered(group, delays, random).first().guid, 1, Int::plus)
        }
        assertEquals(30, load.size)
        assertTrue(load.values.max() < 20_000 / 30 * 5 / 4, "$load")
    }
}
