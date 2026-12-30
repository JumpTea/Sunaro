// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import android.media.AudioManager
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.brain.ReasoningEffort
import io.sunaro.app.core.voice.VoicePhase
import io.sunaro.app.ui.letters.CallRoute
import io.sunaro.app.ui.shell.*
import io.sunaro.app.ui.theme.*

@Composable
internal fun HomeVoiceControls(voice: HomeVoiceSession) {
    val m = LocalSunaroVisuals.current.materials
    val captions = voice.mode.captions
    Row(Modifier.clip(CircleShape).background(m.card).border(.5.dp, m.hairline, CircleShape)
        .padding(horizontal = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        IconToggleButton(captions, voice::captions) {
            SunaroIcon(SunaroIcons.Captions,
                stringResource(if (captions) R.string.live_captions_hide else R.string.live_captions_show),
                Modifier.background(if (captions) m.ink else Color.Transparent, CircleShape).padding(7.dp),
                tint = if (captions) m.onInk else m.ink)
        }
        AudioRouteButton(voice)
        VoiceOptions(voice)
    }
}

/** Use Android communication routing for this session only, restoring legacy overrides on exit. */
@Suppress("DEPRECATION")
@Composable
private fun AudioRouteButton(voice: HomeVoiceSession) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val audio = remember(context) { context.getSystemService(AudioManager::class.java) }
    val route = remember(voice) { CallRoute(audio) }
    val speaker = stringResource(R.string.ui_call_audio_and_session_speaker)
    val earpiece = stringResource(R.string.ui_call_audio_and_session_earpiece)
    val modern = Build.VERSION.SDK_INT >= 31
    fun current() = if (modern) route.currentLabel() else if (audio?.isSpeakerphoneOn == true) speaker else earpiece
    var label by remember(route) { mutableStateOf(current()) }
    var legacy by remember(route) { mutableStateOf<Pair<Int, Boolean>?>(null) }
    DisposableEffect(route, owner) {
        fun release() {
            route.release()
            legacy?.let { (mode, original) ->
                runCatching { audio?.isSpeakerphoneOn = original }
                runCatching { audio?.mode = mode }
                legacy = null
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    label = current()
                    route.observe { label = it }
                }
                Lifecycle.Event.ON_PAUSE -> release()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            release()
        }
    }
    val ink = LocalSunaroVisuals.current.materials
    IconButton(onClick = {
        val result = if (modern) route.switch() else runCatching {
            val manager = checkNotNull(audio)
            if (legacy == null) legacy = manager.mode to manager.isSpeakerphoneOn
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
            manager.isSpeakerphoneOn = label != speaker
            val next = current()
            CallRoute.SwitchResult(next, changed = next != label, failed = next == label)
        }.getOrElse { CallRoute.SwitchResult(label, changed = false, failed = true) }
        label = result.label
        if (result.changed && !result.failed) voice.vm.core.voiceLive.audioRouteChanged()
        voice.vm.showBanner(context.getString(when {
            result.failed -> R.string.ui_nim_conversation_audio_switch_failed_still_using
            result.changed -> R.string.ui_nim_conversation_switched
            else -> R.string.ui_nim_conversation_already_using
        }, label))
    }) {
        val active = label == speaker
        SpeakerGlyph(if (active) ink.onInk else ink.ink, stringResource(R.string.ui_home_voice_route, label),
            Modifier.background(if (active) ink.ink else Color.Transparent, CircleShape).padding(7.dp).size(20.dp))
    }
}

private enum class VoiceMenu { MAIN, DUPLEX, EFFORT }

@Composable
private fun VoiceOptions(voice: HomeVoiceSession) {
    var menu by remember { mutableStateOf<VoiceMenu?>(null) }
    val vm = voice.vm
    val ink = LocalSunaroVisuals.current.materials.ink
    Box {
        IconButton({ menu = VoiceMenu.MAIN }) {
            SunaroIcon(SunaroIcons.More, stringResource(R.string.ui_home_voice_more), tint = ink)
        }
        DropdownMenu(menu != null, { menu = null }, shape = SunaroRadius.Md) {
            val settings by vm.settings.collectAsStateWithLifecycle()
            val state by vm.voiceLiveState.collectAsStateWithLifecycle()
            val smart = settings.voice.smartDuplex
            val duplex = when {
                smart -> R.string.setup_smart
                state.fullDuplex -> R.string.voice_live_duplex_on
                else -> R.string.voice_live_duplex_off
            }
            @Composable fun item(label: String, checked: Boolean = false, action: () -> Unit) {
                DropdownMenuItem(text = { Text(label) }, onClick = { menu = null; action() },
                    trailingIcon = if (checked) {{ SunaroIcon(SunaroIcons.Check, null, tint = ink) }} else null)
            }
            when (menu) {
                VoiceMenu.MAIN -> {
                    if (voice.personal) item(stringResource(R.string.ui_omni_dock)) { voice.drawer = true }
                    if (!state.paused && (state.phase == VoicePhase.SPEAKING || state.phase == VoicePhase.THINKING)) {
                        item(stringResource(R.string.live_interrupt)) { vm.tapVoiceOrb() }
                    } else if (!state.paused && !state.muted && state.phase == VoicePhase.LISTENING) {
                        item(stringResource(R.string.home_voice_finish)) { vm.tapVoiceOrb() }
                    }
                    item(stringResource(if (state.paused) R.string.voice_resume else R.string.voice_pause)) {
                        voice.pauseOrResume()
                    }
                    item(stringResource(R.string.ui_home_voice_duplex, stringResource(duplex))) { menu = VoiceMenu.DUPLEX }
                    item(stringResource(R.string.voice_live_effort_fmt, stringResource(settings.brain.reasoningEffort.titleId))) {
                        menu = VoiceMenu.EFFORT
                    }
                    item(stringResource(R.string.ui_home_voice_end)) { voice.end() }
                }
                VoiceMenu.DUPLEX -> {
                    item(stringResource(R.string.setup_smart), smart) { vm.core.voiceLive.useSmartDuplex() }
                    item(stringResource(R.string.voice_live_duplex_off), !smart && !state.fullDuplex) { vm.setVoiceFullDuplex(false) }
                    item(stringResource(R.string.voice_live_duplex_on), !smart && state.fullDuplex) { vm.setVoiceFullDuplex(true) }
                }
                VoiceMenu.EFFORT -> ReasoningEffort.entries.forEach { effort ->
                    item(stringResource(effort.titleId), settings.brain.reasoningEffort == effort) { vm.setReasoningEffort(effort) }
                }
                null -> Unit
            }
        }
    }
}
