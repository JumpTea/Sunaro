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
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

/**
 * Low-latency 16kHz PCM audio capture with VAD silence detection and Full-Duplex AEC barge-in monitoring.
 */
class VoiceAudioRecorder(private val appContext: Context, private val onSpeechStarted: () -> Unit = {}) {

    fun hasRecordPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    suspend fun captureUtterance(
        vadSilenceMs: Int,
        onEnergy: (Float) -> Unit,
        forceSendCheck: () -> Boolean
    ): ByteArray? = withContext(Dispatchers.IO) {
        if (!hasRecordPermission()) return@withContext null
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
            .coerceAtLeast(FRAME_SAMPLES * 2 * 4)
        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                minBuf
            )
        }.getOrNull() ?: return@withContext null

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder.release() }
            return@withContext null
        }

        val aec = attachAec(recorder.audioSessionId)
        val ns = attachNs(recorder.audioSessionId)

        val pcmOut = ByteArrayOutputStream()
        val preRoll = ArrayDeque<ByteArray>(PRE_ROLL_FRAMES)
        val buf = ShortArray(FRAME_SAMPLES)
        var speechStarted = false
        var speechStartMs = 0L
        var lastVoiceMs = 0L
        var quietBytes = 0
        val sessionStartMs = SystemClock.elapsedRealtime()
        val safeSilenceMs = vadSilenceMs.coerceIn(500, 3000).toLong()

        try {
            recorder.startRecording()
            while (isActive) {
                val read = recorder.read(buf, 0, buf.size)
                if (read < 0) break
                if (read == 0) continue

                val rms = computeRms(buf, read)
                val energy = (rms / 6500f).coerceIn(0f, 1f)
                onEnergy(energy)

                val frameBytes = shortsToLittleEndianBytes(buf, read)
                val now = SystemClock.elapsedRealtime()

                if (!speechStarted) {
                    if (preRoll.size >= PRE_ROLL_FRAMES) preRoll.removeFirst()
                    preRoll.addLast(frameBytes)
                    if (rms >= SPEECH_ONSET_RMS) {
                        speechStarted = true
                        onSpeechStarted()
                        speechStartMs = now
                        lastVoiceMs = now
                        preRoll.forEach { pcmOut.write(it) }
                        preRoll.clear()
                    } else if (forceSendCheck() || (now - sessionStartMs > IDLE_TIMEOUT_MS)) {
                        break
                    }
                } else {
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
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
            runCatching { aec?.release() }
            runCatching { ns?.release() }
            onEnergy(0f)
        }

        val pcm = pcmOut.toByteArray()
        if (!speechStarted || pcm.size < MIN_VALID_PCM_BYTES) return@withContext null
        val length = payloadBytes(pcm.size, quietBytes)
        wrapWavHeader(if (length == pcm.size) pcm else pcm.copyOf(length))
    }

    @SuppressLint("MissingPermission")
    suspend fun monitorBargeIn(
        onEnergy: (Float) -> Unit,
        onBargeIn: () -> Unit
    ) = withContext(Dispatchers.IO) {
        if (!hasRecordPermission()) return@withContext
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
            .coerceAtLeast(FRAME_SAMPLES * 2 * 4)
        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                minBuf
            )
        }.getOrNull() ?: return@withContext

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder.release() }
            return@withContext
        }

        val aec = attachAec(recorder.audioSessionId)
        val ns = attachNs(recorder.audioSessionId)
        val buf = ShortArray(FRAME_SAMPLES)
        val detector = BargeInDetector()

        try {
            recorder.startRecording()
            while (isActive) {
                val read = recorder.read(buf, 0, buf.size)
                if (read < 0) break
                if (read == 0) continue
                val rms = computeRms(buf, read)
                onEnergy((rms / 7500f).coerceIn(0f, 1f))
                if (isActive && detector.accept(rms, read)) {
                    onBargeIn()
                    break
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Ignore hardware contention during barge-in monitoring
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
            runCatching { aec?.release() }
            runCatching { ns?.release() }
        }
    }

    private fun attachAec(sessionId: Int): AcousticEchoCanceler? = runCatching {
        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(sessionId)?.apply { enabled = true } else null
    }.getOrNull()

    private fun attachNs(sessionId: Int): NoiseSuppressor? = runCatching {
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(sessionId)?.apply { enabled = true } else null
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
