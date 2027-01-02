// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import io.sunaro.app.core.session.LiveRecording
import io.sunaro.app.core.vision.LiveSpeech
import android.content.Context
import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.ConversationEngine
import io.sunaro.app.core.brain.DeepSeekChat
import io.sunaro.app.core.brain.recognize
import io.sunaro.app.core.store.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Turn-taking & Full-Duplex Voice Live state coordinator connecting ASR, ConversationEngine, and TTS.
 */
class VoiceLiveController internal constructor(
    private val appContext: Context,
    private val settingsRepo: CoreSettingsRepository,
    secretStore: SecretStore,
    private val conversation: ConversationEngine,
    private val scope: CoroutineScope,
    private val account: DeepSeekChat? = null,
    private val archive: io.sunaro.app.core.session.LiveArchive? = null
) {
    private val audioManager = appContext.getSystemService(android.media.AudioManager::class.java)
    @Volatile private var audioSession: VoiceAudioSession? = null
    internal fun audioRouteChanged() { audioSession?.routeChanged() }
    @Volatile private var speaking: Job? = null
    @Volatile internal var callTool: (suspend (String) -> String?)? = null
    private val toolFeedback = AtomicReference<String?>()

    /** Replay a card through the same focus and barge-in loop. Never feed a receipt to ASR routing. */
    internal fun readCallCard(summary: String) {
        if (!sessionRunning || state.value.paused || state.value.muted || summary.isBlank()) return
        toolFeedback.set(summary)
        capture.cancel()
        speaking?.cancel()
        nativeSpeech.stopPlayback()
    }
    private val pendingPreRoll = PendingPreRoll<VoiceAudioRecorder.Input>(scope)
    private fun voiceConfig(): VoiceConfig {
        val settings = settingsRepo.current()
        val base = settings.voice
        val official = settings.brain.endpoint.trim().trimEnd('/') == "https://api.openai.com/v1"
        return base.routed(account?.isReady() == true, official &&
            cloud.resolveAsrKey(base).isEmpty() && cloud.resolveTtsKey(base).isEmpty())
    }

    private fun effective(cfg: VoiceConfig): VoiceConfig {
        if (cfg.quickReply && cfg.fullDuplex) return cfg
        if (!cfg.smartDuplex) return cfg
        val headphones = runCatching { audioManager.headsets().isNotEmpty() }.getOrDefault(false)
        val aec = runCatching { android.media.audiofx.AcousticEchoCanceler.isAvailable() }.getOrDefault(false)
        return effectiveDuplex(cfg, headphones, aec)
    }
    fun useSmartDuplex() {
        settingsRepo.update { it.copy(voice = it.voice.copy(smartDuplex = true)) }
        _state.update { it.copy(fullDuplex = effective(voiceConfig()).fullDuplex) }
    }

    private val recorder = VoiceAudioRecorder(appContext)
    private val capture = VoiceCapture()
    private val cloud = VoiceCloudClient(secretStore) { settingsRepo.current().brain.endpoint }
    private val nativeSpeech = SunaroNativeSpeech(appContext, communication = true)

    private val _state = MutableStateFlow(
        VoiceLiveState(fullDuplex = voiceConfig().fullDuplex)
    )
    val state: StateFlow<VoiceLiveState> = _state.asStateFlow()
    private val permissionWatch = VoicePermissionWatch()

    /** Re-check permission after returning from system settings or a permission dialog. */
    fun refreshPermission() = permissionWatch.notifyChanged()

    internal fun onRecordPermissionRevoked() {
        capture.cancel()
        pendingPreRoll.clear()
        speaking?.cancel()
        nativeSpeech.stopPlayback()
        _state.update {
            it.copy(
                phase = if (it.paused) VoicePhase.PAUSED else VoicePhase.ERROR,
                assistantTranscript = "",
                micEnergy = 0f,
                statusHint = "需要麦克风权限才能开启实时语音"
            )
        }
        refreshPermission()
    }

    private val sessionJobs = MutableStateFlow<Job?>(null)
    private val sessionJob get() = sessionJobs.value
    internal val runningState = combine(sessionJobs, state) { job, voice ->
        voice.takeIf { job?.isActive == true }
    }
    internal val sessionRunning get() = sessionJob?.isActive == true
    private val sessionLock = Mutex()

    private fun launchSession(sessionId: String = conversation.activeSessionId.value) = scope.launch(CallAudioScope) {
        // A stopped recognizer may still be releasing the shared microphone and player.
        sessionLock.withLock {
            ensureActive()
            val owner = coroutineContext.job
            val switched = launch {
                conversation.activeSessionId.first { it != sessionId }
                owner.cancel()
            }
            try {
                val audio = VoiceAudioSession(appContext, audioManager, _state) {
                    nativeSpeech.stopPlayback()
                    pendingPreRoll.clear()
                }
                audioSession = audio
                audio.run {
                    recorder.resetRoute()
                    try { runConversationLoop(sessionId) } finally { pendingPreRoll.clear() }
                }
            } finally {
                audioSession = null
                pendingPreRoll.clear()
                switched.cancel()
            }
        }
    }

    @Volatile
    private var forceFinalizeFlag: Boolean = false

    internal fun nimSpeechPlan(): LiveSpeechPlan? {
        return LiveSpeechPlan.resolve(effective(voiceConfig()), cloud, account)
    }

    internal fun nimSpeaker(plan: LiveSpeechPlan, allowed: () -> Boolean, callAudio: Boolean = false): LiveSpeech {
        val delegate = CameraSpeech(appContext, plan, cloud, account, null, homeAudio = callAudio, onDeviceOnly = true) {
            allowed() && plan.matches(nimSpeechPlan())
        }
        if (!callAudio) return delegate
        return object : LiveSpeech {
            override val inputActive get() = delegate.inputActive
            override suspend fun listen(level: (Float) -> Unit, partial: (String) -> Unit): String? =
                withContext(CallAudioScope) { delegate.listen(level, partial) }

            override suspend fun listen(level: (Float) -> Unit): String? =
                withContext(CallAudioScope) { delegate.listen(level) }

            override suspend fun speak(text: String, caption: (String) -> Unit, interrupt: () -> Unit) =
                withContext(CallAudioScope) { delegate.speak(text, caption, interrupt) }

            override fun close() = delegate.close()
        }
    }

    internal suspend fun dictate(plan: LiveSpeechPlan, stop: () -> Boolean,
        energy: (Float) -> Unit, processing: () -> Unit): String? {
        check(plan.listenOrigin != null && plan.matches(nimSpeechPlan()))
        val wav = recorder.captureUtterance(plan.config.endPauseMs, energy, stop) ?: return null
        return try {
            currentCoroutineContext().ensureActive()
            check(recorder.hasRecordPermission() && plan.matches(nimSpeechPlan()))
            processing()
            val text = if (plan.config.accountVoice) checkNotNull(account).recognize(wav)
                else cloud.transcribe(wav, plan.config).getOrThrow()
            text.takeIf { recorder.hasRecordPermission() && plan.matches(nimSpeechPlan()) }
        } finally {
            wav.fill(0)
        }
    }

    internal fun visionSpeechPlan(): LiveSpeechPlan? {
        val voice = voiceConfig()
        if (conversation.whale && !voice.accountVoice) return null
        return LiveSpeechPlan.resolve(effective(voice), cloud, account)
    }

    internal fun visionSpeech(plan: LiveSpeechPlan, recording: LiveRecording? = null) =
        CameraSpeech(appContext, plan, cloud, account, recording, homeAudio = true) { plan.matches(visionSpeechPlan()) }

    /** Explicit turn-by-turn fallback. Barge-in is owned by the caller when smart/full duplex is active. */
    internal fun ordinarySpeech(
        plan: LiveSpeechPlan,
        nim: Boolean,
        sharedPreRoll: PendingPreRoll<VoiceAudioRecorder.Input>? = null,
        previewSpeech: Boolean = true,
        current: () -> Boolean
    ) = CameraSpeech(
        appContext, plan, cloud, account, null,
        homeAudio = true,
        onDeviceOnly = nim,
        bargeIn = false,
        sharedPreRoll = sharedPreRoll,
        previewSpeech = previewSpeech
    ) {
        current() && plan.matches(if (nim) nimSpeechPlan() else visionSpeechPlan())
    }

    fun startSession() {
        if (sessionJob?.isActive == true) return
        val duplex = effective(voiceConfig()).fullDuplex
        _state.value = VoiceLiveState(
            phase = VoicePhase.LISTENING, startedAtMs = android.os.SystemClock.elapsedRealtime(),
            fullDuplex = duplex
        )
        startLoop()
    }

    private fun startLoop() {
        val job = launchSession()
        sessionJobs.value = job
        // An earlier microphone owner may finish releasing after the new loop starts.
        job.invokeOnCompletion { sessionJobs.compareAndSet(job, null) }
    }

    /** Keep this chat and its visible text in place when the microphone moves to live vision. */
    internal fun holdForCamera(): Job? {
        toolFeedback.set(null)
        val previous = sessionJob
        previous?.cancel()
        _state.update { it.copy(paused = true).interrupted() }
        capture.cancel()
        pendingPreRoll.clear()
        forceFinalizeFlag = false
        nativeSpeech.releaseAll()
        // sendAndAwaitReply cancels only its own turn. A typed turn may still own the chat.
        return previous
    }

    internal fun returnToVoice(muted: Boolean, paused: Boolean) {
        if (sessionJob?.isActive == true) return
        _state.update { it.backToVoice(muted, paused) }
        if (!paused) startLoop()
    }

    fun stopSession() {
        holdForCamera()
        _state.value = VoiceLiveState(
            phase = VoicePhase.IDLE,
            fullDuplex = voiceConfig().fullDuplex
        )
    }

    fun toggleMute() {
        _state.update { it.toggleMicrophone() }
        if (_state.value.muted) {
            toolFeedback.set(null)
            capture.cancel()
            pendingPreRoll.clear()
        }
    }

    internal fun pauseSession() {
        holdForCamera()
    }

    fun togglePause() {
        if (!_state.value.paused) return pauseSession()
        // Explicit resume always obtains fresh focus, including after a permanent loss.
        holdForCamera()
        returnToVoice(muted = _state.value.muted, paused = false)
    }

    fun toggleFullDuplex() {
        setFullDuplex(!_state.value.fullDuplex)
    }

    fun setFullDuplex(enabled: Boolean) {
        settingsRepo.update { cur -> cur.copy(voice = cur.voice.copy(fullDuplex = enabled, smartDuplex = false)) }
        _state.update { it.copy(fullDuplex = enabled) }
    }

    fun interruptOrFinishListening() {
        val cur = _state.value
        when {
            cur.paused -> togglePause()
            cur.phase == VoicePhase.SPEAKING || cur.phase == VoicePhase.THINKING -> {
                speaking?.cancel()
                pendingPreRoll.clear()
                nativeSpeech.stopPlayback()
                _state.update { it.interrupted() }
            }
            cur.phase == VoicePhase.LISTENING -> {
                forceFinalizeFlag = true
            }
        }
    }

    private suspend fun runConversationLoop(sessionId: String) {
        val feedbackJob = currentCoroutineContext().job
        val feedback = VoiceFeedback(_state, feedbackJob)
        while (kotlin.coroutines.coroutineContext.isActive && conversation.activeSessionId.value == sessionId) {
            try {
                val snapshot = _state.value
                if (snapshot.paused) {
                    pendingPreRoll.clear()
                    _state.update {
                        if (feedbackJob.isActive && it.paused) it.copy(phase = VoicePhase.PAUSED, micEnergy = 0f) else it
                    }
                    return
                }
                if (snapshot.muted) {
                    feedback.update { it.copy(phase = VoicePhase.IDLE, micEnergy = 0f) }
                    state.first { !it.muted || it.paused }
                    continue
                }
                // Capture the revision before checking so a refresh racing this check is never lost.
                val seen = permissionWatch.revision.value
                if (!recorder.hasRecordPermission()) {
                    pendingPreRoll.clear()
                    speaking?.cancel()
                    nativeSpeech.stopPlayback()
                    feedback.update {
                        it.copy(
                            phase = VoicePhase.ERROR,
                            micEnergy = 0f,
                            statusHint = "需要麦克风权限才能开启实时语音"
                        )
                    }
                    permissionWatch.awaitChange(state, seen)
                    continue
                }

                val cfg = effective(voiceConfig())
                if (conversation.whale && (!cfg.accountVoice || account?.isReady() != true)) {
                    feedback.update { it.copy(phase = VoicePhase.ERROR, paused = true,
                        statusHint = appContext.getString(io.sunaro.app.R.string.whale_voice_title)) }
                    continue
                }
                if (cfg.accountVoice && account?.isReady() != true) {
                    feedback.update { it.copy(phase = VoicePhase.ERROR, paused = true, statusHint = "请先登录 DeepSeek 或关闭账号语音") }
                    continue
                }
                forceFinalizeFlag = false
                feedback.update { it.listening(cfg.fullDuplex) }

                val recording = archive?.recording(sessionId)
                val receipt = toolFeedback.getAndSet(null)
                val heardText = receipt ?: capture.listen(
                    allowed = { !_state.value.muted && !_state.value.paused && toolFeedback.get() == null }
                ) { captureAndRecognize(cfg, recording) }
                if (conversation.activeSessionId.value != sessionId) continue
                if (heardText.isNullOrBlank() || _state.value.paused || _state.value.muted) {
                    delay(120L)
                    continue
                }

                coroutineScope {
                    val job = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                        val summary = receipt ?: callTool?.invoke(heardText)
                        ensureActive()
                        if (!_state.value.paused && !_state.value.muted && conversation.activeSessionId.value == sessionId)
                            deliverTurn(sessionId, heardText, cfg, recording.takeIf { summary == null }, summary)
                    }
                    speaking = job
                    feedback.update {
                        it.copy(phase = VoicePhase.THINKING, userTranscript = if (receipt == null) heardText else "",
                            assistantTranscript = "", statusHint = "", micEnergy = 0.26f)
                    }
                    try { job.join() } finally { job.cancel(); speaking = null }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                pendingPreRoll.clear()
                feedback.update {
                    it.copy(
                        phase = VoicePhase.ERROR,
                        micEnergy = 0f,
                        statusHint = t.message?.take(60) ?: "语音通道出现波动，正在恢复"
                    )
                }
                delay(800L)
            }
        }
    }

    private suspend fun captureAndRecognize(cfg: VoiceConfig, recording: LiveRecording?): String? {
        val feedback = VoiceFeedback(_state, currentCoroutineContext().job, microphone = true)
        if (conversation.whale && !cfg.accountVoice) return null
        if (!cfg.accountVoice && cfg.asrVendor == VoiceVendor.SYSTEM_NATIVE) {
            return listenViaSystem().getOrNull()
        }

        if (!cfg.accountVoice && cloud.resolveAsrKey(cfg).isBlank()) {
            pendingPreRoll.clear()
            return if (cfg.autoFallbackSystem) {
                feedback.update { it.copy(statusHint = "未配置云端语音密钥，已自动切换系统听写") }
                listenViaSystem().getOrNull()
            } else {
                feedback.update { it.copy(phase = VoicePhase.ERROR, statusHint = "请先在设置中配置语音或主模型 API 密钥") }
                delay(1200L)
                null
            }
        }

        val initial = pendingPreRoll.take(cfg)
        val wav = try {
            recorder.captureUtterance(
                vadSilenceMs = cfg.endPauseMs,
                onEnergy = { e -> feedback.update { it.copy(micEnergy = e) } },
                forceSendCheck = { forceFinalizeFlag || _state.value.muted || _state.value.paused },
                initialPcm = initial?.pcm,
                runningInput = initial?.input
            )
        } finally {
            initial?.close()
        } ?: run {
            if (!recorder.hasRecordPermission()) onRecordPermissionRevoked()
            return null
        }

        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (_state.value.muted || _state.value.paused) return null

        feedback.update { it.copy(phase = VoicePhase.TRANSCRIBING, micEnergy = 0.22f) }
        if (cfg.accountVoice != voiceConfig().accountVoice) return null
        recording?.sound(wav, "wav", input = true)
        if (cfg.accountVoice) {
            return try {
                checkNotNull(account).recognize(wav)
            } catch (e: CancellationException) { throw e }
            catch (_: NoSpeechDetected) { null }
            catch (_: Exception) {
                feedback.update { it.copy(paused = true, statusHint = "账号听写失败，已暂停，未切换其他服务") }
                null
            }
        }
        val res = cloud.transcribe(wav, cfg)
        return res.getOrElse { err ->
            if (err is NoSpeechDetected) return null
            if (cfg.autoFallbackSystem) {
                feedback.update { it.copy(statusHint = "云端听写暂不可用，已回退系统听写") }
                listenViaSystem().getOrNull()
            } else {
                feedback.update { it.copy(statusHint = err.message ?: "语音识别失败") }
                delay(700L)
                null
            }
        }
    }

    private suspend fun listenViaSystem(): Result<String> {
        pendingPreRoll.clear()
        val feedback = VoiceFeedback(_state, currentCoroutineContext().job, microphone = true)
        val result = nativeSpeech.listenOnce(
            stop = { forceFinalizeFlag || _state.value.muted || _state.value.paused },
            onEnergy = { e -> feedback.update { it.copy(micEnergy = e) } },
            onPartial = { partial -> if (partial.isNotBlank()) feedback.update { it.copy(userTranscript = partial) } }
        )
        result.onFailure { err ->
            feedback.update { it.copy(statusHint = err.message ?: "未听清语音内容",
                paused = it.paused || err.cause is SpeechFailure) }
            delay(350L)
        }
        return result
    }

    internal suspend fun streamSpeech(
        cfg: VoiceConfig,
        updates: kotlinx.coroutines.channels.ReceiveChannel<VoiceText>,
        firstFrame: () -> Unit = {},
        recording: LiveRecording? = null,
        show: (String) -> Unit
    ) {
        require(cfg.ttsVendor == VoiceVendor.DEEPSEEK &&
            cfg.ttsEndpoint.trimEnd('/') == VoiceConfig.DEFAULT_DEEPSEEK_TTS)
        val key = cloud.resolveTtsKey(cfg)
        check(key.isNotBlank())
        streamDeepSeek(cfg, key, updates, firstFrame, show, recording, communication = cfg.fullDuplex)
    }

    private suspend fun deliverTurn(
        sessionId: String, heard: String, cfg: VoiceConfig, recording: LiveRecording?, summary: String?
    ): Unit = coroutineScope {
        val playback = launch {
            val feedback = VoiceFeedback(_state, coroutineContext.job)
            if (cfg.accountVoice != voiceConfig().accountVoice) return@launch
            val key = if (cfg.accountVoice) "" else cloud.resolveTtsKey(cfg)
            val stream = cfg.ttsVendor == VoiceVendor.DEEPSEEK && key.isNotBlank() &&
                cfg.ttsEndpoint.trimEnd('/') == VoiceConfig.DEFAULT_DEEPSEEK_TTS
            val updates = Channel<VoiceText>(1, BufferOverflow.DROP_OLDEST)
            val audible = AtomicBoolean(false)
            fun show(text: String) {
                if (isActive && !_state.value.paused) {
                    audible.set(true)
                    feedback.update { it.copy(phase = VoicePhase.SPEAKING, assistantTranscript = text, micEnergy = 0.52f) }
                }
            }
            val streamFailure = AtomicReference("流式合成未完成")
            val audio = if (stream) async(Dispatchers.IO) {
                try {
                    streamSpeech(cfg, updates, recording = recording, show = ::show)
                    true
                } catch (e: CancellationException) { throw e }
                catch (error: Exception) {
                    if (error is java.net.UnknownHostException) {
                        streamFailure.set("无法解析语音服务域名，请检查网络")
                    }
                    false
                }
            } else null
            // Keep waiting for the written track as a child of playback. TTS can start
            // immediately after the oral answer, including with non-streaming synthesizers.
            val oral = kotlinx.coroutines.CompletableDeferred<String>()
            if (summary != null) oral.complete(summary) else launch {
                val answer = conversation.sendAndAwaitReply(heard, accountVoice = cfg.accountVoice,
                    expectedSessionId = sessionId, spokenReady = { oral.complete(it) }) { partial ->
                    if (stream) updates.trySend(VoiceText(cleanForTts(partial), false))
                }
                oral.complete(answer.orEmpty())
            }
            val reply = oral.await()
            val spoken = cleanForTts(reply)
            if (spoken.isEmpty()) {
                audio?.cancel()
                updates.close()
                if (cfg.accountVoice) feedback.update { it.copy(paused = true, statusHint = "账号未返回可播报内容，已暂停") }
                return@launch
            }
            if (cfg.accountVoice) {
                if (!voiceConfig().accountVoice) return@launch
                try {
                    checkNotNull(account).speakAccount(spoken, cfg.ttsVoice, ::show, recording, communication = cfg.fullDuplex)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    feedback.update { it.copy(paused = true, assistantTranscript = reply, statusHint = "账号播报中断，已保留文字并暂停") }
                }
                return@launch
            }
            updates.trySend(VoiceText(spoken, true))
            updates.close()
            if (audio?.await() == true) return@launch
            if (audible.get()) {
                feedback.update { it.copy(assistantTranscript = reply, statusHint = "播报中断，已保留文字") }
            } else if (stream || cfg.ttsVendor == VoiceVendor.SYSTEM_NATIVE || key.isBlank()) {
                val native = cfg.ttsVendor == VoiceVendor.SYSTEM_NATIVE
                val reason = if (stream) streamFailure.get() else "缺少语音密钥"
                if (native || cfg.autoFallbackSystem) {
                    if (!native) feedback.update { it.copy(statusHint = "$reason，改用系统朗读") }
                    val ok = nativeSpeech.speakWithSystemTts(spoken, cfg.fullDuplex, ::show, recording)
                    feedback.update { it.copy(assistantTranscript = reply,
                        statusHint = if (ok) it.statusHint else "系统朗读不可用，已保留文字") }
                } else {
                    feedback.update { it.copy(assistantTranscript = reply, statusHint = "$reason，已保留文字") }
                }
            } else {
                speakAccordingToVendor(spoken, cfg, recording, ::show)
                if (isActive && !_state.value.paused) feedback.update { it.copy(assistantTranscript = reply) }
            }
        }
        val monitor = launch {
            val feedback = VoiceFeedback(_state, coroutineContext.job, microphone = true)
            if (!cfg.fullDuplex) return@launch
            state.first { it.phase == VoicePhase.SPEAKING && !it.muted }
            if (_state.value.muted) return@launch
            recorder.monitorBargeIn(
                onEnergy = { e -> feedback.update { it.copy(micEnergy = e.coerceAtLeast(0.35f)) } },
                carry = pendingPreRoll,
                onBargeIn = { pcm ->
                    if (isActive && playback.isActive && !_state.value.muted && !_state.value.paused) {
                        pendingPreRoll.store(pcm, cfg)
                        if (!isActive || _state.value.muted || _state.value.paused) pendingPreRoll.clear()
                        playback.cancel()
                        nativeSpeech.stopPlayback()
                        feedback.update { it.interrupted() }
                    } else pcm.fill(0)
                }
            )
        }
        val silence = launch { state.first { it.muted }; monitor.cancel() }
        playback.join()
        silence.cancel()
        monitor.cancelAndJoin()
        VoiceFeedback(_state, coroutineContext.job).update { it.copy(micEnergy = 0f) }
    }

    private suspend fun speakAccordingToVendor(spoken: String, cfg: VoiceConfig, recording: LiveRecording?, show: (String) -> Unit) {
        val feedback = VoiceFeedback(_state, currentCoroutineContext().job)
        var started = false
        val audio = cloud.synthesize(spoken, cfg)
        val failure = audio.fold(
            onSuccess = { (bytes, ext) ->
                recording?.sound(bytes, ext, input = false, text = spoken)
                val result = nativeSpeech.playSynthesizedBytes(bytes, ext) { position, duration ->
                    val caption = captionAt(spoken, position, duration)
                    if (caption.isNotEmpty()) {
                        started = true
                        show(caption)
                    }
                }
                if (result.isSuccess) return
                "云端音频播放异常"
            },
            onFailure = { "云端语音合成异常" }
        )
        if (started || !cfg.autoFallbackSystem) {
            feedback.update { it.copy(statusHint = "$failure，已保留文字") }
            return
        }
        feedback.update { it.copy(statusHint = "$failure，改用系统朗读") }
        if (!nativeSpeech.speakWithSystemTts(spoken, cfg.fullDuplex, show, recording)) {
            feedback.update { it.copy(statusHint = "系统朗读不可用，已保留文字") }
        }
    }

    companion object {
        internal fun effectiveDuplex(cfg: VoiceConfig, headphones: Boolean, aec: Boolean): VoiceConfig =
            if (cfg.smartDuplex) cfg.copy(fullDuplex = headphones || aec || cfg.fullDuplex) else cfg

        private const val TTS_MAX_CHARS = 1500
        private val ACTION_OPENERS = arrayOf(
            "<world_action>",
            "<note_draft>",
            "<gallery_filter>",
            "<memory_story"
        )
        private val ACTION_CLOSERS = arrayOf(
            "</world_action>",
            "</note_draft>",
            "</gallery_filter>",
            "</memory_story>"
        )
        private val MOOD_TAG_REGEX = Regex("</?mood:\\s*[a-zA-Z_]+\\s*>", RegexOption.IGNORE_CASE)
        private val URL_REGEX = Regex("https?://\\S+")
        private val MARKDOWN_CODE_BLOCK = Regex("```[\\s\\S]*?```")
        private val MARKDOWN_SYMBOLS = Regex("[*_`#~>\\[\\]]")
        private val WHITESPACE_RUN = Regex("\\s+")
        // Unicode bidi overrides/isolates, BOM, and C0/C1 control characters (excluding
        // tab/newline/CR which are collapsed as whitespace below).
        private val INVISIBLE_CONTROL_REGEX = Regex(
            "[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F-\\u009F" +
                "\\u061C\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]"
        )

        internal fun cleanForTts(raw: String): String {
            var text = stripActionTags(raw)
            text = text.replace(INVISIBLE_CONTROL_REGEX, " ")
            text = text.replace(MOOD_TAG_REGEX, " ")
            text = stripMarkdownLinks(text)
            text = text.replace(URL_REGEX, " ")
            text = text.replace(MARKDOWN_CODE_BLOCK, " ")
            text = text.replace(MARKDOWN_SYMBOLS, "")
            text = text.replace(WHITESPACE_RUN, " ").trim()
            return safeTruncateTts(text, TTS_MAX_CHARS).trimEnd()
        }

        private fun safeTruncateTts(text: String, max: Int): String {
            if (text.length <= max) return text
            var end = max
            if (end > 0 && text[end - 1].code in 0xD800..0xDBFF && text[end].code in 0xDC00..0xDFFF) {
                end--
            }
            return text.substring(0, end)
        }

        private fun isRegexSpace(c: Char): Boolean =
            c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000B' || c == '\u000C'

        private fun actionOpenEnd(raw: String, index: Int, type: Int): Int {
            val opener = ACTION_OPENERS[type]
            if (!raw.regionMatches(index, opener, 0, opener.length, ignoreCase = true)) return -1
            val after = index + opener.length
            if (type != 3) return after
            if (after >= raw.length) return -1
            val next = raw[after]
            if (next == '>') return after + 1
            if (!isRegexSpace(next)) return -1
            var p = after
            while (p < raw.length && raw[p] != '>') p++
            return if (p < raw.length) p + 1 else NO_GT_FOUND
        }

        private fun indexOfIgnoreCase(text: String, target: String, from: Int): Int {
            val last = text.length - target.length
            var i = if (from < 0) 0 else from
            while (i <= last) {
                if (text.regionMatches(i, target, 0, target.length, ignoreCase = true)) return i
                i++
            }
            return -1
        }

        private const val NO_GT_FOUND = -2

        /** Linear-time equivalent of the lazy action/memory tag regex, immune to quadratic rescanning. */
        private fun stripActionTags(raw: String): String {
            val out = StringBuilder(raw.length)
            val noCloserFrom = IntArray(ACTION_OPENERS.size) { Int.MAX_VALUE }
            // Once a "<memory_story " opener finds no '>' anywhere to the end of input,
            // no later opener can find one either; remember that to keep the scan linear.
            var memoryHasNoGt = false
            var i = 0
            while (i < raw.length) {
                if (raw[i] != '<') {
                    out.append(raw[i])
                    i++
                    continue
                }
                var type = -1
                var openEnd = -1
                for (t in ACTION_OPENERS.indices) {
                    if (t == 3 && memoryHasNoGt) continue
                    val end = actionOpenEnd(raw, i, t)
                    if (end == NO_GT_FOUND) {
                        memoryHasNoGt = true
                        continue
                    }
                    if (end > 0) {
                        type = t
                        openEnd = end
                        break
                    }
                }
                if (type < 0) {
                    out.append(raw[i])
                    i++
                    continue
                }
                if (openEnd >= noCloserFrom[type]) {
                    out.append(raw[i])
                    i++
                    continue
                }
                val close = ACTION_CLOSERS[type]
                val closeStart = indexOfIgnoreCase(raw, close, openEnd)
                if (closeStart < 0) {
                    noCloserFrom[type] = minOf(noCloserFrom[type], openEnd)
                    out.append(raw[i])
                    i++
                    continue
                }
                out.append(' ')
                i = closeStart + close.length
            }
            return out.toString()
        }

        /** Linear-time equivalent of `\\[([^\\]]+)\\]\\([^)]+\\)`, avoiding rescans on unclosed brackets. */
        private fun stripMarkdownLinks(raw: String): String {
            if (raw.indexOf('[') < 0) return raw
            val out = StringBuilder(raw.length)
            var i = 0
            while (i < raw.length) {
                val ch = raw[i]
                if (ch != '[') {
                    out.append(ch)
                    i++
                    continue
                }
                val closeBracket = raw.indexOf(']', i + 1)
                if (closeBracket < 0) {
                    out.append(raw, i, raw.length)
                    break
                }
                if (closeBracket == i + 1) {
                    out.append(ch)
                    i++
                    continue
                }
                if (closeBracket + 1 >= raw.length || raw[closeBracket + 1] != '(') {
                    out.append(raw, i, closeBracket)
                    i = closeBracket
                    continue
                }
                val closeParen = raw.indexOf(')', closeBracket + 2)
                if (closeParen < 0) {
                    out.append(raw, i, raw.length)
                    break
                }
                if (closeParen == closeBracket + 2) {
                    out.append(raw, i, closeParen)
                    i = closeParen
                    continue
                }
                out.append(raw, i + 1, closeBracket)
                i = closeParen + 1
            }
            return out.toString()
        }
    }
}
