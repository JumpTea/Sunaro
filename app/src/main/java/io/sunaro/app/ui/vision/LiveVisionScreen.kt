// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.vision

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.provider.Settings
import android.view.TextureView
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ImageAttachment
import io.sunaro.app.core.brain.isTemporaryChat
import io.sunaro.app.core.session.LiveMediaRef
import io.sunaro.app.core.session.LiveRecording
import io.sunaro.app.core.vision.*
import io.sunaro.app.core.hub.AndroidContextPort
import io.sunaro.app.core.desk.DeskLaunchContract
import io.sunaro.app.core.surface.IslandActivityKind
import io.sunaro.app.ui.island.IslandCallActions
import io.sunaro.app.ui.island.PublishIslandCall
import io.sunaro.app.core.voice.*
import io.sunaro.app.ui.letters.CallAudioFocus
import io.sunaro.app.ui.letters.LiveCallCardOverlay
import io.sunaro.app.ui.letters.LiveCallToolDrawer
import io.sunaro.app.ui.panels.VisionBrainSettingsSection
import io.sunaro.app.ui.shell.SunaroViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Nim owns its own speech grant, mute state and call clock. It never writes into Home history. */
internal class NimVideoCall(
    val startedAt: Long,
    val mailCache: LiveCallSessionCache,
    val allowed: () -> Boolean,
    val returnMuted: (Boolean) -> Unit
)

/** One camera generation owns the microphone and a frozen model route until pause or close. */
private class LensState(
    private val vm: SunaroViewModel,
    private val router: BrainRouter,
    private val context: Context,
    private val scope: CoroutineScope,
    private val makeSpeech: (LiveSpeechPlan, LiveRecording?) -> LiveSpeech,
    preferVoice: Boolean,
    private val nim: NimVideoCall?,
    private val voiceCache: LiveCallSessionCache?
) {
    var foreground by mutableStateOf(false)
    var opened by mutableStateOf(true)
    var ready by mutableStateOf(false)
    var front by mutableStateOf(false)
    var canFlip by mutableStateOf(false)
    var generation by mutableIntStateOf(0)
    var blockedMic by mutableStateOf(false)
    var fault by mutableStateOf<LiveFault?>(null)
    var voice by mutableStateOf(preferVoice)
    var needsModel by mutableStateOf(false)
    var voiceUnavailable by mutableStateOf(false)
    var compare by mutableStateOf<Pair<ImageAttachment, String>?>(null)
    var settings by mutableStateOf(false)
    var run by mutableStateOf<LiveVisionSession?>(null)
    var previousRequests by mutableIntStateOf(0)
    var held by mutableStateOf(false)
    var picking by mutableStateOf(false)
    var reference by mutableStateOf<LiveMediaRef?>(null)
    private val session = vm.activeSessionId.value
    val temporary = nim != null || session.isTemporaryChat || vm.core.conversation.isolated
    val toolsEnabled = nim != null || !temporary
    val cache = LiveCallSessionCache()
    private val tools = LiveCallCapabilityRouter(vm.core, AndroidContextPort(context.applicationContext))
    val startedAt = nim?.startedAt ?: vm.core.voiceLive.state.value.startedAtMs.takeIf { it > 0 }
        ?: SystemClock.elapsedRealtime()
    private var originalJob: Job? = null
    private var originallyPaused = false
    private var returnMuted = !preferVoice
    var camera by mutableStateOf<LiveCamera?>(null)
        private set
    private val audio get() = vm.core.voiceLive
    private val focus = CallAudioFocus(context.getSystemService(android.media.AudioManager::class.java))

    fun cameraAllowed() = context.checkSelfPermission(Manifest.permission.CAMERA) == PERMISSION_GRANTED
    fun micAllowed() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PERMISSION_GRANTED

    fun preview() {
        release()
        opened = cameraAllowed()
        fault = if (opened) null else LiveFault.CAMERA
    }

    fun flip() {
        if (!ready || !canFlip || !foreground || !opened) return
        // Only the preview surface changes. The conversation, microphone and caption stay in place.
        generation++
        front = !front
        ready = false
        canFlip = false
        camera?.close()
        camera = null
        run?.setFrozen(false)
        run?.focus?.select(null, automatic = true)
    }

    private fun holdVoice() {
        if (held || nim != null) return
        originallyPaused = audio.state.value.paused
        returnMuted = audio.state.value.muted
        held = true
        originalJob = audio.holdForCamera()
    }

    private fun release() {
        generation++
        needsModel = false
        voiceUnavailable = false
        compare = null
        run?.let {
            if (voice && it.status.value.phase != LivePhase.ENDED) {
                voice = !it.status.value.muted
                returnMuted = !voice
            }
            previousRequests = it.status.value.requests
            it.close()
        }
        run = null
        focus.release()
        cache.clear()
        camera?.close()
        camera = null
        ready = false
        canFlip = false
    }

    fun pause(error: LiveFault? = null) {
        holdVoice()
        release()
        opened = false
        fault = error
    }

    private var returning = false

    fun backToVoice(then: () -> Unit) {
        if (returning) return
        returning = true
        val previous = run
        if (toolsEnabled && previous != null && voiceCache != null) cache.moveMailTo(voiceCache)
        opened = false
        release()
        scope.launch {
            previous?.awaitRelease()
            returning = false
            if (!foreground) return@launch
            nim?.returnMuted?.invoke(returnMuted)
            if (held && micAllowed()) audio.returnToVoice(muted = returnMuted, paused = originallyPaused)
            held = false
            then()
        }
    }

    fun attach(view: TextureView, id: Int) {
        if (!foreground || !opened || id != generation) return
        val controller = LiveCamera(view, front, { facing, available ->
            if (id != generation) return@LiveCamera
            front = facing
            canFlip = available
            ready = true
        }, { frame, now ->
            if (foreground && id == generation && originalJob?.isCompleted != false) run?.onFrame(frame, now)
        }, { if (id == generation) pause(LiveFault.CAMERA) })
        camera = controller
        controller.attach()
    }

    suspend fun start(id: Int) {
        if (!ready || !foreground || run != null || id != generation) return
        holdVoice()
        originalJob?.join()
        fun speechPlan() = if (nim != null) audio.nimSpeechPlan() else audio.visionSpeechPlan()
        val (destination, available) = withContext(Dispatchers.IO) {
            router.visionTarget() to speechPlan()
        }
        if (!ready || !foreground || run != null || id != generation) return
        when (liveEntry(cameraAllowed(), destination, vm.core.conversation.whale)) {
            LiveEntry.PERMISSION -> return pause(LiveFault.CAMERA)
            LiveEntry.MODEL -> {
                needsModel = true
                return
            }
            LiveEntry.START -> Unit
        }
        val target = requireNotNull(destination)
        val startMuted = !voice
        val plan = available?.takeIf { micAllowed() && (nim != null || focus.acquire { pause() }) }
        val saveMedia = vm.settings.value.saveLiveMedia
        val memory = vm.settings.value.access.shares("MAIN")
        fun allowed() = foreground && cameraAllowed() && session == vm.activeSessionId.value &&
            (nim?.allowed?.invoke() != false) &&
            (!vm.core.conversation.whale || (target.isAccount && plan?.config?.accountVoice != false)) &&
            vm.settings.value.saveLiveMedia == saveMedia && memory == vm.settings.value.access.shares("MAIN") &&
            (plan == null || (micAllowed() && plan.matches(speechPlan())))
        if (!allowed() || !target.matches(router.visionTarget())) {
            pause(LiveFault.DESTINATION)
            return
        }
        voiceUnavailable = plan == null && micAllowed()
        voice = plan != null
        previousRequests = 0
        val record = if (nim == null) vm.core.liveArchive.recording(session) else null
        val intercept: suspend (String, String?) -> LiveCallActionCard? = { words, observation ->
            tools.routeInCall(words, cache, LiveCallModality.VIDEO, observation)
        }
        if (toolsEnabled && voiceCache != null) voiceCache.moveMailTo(cache)
        val active = LiveVisionSession(
            scope, router, target, plan?.let { makeSpeech(it, record) },
            conversation = vm.core.conversation.takeIf { nim == null }, recording = record, compare = compare,
            onToolIntercept = intercept.takeIf { toolsEnabled }, stillAllowed = ::allowed
        )
        if (startMuted && plan != null) active.toggleMute()
        compare = null
        run = active
        scope.launch {
            val ended = active.status.first { it.phase == LivePhase.ENDED }
            if (run === active && ended.fault != null) pause(ended.fault)
        }
    }

    fun chooseHistory() {
        if (temporary || !foreground) return
        pause()
        picking = true
    }

    fun leaveHistory(item: LiveMediaRef?) {
        picking = false
        if (!foreground) return
        reference = item
        if (item == null) preview()
    }

    fun resumeWith(item: Pair<ImageAttachment, String>?) {
        reference = null
        if (foreground) {
            preview()
            compare = item
        }
    }

    fun dispose() = release()
}

@Composable
internal fun CameraConversation(
    vm: SunaroViewModel, preferVoice: Boolean, onVoiceMic: () -> Unit, onCloseCamera: () -> Unit,
    onEnd: () -> Unit, router: BrainRouter = vm.core.brain,
    makeSpeech: (LiveSpeechPlan, LiveRecording?) -> LiveSpeech = vm.core.voiceLive::visionSpeech,
    captions: Boolean = true, onCaptions: ((Boolean) -> Unit)? = null,
    onMinimize: (() -> Unit)? = null, onEditInText: ((String) -> Unit)? = null,
    nim: NimVideoCall? = null, voiceCache: LiveCallSessionCache? = nim?.mailCache
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { LensState(vm, router, context, scope, makeSpeech, preferVoice, nim, voiceCache) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(state.generation, state.foreground, state.ready) {
        state.start(state.generation)
    }
    var localCaptions by remember { mutableStateOf(captions) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> state.foreground = true
                Lifecycle.Event.ON_PAUSE -> {
                    state.foreground = false
                    state.reference = null
                    state.pause()
                }
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            state.dispose()
        }
    }
    val micGrant = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        state.blockedMic = !granted
        state.preview()
        state.voice = granted
    }
    val openSettings = {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
    }
    val configure = {
        state.pause()
        state.settings = true
    }
    fun cameraOff() {
        state.backToVoice(onCloseCamera)
    }
    BackHandler(onBack = ::cameraOff)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize()) {
            if (state.opened && state.foreground) {
                val generation = state.generation
                key(generation) {
                    AndroidView(
                        factory = { parent -> TextureView(parent).also { state.attach(it, generation) } },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
            val session = state.run
            val status = session?.status?.collectAsStateWithLifecycle()?.value
            val activeCard = session?.activeCard?.collectAsStateWithLifecycle()?.value
            var drawer by remember(session) { mutableStateOf(false) }
            fun endCall() {
                state.dispose()
                onEnd()
            }
            if (state.foreground && state.opened && session != null && status != null && status.phase != LivePhase.ENDED) {
                val label = when (status.phase) {
                    LivePhase.TOOL_RUNNING -> R.string.ui_island_tool
                    LivePhase.LISTENING -> R.string.live_listening
                    LivePhase.ANSWERING, LivePhase.SPEAKING -> R.string.live_answering
                    else -> if (status.muted) R.string.ui_dot_call_chrome_microphone_muted else R.string.live_vision
                }
                PublishIslandCall(vm.core.liveIsland, if (nim == null) "home_video" else "nim_video",
                    IslandActivityKind.VIDEO_CALL,
                    if (nim == null) DeskLaunchContract.TARGET_HOME else DeskLaunchContract.TARGET_LETTERS,
                    stringResource(label), state.startedAt, status.muted, status.level,
                    IslandCallActions(
                        expand = { drawer = false },
                        camera = ::cameraOff, mute = if (state.voice) session::toggleMute else null, end = ::endCall
                    ))
            }
            var editRequest by remember(session) { mutableStateOf<String?>(null) }
            val conversion = remember(session) { VisionConversionState() }
            val latest = status?.observation.orEmpty()
            val camera = state.camera
            if (camera != null && camera.frozen) Canvas(Modifier.fillMaxSize()) { camera.drawFrozen(this) }
            if (session != null) FocusOverlay(session.focus)
            val card: (@Composable () -> Unit)? = if (activeCard == null) null else {
                {
                    LiveCallCardOverlay(vm, activeCard, vm.core.mailAccounts, state.cache,
                        onDismiss = session::dismissCard, onTrigger = { session.ask(it) },
                        onEditInText = { text ->
                            session.dismissCard()
                            if (onEditInText != null) {
                                state.backToVoice { onEditInText(text) }
                            } else editRequest = text
                        }, onSpokenFeedback = session::speakFeedback)
                }
            }
            BackHandler(activeCard != null && !drawer) { session?.dismissCard() }
            LensControls(
                state.ready, state.front, state.canFlip, status, session, camera, paused = !state.opened,
                card = card, editRequest = editRequest, consumeEdit = { editRequest = null }, startedAt = state.startedAt,
                tools = if (state.toolsEnabled) ({ drawer = true }) else null,
                onMinimize = onMinimize?.let { minimize -> { state.backToVoice(minimize) } },
                needsModel = state.needsModel, configure = configure,
                captions = if (onCaptions == null) localCaptions else captions,
                onCaptions = onCaptions ?: { localCaptions = it },
                flip = state::flip,
                mute = {
                    when {
                        !state.opened -> state.preview()
                        session != null && state.voice -> session.toggleMute()
                        !state.micAllowed() && state.blockedMic -> openSettings()
                        !state.micAllowed() -> micGrant.launch(Manifest.permission.RECORD_AUDIO)
                        session == null && !state.held -> onVoiceMic()
                        else -> {
                            state.preview()
                            state.voice = true
                        }
                    }
                },
                history = if (!state.temporary) state::chooseHistory else null,
                warning = {
                    if (nim == null) LiveStorageNotice(vm)
                    if (state.voiceUnavailable) {
                        androidx.compose.material3.Text(stringResource(R.string.live_voice_unavailable))
                    }
                    if (state.blockedMic && !state.micAllowed()) {
                        androidx.compose.material3.TextButton(onClick = openSettings) {
                            androidx.compose.material3.Text(stringResource(R.string.live_mic_denied))
                        }
                    }
                },
                conversions = {
                    if (latest.isNotBlank()) CallConversionStrip(latest, conversion)
                },
                cameraOff = ::cameraOff,
                pause = { if (state.opened) state.pause() else state.preview() },
                end = ::endCall
            ) {
                LensPaused(state.fault, state.previousRequests, openSettings, configure)
            }
            if (drawer && session != null) LiveCallToolDrawer({ drawer = false }) { command ->
                session.ask(command)
            }
            VisionConversionDialog(vm, conversion, inCall = true)
            state.reference?.let { item ->
                HistoryComparison(vm, item, state::resumeWith) { state.resumeWith(null) }
            }
        }
    }
    if (state.picking) {
        LiveHistory(vm, close = { state.leaveHistory(null) }, pick = { state.leaveHistory(it) })
    }
    if (state.settings) {
        val dismiss = {
            state.settings = false
            if (state.foreground) state.preview()
        }
        CallReviewPanel(stringResource(R.string.section_vision_brain), dismiss) {
            VisionBrainSettingsSection(vm, standalone = true)
            androidx.compose.material3.TextButton(dismiss) {
                androidx.compose.material3.Text(stringResource(R.string.action_close))
            }
        }
    }
}
