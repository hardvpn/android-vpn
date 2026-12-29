package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.ServerFailover
import com.v2ray.ang.ui.hardvpn.data.ServerFailover.Candidate
import com.v2ray.ang.ui.hardvpn.data.ServerFailover.Result
import com.v2ray.ang.ui.hardvpn.data.ServerWatch
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ServerFailoverTest {

    private class Fake(
        var ownAnswerMs: Long? = null,
        val delays: MutableMap<String, Long> = mutableMapOf(),
        val unstartable: Set<String> = emptySet(),
    ) : ServerFailover.Connection {
        var current = "a"
        val switches = ArrayList<String>()
        var tests = 0
        var pauses = 0
        var onPause: () -> Unit = {}

        override suspend fun answers(): Boolean {
            val answer = ownAnswerMs
            delay(answer ?: 60_000L)
            return true
        }

        override fun currentId() = current
        override suspend fun servers() = ('a'..'z').map { Candidate(it.toString(), 100L + (it - 'a')) }
        override suspend fun test(ids: List<String>): Map<String, Long> {
            tests++
            delay(20)
            return ids.associateWith { delays[it] ?: -1L }
        }

        override suspend fun switchTo(id: String): Boolean {
            switches += id
            if (id in unstartable) return false
            current = id
            return true
        }

        override fun onLost() = Unit
        override suspend fun pause(ms: Long) {
            pauses++
            onPause()
        }
    }

    private fun check(connection: Fake) = runBlocking {
        ServerFailover(connection, { System.nanoTime() / 1_000_000L }).check()
    }

    @Test
    fun `a server that answers at once costs no test`() {
        val connection = Fake(ownAnswerMs = 100, delays = mutableMapOf("b" to 50L))
        assertEquals(Result.StillWorking, check(connection))
        assertEquals(0, connection.tests)
        assertTrue(connection.switches.isEmpty())
    }

    @Test
    fun `a slow server that answers is never replaced by a faster one`() {
        val connection = Fake(ownAnswerMs = 2_600, delays = mutableMapOf("b" to 50L))
        assertEquals(Result.StillWorking, check(connection))
        assertTrue(connection.switches.isEmpty())
    }

    @Test
    fun `a server that is always slow is soon asked without testing others`() = runBlocking {
        val connection = Fake(ownAnswerMs = 1_400, delays = ('b'..'z').associateTo(mutableMapOf()) { it.toString() to 50L })
        val failover = ServerFailover(connection, { System.nanoTime() / 1_000_000L })
        failover.check()
        assertEquals(1, connection.tests)
        failover.check()
        assertEquals(1, connection.tests)
        // Slower than before, but still working.
        connection.ownAnswerMs = 3_600
        assertEquals(Result.StillWorking, failover.check())
        assertTrue(connection.switches.isEmpty())
    }

    @Test
    fun `a dead server is replaced by one that answered, within seconds`() {
        val connection = Fake(delays = mutableMapOf("c" to 80L, "d" to 90L))
        val startedAt = System.nanoTime()
        assertEquals(Result.Replaced, check(connection))
        assertTrue(connection.current in setOf("c", "d"))
        assertTrue((System.nanoTime() - startedAt) / 1_000_000L < ServerFailover.MIN_PATIENCE_MS + 1_000L)
    }

    @Test
    fun `users of a dead server do not all move to the same one`() {
        val chosen = (1..12).map {
            Fake(delays = mutableMapOf("c" to 80L, "d" to 90L, "e" to 85L)).also(::check).current
        }.toSet()
        assertTrue(chosen.size > 1)
    }

    @Test
    fun `the same server is preferred while it answers outside the tunnel`() {
        val connection = Fake(delays = mutableMapOf("a" to 300L, "c" to 80L))
        assertEquals(Result.Replaced, check(connection))
        assertEquals(listOf("a"), connection.switches)
    }

    @Test
    fun `the server in use is not given up because another one was tested faster`() {
        val connection = Fake(delays = mutableMapOf("a" to 300L, "c" to 80L))
        // The first test ends before the server in use had its turn.
        val early = object : ServerFailover.Connection by connection {
            override suspend fun test(ids: List<String>) = connection.test(ids).let { if (ids.size > 1) it - "a" else it }
        }
        runBlocking { ServerFailover(early, { System.nanoTime() / 1_000_000L }).check() }
        assertEquals(listOf("a"), connection.switches)
    }

    @Test
    fun `without internet nothing changes until a server answers`() {
        val connection = Fake()
        connection.onPause = { if (connection.pauses == 2) connection.ownAnswerMs = 10 }
        connection.ownAnswerMs = null
        // Ends each question of the first rounds quickly.
        val quick = object : ServerFailover.Connection by connection {
            override suspend fun answers(): Boolean = connection.ownAnswerMs != null
        }
        val result = runBlocking { ServerFailover(quick, { System.nanoTime() / 1_000_000L }).check() }
        assertEquals(Result.StillWorking, result)
        assertEquals(2, connection.pauses)
        assertTrue(connection.switches.isEmpty())
    }

    @Test
    fun `a server that does not start is skipped`() {
        val connection = Fake(delays = mutableMapOf("c" to 80L, "z" to 900L), unstartable = setOf("c"))
        assertEquals(Result.Replaced, check(connection))
        assertEquals("z", connection.current)
    }

    @Test
    fun `silence after a request raises a suspicion`() {
        val watch = ServerWatch()
        assertFalse(watch.onSample(100, 100, 0))
        assertFalse(watch.onSample(100, 100, 60_000))
        assertFalse(watch.onSample(200, 100, 61_000))
        assertTrue(watch.onSample(200, 100, 61_000 + ServerWatch.SILENCE_MS))
        watch.onConfirmed(63_100)
        assertFalse(watch.onSample(300, 100, 64_000))
        assertFalse(watch.onSample(300, 100, 70_000))
        assertTrue(watch.onSample(300, 100, 64_000 + ServerWatch.CONFIRMED_GAP_MS))
        // Requests to sites without the VPN are answered elsewhere, so the question can wait.
        watch.onConfirmed(73_000)
        assertFalse(watch.onSample(350, 100, 74_000, direct = 10))
        assertFalse(watch.onSample(360, 100, 82_500, direct = 20))
        assertFalse(watch.onSample(400, 150, 100_000))
    }
}
