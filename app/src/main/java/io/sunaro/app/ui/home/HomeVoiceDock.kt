// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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
    LaunchedEffect(attachment) {
        if (attachment && home) voice.type(true)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 6.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        if (hint.isNotBlank() && !typing) {
            Text(hint, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall,
                color = m.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        // Measure the editor and controls first. Captions follow the last two lines in the remaining space.
        Box(Modifier.weight(1f, fill = false)) {
            HomeLiveCaption(state.liveCaption, home && voice.mode.captions, reduced)
        }
        if (typing) {
            VoiceEditor(editor, busy, attachment, send, stop) {
                focus.clearFocus()
                voice.type(false)
            }
        }
        Row(Modifier.fillMaxWidth()
            .horizon(amber, motion, visuals.isDark)
            .clip(CircleShape).background(paper)
            .border(.5.dp, Brush.verticalGradient(listOf(m.hairline, m.hairline,
                amber.copy(alpha = if (visuals.isDark) .66f else .44f))), CircleShape)
            .padding(5.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(attach, enabled = home) {
                SunaroIcon(SunaroIcons.Plus, stringResource(R.string.cd_attach), tint = m.ink, size = 23.dp)
            }
            IconButton({ focus.clearFocus(); voice.openVideo() }, enabled = home) {
                SunaroIcon(SunaroIcons.Camera, stringResource(R.string.ui_home_voice_video), tint = m.ink, size = 23.dp)
            }
            AcousticChip(state, motion, recording, typing, Modifier.weight(1f)) {
                if (typing) focus.clearFocus()
                voice.type(!typing)
            }
            IconButton(voice::mic, enabled = home) {
                MicGlyph(if (recording) m.ink else m.onInk, !recording,
                    Modifier.size(40.dp).background(if (recording) Color.Transparent else m.ink, CircleShape)
                        .padding(8.dp).semantics { contentDescription = micLabel })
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

@Composable
private fun AcousticChip(
    state: VoiceLiveState, phase: State<Float>?, recording: Boolean, typing: Boolean,
    modifier: Modifier, onClick: () -> Unit
) {
    val visuals = LocalSunaroVisuals.current
    val ink = visuals.materials.ink
    val action = stringResource(if (typing) R.string.ui_home_voice_back else R.string.ui_home_voice_type)
    val status = when {
        state.paused -> stringResource(R.string.voice_live_state_paused)
        state.phase == VoicePhase.SPEAKING -> stringResource(R.string.voice_live_phase_speaking, visuals.chatLabel)
        state.phase == VoicePhase.THINKING -> stringResource(R.string.voice_live_phase_thinking)
        state.phase == VoicePhase.TRANSCRIBING -> stringResource(R.string.voice_live_phase_transcribing)
        state.muted -> stringResource(R.string.voice_live_state_muted)
        else -> stringResource(R.string.voice_live_phase_listening)
    }
    BoxWithConstraints(modifier.heightIn(min = 48.dp).clip(CircleShape)
        .clickable(role = Role.Button, onClickLabel = action, onClick = onClick)
        .semantics { stateDescription = status; contentDescription = action }, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Canvas(Modifier.size(34.dp, 16.dp)) {
                val level = when {
                    state.paused -> 0f
                    state.phase == VoicePhase.SPEAKING -> 1f
                    state.phase == VoicePhase.THINKING || state.phase == VoicePhase.TRANSCRIBING -> .44f
                    !recording -> 0f
                    phase == null -> .54f
                    else -> .42f + .58f * state.micEnergy.coerceIn(0f, 1f)
                }
                val pace = if (state.phase == VoicePhase.SPEAKING) 5 else 3
                for (i in -2..2) {
                    val wave = .56f + .44f * sin((phase?.value ?: .6f) * pace + i * 1.35f)
                    val half = (level * wave * (6 - kotlin.math.abs(i)) + .15f).dp.toPx()
                    val x = center.x + (6 * i).dp.toPx()
                    drawLine(ink, Offset(x, center.y - half), Offset(x, center.y + half), 2.6.dp.toPx(), StrokeCap.Round)
                }
            }
            if (this@BoxWithConstraints.maxWidth >= 68.dp) Text(
                if (!typing && (state.paused || state.muted || state.phase != VoicePhase.LISTENING)) status else action,
                Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelSmall, color = ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun VoiceEditor(
    editor: HomeDrafts.Editor, busy: Boolean, attachment: Boolean, send: () -> Unit, stop: () -> Unit, close: () -> Unit
) {
    val focus = remember { FocusRequester() }
    val m = LocalSunaroVisuals.current.materials
    val hint = stringResource(R.string.ui_home_voice_type)
    LaunchedEffect(focus) { focus.requestFocus() }
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(SunaroRadius.Lg).background(horizonPaper())
        .border(.5.dp, m.hairline, SunaroRadius.Lg), verticalAlignment = Alignment.CenterVertically) {
        IconButton(close) { SunaroIcon(SunaroIcons.ChevronDown, stringResource(R.string.ui_home_voice_back), tint = m.ink) }
        BasicTextField(editor.text, editor::edit,
            modifier = Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = hint },
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = m.ink),
            maxLines = 3, cursorBrush = SolidColor(m.ink),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
            decorationBox = { content ->
                Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                    if (editor.text.isEmpty()) Text(hint, color = m.ink.copy(alpha = .65f), maxLines = 1)
                    content()
                }
            })
        IconButton(if (busy) stop else send, enabled = busy || attachment || editor.text.isNotBlank()) {
            SunaroIcon(if (busy) SunaroIcons.Stop else SunaroIcons.ArrowUp,
                stringResource(if (busy) R.string.action_stop else R.string.action_send))
        }
    }
}
