// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import android.Manifest
import android.os.SystemClock
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

/**
 * Low-latency 16kHz PCM audio capture with VAD silence detection and Full-Duplex AEC barge-in monitoring.
 */
class VoiceAudioRecorder(private val appContext: Context, private val onSpeechStarted: () -> Unit = {}) {

    // The session serializes monitors. A route switch joins the old monitor before resetting.
    private val detector = BargeInDetector()
    internal fun resetRoute() = detector.reset(newRoute = true)

    fun hasRecordPermission(): Boolean =
        appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    internal class Input(
        val recorder: AudioRecord,
        private val aec: AcousticEchoCanceler?,
        private val ns: NoiseSuppressor?
    ) : AutoCloseable {
        val echoCancellationEnabled get() = runCatching { aec?.enabled == true }.getOrDefault(false)

        override fun close() {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
            runCatching { aec?.release() }
            runCatching { ns?.release() }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openInput(bufferBytes: Int): Input? {
        if (!hasRecordPermission()) return null
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
            .coerceAtLeast(bufferBytes)
        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                minBuf
            )
        }.getOrNull() ?: return null

        return try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            val id = recorder.audioSessionId
            Input(recorder, attachAec(id), attachNs(id))
        } catch (_: Exception) {
            runCatching { recorder.release() }
            null
        }
    }

    /** A detached device can return zero indefinitely. Keep cancellation and rebind responsive. */
    private suspend fun AudioRecord.readFrame(buffer: ShortArray): Int {
        repeat(100) {
            val count = read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
            if (count != 0) return count
            delay(10)
        }
        return AudioRecord.ERROR_DEAD_OBJECT
    }

    private val continuousLock = Mutex()
    private val inputGuard = Any()
    private var continuous: Input? = null

    /** Revoke the device immediately, including during a non-blocking read. */
    internal fun stopPcm() = synchronized(inputGuard) {
        continuous?.let { runCatching { it.recorder.stop() } }
        continuous = null
    }

    /** Single 16 kHz capture, shared by ASR and live video. No WAV or utterance boundary. */
    internal suspend fun streamPcm(
        onStarted: suspend (echoCancellation: Boolean) -> Unit,
        onPcm: suspend (ByteArray, Float) -> Unit
    ) = withContext(Dispatchers.IO) {
        continuousLock.withLock {
            val input = openInput(FRAME_SAMPLES * 2 * 6) ?: throw java.io.IOException("AudioRecord")
            val samples = ShortArray(FRAME_SAMPLES)
            try {
                synchronized(inputGuard) {
                    ensureActive()
                    input.recorder.startRecording()
                    continuous = input
                }
                check(input.recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                onStarted(input.echoCancellationEnabled)
                var filled = 0
                var emptyReads = 0
                while (isActive) {
                    val read = input.recorder.read(samples, filled, samples.size - filled, AudioRecord.READ_NON_BLOCKING)
                    ensureActive()
                    if (read < 0 || !hasRecordPermission()) throw java.io.IOException("AudioRecord read")
                    if (read == 0) {
                        if (++emptyReads >= 100) throw java.io.IOException("AudioRecord stalled")
                        delay(10)
                        continue
                    }
                    emptyReads = 0
                    filled += read
                    if (filled < samples.size) continue
                    val pcm = shortsToLittleEndianBytes(samples, filled)
                    try { onPcm(pcm, (computeRms(samples, filled) / 6500f).coerceIn(0f, 1f)) }
                    finally { pcm.fill(0) }
                    filled = 0
                }
            } finally {
                synchronized(inputGuard) { if (continuous === input) continuous = null }
                input.close()
                samples.fill(0)
            }
        }
    }

    internal suspend fun captureUtterance(
        vadSilenceMs: Int,
        onEnergy: (Float) -> Unit,
        forceSendCheck: () -> Boolean,
        initialPcm: ByteArray? = null,
        runningInput: Input? = null,
        onSpeechFrame: (ShortArray, Int) -> Unit = { _, _ -> }
    ): ByteArray? = withContext(Dispatchers.IO) {
        if (!hasRecordPermission()) return@withContext null
        val input = runningInput ?: openInput(FRAME_SAMPLES * 2 * 4) ?: return@withContext null
        val recorder = input.recorder

        val pcmOut = ByteArrayOutputStream()
        val preRoll = PcmPreRoll(PRE_ROLL_FRAMES * FRAME_SAMPLES * 2)
        val buf = ShortArray(FRAME_SAMPLES)
        val sessionStartMs = SystemClock.elapsedRealtime()
        val interrupted = initialPcm != null && initialPcm.isNotEmpty()
        var speechStarted = interrupted
        var speechStartMs = sessionStartMs
        var lastVoiceMs = sessionStartMs
        var quietBytes = 0
        val safeSilenceMs = vadSilenceMs.coerceIn(500, 3000).toLong()

        try {
            if (runningInput == null) recorder.startRecording()
            if (interrupted) {
                val seed = checkNotNull(initialPcm)
                pcmOut.write(seed)
                val shorts = littleEndianBytesToShorts(seed)
                if (shorts.isNotEmpty()) onSpeechFrame(shorts, shorts.size)
                onSpeechStarted()
            }
            while (isActive) {
                val read = recorder.readFrame(buf)
                if (read < 0) return@withContext null

                val rms = computeRms(buf, read)
                val energy = (rms / 6500f).coerceIn(0f, 1f)
                onEnergy(energy)

                val frameBytes = shortsToLittleEndianBytes(buf, read)
                val now = SystemClock.elapsedRealtime()

                if (!speechStarted) {
                    preRoll.append(frameBytes)
                    if (rms >= SPEECH_ONSET_RMS) {
                        speechStarted = true
                        onSpeechStarted()
                        speechStartMs = now
                        lastVoiceMs = now
                        val preRollSnap = preRoll.snapshot()
                        val shorts = littleEndianBytesToShorts(preRollSnap)
                        if (shorts.isNotEmpty()) onSpeechFrame(shorts, shorts.size)
                        pcmOut.write(preRollSnap)
                        preRoll.clear()
                    } else if (forceSendCheck() || (now - sessionStartMs > IDLE_TIMEOUT_MS)) {
                        break
                    }
                } else {
                    onSpeechFrame(buf, read)
                    pcmOut.write(frameBytes)
                    quietBytes = if (rms < 120f) quietBytes + frameBytes.size else 0
                    if (rms >= SPEECH_CONTINUE_RMS) {
                        lastVoiceMs = now
                    }
                    val silenceElapsed = now - lastVoiceMs
                    val totalElapsed = now - speechStartMs
                    if (forceSendCheck() || silenceElapsed >= safeSilenceMs || totalElapsed >= MAX_UTTERANCE_MS) {
                        break
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return@withContext null
        } finally {
            // A transferred input belongs to the segment, even if dispatch was cancelled.
            preRoll.clear()
            if (runningInput == null) input.close()
            onEnergy(0f)
        }

        val pcm = pcmOut.toByteArray()
        if (!speechStarted || (!interrupted && pcm.size < MIN_VALID_PCM_BYTES)) return@withContext null
        val length = payloadBytes(pcm.size, quietBytes)
        wrapWavHeader(if (length == pcm.size) pcm else pcm.copyOf(length))
    }

    internal suspend fun monitorBargeIn(
        onEnergy: (Float) -> Unit,
        carry: PendingPreRoll<Input>? = null,
        onBargeIn: (preRollPcm: ByteArray) -> Unit
    ) = withContext(Dispatchers.IO) {
        // Keep recording through playback cancellation. The next read begins immediately
        // after the trigger frame, even if the playback job takes time to unwind.
        val input = openInput(if (carry == null) FRAME_SAMPLES * 8 else SAMPLE_RATE * 2 * 2) ?: return@withContext
        val recorder = input.recorder
        var transferred = false
        val buf = ShortArray(FRAME_SAMPLES)
        detector.reset()
        val preRoll = PcmPreRoll()

        try {
            recorder.startRecording()
            while (isActive) {
                val read = recorder.readFrame(buf)
                if (read < 0) break
                val rms = computeRms(buf, read)
                onEnergy((rms / 7500f).coerceIn(0f, 1f))
                preRoll.append(shortsToLittleEndianBytes(buf, read))
                if (isActive && detector.accept(rms, read)) {
                    val pcm = preRoll.snapshot()
                    onBargeIn(pcm)
                    transferred = carry?.retain(pcm, input) == true
                    break
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Ignore hardware contention during barge-in monitoring
        } finally {
            preRoll.clear()
            if (!transferred) input.close()
        }
    }

    private fun <T : android.media.audiofx.AudioEffect> T.tryEnable(): T? = try {
        enabled = true
        this
    } catch (_: Exception) {
        runCatching { release() }
        null
    }

    private fun attachAec(sessionId: Int): AcousticEchoCanceler? = runCatching {
        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(sessionId)?.tryEnable() else null
    }.getOrNull()

    private fun attachNs(sessionId: Int): NoiseSuppressor? = runCatching {
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(sessionId)?.tryEnable() else null
    }.getOrNull()

    private fun computeRms(buf: ShortArray, count: Int): Float {
        val length = count.coerceIn(0, buf.size)
        var sum = 0.0
        for (i in 0 until length) {
            val s = buf[i].toDouble()
            sum += s * s
        }
        return sqrt(sum / length.coerceAtLeast(1)).toFloat()
    }

    private fun shortsToLittleEndianBytes(buf: ShortArray, count: Int): ByteArray {
        val length = count.coerceIn(0, buf.size)
        val out = ByteArray(length * 2)
        for (i in 0 until length) {
            val v = buf[i].toInt()
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun wrapWavHeader(pcm: ByteArray): ByteArray {
        val totalAudioLen = pcm.size
        val totalDataLen = totalAudioLen + 36
        val byteRate = SAMPLE_RATE * 2
        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        writeIntLE(header, 4, totalDataLen)
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        writeIntLE(header, 16, 16)
        header[20] = 1; header[21] = 0
        header[22] = 1; header[23] = 0
        writeIntLE(header, 24, SAMPLE_RATE)
        writeIntLE(header, 28, byteRate)
        header[32] = 2; header[33] = 0
        header[34] = 16; header[35] = 0
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        writeIntLE(header, 40, totalAudioLen)
        return header + pcm
    }

    private fun writeIntLE(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    companion object {
        internal fun littleEndianBytesToShorts(bytes: ByteArray): ShortArray {
            val count = bytes.size / 2
            val out = ShortArray(count)
            for (i in 0 until count) {
                val lo = bytes[i * 2].toInt() and 0xFF
                val hi = bytes[i * 2 + 1].toInt()
                out[i] = ((hi shl 8) or lo).toShort()
            }
            return out
        }

        // Keep 200 ms after the last non-quiet frame, including low volume word endings.
        internal fun payloadBytes(size: Int, quietBytes: Int): Int {
            val trim = (quietBytes.toLong() - SAMPLE_RATE.toLong() * 2L / 5L).coerceAtLeast(0L)
            return (size.toLong() - trim)
                .coerceAtLeast(MIN_VALID_PCM_BYTES.toLong())
                .coerceAtMost(size.toLong())
                .toInt()
        }

        private const val SAMPLE_RATE = 16_000
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val FRAME_SAMPLES = 640 // 40ms @ 16kHz
        private const val PRE_ROLL_FRAMES = 6
        private const val SPEECH_ONSET_RMS = 950f
        private const val SPEECH_CONTINUE_RMS = 620f
        private const val IDLE_TIMEOUT_MS = 18_000L
        private const val MAX_UTTERANCE_MS = 25_000L
        private const val MIN_VALID_PCM_BYTES = 16_000 // ~0.5s
    }
}
