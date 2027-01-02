// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import io.sunaro.app.core.session.LiveRecording
import android.content.Context
import io.sunaro.app.core.brain.DeepSeekChat
import io.sunaro.app.core.brain.VisionTarget
import io.sunaro.app.core.brain.recognize
import io.sunaro.app.core.vision.LiveSpeech
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Freeze each destination at session start. Do not change vendor after an error. */
internal class LiveSpeechPlan private constructor(
    val config: VoiceConfig,
    val listenOrigin: String?,
    val speakOrigin: String?,
    private val account: VisionTarget?
) {
    fun matches(other: LiveSpeechPlan?) = other != null && config == other.config &&
        listenOrigin == other.listenOrigin && speakOrigin == other.speakOrigin &&
        (if (account == null) other.account == null else account.matches(other.account))

    companion object {
        fun resolve(base: VoiceConfig, cloud: VoiceCloudClient, login: DeepSeekChat?): LiveSpeechPlan? {
            if (base.accountVoice) {
                val account = login?.visionTarget() ?: return null
                return LiveSpeechPlan(base, account.origin, account.origin, account)
            }

            fun service(vendor: VoiceVendor, hasKey: Boolean): VoiceVendor? = when {
                vendor == VoiceVendor.SYSTEM_NATIVE || hasKey -> vendor
                base.autoFallbackSystem -> VoiceVendor.SYSTEM_NATIVE
                else -> null
            }
            val asr = service(base.asrVendor, cloud.resolveAsrKey(base).isNotBlank()) ?: return null
            val tts = service(base.ttsVendor, cloud.resolveTtsKey(base).isNotBlank()) ?: return null
            val cfg = base.copy(asrVendor = asr, ttsVendor = tts, autoFallbackSystem = false)
            val input = if (asr == VoiceVendor.SYSTEM_NATIVE) null else origin(cloud.resolveAsrUrl(cfg)) ?: return null
            val output = if (tts == VoiceVendor.SYSTEM_NATIVE) null else origin(cloud.resolveTtsUrl(cfg)) ?: return null
            return LiveSpeechPlan(cfg, input, output, null)
        }

        private fun origin(raw: String): String? {
            val url = raw.toHttpUrlOrNull() ?: return null
            if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
                url.query != null || url.fragment != null
            ) return null
            return url.newBuilder().encodedPath("/").build().toString().trimEnd('/')
        }
    }
}

/** Uses the existing ASR and timed playback implementations without opening a home chat turn. */
internal class CameraSpeech(
    context: Context,
    plan: LiveSpeechPlan,
    private val cloud: VoiceCloudClient,
    private val account: DeepSeekChat?,
    private val recording: LiveRecording?,
    private val homeAudio: Boolean = false,
    onDeviceOnly: Boolean = false,
    private val bargeIn: Boolean = true,
    private val sharedPreRoll: PendingPreRoll<VoiceAudioRecorder.Input>? = null,
    private val previewSpeech: Boolean = false,
    private val allowed: () -> Boolean
) : LiveSpeech {
    private val appContext = context.applicationContext
    @Volatile private var capturing = false
    override val inputActive get() = capturing
    private val recorder = VoiceAudioRecorder(context) { capturing = true }
    private val handoffScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ownedPreRoll = PendingPreRoll<VoiceAudioRecorder.Input>(handoffScope)
    private val pendingPreRoll get() = sharedPreRoll ?: ownedPreRoll
    private val native = SunaroNativeSpeech(context, communication = homeAudio || plan.config.fullDuplex,
        onDeviceOnly = onDeviceOnly)
    private val cfg = plan.config
    @Volatile private var closed = false

    override suspend fun listen(level: (Float) -> Unit): String? = listen(level) {}

    override suspend fun listen(level: (Float) -> Unit, partial: (String) -> Unit): String? =
        listen(level, partial) {}

    suspend fun listen(
        level: (Float) -> Unit,
        partial: (String) -> Unit,
        onTranscribing: (Boolean) -> Unit
    ): String? {
        check(!closed && recorder.hasRecordPermission() && allowed())
        if (!cfg.accountVoice && cfg.asrVendor == VoiceVendor.SYSTEM_NATIVE) {
            return native.listenOnce(stop = { closed }, onEnergy = level, onPartial = partial)
                .getOrElse { if (it is NoSpeechDetected) null else throw it }
        }
        try {
            return transcribe(level, partial, onTranscribing)
        } finally {
            capturing = false
        }
    }

    private suspend fun transcribe(
        level: (Float) -> Unit,
        partial: (String) -> Unit,
        onTranscribing: (Boolean) -> Unit
    ): String? {
        val initial = pendingPreRoll.take(cfg)
        val previewFrames = if (previewSpeech) {
            Channel<ShortArray>(capacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        } else null
        val previewJob = previewFrames?.let { frames ->
            handoffScope.launch {
                MandarinSpeech.streamPreview(appContext, frames) { text ->
                    if (!closed && allowed()) partial(text)
                }
            }
        }
        val wav = try {
            recorder.captureUtterance(
                cfg.endPauseMs,
                level,
                { closed },
                initial?.pcm,
                initial?.input,
                onSpeechFrame = { buf, count ->
                    if (count > 0) previewFrames?.trySend(buf.copyOf(count))
                }
            )
        } finally {
            previewFrames?.close()
            previewJob?.cancel()
            initial?.close()
        } ?: return null
        try {
            currentCoroutineContext().ensureActive()
            check(!closed && recorder.hasRecordPermission() && allowed())
            recording?.sound(wav, "wav", input = true)
            onTranscribing(true)
            return try {
                if (cfg.accountVoice) checkNotNull(account).recognize(wav)
                else cloud.transcribe(wav, cfg).getOrThrow()
            } catch (_: NoSpeechDetected) {
                null
            } finally {
                onTranscribing(false)
            }
        } finally {
            wav.fill(0)
        }
    }

    override suspend fun speak(text: String, caption: (String) -> Unit, interrupt: () -> Unit) = coroutineScope {
        check(!closed && allowed())
        val spoken = VoiceLiveController.cleanForTts(text)
        if (spoken.isEmpty()) return@coroutineScope
        val began = CompletableDeferred<Unit>()
        val monitor = if (bargeIn && cfg.fullDuplex) launch {
            began.await()
            if (!closed && recorder.hasRecordPermission()) {
                recorder.monitorBargeIn({}, carry = pendingPreRoll) { pcm ->
                    if (isActive && !closed && allowed()) {
                        pendingPreRoll.store(pcm, cfg)
                        if (closed) pendingPreRoll.clear()
                        interrupt()
                    } else pcm.fill(0)
                }
            }
        } else null
        fun play(shown: String) {
            if (shown.isNotBlank() && !closed) {
                began.complete(Unit)
                caption(shown)
            }
        }
        try {
            when {
                cfg.accountVoice -> checkNotNull(account).speakAccount(spoken, cfg.ttsVoice, ::play, recording, homeAudio || cfg.fullDuplex)
                cfg.ttsVendor == VoiceVendor.SYSTEM_NATIVE ->
                    check(native.speakWithSystemTts(spoken, cfg.fullDuplex, ::play, recording))
                cfg.ttsVendor == VoiceVendor.DEEPSEEK &&
                    cloud.resolveTtsUrl(cfg) == VoiceConfig.DEFAULT_DEEPSEEK_TTS -> {
                    val input = Channel<VoiceText>(1)
                    input.trySend(VoiceText(spoken, true))
                    input.close()
                    streamDeepSeek(cfg, cloud.resolveTtsKey(cfg), input, {}, ::play, recording, homeAudio || cfg.fullDuplex)
                }
                else -> {
                    val (bytes, ext) = cloud.synthesize(spoken, cfg).getOrThrow()
                    recording?.sound(bytes, ext, input = false, text = spoken)
                    native.playSynthesizedBytes(bytes, ext) { position, total ->
                        play(captionAt(spoken, position, total))
                    }.getOrThrow()
                }
            }
        } finally {
            monitor?.cancel()
        }
        Unit
    }

    override fun close() {
        closed = true
        ownedPreRoll.clear()
        handoffScope.cancel()
        native.releaseAll()
    }
}
