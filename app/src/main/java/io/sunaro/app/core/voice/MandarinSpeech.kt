// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import io.sunaro.app.R
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream
import kotlin.math.sqrt
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer

internal class SpeechFailure(val messageId: Int) : Exception()

/**
 * One-shot guard for the audio recorder. Cancellation may fire while another thread is already
 * running normal cleanup, so stop and release must each be delivered at most once.
 */
internal class AudioRecordGuard(
    private val stopAction: () -> Unit,
    private val releaseAction: () -> Unit
) {
    private val lock = Any()
    private var stopped = false
    private var released = false

    fun stopOnce(): Boolean = synchronized(lock) {
        if (stopped) return false
        stopped = true
        runCatching(stopAction)
        true
    }

    fun releaseOnce(): Boolean = synchronized(lock) {
        if (!stopped) {
            stopped = true
            runCatching(stopAction)
        }
        if (released) return false
        released = true
        runCatching(releaseAction)
        true
    }

    /**
     * A blocking AudioRecord.read() ignores coroutine cancellation. Stopping the recorder as soon
     * as the owning job starts cancelling makes the read return promptly so finally can release it.
     */
    @OptIn(InternalCoroutinesApi::class)
    fun stopOnCancellation(job: Job?): DisposableHandle? {
        val active = job ?: return null
        return active.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { stopOnce() }
    }
}

internal fun Context.microphoneIssue(): Int? = when {
    checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
        R.string.nim_dictation_denied
    getSystemService(AudioManager::class.java)?.isMicrophoneMute == true -> R.string.nim_mic_muted
    else -> null
}

/** Only the verified model is unpacked. Audio samples never leave memory. */
internal object MandarinSpeech {
    private const val RATE = 16000
    private const val DIRECTORY = "vosk-model-small-cn-0.22"
    private const val RETIRE_DELAY_MS = 60_000L
    private val input = Mutex()
    private var loaded: Model? = null
    private val retireLock = Any()
    private var retire: Job? = null
    private var generation = 0L
    private val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Must only be called while holding [input]. */
    private fun closeModel() {
        val model = loaded ?: return
        loaded = null
        runCatching { model.close() }
    }

    private fun unpack(context: Context): File {
        val base = context.noBackupFilesDir
        val target = File(base, DIRECTORY)
        if (target.isDirectory) return target
        val staging = File(base, "$DIRECTORY.install")
        check(staging.isDirectory || staging.mkdirs())
        ZipInputStream(context.assets.open("mandarin.zip").buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                require(entry.name.startsWith("$DIRECTORY/"))
                val file = File(staging, entry.name.removePrefix("$DIRECTORY/"))
                require(file.canonicalPath.startsWith(staging.canonicalPath + File.separator))
                file.parentFile?.mkdirs()
                file.outputStream().buffered().use { zip.copyTo(it) }
            }
        }
        check(File(staging, "am/final.mdl").isFile && staging.renameTo(target))
        return target
    }

    private suspend fun decode(context: Context, block: suspend (Recognizer) -> String): String =
        withContext(Dispatchers.IO) {
            input.withLock {
                val startGeneration = synchronized(retireLock) {
                    retire?.cancel()
                    retire = null
                    generation
                }
                try {
                    val model = loaded ?: Model(unpack(context).absolutePath).also { loaded = it }
                    ensureActive()
                    Recognizer(model, RATE.toFloat()).use { block(it) }
                } catch (e: CancellationException) { throw e }
                catch (e: SpeechFailure) { throw e }
                catch (_: LinkageError) { throw SpeechFailure(R.string.nim_model_failed) }
                catch (_: Exception) { throw SpeechFailure(R.string.nim_model_failed) }
                finally {
                    synchronized(retireLock) {
                        if (generation == startGeneration) {
                            retire = lifetime.launch {
                                delay(RETIRE_DELAY_MS)
                                input.withLock {
                                    ensureActive()
                                    closeModel()
                                }
                            }
                        }
                    }
                }
            }
        }

    /**
     * Explicitly releases the native model now instead of leaving it to the 60-second retire
     * timer. The close is performed under [input] so it can never race an active Recognizer.
     */
    fun releaseNow() {
        val previous = synchronized(retireLock) {
            generation++
            retire.also { retire = null }
        }
        previous?.cancel()
        if (input.tryLock()) {
            try {
                closeModel()
            } finally {
                input.unlock()
            }
        } else {
            lifetime.launch {
                input.withLock {
                    synchronized(retireLock) {
                        generation++
                        retire?.cancel()
                        retire = null
                    }
                    closeModel()
                }
            }
        }
    }

    private val separator = Regex("(?<=\\p{IsHan}) +(?=\\p{IsHan})")
    private fun words(json: String, key: String = "text") =
        JSONObject(json).optString(key).trim().replace(separator, "")

    suspend fun streamPreview(
        context: Context,
        frames: kotlinx.coroutines.channels.ReceiveChannel<ShortArray>,
        onPartial: (String) -> Unit
    ) = withContext(Dispatchers.IO) {
        val lang = runCatching { context.resources.configuration.locales[0].language }.getOrNull()
        if (lang != "zh") return@withContext
        if (!input.tryLock()) return@withContext
        val startGeneration = synchronized(retireLock) {
            retire?.cancel()
            retire = null
            generation
        }
        try {
            val model = loaded ?: Model(unpack(context).absolutePath).also { loaded = it }
            ensureActive()
            Recognizer(model, RATE.toFloat()).use { decoder ->
                val committed = StringBuilder()
                var last = ""
                for (chunk in frames) {
                    ensureActive()
                    if (chunk.isEmpty()) continue
                    if (decoder.acceptWaveForm(chunk, chunk.size)) {
                        val part = words(decoder.result)
                        if (part.isNotEmpty()) committed.append(part)
                    }
                    val next = (committed.toString() + words(decoder.partialResult, "partial")).trim()
                    if (next.isNotEmpty() && next != last) {
                        last = next
                        withContext(Dispatchers.Main.immediate) { onPartial(next) }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Local preview is best-effort only; never disrupt cloud ASR capture.
        } finally {
            synchronized(retireLock) {
                if (generation == startGeneration) {
                    retire = lifetime.launch {
                        delay(RETIRE_DELAY_MS)
                        input.withLock {
                            ensureActive()
                            closeModel()
                        }
                    }
                }
            }
            input.unlock()
        }
    }

    suspend fun transcribe(context: Context, samples: ShortArray): String = decode(context) { decoder ->
        val result = StringBuilder()
        var cursor = 0
        while (cursor < samples.size) {
            currentCoroutineContext().ensureActive()
            val chunk = samples.copyOfRange(cursor, minOf(cursor + 1600, samples.size))
            if (decoder.acceptWaveForm(chunk, chunk.size)) result.append(words(decoder.result))
            cursor += chunk.size
        }
        result.append(words(decoder.finalResult)).toString()
    }

    @SuppressLint("MissingPermission")
    suspend fun listen(
        context: Context, stop: () -> Boolean, ready: () -> Unit,
        level: (Float) -> Unit, partial: (String) -> Unit
    ): String {
        context.microphoneIssue()?.let { throw SpeechFailure(it) }
        return decode(context) { decoder ->
            currentCoroutineContext().ensureActive()
            if (stop()) return@decode ""
            context.microphoneIssue()?.let { throw SpeechFailure(it) }
            val channel = AudioFormat.CHANNEL_IN_MONO
            val format = AudioFormat.ENCODING_PCM_16BIT
            val min = AudioRecord.getMinBufferSize(RATE, channel, format)
            if (min <= 0) throw SpeechFailure(R.string.nim_mic_unavailable)
            val mic = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, channel, format, maxOf(min, RATE))
            } catch (_: RuntimeException) {
                throw SpeechFailure(context.microphoneIssue() ?: R.string.nim_mic_unavailable)
            }
            val guard = AudioRecordGuard({ mic.stop() }, { mic.release() })
            var cancellationHook: DisposableHandle? = null
            try {
                currentCoroutineContext().ensureActive()
                if (mic.state != AudioRecord.STATE_INITIALIZED) throw SpeechFailure(R.string.nim_mic_unavailable)
                mic.startRecording()
                cancellationHook = guard.stopOnCancellation(currentCoroutineContext()[Job])
                if (mic.recordingState != AudioRecord.RECORDSTATE_RECORDING)
                    throw SpeechFailure(R.string.nim_mic_unavailable)
                currentCoroutineContext().ensureActive()
                withContext(Dispatchers.Main.immediate) { ready() }
                currentCoroutineContext().ensureActive()
                val data = ShortArray(1280)
                val start = SystemClock.elapsedRealtime()
                var last = ""
                var silent = true
                while (!stop() && SystemClock.elapsedRealtime() - start < 26_000) {
                    currentCoroutineContext().ensureActive()
                    val count = mic.read(data, 0, data.size)
                    currentCoroutineContext().ensureActive()
                    if (count <= 0) throw SpeechFailure(R.string.nim_mic_unavailable)
                    context.microphoneIssue()?.let { throw SpeechFailure(it) }
                    var sum = 0.0
                    for (i in 0 until count) sum += data[i].toDouble() * data[i]
                    val rms = sqrt(sum / count)
                    if (rms > 1.0) silent = false
                    if (silent && SystemClock.elapsedRealtime() - start > 3000)
                        throw SpeechFailure(R.string.nim_mic_silent)
                    if (decoder.acceptWaveForm(data, count)) {
                        val final = words(decoder.result)
                        if (final.isNotEmpty()) return@decode final
                    }
                    val next = words(decoder.partialResult, "partial")
                    withContext(Dispatchers.Main.immediate) {
                        level((rms / 5000).toFloat().coerceIn(0f, 1f))
                        if (last != next) partial(next)
                    }
                    last = next
                    if (last.isEmpty() && SystemClock.elapsedRealtime() - start > 12_000) break
                }
                currentCoroutineContext().ensureActive()
                words(decoder.finalResult)
            } catch (_: SecurityException) {
                currentCoroutineContext().ensureActive()
                throw SpeechFailure(context.microphoneIssue() ?: R.string.nim_mic_unavailable)
            } catch (_: IllegalStateException) {
                currentCoroutineContext().ensureActive()
                throw SpeechFailure(context.microphoneIssue() ?: R.string.nim_mic_unavailable)
            } finally {
                cancellationHook?.dispose()
                guard.releaseOnce()
            }
        }
    }
}
