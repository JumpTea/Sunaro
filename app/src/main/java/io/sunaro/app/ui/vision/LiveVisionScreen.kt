// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.vision

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.provider.Settings
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
import io.sunaro.app.core.voice.LiveSpeechPlan
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.panels.VisionBrainSettingsSection
import io.sunaro.app.ui.shell.SunaroViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** One camera generation owns the microphone and a frozen model route until pause or close. */
private class LensState(
    private val vm: SunaroViewModel,
    private val router: BrainRouter,
    private val context: Context,
    private val scope: CoroutineScope,
    private val makeSpeech: (LiveSpeechPlan, LiveRecording?) -> LiveSpeech,
    preferVoice: Boolean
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
    val temporary = session.isTemporaryChat || vm.core.conversation.isolated
    private var originalJob: Job? = null
    private var originallyPaused = false
    private var returnMuted = false
    private var camera: LiveCamera? = null
    private val audio get() = vm.core.voiceLive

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
        run?.focus?.select(null, automatic = true)
    }

    private fun holdVoice() {
        if (held) return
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

    fun backToVoice() {
        val paused = originallyPaused || !foreground
        release()
        if (held && micAllowed()) audio.returnToVoice(muted = returnMuted, paused = paused)
        held = false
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
        val (destination, available) = withContext(Dispatchers.IO) {
            router.visionTarget() to audio.visionSpeechPlan()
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
        val plan = available.takeIf { micAllowed() }
        val saveMedia = vm.settings.value.saveLiveMedia
        val memory = vm.settings.value.access.shares("MAIN")
        fun allowed() = cameraAllowed() && session == vm.activeSessionId.value &&
            (!vm.core.conversation.whale || (target.isAccount && plan?.config?.accountVoice != false)) &&
            vm.settings.value.saveLiveMedia == saveMedia && memory == vm.settings.value.access.shares("MAIN") &&
            (plan == null || (micAllowed() && plan.matches(audio.visionSpeechPlan())))
        if (!allowed() || !target.matches(router.visionTarget())) {
            pause(LiveFault.DESTINATION)
            return
        }
        voiceUnavailable = available == null && micAllowed()
        voice = plan != null
        previousRequests = 0
        val record = vm.core.liveArchive.recording(session)
        val active = LiveVisionSession(
            scope, router, target, plan?.let { makeSpeech(it, record) },
            conversation = vm.core.conversation, recording = record, compare = compare, stillAllowed = ::allowed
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
    captions: Boolean = true, onCaptions: ((Boolean) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { LensState(vm, router, context, scope, makeSpeech, preferVoice) }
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
        state.backToVoice()
        onCloseCamera()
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
            val conversion = remember(session) { VisionConversionState() }
            val latest = status?.transcript.orEmpty()
            if (session != null) FocusOverlay(session.focus)
            LensControls(
                state.ready, state.front, state.canFlip, status, session, paused = !state.opened,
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
                    LiveStorageNotice(vm)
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
                    if (latest.isNotBlank()) Surface(
                        modifier = Modifier.padding(bottom = 6.dp), shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = .68f)
                    ) {
                        VisionConversionBar(latest, conversion, Modifier.padding(horizontal = 6.dp))
                    }
                },
                ask = { session?.ask(it) == true },
                interrupt = { if (session == null) vm.core.voiceLive.interruptOrFinishListening() else session.interrupt() },
                cameraOff = ::cameraOff,
                pause = { if (state.opened) state.pause() else state.preview() },
                end = { state.dispose(); onEnd() }
            ) {
                LensPaused(state.fault, state.previousRequests, openSettings, configure)
            }
            VisionConversionDialog(vm, conversion)
            state.reference?.let { item ->
                HistoryComparison(vm, item, state::resumeWith) { state.resumeWith(null) }
            }
        }
    }
    if (state.picking) {
        LiveHistory(vm, close = { state.leaveHistory(null) }, pick = { state.leaveHistory(it) })
    }
    if (state.settings) {
        SunaroSheet(stringResource(R.string.section_vision_brain), {
            state.settings = false
            if (state.foreground) state.preview()
        }) {
            VisionBrainSettingsSection(vm, standalone = true)
        }
    }
}
