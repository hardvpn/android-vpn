package com.v2ray.ang.ui.hardvpn.data

/** What a connect tap asked for; [id] is null for automatic selection. */
data class ConnectTarget(val owner: ConnectionOwner, val id: String?)

/**
 * Decides which taps on the connect controls count. The newest target wins, and the second tap of
 * a double tap does not undo the first one, because the button has changed its meaning by then.
 */
class SwitchPolicy {

    private var wanted: ConnectTarget? = null
    private var connectedAtMs: Long? = null
    private var stoppedAtMs: Long? = null

    /** @param busy a request or a transition is still running */
    fun acceptConnect(target: ConnectTarget, nowMs: Long, busy: Boolean): Boolean {
        if (isDoubleTap(stoppedAtMs, nowMs)) return false
        if (busy && target == wanted) return false
        wanted = target
        connectedAtMs = nowMs
        return true
    }

    /** The next target of an automatic connection. It is not a tap, so a cancel right after it counts. */
    fun follow(target: ConnectTarget) {
        wanted = target
    }

    fun acceptStop(nowMs: Long): Boolean {
        if (isDoubleTap(connectedAtMs, nowMs)) return false
        wanted = null
        stoppedAtMs = nowMs
        return true
    }

    /** False once a newer tap or a stop replaced this very request. */
    fun isWanted(target: ConnectTarget): Boolean = wanted === target

    private fun isDoubleTap(previousMs: Long?, nowMs: Long): Boolean =
        previousMs != null && nowMs - previousMs in 0L until DOUBLE_TAP_MS

    companion object {
        const val DOUBLE_TAP_MS = 350L

        /**
         * Whether the running tunnel can move to a server of [next] by itself. Stopping it first
         * would let traffic pass outside the VPN until the next tunnel is up.
         */
        fun keepsTunnel(next: ConnectionOwner, xrayUp: Boolean, openVpnUp: Boolean): Boolean = when (next) {
            ConnectionOwner.Home, ConnectionOwner.Explore, ConnectionOwner.Manual -> xrayUp
            ConnectionOwner.OpenVpn -> openVpnUp
            // Automatic selection decides later and stops the tunnel itself where that is needed.
            ConnectionOwner.None -> xrayUp || openVpnUp
            ConnectionOwner.WireGuard -> false
        }

        /**
         * Whether the phone may be without a VPN for a moment on the way to [next], which the user
         * has to accept first. Another kind of connection needs a new tunnel, and so does another
         * WireGuard server.
         */
        fun leavesGap(next: ConnectionOwner, xrayUp: Boolean, openVpnUp: Boolean, wireGuardUp: Boolean): Boolean =
            (xrayUp || openVpnUp || wireGuardUp) &&
                    // Automatic selection may end at any kind.
                    (next == ConnectionOwner.None || !keepsTunnel(next, xrayUp, openVpnUp))
    }
}
