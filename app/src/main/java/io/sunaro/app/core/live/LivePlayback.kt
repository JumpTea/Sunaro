// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import io.sunaro.app.core.voice.PcmCaptionClock
import io.sunaro.app.core.voice.SpokenPrefix
import io.sunaro.app.core.voice.playPcm
import kotlinx.coroutines.channels.Channel
import okio.ByteString

/**
 * One server response, one playback head. Transcripts are available to the clock
 * immediately but the transcript UI advances only when the device plays samples.
 */
internal class LivePlayback(val response: String) {
    private val text = SpokenPrefix()
    private val clock = PcmCaptionClock(streamingTranscript = true)
    private val queue = Channel<ByteString>(128)
    private var received = 0L
    private var done = false
    private var transcriptComplete = false
    private var pendingSurrogate = ""
    val words get() = synchronized(text) { text.text }

    fun pcm(bytes: ByteString): Boolean {
        if (done || bytes.size !in 2..384_000 || bytes.size % 2 != 0) return false
        received += bytes.size
        if (received > 48_000 * 180) return false
        clock.feed(bytes)
        return queue.trySend(bytes).isSuccess
    }

    fun append(value: String, final: Boolean = false): Boolean = synchronized(text) {
        if (done || value.length > 32_768) return false
        if (transcriptComplete) return true
        // The service's done event is a full snapshot. It may arrive after
        // partial deltas, or be the only transcript received for this reply.
        val snapshot = if (final) value else text.text + pendingSurrogate + value
        if (snapshot.length > 32_768) return false
        if (final) transcriptComplete = true
        if (snapshot.startsWith(text.text)) {
            pendingSurrogate = snapshot.takeLast(1).takeIf { it.firstOrNull()?.isHighSurrogate() == true }.orEmpty()
            text.append(snapshot, final = true)
        }
        true
    }

    fun finish(): Boolean {
        if (received == 0L || words.isBlank()) return false
        clock.finish()
        done = true
        queue.close()
        return true
    }

    suspend fun play(onCaption: (String) -> Unit) {
        playPcm(queue, text, clock, communication = true, caption = onCaption)
    }

    fun stop() {
        done = true
        queue.cancel()
    }
}
