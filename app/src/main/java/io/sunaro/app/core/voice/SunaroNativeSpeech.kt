// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import io.sunaro.app.core.session.LiveRecording
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import android.media.MediaDataSource
import java.util.Locale
import java.util.UUID

/**
 * Compact Sunaro bridge for Android platform speech input, local TTS fallback, and direct PCM/cached audio reply playback.
 */
internal class SunaroNativeSpeech(
    private val appContext: Context,
    private val communication: Boolean = false,
    private val onDeviceOnly: Boolean = false
) {

    private val playerLock = Any()
    private val ttsLock = Any()

    @Volatile
    private var activePlayer: MediaPlayer? = null

    @Volatile
    private var activePlayerDone: CompletableDeferred<Result<Unit>>? = null

    @Volatile
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var ttsEngine: TextToSpeech? = null

    @Volatile
    private var ttsReady: Boolean = false

    @Volatile
    private var ttsInitDeferred: CompletableDeferred<Boolean>? = null

    @Volatile
    private var activeTtsDone: CompletableDeferred<Boolean>? = null

    suspend fun listenOnce(
        stop: () -> Boolean = { false },
        onEnergy: (Float) -> Unit,
        onPartial: (String) -> Unit
    ): Result<String> = withContext(Dispatchers.Main) {
        if (appContext.resources.configuration.locales[0].language == "zh") {
            return@withContext try {
                val words = MandarinSpeech.listen(appContext, stop, {}, onEnergy, onPartial)
                if (words.isBlank()) Result.failure(NoSpeechDetected("没有听清，请再说一次"))
                else Result.success(words)
            } catch (e: SpeechFailure) {
                Result.failure(IllegalStateException(appContext.getString(e.messageId), e))
            } finally {
                onEnergy(0f)
            }
        }
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            return@withContext Result.failure(IllegalStateException("当前设备不支持系统语音识别"))
        }
        val recognizer = when {
            !onDeviceOnly -> SpeechRecognizer.createSpeechRecognizer(appContext)
            android.os.Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext) ->
                SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
            else -> return@withContext Result.failure(IllegalStateException("On-device ASR unavailable"))
        }
        val outcome = CompletableDeferred<Result<String>>()

        val listener = object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) {
                if (!outcome.isCompleted) onEnergy(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onError(error: Int) {
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "没有听清，可以再说一次"
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "语音识别网络不稳定"
                    SpeechRecognizer.ERROR_AUDIO -> "麦克风音频不可用"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> appContext.getString(
                        appContext.microphoneIssue() ?: io.sunaro.app.R.string.nim_speech_rejected)
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "语音识别正忙，请稍候"
                    else -> "系统语音识别暂不可用"
                }
                val quiet = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                outcome.complete(Result.failure(if (quiet) NoSpeechDetected(msg) else IllegalStateException(msg)))
            }

            override fun onResults(results: Bundle?) {
                val text = extractTopCandidate(results)
                outcome.complete(
                    if (text.isNotBlank()) Result.success(text)
                    else Result.failure(NoSpeechDetected("未听清语音内容"))
                )
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val text = extractTopCandidate(partialResults)
                if (text.isNotBlank() && !outcome.isCompleted) onPartial(text)
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            if (onDeviceOnly) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }

        try {
            recognizer.setRecognitionListener(listener)
            recognizer.startListening(intent)
            withTimeoutOrNull(30_000L) { outcome.await() }
                ?: Result.failure(IllegalStateException("语音识别超时，请再试一次"))
        } finally {
            outcome.cancel()
            onEnergy(0f)
            runCatching { recognizer.cancel() }
            runCatching { recognizer.destroy() }
        }
    }

    suspend fun speakWithSystemTts(text: String, @Suppress("UNUSED_PARAMETER") voiceCommMode: Boolean = false,
        onProgress: (String) -> Unit = {}, recording: LiveRecording? = null
    ): Boolean {
        val engine = ensureTts() ?: return false
        if (onDeviceOnly) {
            val locale = appContext.resources.configuration.locales[0]
            val voice = engine.voices.orEmpty().filter { !it.isNetworkConnectionRequired && it.locale.language == locale.language }
                .maxByOrNull { if (it.locale == locale) 1 else 0 } ?: return false
            if (engine.setVoice(voice) != TextToSpeech.SUCCESS) return false
        }
        val uttId = "sunaro-${UUID.randomUUID()}"
        val done = CompletableDeferred<Boolean>()
        activeTtsDone?.complete(false)
        activeTtsDone = done

        val save = java.util.concurrent.atomic.AtomicReference<RecordedSpeech?>()
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onBeginSynthesis(utteranceId: String?, sampleRateInHz: Int, audioFormat: Int, channelCount: Int) {
                if (utteranceId != uttId || done.isCompleted || recording == null) return
                val bits = when (audioFormat) {
                    AudioFormat.ENCODING_PCM_8BIT -> 8
                    AudioFormat.ENCODING_PCM_16BIT -> 16
                    AudioFormat.ENCODING_PCM_FLOAT -> 32
                    else -> return
                }
                save.set(RecordedSpeech.from(recording, sampleRateInHz, channelCount, bits) { text })
            }

            override fun onAudioAvailable(utteranceId: String?, audio: ByteArray?) {
                if (utteranceId == uttId && !done.isCompleted && audio != null) save.get()?.append(audio)
            }

            override fun onStart(utteranceId: String?) {
                if (utteranceId == uttId && !done.isCompleted) onProgress(captionAt(text, 1, null))
            }
            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                if (utteranceId == uttId && !done.isCompleted && end in 1..text.length) {
                    onProgress(text.take(end).dropLastWhile { it.isHighSurrogate() })
                }
            }
            override fun onDone(utteranceId: String?) {
                if (utteranceId == uttId) done.complete(true)
            }

            @Deprecated("Deprecated in Java")
            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            override fun onError(utteranceId: String?) {
                if (utteranceId == uttId) done.complete(false)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId == uttId) done.complete(false)
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                if (utteranceId == uttId) done.complete(false)
            }
        })

        return try {
            runCatching {
                engine.setAudioAttributes(voiceAudioAttributes(communication))
            }
            val speakResult = withContext(Dispatchers.Main) {
                engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, uttId)
            }
            if (speakResult != TextToSpeech.SUCCESS) {
                done.complete(false)
                false
            } else {
                withTimeoutOrNull(60_000L) { done.await() } ?: run { engine.stop(); false }
            }
        } catch (e: CancellationException) {
            runCatching { engine.stop() }
            throw e
        } catch (_: Throwable) {
            Log.w(TAG, "System TTS speak failed")
            false
        } finally {
            done.complete(false)
            save.getAndSet(null)?.finish()
            if (activeTtsDone === done) activeTtsDone = null
        }
    }

    suspend fun playSynthesizedBytes(
        bytes: ByteArray,
        ext: String,
        progress: (Long, Long) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            stopPlayback()
            val normalizedExt = ext.lowercase().ifBlank { "wav" }
            var started = false
            val report = { head: Long, duration: Long ->
                if (head > 0 && duration > 0) {
                    started = true
                    progress(head, duration)
                }
            }
            if (normalizedExt == "wav") {
                val parsed = parsePcmWav(bytes)
                if (parsed != null) {
                    val trackResult = playWavViaAudioTrack(bytes, parsed, report)
                    if (started || trackResult.isSuccess) {
                        return@withContext trackResult
                    }
                    Log.w(TAG, "AudioTrack WAV playback failed, falling back to MediaPlayer")
                }
            }
            playViaMediaPlayer(bytes, report)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Synthesized audio playback failed")
            Result.failure(t)
        }
    }

    private suspend fun playWavViaAudioTrack(bytes: ByteArray, wav: ParsedWav, report: (Long, Long) -> Unit): Result<Unit> {
        val minBuf = AudioTrack.getMinBufferSize(wav.sampleRate, wav.channelOutMask, wav.encoding)
        if (minBuf <= 0) {
            return Result.failure(IllegalStateException("AudioTrack 不支持该采样格式 (${wav.sampleRate}Hz)"))
        }
        val bufferSize = maxOf(minBuf, 8192)
        val attrs = voiceAudioAttributes(communication)
        val format = AudioFormat.Builder()
            .setSampleRate(wav.sampleRate)
            .setChannelMask(wav.channelOutMask)
            .setEncoding(wav.encoding)
            .build()

        val track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            return Result.failure(IllegalStateException("AudioTrack 初始化失败"))
        }

        synchronized(playerLock) {
            activeTrack = track
        }

        return try {
            track.play()
            var offset = wav.dataOffset
            val end = wav.dataOffset + wav.dataLength
            val chunkBytes = 4096
            val totalFrames = (wav.dataLength / wav.frameBytes).toLong()

            if (wav.encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                val floatBuf = FloatArray(chunkBytes / 4)
                while (offset + 4 <= end && kotlin.coroutines.coroutineContext.isActive) {
                    val stillActive = synchronized(playerLock) { activeTrack === track }
                    if (!stillActive) return Result.success(Unit)
                    val bytesToConvert = minOf(chunkBytes, end - offset) and -4
                    val floatCount = bytesToConvert / 4
                    for (i in 0 until floatCount) {
                        val bits = readIntLE(bytes, offset + i * 4)
                        floatBuf[i] = Float.fromBits(bits)
                    }
                    val written = track.write(floatBuf, 0, floatCount, AudioTrack.WRITE_NON_BLOCKING)
                    if (written < 0) {
                        val activeAfter = synchronized(playerLock) { activeTrack === track }
                        return if (!activeAfter) Result.success(Unit)
                        else Result.failure(IllegalStateException("AudioTrack float write error $written"))
                    }
                    if (written == 0) {
                        delay(15L)
                        continue
                    }
                    offset += written * 4
                    report(track.playbackHeadPosition.toLong(), totalFrames)
                }
            } else {
                while (offset < end && kotlin.coroutines.coroutineContext.isActive) {
                    val stillActive = synchronized(playerLock) { activeTrack === track }
                    if (!stillActive) return Result.success(Unit)
                    val toWrite = minOf(chunkBytes, end - offset)
                    val written = track.write(bytes, offset, toWrite, AudioTrack.WRITE_NON_BLOCKING)
                    if (written < 0) {
                        val activeAfter = synchronized(playerLock) { activeTrack === track }
                        return if (!activeAfter) Result.success(Unit)
                        else Result.failure(IllegalStateException("AudioTrack write error $written"))
                    }
                    if (written == 0) {
                        delay(15L)
                    } else {
                        offset += written
                        report(track.playbackHeadPosition.toLong(), totalFrames)
                    }
                }
            }

            val maxDrainMs = ((bufferSize.toLong() * 1000L) / wav.byteRate.coerceAtLeast(1)).coerceIn(150L, 2500L) + 450L
            val drainStart = System.currentTimeMillis()
            while (kotlin.coroutines.coroutineContext.isActive) {
                val stillActive = synchronized(playerLock) { activeTrack === track }
                if (!stillActive) break
                val head = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(totalFrames)
                report(head, totalFrames)
                if (head >= totalFrames || (System.currentTimeMillis() - drainStart) >= maxDrainMs) {
                    break
                }
                delay(25L)
            }
            Result.success(Unit)
        } finally {
            synchronized(playerLock) {
                if (activeTrack === track) activeTrack = null
            }
            track.discardPlayback()
            runCatching { track.release() }
        }
    }

    private suspend fun playViaMediaPlayer(bytes: ByteArray, report: (Long, Long) -> Unit): Result<Unit> {
        val data = object : MediaDataSource() {
            override fun getSize() = bytes.size.toLong()
            override fun close() = Unit
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                if (size == 0) return 0
                if (position < 0 || position >= bytes.size) return -1
                val count = minOf(size, bytes.size - position.toInt())
                bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
                return count
            }
        }
        val done = CompletableDeferred<Result<Unit>>()
        val mp = MediaPlayer()
        synchronized(playerLock) {
            activePlayer = mp
            activePlayerDone = done
        }
        return try {
            mp.setAudioAttributes(voiceAudioAttributes(communication))
            mp.setDataSource(data)
            mp.setOnCompletionListener { done.complete(Result.success(Unit)) }
            mp.setOnErrorListener { _, what, extra ->
                done.complete(Result.failure(IllegalStateException("MediaPlayer error $what/$extra")))
                true
            }
            mp.prepare()
            kotlin.coroutines.coroutineContext.ensureActive()
            synchronized(playerLock) {
                if (activePlayer === mp) mp.start()
            }
            val duration = mp.duration.toLong()
            while (!done.isCompleted) {
                val position = synchronized(playerLock) {
                    if (activePlayer === mp) mp.currentPosition.toLong() else null
                } ?: break
                report(position, duration)
                if (!done.isCompleted) delay(if (position == 0L) 10 else 40)
            }
            done.await()
        } finally {
            synchronized(playerLock) {
                if (activePlayer === mp) activePlayer = null
                if (activePlayerDone === done) activePlayerDone = null
            }
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.release() }
            data.close()
        }
    }

    fun stopPlayback() {
        val (mpToStop, mpDone, trackToStop) = synchronized(playerLock) {
            val mp = activePlayer
            val done = activePlayerDone
            val tr = activeTrack
            activePlayer = null
            activePlayerDone = null
            activeTrack = null
            Triple(mp, done, tr)
        }
        trackToStop?.discardPlayback()
        mpToStop?.let { mp ->
            runCatching { if (mp.isPlaying) mp.stop() }
        }
        mpDone?.complete(Result.success(Unit))
        activeTtsDone?.complete(false)
        runCatching { ttsEngine?.stop() }
    }

    fun releaseAll() {
        stopPlayback()
        synchronized(ttsLock) {
            ttsInitDeferred?.complete(false)
            ttsInitDeferred = null
            runCatching { ttsEngine?.shutdown() }
            ttsEngine = null
            ttsReady = false
        }
    }

    private suspend fun ensureTts(): TextToSpeech? {
        synchronized(ttsLock) {
            val existing = ttsEngine
            if (existing != null && ttsReady) return existing
        }

        val deferred = synchronized(ttsLock) {
            ttsInitDeferred ?: CompletableDeferred<Boolean>().also { initDef ->
                ttsInitDeferred = initDef
            }
        }

        val needCreate = synchronized(ttsLock) { ttsEngine == null }
        if (needCreate) {
            withContext(Dispatchers.Main) {
                val stillNeedCreate = synchronized(ttsLock) { ttsEngine == null && ttsInitDeferred === deferred }
                if (stillNeedCreate) {
                    var created: TextToSpeech? = null
                    created = TextToSpeech(appContext) { status ->
                        val ok = status == TextToSpeech.SUCCESS
                        if (ok) {
                            runCatching { created?.language = Locale.getDefault() }
                        }
                        synchronized(ttsLock) {
                            if (ttsInitDeferred !== deferred || deferred.isCompleted) return@synchronized
                            ttsReady = ok
                            if (!ok) {
                                runCatching { created?.shutdown() }
                                if (ttsEngine === created) ttsEngine = null
                            }
                            deferred.complete(ok)
                        }
                    }
                    synchronized(ttsLock) {
                        if (ttsEngine == null && ttsInitDeferred === deferred) {
                            ttsEngine = created
                        } else {
                            runCatching { created.shutdown() }
                        }
                    }
                }
            }
        }

        val ok = withTimeoutOrNull(3500L) { deferred.await() } ?: false
        return synchronized(ttsLock) {
            if (ttsInitDeferred !== deferred) return@synchronized null
            if (ok && ttsReady) {
                ttsEngine
            } else {
                ttsInitDeferred = null
                runCatching { ttsEngine?.shutdown() }
                ttsEngine = null
                ttsReady = false
                null
            }
        }
    }

    private data class ParsedWav(
        val sampleRate: Int,
        val channelOutMask: Int,
        val encoding: Int,
        val frameBytes: Int,
        val byteRate: Int,
        val dataOffset: Int,
        val dataLength: Int
    )

    private fun parsePcmWav(bytes: ByteArray): ParsedWav? {
        if (bytes.size < 44) return null
        if (bytes[0] != 'R'.code.toByte() ||
            bytes[1] != 'I'.code.toByte() ||
            bytes[2] != 'F'.code.toByte() ||
            bytes[3] != 'F'.code.toByte() ||
            bytes[8] != 'W'.code.toByte() ||
            bytes[9] != 'A'.code.toByte() ||
            bytes[10] != 'V'.code.toByte() ||
            bytes[11] != 'E'.code.toByte()
        ) {
            return null
        }

        var audioFormat = -1
        var channels = -1
        var sampleRate = -1
        var bitsPerSample = -1

        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = readIntLE(bytes, pos + 4)
            if (id == "fmt " && chunkSize >= 16 && pos + 8 + 16 <= bytes.size) {
                audioFormat = readUShortLE(bytes, pos + 8)
                channels = readUShortLE(bytes, pos + 10)
                sampleRate = readIntLE(bytes, pos + 12)
                bitsPerSample = readUShortLE(bytes, pos + 22)
            } else if (id == "data") {
                if (sampleRate !in 4000..192000 || channels !in 1..2) return null
                val encoding = when {
                    audioFormat == 1 && bitsPerSample == 16 -> AudioFormat.ENCODING_PCM_16BIT
                    audioFormat == 1 && bitsPerSample == 8 -> AudioFormat.ENCODING_PCM_8BIT
                    audioFormat == 3 && bitsPerSample == 32 -> AudioFormat.ENCODING_PCM_FLOAT
                    else -> return null
                }
                val frameBytes = channels * (bitsPerSample / 8)
                if (frameBytes <= 0) return null
                val dataStart = pos + 8
                val remaining = bytes.size - dataStart
                val rawLen = if (chunkSize <= 0 || chunkSize > remaining) remaining else chunkSize
                val alignedLen = rawLen - (rawLen % frameBytes)
                if (alignedLen <= 0) return null
                val channelMask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
                return ParsedWav(
                    sampleRate = sampleRate,
                    channelOutMask = channelMask,
                    encoding = encoding,
                    frameBytes = frameBytes,
                    byteRate = sampleRate * frameBytes,
                    dataOffset = dataStart,
                    dataLength = alignedLen
                )
            }
            if (chunkSize < 0) break
            val nextPos = pos.toLong() + 8L + chunkSize.toLong() + (chunkSize and 1).toLong()
            if (nextPos <= pos.toLong() || nextPos > bytes.size.toLong()) break
            pos = nextPos.toInt()
        }
        return null
    }

    private fun readUShortLE(src: ByteArray, offset: Int): Int {
        return (src[offset].toInt() and 0xFF) or ((src[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun readIntLE(src: ByteArray, offset: Int): Int {
        return (src[offset].toInt() and 0xFF) or
            ((src[offset + 1].toInt() and 0xFF) shl 8) or
            ((src[offset + 2].toInt() and 0xFF) shl 16) or
            ((src[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun extractTopCandidate(bundle: Bundle?): String =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
            ?.trim()
            .orEmpty()

    companion object {
        private const val TAG = "SunaroNativeSpeech"
    }
}

internal class NoSpeechDetected(message: String) : IllegalStateException(message)
