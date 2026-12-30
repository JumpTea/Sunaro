// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Platform callbacks can outlive their recognition or playback job. Check on every CAS retry. */
internal class VoiceFeedback(
    private val state: MutableStateFlow<VoiceLiveState>,
    private val job: Job,
    private val microphone: Boolean = false
) {
    fun update(change: (VoiceLiveState) -> VoiceLiveState) {
        state.update {
            if (job.isActive && !it.paused && !(microphone && it.muted)) change(it) else it
        }
    }
}

/** Mute cancels the current microphone/ASR job without ending the conversation. */
internal class VoiceCapture {
    private val current = AtomicReference<Job?>()

    fun cancel() {
        current.getAndSet(null)?.cancel()
    }

    suspend fun listen(allowed: () -> Boolean, capture: suspend () -> String?): String? = coroutineScope {
        val job = async(start = CoroutineStart.LAZY) { if (allowed()) capture() else null }
        current.getAndSet(job)?.cancel()
        try {
            val text = job.await()
            if (current.compareAndSet(job, null) && allowed()) text else null
        } catch (e: CancellationException) {
            ensureActive()
            null
        } finally {
            current.compareAndSet(job, null)
        }
    }
}

/** Count actual 16 kHz speech samples so scheduling delays cannot turn a click into speech. */
internal class BargeInDetector {
    private var noiseFloor = 260f
    private var calibrated = false
    private var voiced = 0L
    private var gap = 0L

    private companion object {
        const val TRIGGER = 16L * 180
        const val MAX_GAP = 16L * 80
    }

    /** Keep only the ambient estimate between utterances on the same device. */
    fun reset(newRoute: Boolean = false) {
        voiced = 0L
        gap = 0L
        if (newRoute) {
            noiseFloor = 260f
            calibrated = false
        }
    }

    fun accept(rms: Float, samples: Int): Boolean {
        if (samples <= 0 || !rms.isFinite() || rms < 0f) return false
        val onset = maxOf(760f, noiseFloor * 2.3f).coerceAtMost(1900f)
        if (rms >= onset) {
            gap = 0
            voiced = minOf(voiced + samples, TRIGGER)
        } else {
            gap = minOf(gap + samples, MAX_GAP + 1)
            if (gap > MAX_GAP) voiced = 0
            // Never train on speech or the brief, softer sounds within it.
            if (voiced == 0L) {
                val quiet = rms.coerceIn(40f, 830f)
                // Very short reads should not move the estimate as much as a full 40 ms frame.
                val weight = .12f * minOf(samples, 640) / 640f
                noiseFloor = if (calibrated) noiseFloor + weight * (quiet - noiseFloor) else quiet
                calibrated = true
            }
        }
        return voiced >= TRIGGER
    }
}

/** One half-second of mono PCM16, including partial recorder reads. */
internal class PcmPreRoll(capacity: Int = 16_000) {
    private val ring = ByteArray(capacity)
    private var next = 0
    private var size = 0

    fun append(chunk: ByteArray) {
        val count = minOf(chunk.size, ring.size)
        val first = minOf(count, ring.size - next)
        val start = chunk.size - count
        chunk.copyInto(ring, next, start, start + first)
        chunk.copyInto(ring, 0, start + first)
        next = (next + count) % ring.size
        size = minOf(size + count, ring.size)
    }

    fun snapshot(): ByteArray = if (size < ring.size) ring.copyOf(size)
        else ring.copyOfRange(next, size) + ring.copyOf(next)

    fun clear() {
        ring.fill(0)
        size = 0
        next = 0
    }
}

/** Only the next capture on the same voice route may take the PCM and its running microphone. */
internal class PendingPreRoll<T : AutoCloseable>(
    private val scope: CoroutineScope,
    private val now: () -> Long = System::nanoTime
) {
    class Segment<T : AutoCloseable>(val pcm: ByteArray) : AutoCloseable {
        var input: T? = null
        @Synchronized override fun close() {
            pcm.fill(0)
            val displaced = input
            input = null
            runCatching { displaced?.close() }
        }
    }

    private var segment: Segment<T>? = null
    private var expiry: Job? = null
    private var route: VoiceConfig? = null
    private var timestamp = 0L

    @Synchronized fun store(bytes: ByteArray, cfg: VoiceConfig) {
        clear()
        if (!cfg.accountVoice && cfg.asrVendor == VoiceVendor.SYSTEM_NATIVE) {
            bytes.fill(0)
            return
        }
        val next = Segment<T>(bytes)
        segment = next
        route = cfg
        timestamp = now()
        expiry = scope.launch(start = CoroutineStart.UNDISPATCHED) { delay(2000L) }.also { job ->
            job.invokeOnCompletion {
                synchronized(this) { if (segment === next) clear() }
            }
        }
    }

    /** The callback may have rejected the audio, or mute may already have discarded it. */
    @Synchronized fun retain(bytes: ByteArray, input: T): Boolean {
        val next = segment ?: return false
        if (expired()) {
            clear()
            return false // Recorder still owns this input.
        }
        if (next.pcm !== bytes || next.input != null) return false
        next.input = input
        return true
    }

    private fun expired() = now() - timestamp !in 0L until 2_000_000_000L

    @Synchronized fun take(cfg: VoiceConfig): Segment<T>? {
        val keep = route == cfg && !expired()
        val result = if (keep) segment.also { segment = null } else null
        clear()
        return result
    }

    @Synchronized fun clear() {
        val old = segment
        segment = null
        route = null
        expiry?.cancel()
        expiry = null
        old?.close()
    }
}
