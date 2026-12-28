// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.animation.*
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.voice.HomeVoiceMode
import io.sunaro.app.core.voice.HomeVoiceMode.Page
import io.sunaro.app.core.voice.VoicePermission
import io.sunaro.app.core.voice.VoicePermission.Action
import io.sunaro.app.ui.onboarding.AccountVoiceOption
import io.sunaro.app.ui.onboarding.DeepSeekSignIn
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.shell.*
import io.sunaro.app.ui.theme.SunaroMotion
import io.sunaro.app.ui.vision.CameraConversation
import io.sunaro.app.ui.vision.CameraNotice

/** One owner across the composer, IME and camera. No callbacks survive a chat switch. */
internal class HomeVoiceSession(
    val vm: SunaroViewModel,
    private val context: Context,
    private val dismiss: () -> Unit
) {
    val microphone = VoicePermission(openOnEntry = true)
    val camera = VoicePermission()
    var mode by mutableStateOf(HomeVoiceMode().start())
        private set
    var hasMic by mutableStateOf(micAllowed())
        private set
    var explainCamera by mutableStateOf(false)
    var denied by mutableStateOf(false)
    private var resumeAfterDialog = false
    private var pickerActive = false
    private val started get() = vm.core.voiceLive.sessionRunning || vm.voiceLiveState.value.paused
    lateinit var requestMic: () -> Unit

    fun micAllowed() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PERMISSION_GRANTED
    fun cameraAllowed() = context.checkSelfPermission(Manifest.permission.CAMERA) == PERMISSION_GRANTED

    fun type(enabled: Boolean) { mode = mode.type(enabled) }
    fun captions(enabled: Boolean) { mode = mode.captions(enabled) }
    fun home() {
        hasMic = micAllowed()
        mode = mode.home()
    }

    // An external file picker can stop the activity. Only a result from that picker may
    // resume an active mic, and only after the same Home session returns to the foreground.
    fun pickerOpening() {
        pickerActive = started && microphone.foreground && !vm.voiceLiveState.value.paused
    }

    fun pickerReturned() {
        if (!pickerActive || mode.page != Page.IN_HOME_VOICE) return
        pickerActive = false
        if (microphone.foreground) {
            if (micAllowed()) vm.core.voiceLive.returnToVoice(vm.voiceLiveState.value.muted, false)
        } else resumeAfterDialog = true
    }

    fun openVideo() {
        if (!camera.foreground) return
        val settings = vm.settings.value
        when {
            settings.persona == HomePersona.WHALE && !settings.access.accountVision ->
                vm.showBanner(context.getString(R.string.whale_vision_note))
            !cameraAllowed() -> explainCamera = true
            else -> mode = mode.video()
        }
    }

    fun enter(action: Action) {
        hasMic = micAllowed()
        if (mode.page != Page.IN_HOME_VOICE) return
        when (action) {
            Action.REQUEST -> requestMic()
            Action.OPEN -> if (hasMic && microphone.foreground) {
                if (started) vm.core.voiceLive.returnToVoice(vm.voiceLiveState.value.muted, paused = false)
                else vm.startVoiceLive()
            }
            Action.NONE -> Unit
        }
    }

    fun mic() {
        if (!microphone.foreground) return
        when {
            !hasMic || !micAllowed() || !started -> enter(microphone.request(micAllowed()))
            vm.voiceLiveState.value.paused -> vm.toggleVoicePause()
            else -> vm.toggleVoiceMute()
        }
    }

    fun pauseOrResume() {
        if (!microphone.foreground) return
        if (!hasMic || !micAllowed() || !started) mic() else vm.toggleVoicePause()
    }

    fun lifecycle(event: Lifecycle.Event) {
        when (event) {
            Lifecycle.Event.ON_RESUME -> {
                enter(microphone.resume(micAllowed()))
                if (resumeAfterDialog && hasMic) vm.core.voiceLive.returnToVoice(vm.voiceLiveState.value.muted, false)
                resumeAfterDialog = false
                if (camera.resume(cameraAllowed()) == Action.OPEN) openVideo()
            }
            Lifecycle.Event.ON_PAUSE -> {
                // A camera permission dialog may pause the host before its result arrives.
                resumeAfterDialog = camera.awaitingResult && started && !vm.voiceLiveState.value.paused
                camera.pause()
                microphone.pause()
                if (mode.page == Page.IN_HOME_VOICE && started) vm.core.voiceLive.pauseSession()
            }
            Lifecycle.Event.ON_STOP -> {
                resumeAfterDialog = false
                camera.stop()
                microphone.stop()
            }
            else -> Unit
        }
    }

    fun dispose() {
        if (mode.page == Page.IDLE) return
        mode = mode.end()
        microphone.stop()
        camera.stop()
        vm.stopVoiceLive()
    }

    fun end() {
        dispose()
        dismiss()
    }
}

@Composable
internal fun rememberHomeVoice(
    vm: SunaroViewModel, session: String, blocked: Boolean, onDismiss: () -> Unit
): HomeVoiceSession? {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val signedIn by vm.core.deepSeekChat.signedIn.collectAsStateWithLifecycle()
    if (settings.persona == HomePersona.WHALE && (!settings.voice.accountVoice || !signedIn)) {
        SunaroSheet(stringResource(R.string.whale_voice_title), onDismiss) {
            Text(stringResource(R.string.whale_voice_note))
            if (!signedIn) DeepSeekSignIn(vm, compact = true) else AccountVoiceOption(vm)
        }
        return null
    }
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val focus = LocalFocusManager.current
    val voice = remember(owner, vm, session) { HomeVoiceSession(vm, context, onDismiss) }
    val mic = rememberLauncherForActivityResult(RequestPermission()) { allowed ->
        voice.enter(voice.microphone.result(allowed && voice.micAllowed()))
    }
    val camera = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        val allowed = granted && voice.cameraAllowed()
        if (!allowed && voice.camera.awaitingResult) {
            voice.denied = true
            voice.explainCamera = true
        }
        if (voice.camera.result(allowed) == Action.OPEN) voice.openVideo()
    }
    DisposableEffect(voice) {
        voice.requestMic = { mic.launch(Manifest.permission.RECORD_AUDIO) }
        val observer = LifecycleEventObserver { _, event -> voice.lifecycle(event) }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            voice.dispose()
        }
    }
    if (voice.explainCamera) CameraNotice(voice.denied, onOpen = {
        voice.explainCamera = false
        when (voice.camera.request(voice.cameraAllowed())) {
            Action.OPEN -> voice.openVideo()
            Action.REQUEST -> camera.launch(Manifest.permission.CAMERA)
            Action.NONE -> Unit
        }
    }, dismiss = { voice.explainCamera = false })
    BackHandler(enabled = !blocked && voice.mode.page == Page.IN_HOME_VOICE) {
        if (voice.mode.typing) {
            focus.clearFocus()
            voice.type(false)
        } else voice.end()
    }
    return voice
}

@Composable
internal fun HomeVideoLayer(voice: HomeVoiceSession) {
    val video = voice.mode.page == Page.FULL_SCREEN_VIDEO
    val reduced = rememberReduceMotion()
    AnimatedVisibility(
        visible = video,
        enter = if (reduced) EnterTransition.None else fadeIn(SunaroMotion.enter()),
        exit = if (reduced) ExitTransition.None else fadeOut(SunaroMotion.exit())
    ) {
        // Release the lens as soon as Video is switched off, before the exit fade finishes.
        Surface(Modifier.fillMaxSize()) {
            if (video) {
                val state by voice.vm.voiceLiveState.collectAsStateWithLifecycle()
                CameraConversation(
                    voice.vm, preferVoice = voice.hasMic && !state.muted && !state.paused,
                    onVoiceMic = voice::mic, onCloseCamera = voice::home, onEnd = voice::end,
                    captions = voice.mode.captions, onCaptions = voice::captions
                )
            }
        }
    }
}
