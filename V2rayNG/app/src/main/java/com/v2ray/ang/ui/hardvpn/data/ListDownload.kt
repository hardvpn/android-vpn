package com.v2ray.ang.ui.hardvpn.data

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.HttpStatusException
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import java.io.IOException

/**
 * Downloads a server list that is published at several places, because a network may block some of
 * them. The first place that gives a usable list wins and is asked first the next time.
 */
object ListDownload {

    /** One way to a list. [address] is its place in the shipped order and the only part ever logged. */
    data class Attempt(val url: String, val address: Int, val proxied: Boolean, val answerTimeoutMs: Int)

    /** @property text null when the place says that its copy is still the one with the known ETag */
    class Answer(val url: String, val text: String?, val etag: String?)

    enum class Verdict { Stored, Unusable, UpToDate }

    private const val KEY_LAST_ADDRESS = "hardvpn_list_address_"
    private const val KEY_RESTS = "hardvpn_list_rests_"

    /** Many phones share one address, so a place that refuses for that reason gets a long pause. */
    private const val REST_MS = 60 * 60_000L
    private const val NOT_MODIFIED = 304
    private val TOO_MANY = setOf(403, 429)

    /** A blocked address mostly answers never, so it must not hold up the ones behind it. */
    private const val QUICK_ANSWER_MS = 6_000

    /** For a second round on very slow networks. */
    private const val PATIENT_ANSWER_MS = 20_000
    private const val DOWNLOAD_TIMEOUT_MS = 90_000
    private const val PLACES_WITHOUT_NEWS = 2
    private const val MAX_BYTES = 12L * 1024 * 1024

    /**
     * @param etagOf the ETag of the copy that is already known from an address
     * @param accept stores the list, or finds it unusable, such as the block page of a network. The
     *   stored list then stays and the next place is asked.
     * @return true when the stored list is a downloaded one or as new as the ones that were found
     */
    fun fromFirst(
        listId: String,
        urls: List<String>,
        etagOf: (String) -> String? = { null },
        accept: (Answer) -> Verdict,
    ): Boolean {
        val last = MmkvManager.decodeSettingsString(KEY_LAST_ADDRESS + listId)
        val now = System.currentTimeMillis()
        val rests = JsonUtil.fromJsonSafe(MmkvManager.decodeSettingsString(KEY_RESTS + listId).orEmpty(), Array<Rest>::class.java)
            .orEmpty().filter { now - it.since in 0 until REST_MS }.toMutableList()
        val ways = attempts(urls, last).filterNot { attempt -> rests.any { it.url == attempt.url && it.proxied == attempt.proxied } }
        val end = firstAccepted(ways, { download(it, etagOf(it.url)) }, accept) { attempt, e ->
            if (e is HttpStatusException && e.code in TOO_MANY) {
                rests += Rest(attempt.url, attempt.proxied, now)
                MmkvManager.encodeSettings(KEY_RESTS + listId, JsonUtil.toJson(rests))
            }
            val route = if (attempt.proxied) "proxy" else "direct"
            // The message of a network error names the host, so only its kind is logged.
            val reason = if (e.javaClass == IOException::class.java || e is HttpStatusException) e.message else e.javaClass.simpleName
            LogUtil.e(AppConfig.TAG, "List update: no usable list, list=$listId address=${attempt.address} route=$route, $reason")
        }
        if (end.used != null && end.used.url != last) MmkvManager.encodeSettings(KEY_LAST_ADDRESS + listId, end.used.url)
        return end.used != null || end.upToDate
    }

    /** A refusal on one way says nothing about the other: the VPN has another address. */
    private data class Rest(val url: String, val proxied: Boolean, val since: Long)

    internal fun attempts(urls: List<String>, lastUsed: String?): List<Attempt> {
        val ordered = urls.withIndex().filter { it.value.startsWith("https://") }.sortedByDescending { it.value == lastUsed }
        return listOf(QUICK_ANSWER_MS, PATIENT_ANSWER_MS).flatMap { limit ->
            // This app stays outside its own Xray VPN, so a list that is blocked on the user's network
            // is reached through the local proxy. Without a running core that port refuses at once.
            ordered.flatMap { (index, url) ->
                listOf(true, false).map { Attempt(url, index + 1, proxied = it, limit) }
            }
        }
    }

    internal data class End(val used: Attempt? = null, val upToDate: Boolean = false)

    /**
     * Only a place that did not answer in time is asked again in the second round. A place without
     * news may hold a copy that is no longer updated, so one more is asked before believing it.
     */
    internal fun firstAccepted(
        attempts: List<Attempt>,
        download: (Attempt) -> Answer,
        accept: (Answer) -> Verdict,
        onFailure: (Attempt, Exception) -> Unit = { _, _ -> },
    ): End {
        val current = mutableSetOf<String>()
        val refused = mutableSetOf<Pair<String, Boolean>>()
        for (attempt in attempts) {
            val way = attempt.url to attempt.proxied
            if (way in refused || attempt.url in current) continue
            val startedAt = System.nanoTime()
            try {
                when (accept(download(attempt))) {
                    Verdict.Stored -> return End(used = attempt)
                    Verdict.UpToDate -> {
                        current += attempt.url
                        if (current.size == PLACES_WITHOUT_NEWS) return End(upToDate = true)
                    }
                    Verdict.Unusable -> {
                        refused += way
                        onFailure(attempt, IOException("Not a server list"))
                    }
                }
            } catch (e: Exception) {
                val tookMs = (System.nanoTime() - startedAt) / 1_000_000
                if (tookMs < attempt.answerTimeoutMs) refused += way
                onFailure(attempt, e)
            }
        }
        return End(upToDate = current.isNotEmpty())
    }

    private fun download(attempt: Attempt, knownEtag: String?): Answer {
        var etag: String? = null
        val request = UrlContentRequest(
            url = attempt.url,
            totalTimeout = DOWNLOAD_TIMEOUT_MS,
            answerTimeout = attempt.answerTimeoutMs,
            maxBytes = MAX_BYTES,
            httpPort = if (attempt.proxied) SettingsManager.getHttpPort() else 0,
            proxyUsername = SettingsManager.getSocksUsername(),
            proxyPassword = SettingsManager.getSocksPassword(),
            requestHeaders = knownEtag?.let { JsonUtil.toJson(mapOf("If-None-Match" to it)) },
        )
        val text = try {
            HttpUtil.getUrlContentWithUserAgent(request) { etag = it["ETag"] }
        } catch (e: HttpStatusException) {
            if (e.code != NOT_MODIFIED || knownEtag == null) throw e
            null
        }
        return Answer(attempt.url, text, etag ?: knownEtag.takeIf { text == null })
    }
}
