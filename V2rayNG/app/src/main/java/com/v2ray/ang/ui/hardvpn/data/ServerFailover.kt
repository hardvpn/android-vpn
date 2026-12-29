package com.v2ray.ang.ui.hardvpn.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/**
 * Moves a connection to another server once the one in use is dead, and only then.
 *
 *  - The server in use keeps the connection whenever it answers, however slow it is.
 *  - It counts as dead only when another server answered and it did not. Without any answer the
 *    internet of the phone is the problem, so nothing is changed and the test is repeated later.
 *  - The next server is drawn like in every automatic connection, see [ServerSpread], so the users
 *    of a dead server do not all move to the same one.
 *
 * Holds no Android dependency, so these rules can be tested on the JVM.
 */
class ServerFailover(
    private val connection: Connection,
    private val now: () -> Long,
    private val random: Random = Random.Default,
) {
    /** What the running tunnel offers; both engines implement it. */
    interface Connection {
        /** Asks through the tunnel in use. Suspends until the answer or a time limit. */
        suspend fun answers(): Boolean

        fun currentId(): String?

        /** Servers that may replace the current one, with their last known ping. */
        suspend fun servers(): List<Candidate>

        /** Tests [ids] outside the tunnel; ends soon after the first answer. */
        suspend fun test(ids: List<String>): Map<String, Long>

        /** Uses [id], also when it is the current one; false when it could not be started. */
        suspend fun switchTo(id: String): Boolean

        /** Tells the screen that the server in use does not answer. */
        fun onLost()

        /** Suspends for [ms], less when the network of the phone changes, and while there is none. */
        suspend fun pause(ms: Long)
    }

    data class Candidate(val id: String, val pingMs: Long?)

    enum class Result { StillWorking, Replaced }

    private val lostAt = HashMap<String, Long>()

    /** How long the server in use took for its last answers; a slow network makes all of them slow. */
    private val answerTimes = ArrayDeque<Long>()
    private var answerTimesOf: String? = null

    /** Returns once a server answers, which can take as long as the internet is away. */
    suspend fun check(): Result {
        var pauseMs = FIRST_PAUSE_MS
        var reported = false
        while (true) {
            round()?.let { return it }
            if (!reported) connection.onLost()
            reported = true
            connection.pause(pauseMs)
            pauseMs = (pauseMs * 2).coerceAtMost(MAX_PAUSE_MS)
        }
    }

    /** Null when nobody answered. */
    private suspend fun round(): Result? = coroutineScope {
        val startedAt = now()
        val id = connection.currentId()
        if (id != answerTimesOf) answerTimes.clear()
        answerTimesOf = id
        val own = async {
            connection.answers().also { if (it) noteAnswer(now() - startedAt) }
        }
        try {
            decide(own, startedAt)
        } finally {
            own.cancel()
        }
    }

    private fun noteAnswer(ms: Long) {
        answerTimes.addLast(ms)
        if (answerTimes.size > REMEMBERED_ANSWERS) answerTimes.removeFirst()
    }

    private suspend fun CoroutineScope.decide(own: Deferred<Boolean>, startedAt: Long): Result? {
        val slowest = answerTimes.maxOrNull() ?: 0L
        if (own.within((slowest * 3 / 2).coerceIn(HEAD_START_MS, MAX_HEAD_START_MS))) return Result.StillWorking
        val current = connection.currentId()
        val others = order(connection.servers().filter { it.id != current })
        var skipped = 0
        var ownDelay: Long? = null
        for (limit in GROUPS) {
            val group = others.drop(skipped).take(limit)
            if (group.isEmpty() && skipped > 0) break
            skipped += group.size
            // The current one is tested outside the tunnel as well: its connection may be stale
            // while the server is fine.
            val test = async { connection.test((listOfNotNull(current.takeIf { skipped == group.size }) + group.map { it.id })) }
            // An answer through the tunnel ends the question at any time.
            val delays = firstOf(own, test) ?: return Result.StillWorking
            ownDelay = delays[current] ?: ownDelay
            val best = delays.values.filter { it > 0L }.minOrNull() ?: continue
            // The internet works, so these are at fault; the next question starts with the others.
            delays.filter { (id, delay) -> delay < 0L && id != current }.keys.forEach { lostAt[it] = now() }
            val patience = maxOf(best * PATIENCE_FACTOR, slowest * 3).coerceIn(MIN_PATIENCE_MS, MAX_PATIENCE_MS) - (now() - startedAt)
            // The test ends soon after the first answer. After a gap in the phone's own internet that
            // may be another server, so the one in use gets a test of its own before it is given up.
            val again = async {
                if (current == null || ownDelay != null || wasLost(current)) null
                else connection.test(listOf(current))[current]
            }
            if (own.within(patience)) {
                again.cancel()
                return Result.StillWorking
            }
            val currentDelay = ownDelay ?: withTimeoutOrNull(OWN_TEST_MS) { again.await() } ?: 0L
            again.cancel()
            // The answer may have come during that test.
            if (own.within(0L)) return Result.StillWorking
            own.cancel()
            if (current != null && currentDelay > 0L && !wasLost(current)) {
                lostAt[current] = now()
                if (connection.switchTo(current)) return Result.Replaced
            }
            connection.onLost()
            if (current != null) lostAt[current] = now()
            val answered = ServerSpread.order(
                delays.filter { (id, delay) -> delay > 0L && id != current }.entries.toList(), random,
            ) { it.value }
            for ((id) in answered.take(MAX_ATTEMPTS)) {
                if (connection.switchTo(id)) return Result.Replaced
                lostAt[id] = now()
            }
            if (current != null && currentDelay > 0L && connection.switchTo(current)) return Result.Replaced
        }
        return if (own.isActive && own.await()) Result.StillWorking else null
    }

    private suspend fun Deferred<Boolean>.within(ms: Long): Boolean =
        !isCancelled && (if (isCompleted) await() else withTimeoutOrNull(ms) { await() } == true)

    /** The test results, or null when the tunnel answered first. */
    private suspend fun firstOf(own: Deferred<Boolean>, test: Deferred<Map<String, Long>>): Map<String, Long>? {
        while (test.isActive) {
            withTimeoutOrNull(POLL_MS) { test.join() }
            if (own.isCompleted && !own.isCancelled && own.await()) {
                test.cancel()
                return null
            }
        }
        return test.await()
    }

    /** As in every automatic connection, but servers that just failed come last. */
    private fun order(servers: List<Candidate>): List<Candidate> {
        val (lost, good) = servers.partition { wasLost(it.id) }
        return ServerSpread.order(good, random) { it.pingMs } + lost.shuffled(random)
    }

    private fun wasLost(id: String): Boolean = lostAt[id]?.let { now() - it < LOST_MEMORY_MS } == true

    companion object {
        /** A working server usually answers within it, and then nothing else is tested. */
        const val HEAD_START_MS = 1_000L
        private const val MAX_HEAD_START_MS = 3_000L
        private const val REMEMBERED_ANSWERS = 5

        /** How long the server in use may take, compared with the best of the others. */
        private const val PATIENCE_FACTOR = 4
        const val MIN_PATIENCE_MS = 3_000L
        const val MAX_PATIENCE_MS = 6_000L

        /** More time for the test of the server in use, after the patience with it has ended. */
        private const val OWN_TEST_MS = 1_500L

        private val GROUPS = listOf(12, 48)
        private const val MAX_ATTEMPTS = 3
        private const val LOST_MEMORY_MS = 5 * 60_000L
        const val FIRST_PAUSE_MS = 3_000L
        const val MAX_PAUSE_MS = 60_000L
        private const val POLL_MS = 50L
    }
}
