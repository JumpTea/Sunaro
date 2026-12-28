// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import android.os.SystemClock
import android.media.AudioManager
import android.media.AudioAttributes
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import io.sunaro.app.ui.theme.*
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.rememberReduceMotion
import kotlinx.coroutines.*
import io.sunaro.app.core.voice.VoiceAudioRecorder
import io.sunaro.app.core.voice.VoiceLiveController
import android.Manifest
import android.speech.tts.TextToSpeech
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal fun NimConversation(vm: SunaroViewModel, connector: ConnectorChat,
    collapsed: Boolean, collapse: (Boolean) -> Unit, record: (String) -> Unit,
    onTool: (String, io.sunaro.app.core.brain.AgentIntent?) -> Unit,
    onEditInText: (String) -> Unit = {}, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val voice = vm.core.voiceLive
    val plan = remember { voice.nimSpeechPlan() }
    val speech = remember { context.preferredSpeech() }
    val callTarget = remember { vm.core.letters.target() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val service = vm.core.letters
    val settings by vm.settings.collectAsStateWithLifecycle()
    val box by service.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val sessions = remember { CallSessionCoordinator(scope) }
    var started by remember { mutableStateOf(false) }
    // Permission granted from this screen refreshes the setup. Freeze it for the whole call.
    var grant by remember { mutableStateOf(settings.letters) }
    var recipientAtStart by remember { mutableStateOf<ProjectRecipient?>(null) }
    LaunchedEffect(settings.letters) { if (!started) grant = settings.letters }
    val recipient = if (started) recipientAtStart else ProjectRecipient.from(grant, service.target())
    var askedMic by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf<Job?>(null) }
    val duplex = plan?.config?.fullDuplex == true
    var captionsOnly by remember { mutableStateOf(false) }
    var connected by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(false) }
    CallRingback(started && !connected, muted)
    val log = remember { NimCallLog() }
    val route = remember { CallRoute(context.getSystemService(AudioManager::class.java)) }
    var routeLabel by remember { mutableStateOf(route.currentLabel()) }
    var routeNote by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(started) {
        if (started) {
            routeLabel = route.currentLabel()
            route.observe { latest -> routeLabel = latest }
        }
    }
    LaunchedEffect(routeNote) {
        val note = routeNote ?: return@LaunchedEffect
        delay(2600)
        if (routeNote == note) routeNote = null
    }
    var elapsed by remember { mutableStateOf("连接中…") }
    val window = LocalWindowInfo.current
    fun now() = SystemClock.elapsedRealtime()
    var status by remember { mutableIntStateOf(0) }
    var granted by remember { mutableStateOf(context.micGranted()) }
    var transcript by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf("") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it && context.micGranted()
        if (!sessions.ended) status = if (granted) 0 else R.string.nim_dictation_denied
        voice.refreshPermission()
    }
    fun finishCall(reason: String? = null) {
        if (!sessions.end()) return
        active = null
        route.release()
        if (started) log.finish(now(), reason)?.let(record)
        close()
    }
    val end by rememberUpdatedState<(String?) -> Unit> { finishCall(it) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE && started) end("切换到后台，通话已结束")
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = context.micGranted()
                voice.refreshPermission()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            if (sessions.end()) {
                route.release()
                if (started) log.finish(now(), "离开通话")?.let(record)
            }
            lifecycle.removeObserver(observer)
        }
    }
    fun allowed() = lifecycle.currentState == Lifecycle.State.RESUMED && window.isWindowFocused &&
        context.micGranted() && !service.state.value.paused && vm.settings.value.letters == grant &&
        recipient != null && recipient.target == callTarget && callTarget == service.target() &&
        plan != null && plan.matches(voice.nimSpeechPlan())
    LaunchedEffect(started, settings.letters, recipient, box.paused, window.isWindowFocused) {
        if (started && (grant != settings.letters || (recipient != null && recipient.target != service.target()))) {
            finishCall("授权已变更，通话已结束")
            return@LaunchedEffect
        }
        if (!started) return@LaunchedEffect
        while (isActive) {
            if (!allowed()) {
                finishCall("通话已中断，请检查权限和应用状态")
                break
            }
            if (log.ready) elapsed = log.duration(now())
            delay(250)
        }
    }
    fun canStartCall() = allowed() && speech.issue == null && speech.component == null
    suspend fun CoroutineScope.callWork(token: Long) {
        active = coroutineContext.job
        var tts: TextToSpeech? = null
        var listener: DictationListener? = null
        var preparingSpeech = true
        try {
            status = R.string.nim_dictation_wait
            if (plan?.speakOrigin == null) {
                val ready = CompletableDeferred<Int>()
                val engine = TextToSpeech(context) { ready.complete(it) }
                tts = engine
                val ttsReady = withTimeoutOrNull(4500) { ready.await() } == TextToSpeech.SUCCESS
                val locale = if (speech.mandarin) java.util.Locale.SIMPLIFIED_CHINESE else java.util.Locale.getDefault()
                val voices = if (!ttsReady) emptyList() else (listOfNotNull(engine.voice, engine.defaultVoice) + engine.voices.orEmpty())
                    .distinctBy { it.name }
                    .filter { !it.isNetworkConnectionRequired && it.locale.language == locale.language }
                    .sortedByDescending { it.locale == locale }
                captionsOnly = voices.none { engine.setVoice(it) == TextToSpeech.SUCCESS }
                if (!captionsOnly) engine.setAudioAttributes(AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build())
            }
            preparingSpeech = false
            while (isActive && allowed()) {
                val heard = CompletableDeferred<Pair<String?, Int?>>()
                listener = DictationListener({
                    if (isActive && allowed()) {
                        status = it
                        if (it == R.string.nim_dictation_listening) {
                            log.connect(now())
                            connected = true
                            elapsed = log.duration(now())
                        }
                    }
                }, { partial ->
                    if (isActive && allowed() && !heard.isCompleted) transcript = partial
                }) { words, issue -> heard.complete(words to issue) }
                listener.start(context, speech)
                val (words, issue) = withTimeout(if (speech.cloud != null) 70000L else 30000L) { heard.await() }
                listener.close()
                listener = null
                if (issue != null || words.isNullOrBlank() || words.length > 600) {
                    status = issue ?: R.string.nim_dictation_failed
                    break
                }
                if (!allowed()) break
                transcript = words
                reply = ""
                status = R.string.nim_dictation_processing
                val assessed = VoiceContinuity.assess(words)
                if (assessed.quality == TranscriptQuality.UNCLEAR) {
                    finishCall("转写不够清晰，已转入文字框供核对")
                    onEditInText(words.trim())
                    break
                }
                val resolved = assessed.text
                transcript = resolved
                val local = io.sunaro.app.core.mail.HomeMailRequest.nim(resolved)
                val direct = connector.localPlan(resolved, local)
                val skill = NimLocalSkill.parse(resolved, vm.worldNodes.value, vm.discovery.value)
                val slotSwitch = connector.pendingSlot != null && !connector.editing && connector.capture == null &&
                    SlotParser.parseSwitchCommand(resolved) != null
                if (slotSwitch || local != null || direct != null || skill != null ||
                    NimLocalSkill.errand(resolved, true) { context.getString(it) } != null) {
                    finishCall(if (assessed.corrected) "已按纠正后的指令转入文字核对" else "已转到聊天中处理")
                    // A speech recognition result cannot approve an existing draft or change a saved rule.
                    if (connector.editing || local?.invalid == true || direct == io.sunaro.app.core.mail.NimPlan.Confirm ||
                        direct is io.sunaro.app.core.mail.NimPlan.Preference ||
                        skill is NimLocalSkill.Routine && skill.command !is RoutineCommand.DryRun &&
                            skill.command != RoutineCommand.OpenPanel && skill.command != RoutineCommand.History ||
                        skill is NimLocalSkill.Memory && skill.command == NimMemoryCommand.REVOKE_SHARING ||
                        skill is NimLocalSkill.Project && skill.command == ContinuityCommand.ReconcileSync
                    ) onEditInText(resolved) else onTool(resolved, null)
                    break
                }
                val safe = connector.modelInput(resolved, local)
                val intent = safe?.let {
                    service.interpret(it, requireNotNull(recipient), connector.capabilities() + connector.turnContext())
                }
                if (!allowed()) break
                if (intent?.plan(connector.rows.size, connector.rows.indexOf(connector.selected)) != null ||
                    intent?.errand(resolved) != null || intent?.tool in setOf(io.sunaro.app.core.brain.AgentTool.AUTHOR,
                        io.sunaro.app.core.brain.AgentTool.CONTENT, io.sunaro.app.core.brain.AgentTool.SUBJECT)) {
                    finishCall("已转到聊天中处理")
                    onTool(resolved, requireNotNull(intent))
                    break
                }
                if (safe != resolved.trim() || connector.privateFollowUp(resolved) || intent == null && connector.editing) {
                    status = R.string.nt_call_failure
                    break
                }
                val answer = withTimeout(90000) {
                    service.voiceAnswer(resolved, grant) { partial ->
                        withContext(Dispatchers.Main.immediate) {
                            if (allowed()) reply = partial
                        }
                    }
                } ?: error("reply")
                if (!allowed()) break
                log.note(words, answer)
                reply = answer
                if (captionsOnly) continue
                status = R.string.nt_speaking
                val finished = CompletableDeferred<Boolean>()
                val spoken = VoiceLiveController.cleanForTts(answer)
                if (spoken.isBlank()) {
                    status = R.string.nt_call_failure
                    break
                }
                val monitor = if (duplex && tts != null) launch {
                    delay(220)
                    if (allowed()) VoiceAudioRecorder(context).monitorBargeIn({}) { finished.complete(false) }
                } else null
                try {
                    withTimeout(120000) {
                        val engine = tts
                        if (engine != null) engine.readAnswer(spoken, finished)
                        else {
                            val output = voice.nimSpeaker(requireNotNull(plan), ::allowed, callAudio = true)
                            try {
                                val playback = launch {
                                    output.speak(spoken, {}) { finished.complete(false) }
                                    finished.complete(true)
                                }
                                if (!finished.await()) playback.cancelAndJoin()
                            } finally {
                                output.close()
                            }
                        }
                    }
                } catch (_: Exception) {
                    ensureActive()
                    captionsOnly = true
                } finally {
                    tts?.stop()
                    monitor?.cancelAndJoin()
                }
                delay(350)
            }
        } catch (_: Exception) {
            ensureActive()
            reply = ""
            status = if (preparingSpeech) R.string.nim_tts_missing else R.string.nt_call_failure
        } finally {
            listener?.close()
            runCatching { tts?.stop() }
            runCatching { tts?.shutdown() }
            if (sessions.sessionFinished(token, coroutineContext.job)) {
                val reason = when (status) {
                    R.string.nim_dictation_empty, R.string.nim_dictation_failed,
                    R.string.nim_dictation_busy, R.string.nim_dictation_language,
                    R.string.nim_mic_silent, R.string.nim_mic_muted, R.string.nim_mic_unavailable,
                    R.string.nim_model_failed, R.string.nim_speech_rejected,
                    R.string.nim_dictation_denied, R.string.nt_call_failure,
                    R.string.nim_speech_probe_failed, R.string.nim_tts_missing, R.string.nim_speech_network,
                    R.string.nim_dictation_unavailable -> context.getString(status)
                    else -> "通话已中断"
                }
                finishCall(reason)
            }
            active = sessions.active
        }
    }
    fun begin() {
        if (speech.issue != null || speech.component != null) return
        if (!started) recipientAtStart = recipient
        val launched = sessions.begin(eligible = ::canStartCall) { token -> callWork(token) }
        if (!launched) return
        started = true
        muted = false
        active = sessions.active
    }
    fun muteCall() {
        if (!started) return
        sessions.mute()
        muted = true
        active = sessions.active
    }
    fun resumeCall() {
        if (!started) return
        val queued = sessions.resume(eligible = ::canStartCall) { token -> callWork(token) }
        if (queued) {
            muted = false
            active = sessions.active
        }
    }
    val resumed by lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(resumed, window.isWindowFocused, granted, recipient, box.paused, grant) {
        if (started || resumed != Lifecycle.State.RESUMED || !window.isWindowFocused || box.paused ||
            callTarget == null || !grant.useConnectedModel || plan == null || speech.issue != null || speech.component != null) return@LaunchedEffect
        if (service.target() != callTarget || !plan.matches(voice.nimSpeechPlan())) {
            status = R.string.nim_speech_changed
            return@LaunchedEffect
        }
        if (!granted) {
            if (!askedMic) {
                askedMic = true
                try { permission.launch(Manifest.permission.RECORD_AUDIO) }
                catch (_: RuntimeException) { status = R.string.nim_dictation_denied }
            }
            return@LaunchedEffect
        }
        if (recipient == null) {
            if (!connecting) {
                connecting = true
                val before = grant
                service.change { old ->
                    if (old == before && service.target() == callTarget)
                        old.allowModel(callTarget.id, System.currentTimeMillis()) else old
                }
            }
            delay(5000)
            if (!started) status = R.string.nt_call_failure
        } else begin()
    }
    fun switchRoute() {
        val result = route.switch()
        routeLabel = result.label
        routeNote = when {
            result.failed -> "音频切换失败，仍为${result.label}"
            result.changed -> "已切换到${result.label}"
            else -> "当前已是${result.label}"
        }
    }
    fun restoreModel() {
        val target = callTarget ?: return
        val before = grant
        service.change { old ->
            if (old == before && service.target() == target)
                old.allowModel(target.id, System.currentTimeMillis()) else old
        }
    }
    val reduceMotion = rememberReduceMotion()
    val palette = rememberCallPalette()
    val fontScale = LocalDensity.current.fontScale
    BackHandler {
        if (started && !collapsed) collapse(true) else finishCall()
    }
    if (collapsed) {
        CollapsedCallPill(palette, muted, connected, elapsed) { collapse(false) }
        return
    }
    val engineLabel = if (started && !captionsOnly) when {
        plan?.listenOrigin != null && plan?.speakOrigin != null -> "云端语音"
        plan?.listenOrigin != null -> "云端听写 · 本机朗读"
        plan?.speakOrigin != null -> "本机听写 · 云端朗读"
        else -> "本机语音"
    } else null
    val setup: CallSetup? = when {
        started -> null
        callTarget == null -> CallSetup.Message(stringResource(R.string.mail_config))
        !grant.useConnectedModel -> CallSetup.RestoreModel
        box.paused -> CallSetup.Message(stringResource(R.string.task_pause_hint))
        plan == null || speech.component != null -> CallSetup.Message(stringResource(R.string.nim_speech_missing))
        speech.issue != null -> CallSetup.Message(stringResource(requireNotNull(speech.issue)))
        !granted && status == R.string.nim_dictation_denied -> CallSetup.RequestMic
        else -> CallSetup.Connecting
    }
    DotCallScreen(
        palette = palette,
        started = started,
        connected = connected,
        muted = muted,
        elapsed = elapsed,
        active = active != null && !muted,
        shape = grant.shape,
        statusText = if (status != 0) stringResource(status) else null,
        engineLabel = engineLabel,
        routeLabel = routeLabel,
        routeNote = routeNote,
        canSwitchRoute = Build.VERSION.SDK_INT >= 31,
        onSwitchRoute = ::switchRoute,
        onCollapse = { collapse(true) },
        onHangUp = { finishCall() },
        onToggleMute = { if (muted) resumeCall() else muteCall() },
        canToggle = !sessions.ended,
        reduceMotion = reduceMotion,
        fontScale = fontScale,
        captionsNotice = if (started && captionsOnly) "朗读暂不可用，回复将以文字显示" else null,
        transcript = transcript,
        reply = reply,
        setup = setup,
        onRestoreModel = ::restoreModel,
        onRequestMic = {
            try { permission.launch(Manifest.permission.RECORD_AUDIO) }
            catch (_: RuntimeException) { status = R.string.nim_dictation_denied }
        },
        onEditText = {
            val text = transcript
            finishCall("已转入文字核对")
            if (text.isNotBlank()) onEditInText(text)
        },
        onClose = { finishCall() }
    )
}
