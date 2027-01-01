// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

/** Owned by a single unlocked call. A successful handshake alone cannot reset a retry loop. */
internal class LiveRecovery {
    private var attempts = 0
    private var readyAt: Long? = null

    fun connected(now: Long) { readyAt = now }

    fun retryAfter(reason: LiveEvent.Fault.Reason, now: Long): Long? {
        if (readyAt?.let { now - it >= 45_000L } == true) attempts = 0
        readyAt = null
        if (reason != LiveEvent.Fault.Reason.NETWORK) return null
        return when (attempts++) {
            0 -> 350L
            1 -> 1_000L
            else -> null
        }
    }
}
