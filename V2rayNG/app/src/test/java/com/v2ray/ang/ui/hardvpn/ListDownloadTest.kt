package com.v2ray.ang.ui.hardvpn

import com.v2ray.ang.ui.hardvpn.data.ListDownload
import com.v2ray.ang.ui.hardvpn.data.ListDownload.Answer
import com.v2ray.ang.ui.hardvpn.data.ListDownload.Verdict
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.IOException

class ListDownloadTest {

    private val a = "https://a.example/s"
    private val b = "https://b.example/s"
    private val c = "https://c.example/s"

    @Test
    fun thePlaceThatWorkedLastIsAskedFirstAndPlainHttpNever() {
        val attempts = ListDownload.attempts(listOf(a, "http://x.example/s", b), lastUsed = b)
        assertEquals(listOf(b, b, a, a), attempts.take(4).map { it.url })
        // Numbers follow the shipped order, so a log line names the right place.
        assertEquals(listOf(3, 3, 1, 1), attempts.take(4).map { it.address })
        assertEquals(setOf(a, b), attempts.map { it.url }.toSet())
    }

    @Test
    fun aBlockedOrFakedPlaceLeadsToTheNextOne() {
        val failed = mutableListOf<String>()
        val used = ListDownload.firstAccepted(
            attempts = ListDownload.attempts(listOf(a, b, c), null).filter { !it.proxied },
            download = { attempt ->
                when (attempt.url) {
                    a -> throw IOException("refused")
                    b -> Answer(b, "<html>blocked</html>", null)
                    else -> Answer(c, "list", null)
                }
            },
            accept = { if (it.text == "list") Verdict.Stored else Verdict.Unusable },
            onFailure = { attempt, _ -> failed += attempt.url },
        )
        assertEquals(c, used.used?.url)
        assertEquals(listOf(a, b), failed)
    }

    @Test
    fun aCopyThatIsNoLongerUpdatedDoesNotHideTheNewList() {
        fun ask(vararg answers: Verdict): Pair<ListDownload.End, List<String>> {
            val asked = mutableListOf<String>()
            val end = ListDownload.firstAccepted(
                attempts = ListDownload.attempts(listOf(a, b, c), null),
                download = { asked += it.url; Answer(it.url, "", null) },
                accept = { answers[listOf(a, b, c).indexOf(it.url)] },
            )
            return end to asked
        }
        val (found, _) = ask(Verdict.UpToDate, Verdict.Stored, Verdict.Stored)
        assertEquals(b, found.used?.url)
        val (nothingNew, asked) = ask(Verdict.UpToDate, Verdict.UpToDate, Verdict.Stored)
        assertEquals(ListDownload.End(upToDate = true), nothingNew)
        assertEquals(listOf(a, b), asked)
        assertEquals(true, ask(Verdict.UpToDate, Verdict.Unusable, Verdict.Unusable).first.upToDate)
    }

    @Test
    fun aPlaceThatRefusedIsNotAskedAgain() {
        val asked = mutableListOf<String>()
        val used = ListDownload.firstAccepted(
            attempts = ListDownload.attempts(listOf(a, b), null).filter { !it.proxied },
            download = { asked += it.url; throw IOException("refused") },
            accept = { Verdict.Stored },
        )
        assertEquals(ListDownload.End(), used)
        assertEquals(listOf(a, b), asked)
    }

    @Test
    fun aPlaceThatOnlyTookTooLongGetsMoreTimeAfterTheOthers() {
        val asked = mutableListOf<String>()
        ListDownload.firstAccepted(
            attempts = listOf(1, 1_000).flatMap { limit ->
                listOf(a, b).map { ListDownload.Attempt(it, 1, proxied = false, answerTimeoutMs = limit) }
            },
            download = {
                asked += it.url
                if (it.url == a) Thread.sleep(5)
                throw IOException()
            },
            accept = { Verdict.Stored },
        )
        assertEquals(a, asked[2])
    }
}
