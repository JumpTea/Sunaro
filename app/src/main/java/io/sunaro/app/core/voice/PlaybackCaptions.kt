// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import java.math.BigInteger
import okio.ByteString

/** Estimate character progress only when a playback head has actually advanced. */
internal fun captionAt(text: String, played: Long, total: Long?): String {
    if (played <= 0 || text.isEmpty()) return ""
    if (total != null && total > 0 && played >= total) return text
    val length = text.length.toLong()
    val elapsed = played - 1L
    val raw = if (total != null && total > 0) {
        when {
            elapsed <= Long.MAX_VALUE / length -> elapsed * length / total
            elapsed / total >= 1L -> length
            else -> BigInteger.valueOf(elapsed)
                .multiply(BigInteger.valueOf(length))
                .divide(BigInteger.valueOf(total))
                .min(BigInteger.valueOf(length))
                .toLong()
        }
    } else {
        // Unknown duration: 24 kHz mono, about five characters per second.
        elapsed / 4800L
    }
    val end = (if (raw >= length) length else raw + 1L).toInt()
    val cut = if (end < text.length && text[end - 1].isHighSurrogate()) {
        if (text[end].isLowSurrogate()) end + 1 else end - 1
    } else {
        end
    }
    return text.take(cut)
}

/**
 * 24 kHz signed little-endian PCM. Keep a cumulative count per 20 ms window, never audio.
 * The producer can finish before playback drains, giving the player a duration estimate.
 */
internal class PcmCaptionClock(private val streamingTranscript: Boolean = false) {
    private val window = 480
    private var counts = IntArray(128)
    private var windows = 0
    private var pending = 0
    private var firstSound = -1
    private var finished = false
    private var lastElapsed = 0
    private var shown = ""
    private var nextCharacterAt = 0L

    // With no word timings yet, 5 characters/sec is a reasonable starting
    // pace for Chinese but lags far behind an English speaker. Count played,
    // non-silent samples per script until we know the actual audio duration.
    private fun streamingPrefix(text: String, elapsed: Int): String {
        var end = shown.length
        while (end < text.length && nextCharacterAt < elapsed) {
            val code = text.codePointAt(end)
            if (code in 0xD800..0xDFFF) break
            end += Character.charCount(code)
            nextCharacterAt += when {
                Character.isWhitespace(code) -> 800L
                code in 0x21..0x024F -> 1_800L
                else -> 4_800L
            }
        }
        return if (end <= shown.length) shown else text.take(end)
    }

    @Synchronized fun feed(bytes: ByteString) {
        require(bytes.size % 2 == 0)
        var offset = 0
        while (offset < bytes.size) {
            val frames = minOf(window - pending, (bytes.size - offset) / 2)
            if (firstSound < 0) {
                for (i in 0 until frames) {
                    val at = offset + i * 2
                    val sample = (bytes[at].toInt() and 255) or (bytes[at + 1].toInt() shl 8)
                    if (sample !in -95..95) {
                        firstSound = pending + i
                        break
                    }
                }
            }
            pending += frames
            offset += frames * 2
            if (pending == window) {
                if (windows + 1 == counts.size) counts = counts.copyOf(counts.size * 2)
                counts[windows + 1] = counts[windows] + active(pending)
                windows++
                pending = 0
                firstSound = -1
            }
        }
    }

    @Synchronized fun finish() {
        finished = true
    }

    private fun active(size: Int) = if (firstSound < 0) 0 else (size - firstSound).coerceAtLeast(0)

    @Synchronized fun caption(text: String, head: Long): String {
        val pos = head.coerceIn(0L, windows.toLong() * window + pending).toInt()
        val index = pos / window
        val part = pos % window
        val elapsed = counts[index] + if (index == windows) active(part)
            else (counts[index + 1] - counts[index] - (window - part)).coerceAtLeast(0)
        val duration = if (finished) (counts[windows] + active(pending)).toLong() else null
        // Receiving the final packet during a pause is not a playback event.
        if (elapsed <= lastElapsed && !(finished && pos == windows * window + pending)) return shown
        lastElapsed = elapsed
        val next = if (streamingTranscript && duration == null) streamingPrefix(text, elapsed)
            else captionAt(text, elapsed.toLong(), duration)
        if (next.length > shown.length) shown = next
        return shown
    }
}
