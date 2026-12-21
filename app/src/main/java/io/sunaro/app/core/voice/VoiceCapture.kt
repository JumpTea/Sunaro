// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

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
    private var loudSamples = 0L
    fun accept(rms: Float, samples: Int): Boolean {
        if (rms >= 1650f) {
            // Ignore non-positive frames and cap at the threshold so accumulation can never overflow.
            if (samples > 0) {
                loudSamples = minOf(loudSamples + samples.toLong(), THRESHOLD_SAMPLES)
            }
        } else {
            loudSamples = 0L
        }
        return loudSamples >= THRESHOLD_SAMPLES
    }

    private companion object {
        const val THRESHOLD_SAMPLES = 16_000L * 240L / 1000L
    }
}
