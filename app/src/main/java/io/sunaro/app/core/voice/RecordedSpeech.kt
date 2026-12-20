// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import io.sunaro.app.core.session.LiveRecording
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Copies audio already supplied to the player. It never opens a second microphone. */
internal class RecordedSpeech(
    private val rate: Int,
    private val channels: Int,
    private val bits: Int,
    private val accept: (ByteArray) -> Unit
) {
    private val pcm = ByteArrayOutputStream()
    private val frame = channels * bits / 8
    private var closed = false

    init {
        require(rate in 4000..192000 && channels in 1..2 && bits in setOf(8, 16, 32))
    }

    @Synchronized fun append(data: ByteArray, offset: Int = 0, size: Int = data.size) {
        if (closed) return
        var start = offset
        val end = offset + size
        while (start < end) {
            val count = minOf(end - start, PART_SIZE - pcm.size())
            pcm.write(data, start, count)
            start += count
            if (pcm.size() == PART_SIZE) flush()
        }
    }

    @Synchronized fun finish() {
        if (closed) return
        closed = true
        flush()
    }

    private fun flush() {
        val count = pcm.size() / frame * frame
        if (count == 0) return
        val wav = ByteBuffer.allocate(44 + count).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + count).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(if (bits == 32) 3 else 1).putShort(channels.toShort())
            .putInt(rate).putInt(rate * frame).putShort(frame.toShort()).putShort(bits.toShort())
            .put("data".toByteArray()).putInt(count).put(pcm.toByteArray(), 0, count)
        pcm.reset()
        accept(wav.array())
    }

    companion object {
        internal const val PART_SIZE = 1024 * 1024

        fun from(recording: LiveRecording?, rate: Int = 24000, channels: Int = 1, bits: Int = 16,
                 caption: () -> String): RecordedSpeech? {
            if (recording == null || rate !in 4000..192000 || channels !in 1..2 || bits !in setOf(8, 16, 32)) return null
            return RecordedSpeech(rate, channels, bits) { recording.sound(it, "wav", input = false, text = caption()) }
        }
    }
}
