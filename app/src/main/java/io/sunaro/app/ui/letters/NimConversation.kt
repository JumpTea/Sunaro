// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import android.os.SystemClock
import android.media.AudioManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.rememberReduceMotion
import kotlinx.coroutines.*
import io.sunaro.app.core.voice.*
import io.sunaro.app.core.desk.DeskLaunchContract
import io.sunaro.app.core.surface.IslandActivityKind
import io.sunaro.app.ui.island.IslandCallActions
import io.sunaro.app.ui.island.PublishIslandCall
import io.sunaro.app.core.hub.AndroidContextPort
import io.sunaro.app.ui.vision.NimVideoCall
import io.sunaro.app.ui.vision.CameraNotice
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.Manifest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal fun NimConversation(vm: SunaroViewModel, connector: ConnectorChat,
    collapsed: Boolean, collapse: (Boolean) -> Unit, record: (String) -> Unit,
    onEditInText: (String) -> Unit, videoRequested: Boolean, videoRequestConsumed: () -> Unit = {}, close: () -> Unit,
    videoLayer: @Composable (NimVideoCall?, Boolean, () -> Unit, () -> Unit) -> Unit) {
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
    val tools = remember(vm) { LiveCallCapabilityRouter(vm.core, AndroidContextPort(context)) }
    val cache = remember { LiveCallSessionCache() }
    var card by remember { mutableStateOf<LiveCallActionCard?>(null) }
    var drawer by remember { mutableStateOf(false) }
    var toolJob by remember { mutableStateOf<Job?>(null) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var video by remember { mutableStateOf<NimVideoCall?>(null) }
    var switching by remember { mutableStateOf(false) }
    var explain by remember { mutableStateOf(false) }
    var requestPermission by remember { mutableStateOf(false) }
    var askingCamera by remember { mutableStateOf(false) }
    var cameraDenied by remember { mutableStateOf(false) }
    var openCamera by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(false) }
    // Permission granted from this screen refreshes the setup. Freeze it for the whole call.
    var grant by remember { mutableStateOf(settings.letters) }
    var recipientAtStart by remember { mutableStateOf<ProjectRecipient?>(null) }
    LaunchedEffect(settings.letters) { if (!started) grant = settings.letters }
    val recipient = if (started) recipientAtStart else ProjectRecipient.from(grant, service.target())
    var askedMic by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf<Job?>(null) }
    var captionsOnly by remember { mutableStateOf(false) }
    var connected by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(false) }
    var energy by remember { mutableFloatStateOf(0f) }
    CallRingback(started && !connected && !switching && video == null, muted)
    val log = remember { NimCallLog() }
    val audio = remember { context.getSystemService(AudioManager::class.java) }
    val focus = remember { CallAudioFocus(audio) }
    val route = remember { CallRoute(audio) }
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
    var elapsed by remember { mutableStateOf(uiString(R.string.ui_nim_conversation_connecting)) }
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
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!sessions.ended && askingCamera) {
            askingCamera = false
            openCamera = ok
            cameraDenied = !ok
            explain = !ok
        }
    }
    fun clearTools(switchingLens: Boolean = false) {
        toolJob?.cancel()
        if (!switchingLens) cache.clear()
        toolJob = null
        card = null
        drawer = false
    }
    fun finishCall(reason: String? = null) {
        if (!sessions.end()) return
        vm.core.liveIsland.clear("nim_call")
        vm.core.liveIsland.clear("nim_video")
        clearTools()
        video = null
        active = null
        focus.release()
        route.release()
        if (started) log.finish(now(), reason)?.let(record)
        close()
    }
    val end by rememberUpdatedState<(String?) -> Unit> { finishCall(it) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            // A system camera request is launched only after the microphone has been released.
            if (started && (event == Lifecycle.Event.ON_STOP ||
                    event == Lifecycle.Event.ON_PAUSE && !askingCamera)) {
                end(uiString(R.string.ui_nim_conversation_app_background_call_ended))
            }
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = context.micGranted()
                voice.refreshPermission()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            if (sessions.end()) {
                clearTools()
                focus.release()
                route.release()
                if (started) log.finish(now(), uiString(R.string.ui_nim_conversation_leave_call))?.let(record)
            }
            lifecycle.removeObserver(observer)
        }
    }
    fun allowed() = !sessions.ended && lifecycle.currentState == Lifecycle.State.RESUMED &&
        window.isWindowFocused &&
        context.micGranted() && !service.state.value.paused && vm.settings.value.letters == grant &&
        recipient != null && recipient.target == callTarget && callTarget == service.target() &&
        plan != null && plan.matches(voice.nimSpeechPlan())
    LaunchedEffect(started, settings.letters, recipient, box.paused, window.isWindowFocused) {
        if (started && (grant != settings.letters || (recipient != null && recipient.target != service.target()))) {
            finishCall(uiString(R.string.ui_nim_conversation_access_changed_call_ended))
            return@LaunchedEffect
        }
        if (!started) return@LaunchedEffect
        while (isActive) {
            if (!switching && !allowed()) {
                finishCall(uiString(R.string.ui_nim_conversation_call_interrupted_check_permissions_app))
                break
            }
            if (log.ready) elapsed = log.duration(now())
            delay(250)
        }
    }
    fun canStartCall() = allowed() && speech.issue == null && speech.component == null &&
        focus.acquire { end(uiString(R.string.voice_focus_lost)) }
    // Neither a speech transcript nor a model's intent can approve a draft or change a rule.
    suspend fun answerForVoice(words: String): String? {
        transcript = words
        reply = ""
        status = R.string.nim_dictation_processing
        fun show(review: LiveCallActionCard): String {
            card = review
            collapse(false)
            return review.spokenSummary
        }
        val assessed = VoiceContinuity.assess(words)
        if (assessed.quality == TranscriptQuality.UNCLEAR) return show(tools.reviewInText(words))
        val resolved = assessed.text
        transcript = resolved
        val result = tools.routeInCall(words, cache, LiveCallModality.VOICE)
        currentCoroutineContext().ensureActive()
        if (!allowed()) return null
        if (result != null) return show(result)
        val local = io.sunaro.app.core.mail.HomeMailRequest.nim(resolved)
        if (local != null || connector.localPlan(resolved, local) != null ||
            NimLocalSkill.parse(resolved, vm.worldNodes.value, vm.discovery.value) != null ||
            connector.pendingSlot != null && SlotParser.parseSwitchCommand(resolved) != null ||
            NimLocalSkill.errand(resolved, true) { context.getString(it) } != null ||
            connector.editing || connector.privateFollowUp(resolved)) return show(tools.reviewInText(resolved))
        val safe = connector.modelInput(resolved, local)
        if (safe != resolved.trim()) return show(tools.reviewInText(resolved))
        val intent = service.interpret(safe, requireNotNull(recipient), connector.capabilities() + connector.turnContext())
        if (!allowed()) return null
        if (intent?.plan(connector.rows.size, connector.rows.indexOf(connector.selected)) != null ||
            intent?.errand(resolved) != null || intent?.tool in setOf(io.sunaro.app.core.brain.AgentTool.AUTHOR,
                io.sunaro.app.core.brain.AgentTool.CONTENT, io.sunaro.app.core.brain.AgentTool.SUBJECT)) {
            return show(tools.reviewInText(resolved))
        }
        val answer = withTimeout(90000) {
            service.voiceAnswer(resolved, grant) { partial ->
                withContext(Dispatchers.Main.immediate) { if (allowed()) reply = partial }
            }
        } ?: return null
        if (!allowed()) return null
        log.note(words, answer)
        return answer
    }
    val callAudio = NimCallAudio(context, voice, plan, speech, ::allowed, status = {
        status = it
        if (it == R.string.nim_dictation_listening) {
            if (!log.ready) startedAt = now()
            log.connect(startedAt)
            connected = true
            elapsed = log.duration(now())
        }
    }, partial = { transcript = it }, reply = { reply = it }, captions = { captionsOnly = it },
        level = { energy = it }, answer = ::answerForVoice)
    suspend fun CoroutineScope.callWork(token: Long, feedback: String? = null) {
        active = coroutineContext.job
        try {
            callAudio.run(feedback)
        } finally {
            if (sessions.sessionFinished(token, coroutineContext.job)) {
                val reason = when (status) {
                    R.string.nim_dictation_empty, R.string.nim_dictation_failed,
                    R.string.nim_dictation_busy, R.string.nim_dictation_language,
                    R.string.nim_mic_silent, R.string.nim_mic_muted, R.string.nim_mic_unavailable,
                    R.string.nim_model_failed, R.string.nim_speech_rejected,
                    R.string.nim_dictation_denied, R.string.nt_call_failure,
                    R.string.nim_speech_probe_failed, R.string.nim_tts_missing, R.string.nim_speech_network,
                    R.string.nim_dictation_unavailable -> context.getString(status)
                    else -> uiString(R.string.ui_nim_conversation_call_interrupted)
                }
                end(reason)
            }
            active = sessions.active
        }
    }
    fun begin() {
        if (speech.issue != null || speech.component != null) return
        if (!started) recipientAtStart = recipient
        val launched = sessions.begin(eligible = ::canStartCall) { token -> callWork(token) }
        if (!launched) { status = R.string.nt_call_failure; return }
        started = true
        muted = false
        active = sessions.active
    }
    fun muteCall() {
        if (!started || switching) return
        sessions.mute()
        muted = true
        active = sessions.active
    }
    fun resumeCall(feedback: String? = null) {
        if (!started || switching || video != null) return
        val queued = sessions.resume(eligible = ::canStartCall) { token -> callWork(token, feedback) }
        if (queued) {
            muted = false
            active = sessions.active
        }
    }
    fun fromCard(command: String? = null, feedback: String? = null) {
        if (!allowed() || switching || video != null) return
        toolJob?.cancel()
        sessions.mute()
        active = null
        toolJob = scope.launch {
            sessions.awaitRelease()
            if (!allowed()) return@launch
            val summary = if (command == null) feedback else {
                transcript = command
                status = R.string.ui_omni_running
                val next = tools.routeInCall(command, cache, LiveCallModality.VOICE) ?: tools.reviewInText(command)
                ensureActive()
                if (!allowed()) return@launch
                card = next
                next.spokenSummary
            }
            reply = summary.orEmpty()
            if (!muted) resumeCall(summary)
        }
    }
    fun requestVideo() {
        if (switching || !allowed()) return
        switching = true
        sessions.mute()
        active = null
        clearTools(switchingLens = true)
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PERMISSION_GRANTED) openCamera = true
        else explain = true
    }
    val resumed by lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(switching, openCamera, explain, askingCamera, resumed, window.isWindowFocused, requestPermission) {
        if (!switching || explain || askingCamera || resumed != Lifecycle.State.RESUMED || !window.isWindowFocused)
            return@LaunchedEffect
        sessions.awaitRelease()
        if (!allowed()) return@LaunchedEffect finishCall()
        if (requestPermission) {
            requestPermission = false
            askingCamera = true
            try { cameraPermission.launch(Manifest.permission.CAMERA) }
            catch (_: RuntimeException) { askingCamera = false; cameraDenied = true; explain = true }
            return@LaunchedEffect
        }
        if (openCamera && context.checkSelfPermission(Manifest.permission.CAMERA) == PERMISSION_GRANTED) {
            if (!log.ready) {
                startedAt = now()
                log.connect(startedAt)
                connected = true
            }
            video = NimVideoCall(startedAt, cache, ::allowed) { muted = it }
        }
        openCamera = false
        switching = false
        if (video == null && !muted) resumeCall()
    }
    LaunchedEffect(started, videoRequested) {
        if (started && videoRequested) {
            requestVideo()
            videoRequestConsumed()
        }
    }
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
            result.failed -> uiString(R.string.ui_nim_conversation_audio_switch_failed_still_using, result.label)
            result.changed -> uiString(R.string.ui_nim_conversation_switched, result.label)
            else -> uiString(R.string.ui_nim_conversation_already_using, result.label)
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
        when {
            drawer -> drawer = false
            card != null -> card = null
            started && !collapsed -> collapse(true)
            else -> finishCall()
        }
    }
    if (started && video == null && !sessions.ended) {
        val label = when {
            muted -> R.string.ui_dot_call_chrome_microphone_muted
            !connected -> R.string.ui_dot_call_chrome_connecting_2
            status == R.string.nim_dictation_listening -> R.string.live_listening
            status != 0 -> status
            else -> R.string.ui_omni_running
        }
        PublishIslandCall(vm.core.liveIsland, "nim_call", IslandActivityKind.VOICE_CALL,
            DeskLaunchContract.TARGET_LETTERS, stringResource(label), startedAt, muted, energy,
            IslandCallActions(
                expand = { collapse(false) },
                camera = if (switching) null else ({ collapse(false); requestVideo() }),
                mute = if (switching) null else ({ if (muted) resumeCall() else muteCall() }),
                end = { finishCall() }
            ))
    }
    if (collapsed) {
        if (!settings.dynamicIslandEnabled || !started) {
            CollapsedCallPill(palette, muted, connected, elapsed) { collapse(false) }
        }
        return
    }
    val engineLabel = if (started && !captionsOnly) when {
        plan?.listenOrigin != null && plan?.speakOrigin != null -> uiString(R.string.ui_nim_conversation_cloud_voice)
        plan?.listenOrigin != null -> uiString(R.string.ui_nim_conversation_cloud_dictation_local_playback)
        plan?.speakOrigin != null -> uiString(R.string.ui_nim_conversation_local_dictation_cloud_playback)
        else -> uiString(R.string.ui_nim_conversation_local_voice)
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
    fun edit(text: String) {
        finishCall(uiString(R.string.ui_nim_conversation_moved_text_review))
        if (text.isNotBlank()) onEditInText(text)
    }
    val overlay: (@Composable () -> Unit)? = card?.let { current ->
        {
            LiveCallCardOverlay(vm, current, vm.core.mailAccounts, cache, onDismiss = { card = null },
                onTrigger = { fromCard(command = it) }, onEditInText = ::edit,
                onSpokenFeedback = { fromCard(feedback = it) })
        }
    }
    if (video == null) DotCallScreen(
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
        captionsNotice = if (started && captionsOnly) uiString(R.string.ui_nim_conversation_speech_unavailable_replies_will_appear) else null,
        transcript = transcript,
        reply = reply,
        setup = setup,
        onRestoreModel = ::restoreModel,
        onRequestMic = {
            try { permission.launch(Manifest.permission.RECORD_AUDIO) }
            catch (_: RuntimeException) { status = R.string.nim_dictation_denied }
        },
        onEditText = { edit(transcript) },
        onClose = { finishCall() },
        onOpenVideo = ::requestVideo, onTools = { drawer = true }, overlay = overlay
    )
    if (drawer) LiveCallToolDrawer({ drawer = false }) { fromCard(command = it) }
    if (explain) CameraNotice(cameraDenied, onOpen = {
        requestPermission = true
        explain = false
    }, dismiss = { explain = false })
    videoLayer(video, muted, {
        video = null
        if (!muted) resumeCall()
    }, { finishCall() })
}
