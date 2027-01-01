// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import io.sunaro.app.core.voice.PcmPreRoll

/** Only newly recorded samples while the replacement ASR socket opens. Never
 * discard the first word of a command and then treat the rest as a new one. */
internal class LiveMicBuffer {
    private val buffer = PcmPreRoll(MAX_BYTES)
    private var size = 0
    private var generation: Long? = null
    private var started = 0L
    val pending get() = generation != null

    fun start(id: Long, now: Long) {
        discardAudio()
        generation = id
        started = now
    }

    fun expired(now: Long) = pending && now - started >= 2_000L

    fun append(bytes: ByteArray): Boolean {
        if (!pending || bytes.size > MAX_BYTES - size) return false
        size += bytes.size
        buffer.append(bytes)
        return true
    }

    fun complete(id: Long, accept: (ByteArray) -> Unit) {
        if (id != generation) return
        val bytes = buffer.snapshot()
        clear()
        try { accept(bytes) } finally { bytes.fill(0) }
    }

    fun discardAudio() {
        if (size > 0) buffer.clear()
        size = 0
    }

    fun clear() {
        generation = null
        discardAudio()
    }

    private companion object {
        const val MAX_BYTES = 2 * 16_000 * 2
    }
}
