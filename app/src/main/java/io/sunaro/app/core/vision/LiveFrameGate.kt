// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vision

import io.sunaro.app.core.brain.ImageAttachment

/** The view owns its texture. A session may sample it only during a fresh preview callback. */
internal interface LiveFrameSource {
    fun trackingPixels(): IntArray? = null
    fun signature(): VisualSignature?
    suspend fun compress(): ImageAttachment?
}

/** Event-driven, with no timer that can initiate a request. Never queue old pictures. */
internal class LiveFrameGate {
    private var lastSampleAt: Long? = null
    private var sentAt: Long? = null
    private var previous: VisualSignature? = null
    private var sent: VisualSignature? = null
    private var movementSince: Long? = null

    fun isDue(now: Long, question: Boolean) =
        question || lastSampleAt?.let { gap(now, it) >= SAMPLE_MS } != false

    fun accept(now: Long, sample: VisualSignature, question: Boolean): Boolean {
        if (!isDue(now, question)) return false
        val before = previous
        previous = sample
        lastSampleAt = now
        if (!question) {
            if (sent?.let { !sample.changedFrom(it) } == true) {
                movementSince = null
                return false
            }
            val since = movementSince ?: now.also { movementSince = now }
            if (sentAt?.let { gap(now, it) < SPACING_MS } == true) return false
            // Let exposure settle, but keep following a slow pan.
            if ((before == null || sample.changedFrom(before)) && gap(now, since) < PAN_MS) return false
        }
        sent = sample
        sentAt = now
        movementSince = null
        return true
    }

    private fun gap(now: Long, then: Long): Long {
        val diff = now - then
        return when {
            now >= then && diff < 0 -> Long.MAX_VALUE
            now < then && diff >= 0 -> Long.MAX_VALUE
            else -> diff
        }
    }

    companion object {
        const val SAMPLE_MS = 300L
        const val SPACING_MS = 1_300L
        const val PAN_MS = 1_500L
    }
}
