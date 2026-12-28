package com.v2ray.ang.ui.hardvpn.data

/**
 * Notices a server that stopped answering, from byte counters alone, so a working connection costs
 * no extra traffic. It only raises a suspicion; [ServerFailover] then finds out whether it is true.
 */
class ServerWatch {

    private var lastSent = 0L
    private var lastReceived = 0L
    private var lastDirect = 0L
    private var unansweredSince: Long? = null
    private var confirmedAt: Long? = null
    private var directAt: Long? = null

    /** Something was sent and is not answered yet; the next sample should follow soon. */
    val isWaiting: Boolean get() = unansweredSince != null

    /**
     * Feeds one sample; true when something was sent and nothing came back for [SILENCE_MS].
     *
     * @param sent bytes the device put into the tunnel, or null when that is not known; silence
     *        alone is then reason enough
     * @param direct bytes received from sites that are opened without the VPN, whose requests are
     *        part of [sent]
     */
    fun onSample(sent: Long?, received: Long, nowMs: Long, direct: Long = 0L): Boolean {
        val answered = received != lastReceived
        val asked = sent == null || sent != lastSent
        lastSent = sent ?: 0L
        lastReceived = received
        if (direct != lastDirect) directAt = nowMs
        lastDirect = direct
        if (answered) {
            unansweredSince = null
            return false
        }
        val since = unansweredSince ?: if (asked) nowMs.also { unansweredSince = it } else return false
        val gap = when {
            sent == null -> UNKNOWN_GAP_MS
            directAt?.let { nowMs - it < DIRECT_MEMORY_MS } == true -> DIRECT_GAP_MS
            else -> CONFIRMED_GAP_MS
        }
        if (confirmedAt?.let { nowMs - it < gap } == true) return false
        return nowMs - since >= SILENCE_MS
    }

    /** The server was just found working. */
    fun onConfirmed(nowMs: Long) {
        confirmedAt = nowMs
        unansweredSince = null
    }

    /** Another server is in use now, and nothing is known about it yet. */
    fun onReplaced() {
        confirmedAt = null
        unansweredSince = null
    }

    companion object {
        const val SILENCE_MS = 1_500L

        /** Pauses after a server was found working, so that no traffic is wasted on questions. */
        const val CONFIRMED_GAP_MS = 8_000L
        const val DIRECT_GAP_MS = 30_000L
        private const val DIRECT_MEMORY_MS = 10_000L
        const val UNKNOWN_GAP_MS = 60_000L
    }
}
