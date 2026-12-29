// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.voice.HomeVoiceMode.Page
import io.sunaro.app.core.voice.VoiceLiveState
import io.sunaro.app.core.voice.VoicePhase
import io.sunaro.app.core.voice.liveCaption
import io.sunaro.app.ui.shell.HomeDrafts
import io.sunaro.app.ui.shell.tapVoiceOrb
import io.sunaro.app.ui.shell.voiceLiveState
import io.sunaro.app.ui.theme.*
import kotlin.math.PI
import kotlin.math.sin

/** Keep the warmth of paper even when a custom theme has a cool accent. */
@Composable
internal fun horizonAmber(): Color {
    val dark = LocalSunaroVisuals.current.isDark
    return lerp(if (dark) Color(0xFFFFB562) else Color(0xFFE6A03E), MaterialTheme.colorScheme.primary, .09f)
}

@Composable
internal fun horizonPaper(): Color {
    val visuals = LocalSunaroVisuals.current
    return horizonAmber().copy(alpha = if (visuals.isDark) .045f else .065f)
        .compositeOver(visuals.materials.card.copy(alpha = .96f))
}

@Composable
internal fun HomeVoiceDock(
    voice: HomeVoiceSession, editor: HomeDrafts.Editor, busy: Boolean, attachment: Boolean,
    attach: () -> Unit, send: () -> Unit, stop: () -> Unit, reduced: Boolean
) {
    val visuals = LocalSunaroVisuals.current
    val m = visuals.materials
    val amber = horizonAmber()
    val paper = horizonPaper()
    val focus = LocalFocusManager.current
    val state by voice.vm.voiceLiveState.collectAsStateWithLifecycle()
    val home = voice.mode.page == Page.IN_HOME_VOICE
    val typing = voice.mode.typing
    val recording = voice.hasMic && !state.muted && !state.paused
    val motion = if (reduced || !home || !visuals.microFx.breathingGlow || state.paused) null else {
        rememberInfiniteTransition(label = "horizon").animateFloat(0f, (2 * PI).toFloat(),
            infiniteRepeatable(tween(4800, easing = LinearEasing)), label = "sunlight")
    }
    val hint = when {
        !voice.hasMic -> stringResource(R.string.voice_live_need_mic_perm)
        state.paused -> state.statusHint.ifBlank { stringResource(R.string.ui_home_voice_hint) }
        else -> state.statusHint
    }
    val microphone = when {
        !voice.hasMic -> R.string.ui_home_voice_grant
        state.paused -> R.string.voice_resume
        state.muted -> R.string.voice_unmute
        else -> R.string.voice_mute
    }
    val micLabel = stringResource(microphone)
    val focusRequester = remember { FocusRequester() }
    val showSend = editor.text.isNotBlank() || attachment || (busy && typing)
    val dockShape = RoundedCornerShape(28.dp)
    val captionText = when {
        state.liveCaption.isNotBlank() -> state.liveCaption
        !state.paused && !state.muted && state.phase == VoicePhase.TRANSCRIBING ->
            stringResource(R.string.voice_live_phase_transcribing)
        else -> ""
    }
    LaunchedEffect(attachment) {
        if (attachment && home) {
            voice.type(true)
            runCatching { focusRequester.requestFocus() }
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 6.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        if (hint.isNotBlank() && !typing) {
            Text(hint, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall,
                color = m.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        // Keep the user's live speech recognition capsule cleanly floating right above the shared voice pill.
        Box(Modifier.weight(1f, fill = false)) {
            HomeLiveCaption(captionText, home && voice.mode.captions, reduced)
        }
        Row(Modifier.fillMaxWidth()
            .horizon(amber, motion, visuals.isDark)
            .clip(dockShape).background(paper)
            .border(.5.dp, Brush.verticalGradient(listOf(m.hairline, m.hairline,
                amber.copy(alpha = if (visuals.isDark) .66f else .44f))), dockShape)
            .padding(5.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(attach, enabled = home) {
                SunaroIcon(SunaroIcons.Plus, stringResource(R.string.cd_attach), tint = m.ink, size = 23.dp)
            }
            IconButton({ focus.clearFocus(); voice.openVideo() }, enabled = home) {
                SunaroIcon(SunaroIcons.Camera, stringResource(R.string.ui_home_voice_video), tint = m.ink, size = 23.dp)
            }
            if (state.canInterrupt && !typing && editor.text.isEmpty() && !attachment) {
                AcousticChip(state, motion, recording, Modifier.weight(1f)) {
                    voice.vm.tapVoiceOrb()
                }
            } else {
                InlineVoiceInput(
                    editor = editor,
                    state = state,
                    phase = motion,
                    recording = recording,
                    focusRequester = focusRequester,
                    onFocusChanged = { focused -> voice.type(focused) },
                    onSend = {
                        if (editor.text.isNotBlank() || attachment) {
                            focus.clearFocus()
                            voice.type(false)
                            send()
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
            if (showSend) {
                IconButton({
                    if (busy) stop() else {
                        focus.clearFocus()
                        voice.type(false)
                        send()
                    }
                }, enabled = busy || attachment || editor.text.isNotBlank()) {
                    SunaroIcon(if (busy) SunaroIcons.Stop else SunaroIcons.ArrowUp,
                        stringResource(if (busy) R.string.action_stop else R.string.action_send),
                        Modifier.size(40.dp).background(m.ink, CircleShape).padding(8.dp),
                        tint = m.onInk, size = 22.dp)
                }
            } else {
                IconButton(voice::mic, enabled = home) {
                    MicGlyph(if (recording) m.ink else m.onInk, !recording,
                        Modifier.size(40.dp).background(if (recording) Color.Transparent else m.ink, CircleShape)
                            .padding(8.dp).semantics { contentDescription = micLabel })
                }
            }
            IconButton(voice::end, enabled = home) {
                SunaroIcon(SunaroIcons.Close, stringResource(R.string.ui_home_voice_end),
                    Modifier.background(m.chrome, CircleShape).padding(8.dp), tint = m.ink, size = 24.dp)
            }
        }
    }
}

// Flatten a radial wash along the lower edge. Only the drawing phase observes the clock.
private fun Modifier.horizon(amber: Color, phase: State<Float>?, dark: Boolean) = drawWithCache {
    val origin = Offset(size.width / 2, size.height - 4.dp.toPx())
    val radius = (size.width * .55f).coerceAtLeast(1f)
    val light = Brush.radialGradient(listOf(amber, amber.copy(alpha = .48f), amber.copy(alpha = 0f)), origin, radius)
    onDrawBehind {
        val breath = phase?.let { sin(it.value) } ?: 0f
        scale(1f, (24.dp.toPx() / radius) * (1f + .10f * breath), origin) {
            drawCircle(light, radius, origin, alpha = (if (dark) .42f else .33f) + .08f * breath)
        }
    }
}

private val VoiceLiveState.canInterrupt get() = !paused && (phase == VoicePhase.SPEAKING || phase == VoicePhase.THINKING)

@Composable
private fun AcousticWave(state: VoiceLiveState, phase: State<Float>?, recording: Boolean, ink: Color) {
    Canvas(Modifier.size(22.dp, 14.dp)) {
        val level = when {
            state.paused -> 0f
            state.phase == VoicePhase.SPEAKING -> 1f
            state.phase == VoicePhase.THINKING || state.phase == VoicePhase.TRANSCRIBING -> .44f
            !recording -> 0f
            phase == null -> .54f
            else -> .42f + .58f * state.micEnergy.coerceIn(0f, 1f)
        }
        val pace = if (state.phase == VoicePhase.SPEAKING) 5 else 3
        for (i in -1..1) {
            val wave = .56f + .44f * sin((phase?.value ?: .6f) * pace + i * 1.45f)
            val half = (level * wave * (5 - kotlin.math.abs(i)) + .35f).dp.toPx()
            val x = center.x + (6 * i).dp.toPx()
            drawLine(ink, Offset(x, center.y - half), Offset(x, center.y + half), 2.4.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable
private fun AcousticChip(
    state: VoiceLiveState, phase: State<Float>?, recording: Boolean,
    modifier: Modifier, onClick: () -> Unit
) {
    val visuals = LocalSunaroVisuals.current
    val ink = visuals.materials.ink
    val action = stringResource(R.string.live_interrupt)
    val status = when {
        state.phase == VoicePhase.SPEAKING -> stringResource(R.string.voice_live_phase_speaking, visuals.chatLabel)
        else -> stringResource(R.string.voice_live_phase_thinking)
    }
    Row(modifier.heightIn(min = 48.dp).clip(CircleShape)
        .clickable(role = Role.Button, onClickLabel = action, onClick = onClick)
        .semantics { stateDescription = status; contentDescription = action }
        .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        AcousticWave(state, phase, recording, ink)
        Text(action, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.bodyMedium, color = ink,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun InlineVoiceInput(
    editor: HomeDrafts.Editor,
    state: VoiceLiveState,
    phase: State<Float>?,
    recording: Boolean,
    focusRequester: FocusRequester,
    onFocusChanged: (Boolean) -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier
) {
    val visuals = LocalSunaroVisuals.current
    val m = visuals.materials
    val placeholder = stringResource(R.string.input_placeholder, visuals.chatLabel)
    val accessible = stringResource(R.string.ui_home_voice_type)
    BasicTextField(
        value = editor.text,
        onValueChange = editor::edit,
        modifier = modifier
            .focusRequester(focusRequester)
            .onFocusChanged { onFocusChanged(it.isFocused) }
            .semantics { contentDescription = accessible },
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = m.ink),
        maxLines = 3,
        cursorBrush = SolidColor(m.ink),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { onSend() }),
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 6.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (editor.text.isEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (recording && !state.paused) AcousticWave(state, phase, true, m.ink.copy(alpha = .72f))
                        Text(
                            placeholder,
                            color = m.ink.copy(alpha = .58f),
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                inner()
            }
        }
    )
}
