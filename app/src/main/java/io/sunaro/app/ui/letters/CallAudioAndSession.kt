// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import android.app.NotificationManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import io.sunaro.app.core.voice.voiceAudioAttributes
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns the single call session job. Mute invalidates and cancels the live session immediately;
 * its stale finalizer can never end the call or clear a newer session. Resume waits for the
 * cancelled session to finish releasing audio/network resources before starting a new one.
 */
internal class CallSessionCoordinator(private val scope: CoroutineScope) {
    private var activeJob: Job? = null
    private var transitionJob: Job? = null
    private var retiringJob: Job? = null
    private var liveToken: Long? = null
    private var nextToken = 0L
    var muted: Boolean = false
        private set
    var ended: Boolean = false
        private set
    val active: Job? get() = activeJob

    fun begin(eligible: () -> Boolean, body: suspend CoroutineScope.(Long) -> Unit): Boolean {
        if (ended || muted || activeJob != null || transitionJob?.isActive == true) return false
        if (retiringJob?.isActive == true) return false
        if (!eligible()) return false
        launchNow(body)
        return true
    }

    private fun launchNow(body: suspend CoroutineScope.(Long) -> Unit) {
        val token = ++nextToken
        liveToken = token
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) { body(token) }
        activeJob = job
        job.start()
    }

    fun mute(): Boolean {
        if (ended || muted) return false
        muted = true
        liveToken = null
        val job = activeJob
        activeJob = null
        transitionJob?.cancel()
        transitionJob = null
        if (job != null) {
            job.cancel()
            retiringJob = job
        }
        return true
    }

    suspend fun awaitRelease() { retiringJob?.join() }

    fun resume(eligible: () -> Boolean, body: suspend CoroutineScope.(Long) -> Unit): Boolean {
        if (ended || !muted) return false
        muted = false
        val previous = transitionJob
        transitionJob = scope.launch {
            previous?.join()
            val retiring = retiringJob
            if (retiring != null) {
                retiring.join()
                if (retiringJob === retiring) retiringJob = null
            }
            if (ended || muted || activeJob != null || !eligible()) return@launch
            launchNow(body)
        }
        return true
    }

    /** True only when this token is still the live, unmuted session and may end the call. */
    fun sessionFinished(token: Long, job: Job): Boolean {
        if (activeJob === job) activeJob = null
        if (liveToken != token) return false
        liveToken = null
        return !ended && !muted
    }

    /** Idempotent end: only the first caller gets true and performs release/recording. */
    fun end(): Boolean {
        if (ended) return false
        ended = true
        muted = true
        liveToken = null
        val job = activeJob
        activeJob = null
        transitionJob?.cancel()
        transitionJob = null
        job?.cancel()
        retiringJob = null
        return true
    }
}

/** One foreground focus owner survives Nim lens changes. Loss always stops audio immediately. */
internal class CallAudioFocus(private val manager: AudioManager?) {
    private var request: AudioFocusRequest? = null

    fun acquire(lost: () -> Unit): Boolean {
        if (request != null) return true
        val audio = manager ?: return false
        lateinit var next: AudioFocusRequest
        next = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(voiceAudioAttributes(true))
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({ change ->
                if (change < 0 && request === next) {
                    release()
                    lost()
                }
            }, android.os.Handler(android.os.Looper.getMainLooper())).build()
        val granted = runCatching { audio.requestAudioFocus(next) }.getOrNull() == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) request = next
        return granted
    }

    fun release() {
        val previous = request ?: return
        request = null
        runCatching { manager?.abandonAudioFocusRequest(previous) }
    }
}

internal object CallRingbackPolicy {
    const val TONE_MS = 570L
    const val PERIOD_MS = 2600L
    const val MAX_REPEATS = 6
    val STREAM = AudioManager.STREAM_VOICE_CALL

    fun audible(ringerMode: Int, streamMuted: Boolean, streamVolume: Int, interruptionFilter: Int): Boolean {
        if (ringerMode != AudioManager.RINGER_MODE_NORMAL) return false
        if (streamMuted || streamVolume <= 0) return false
        return when (interruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            NotificationManager.INTERRUPTION_FILTER_NONE,
            NotificationManager.INTERRUPTION_FILTER_ALARMS -> false
            else -> true
        }
    }

    fun shouldRing(connecting: Boolean, muted: Boolean, ringerMode: Int, streamMuted: Boolean,
        streamVolume: Int, interruptionFilter: Int): Boolean = connecting && !muted &&
        audible(ringerMode, streamMuted, streamVolume, interruptionFilter)
}

private const val RINGBACK_SAMPLE_RATE = 24_000

internal fun ringbackPcm(sampleRate: Int = RINGBACK_SAMPLE_RATE,
    durationMs: Long = CallRingbackPolicy.TONE_MS, frequencyHz: Double = 440.0): ShortArray {
    val count = (sampleRate.toLong() * durationMs / 1000L).toInt().coerceAtLeast(0)
    val fade = minOf(count / 8, sampleRate / 100)
    return ShortArray(count) { i ->
        val envelope = when {
            fade > 0 && i < fade -> i.toDouble() / fade
            fade > 0 && i >= count - fade -> (count - 1 - i).toDouble() / fade
            else -> 1.0
        }
        (sin(2.0 * PI * frequencyHz * i / sampleRate) * 0.22 * envelope * Short.MAX_VALUE).toInt().toShort()
    }
}

/** Ringback uses the same voice-communication route as call TTS and stays silent when muted/DND. */
@Composable
internal fun CallRingback(connecting: Boolean, muted: Boolean) {
    val context = LocalContext.current
    LaunchedEffect(connecting, muted) {
        if (!connecting || muted) return@LaunchedEffect
        val audio = context.getSystemService(AudioManager::class.java) ?: return@LaunchedEffect
        val notifications = runCatching { context.getSystemService(NotificationManager::class.java) }.getOrNull()
        fun audible(): Boolean = runCatching {
            CallRingbackPolicy.audible(
                audio.ringerMode,
                audio.isStreamMute(CallRingbackPolicy.STREAM),
                audio.getStreamVolume(CallRingbackPolicy.STREAM),
                notifications?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
            )
        }.getOrDefault(false)
        if (!audible()) return@LaunchedEffect
        val pcm = ringbackPcm()
        repeat(CallRingbackPolicy.MAX_REPEATS) {
            ensureActive()
            if (muted || !audible()) return@LaunchedEffect
            playRingbackBurst(pcm)
            delay((CallRingbackPolicy.PERIOD_MS - CallRingbackPolicy.TONE_MS).coerceAtLeast(0L))
        }
    }
}

private suspend fun playRingbackBurst(pcm: ShortArray) = withContext(Dispatchers.IO) {
    val format = AudioFormat.Builder()
        .setSampleRate(RINGBACK_SAMPLE_RATE)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .build()
    val track = runCatching {
        AudioTrack.Builder()
            .setAudioAttributes(voiceAudioAttributes(communication = true))
            .setAudioFormat(format)
            .setBufferSizeInBytes(pcm.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
    }.getOrNull() ?: return@withContext
    try {
        if (track.state != AudioTrack.STATE_INITIALIZED) return@withContext
        track.write(pcm, 0, pcm.size)
        track.play()
        delay(CallRingbackPolicy.TONE_MS)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
    } finally {
        runCatching { track.stop() }
        runCatching { track.release() }
    }
}

internal fun callRouteLabel(type: Int?): String = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> uiString(R.string.ui_call_audio_and_session_earpiece)
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> uiString(R.string.ui_call_audio_and_session_speaker)
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> uiString(R.string.ui_call_audio_and_session_bluetooth)
    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> uiString(R.string.ui_call_audio_and_session_bluetooth)
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> uiString(R.string.ui_call_audio_and_session_wired_headphones)
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> uiString(R.string.ui_call_audio_and_session_usb_audio)
    else -> uiString(R.string.ui_call_audio_and_session_system_default)
}

internal class CallRoute(private val audio: AudioManager?) {
    data class SwitchResult(val label: String, val changed: Boolean, val failed: Boolean = false)
    private var overridden = false
    private var unregister: (() -> Unit)? = null

    fun currentLabel(): String {
        if (Build.VERSION.SDK_INT < 31) return uiString(R.string.ui_call_audio_and_session_system_default)
        return runCatching { callRouteLabel(audio?.communicationDevice?.type) }.getOrDefault(uiString(R.string.ui_call_audio_and_session_system_default))
    }

    fun observe(onChange: (String) -> Unit) {
        if (Build.VERSION.SDK_INT < 31 || audio == null || unregister != null) return
        val manager = audio ?: return
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val listener = AudioManager.OnCommunicationDeviceChangedListener { device ->
            val label = callRouteLabel(device?.type)
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) onChange(label)
            else main.post { onChange(label) }
        }
        val executor = java.util.concurrent.Executor { it.run() }
        unregister = runCatching {
            manager.addOnCommunicationDeviceChangedListener(executor, listener)
            val remove: () -> Unit = { runCatching { manager.removeOnCommunicationDeviceChangedListener(listener) } }
            remove
        }.getOrNull()
    }

    fun switch(): SwitchResult {
        val current = currentLabel()
        if (Build.VERSION.SDK_INT < 31 || audio == null) return SwitchResult(current, false, true)
        val manager = audio ?: return SwitchResult(current, false, true)
        return runCatching {
            val devices = manager.availableCommunicationDevices
            val order = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE
            )
            val ordered = order.mapNotNull { type -> devices.firstOrNull { it.type == type } }
                .distinctBy { callRouteLabel(it.type) }
            val currentType = manager.communicationDevice?.type
            val index = ordered.indexOfFirst { it.type == currentType }
            val next = when {
                ordered.isEmpty() -> null
                index < 0 -> ordered.first()
                else -> ordered[(index + 1) % ordered.size]
            }
            if (next == null || !manager.setCommunicationDevice(next)) {
                SwitchResult(current, false, true)
            } else {
                overridden = true
                val label = callRouteLabel(next.type)
                SwitchResult(label, label != current, false)
            }
        }.getOrElse { SwitchResult(current, false, true) }
    }

    fun release() {
        runCatching { unregister?.invoke() }
        unregister = null
        if (Build.VERSION.SDK_INT >= 31 && overridden) runCatching { audio?.clearCommunicationDevice() }
        overridden = false
    }
}

internal suspend fun TextToSpeech.readAnswer(text: String, finished: CompletableDeferred<Boolean>) {
    val id = java.util.UUID.randomUUID().toString()
    setOnUtteranceProgressListener(object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit
        override fun onDone(utteranceId: String?) { if (utteranceId == id) finished.complete(true) }
        @Suppress("OVERRIDE_DEPRECATION")
        override fun onError(utteranceId: String?) { if (utteranceId == id) finished.completeExceptionally(IllegalStateException("tts")) }
    })
    check(speak(text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.SUCCESS)
    finished.await()
}
