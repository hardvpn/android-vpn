package com.v2ray.ang.ui.hardvpn.data

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.LogUtil
import java.io.IOException

/**
 * Downloads a server list that is published at several places, because a network may block some of
 * them. The first place that gives a usable list wins and is asked first the next time.
 */
object ListDownload {

    /** One way to a list. [address] is its place in the shipped order and the only part ever logged. */
    data class Attempt(val url: String, val address: Int, val proxied: Boolean, val answerTimeoutMs: Int)

    enum class Verdict { Stored, Unusable, UpToDate }

    private const val KEY_LAST_ADDRESS = "hardvpn_list_address_"

    /** A blocked address mostly answers never, so it must not hold up the ones behind it. */
    private const val QUICK_ANSWER_MS = 6_000

    /** For a second round on very slow networks. */
    private const val PATIENT_ANSWER_MS = 20_000
    private const val DOWNLOAD_TIMEOUT_MS = 90_000
    private const val PLACES_WITHOUT_NEWS = 2
    private const val MAX_BYTES = 12L * 1024 * 1024

    /**
     * @param accept stores the list, or finds it unusable, such as the block page of a network. The
     *   stored list then stays and the next place is asked.
     * @return true when the stored list is a downloaded one or as new as the ones that were found
     */
    fun fromFirst(listId: String, urls: List<String>, accept: (String) -> Verdict): Boolean {
        val last = MmkvManager.decodeSettingsString(KEY_LAST_ADDRESS + listId)
        val end = firstAccepted(attempts(urls, last), ::download, accept) { attempt, e ->
            val route = if (attempt.proxied) "proxy" else "direct"
            // The message of a network error names the host, so only its kind is logged.
            val reason = if (e.javaClass == IOException::class.java) e.message else e.javaClass.simpleName
            LogUtil.e(AppConfig.TAG, "List update: no usable list, list=$listId address=${attempt.address} route=$route, $reason")
        }
        if (end.used != null && end.used.url != last) MmkvManager.encodeSettings(KEY_LAST_ADDRESS + listId, end.used.url)
        return end.used != null || end.upToDate
    }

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
        download: (Attempt) -> String,
        accept: (String) -> Verdict,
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

    private fun download(attempt: Attempt): String = HttpUtil.getUrlContentWithUserAgent(
        UrlContentRequest(
            url = attempt.url,
            totalTimeout = DOWNLOAD_TIMEOUT_MS,
            answerTimeout = attempt.answerTimeoutMs,
            maxBytes = MAX_BYTES,
            httpPort = if (attempt.proxied) SettingsManager.getHttpPort() else 0,
            proxyUsername = SettingsManager.getSocksUsername(),
            proxyPassword = SettingsManager.getSocksPassword(),
        )
    )
}
