// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.vision

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.vision.*
import io.sunaro.app.ui.shell.rememberReduceMotion
import io.sunaro.app.ui.theme.*
import java.util.Locale

private val ember = Color(0xFFFFC47D)
private val ivory = Color(0xFFFFF6E9)
private val night = Color(0xFF171410)

private fun Modifier.glass(radius: Int = 32): Modifier {
    val shape = RoundedCornerShape(radius.dp)
    return clip(shape).background(Brush.verticalGradient(listOf(Color(0xE9322D29), Color(0xEF131315))))
        .border(1.dp, Brush.linearGradient(listOf(ember.copy(.44f), Color.White.copy(.09f),
            Color.White.copy(.04f), ember.copy(.2f))), shape)
}

@Composable
private fun breath(reduced: Boolean, speed: Int): State<Float> {
    if (reduced) return remember { mutableFloatStateOf(.25f) }
    return rememberInfiniteTransition(label = "acoustic").animateFloat(
        0f, 1f, infiniteRepeatable(tween(speed, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "breath"
    )
}

@Composable
internal fun AcousticFrameHalo(phase: LivePhase, level: Float, reduced: Boolean, modifier: Modifier = Modifier) {
    val accent = lerp(ember, MaterialTheme.colorScheme.primary, .17f)
    val warmth = when (phase) {
        LivePhase.SPEAKING -> .95f
        LivePhase.TOOL_RUNNING -> .78f
        LivePhase.LISTENING -> .54f
        LivePhase.SUPERVISING -> .42f
        else -> .16f
    }
    val pulse = breath(reduced, if (phase == LivePhase.TOOL_RUNNING) 820 else 1800)
    val energy = if (level.isFinite()) level.coerceIn(0f, 1f) else 0f
    Spacer(modifier.drawWithCache {
        val gradient = Brush.sweepGradient(listOf(accent, ivory, accent.copy(.18f), ember, accent.copy(.4f), accent))
        val radius = CornerRadius(27.dp.toPx())
        val widths = listOf(32.dp, 18.dp, 8.dp, 3.dp).map { Stroke(it.toPx()) }
        onDrawBehind {
            val intensity = if (reduced) .2f else (.16f + warmth * (.23f + .3f * pulse.value) + energy * .4f).coerceAtMost(1f)
            widths.forEachIndexed { i, stroke ->
                drawRoundRect(gradient, cornerRadius = radius, style = stroke,
                    alpha = intensity * when (i) { 0 -> .05f; 1 -> .1f; 2 -> .18f; else -> .88f })
            }
        }
    })
}

@Composable
private fun WaveDot(reduced: Boolean) {
    val beat = breath(reduced, 900)
    Canvas(Modifier.size(24.dp)) {
        val t = beat.value
        drawCircle(ember.copy(.14f + t * .1f))
        for (i in -1..1) {
            val x = center.x + i * 4.dp.toPx()
            val h = (if (i == 0) 4f + 2.5f * t else 3f - t).dp.toPx()
            drawLine(ember, Offset(x, center.y - h), Offset(x, center.y + h), 2.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable
private fun HudButton(icon: ImageVector, label: Int, selected: Boolean = false, enabled: Boolean = true,
    hangUp: Boolean = false, click: () -> Unit) {
    val fill = when {
        hangUp -> Color(0xFFD74542)
        selected -> ember
        else -> Color.White.copy(.08f)
    }
    IconButton(click, Modifier.size(48.dp).background(fill, CircleShape), enabled = enabled) {
        SunaroIcon(icon, stringResource(label), modifier = if (hangUp) Modifier.rotate(135f) else Modifier,
            tint = if (!enabled) ivory.copy(.4f) else if (selected) night else ivory, size = 23.dp)
    }
}

@Composable
private fun HudLabel(text: String, chosen: Boolean, click: () -> Unit) {
    Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(CircleShape)
        .background(if (chosen) ember else Color.Transparent)
        .semantics { selected = chosen }.clickable(role = Role.Button, onClick = click)
        .padding(horizontal = 13.dp), contentAlignment = Alignment.Center) {
        Text(text, maxLines = 1, color = if (chosen) night else ivory, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun OmnimodalTopBar(
    ready: Boolean, status: LiveStatus?, elapsed: String, camera: LiveCamera?, front: Boolean, canFlip: Boolean,
    onMinimize: (() -> Unit)?, history: (() -> Unit)?, flip: () -> Unit, freeze: () -> Unit,
    captions: Boolean, onCaptions: (Boolean) -> Unit, pause: () -> Unit
) {
    val frozen = status?.frozenFrame == true
    val state = when {
        !ready -> stringResource(R.string.live_wait)
        status == null -> stringResource(R.string.live_local)
        status.phase == LivePhase.TOOL_RUNNING -> status.activeToolStatus.ifBlank { stringResource(R.string.ui_omni_running) }
        status.phase == LivePhase.ANSWERING -> stringResource(R.string.live_answering)
        status.phase == LivePhase.SPEAKING -> stringResource(R.string.live_speaking)
        status.muted -> stringResource(R.string.live_observing)
        status.phase == LivePhase.SUPERVISING -> stringResource(R.string.live_supervising)
        else -> stringResource(R.string.live_listening)
    }
    val counts = status?.let { stringResource(R.string.history_live_counts, it.requests, it.images) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
        if (onMinimize != null) Box(Modifier.glass()) {
            HudButton(SunaroIcons.ChevronDown, R.string.ui_dot_call_chrome_minimize_call, click = onMinimize)
        }
        Row(Modifier.weight(1f, fill = false).glass().heightIn(min = 48.dp)
            .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WaveDot(rememberReduceMotion())
            Text(state, Modifier.weight(1f, fill = false).semantics { if (counts != null) stateDescription = counts },
                color = ivory, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(elapsed, color = ember, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
        Box(Modifier.glass()) { HudButton(SunaroIcons.Pause, R.string.voice_pause, click = pause) }
    }
    if (!ready) return
    Row(Modifier.glass().horizontalScroll(rememberScrollState()).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (status != null) {
            HudLabel(stringResource(if (frozen) R.string.ui_omni_thaw else R.string.ui_omni_freeze), frozen, freeze)
        }
        if (camera != null && !frozen) {
            if (camera.hasTorch) HudButton(SunaroIcons.Sun,
                if (camera.torchEnabled) R.string.ui_omni_torch_off else R.string.ui_omni_torch_on,
                camera.torchEnabled) { camera.setTorch(!camera.torchEnabled) }
            if (camera.maxZoom > 1.2f) {
                val zoomed = camera.zoomRatio > 1f
                val ratio = String.format(Locale.ROOT, "%.1f", camera.zoomRatio).removeSuffix(".0")
                HudLabel(stringResource(R.string.ui_omni_zoom, ratio), zoomed) {
                    camera.setZoom(if (zoomed) 1f else 2f)
                }
            }
        }
        if (canFlip) HudButton(SunaroIcons.FlipLens,
            if (front) R.string.live_flip_back else R.string.live_flip_front, click = flip)
        if (status != null && history != null) HudButton(SunaroIcons.History, R.string.history_pick_label, click = history)
        if (status != null) HudButton(SunaroIcons.Captions,
            if (captions) R.string.live_captions_hide else R.string.live_captions_show, captions) { onCaptions(!captions) }
    }
}

@Composable
internal fun LensModeRibbon(selected: OmnimodalLensMode, onSelect: (OmnimodalLensMode) -> Unit,
    modifier: Modifier = Modifier) {
    Row(modifier.glass().horizontalScroll(rememberScrollState()).padding(3.dp)) {
        OmnimodalLensMode.entries.forEach { mode ->
            val name = when (mode) {
                OmnimodalLensMode.COMPANION -> R.string.ui_omni_companion
                OmnimodalLensMode.DOCUMENT_CAPTURE -> R.string.ui_omni_document
                OmnimodalLensMode.COMPARE_DIFF -> R.string.ui_omni_compare
                OmnimodalLensMode.PRECISION_FOCUS -> R.string.ui_omni_precision
            }
            HudLabel(stringResource(name), selected == mode) { onSelect(mode) }
        }
    }
}

@Composable
internal fun OmnimodalLiquidDock(
    status: LiveStatus?, paused: Boolean, keyboard: Boolean, tools: (() -> Unit)?,
    cameraOff: () -> Unit, mute: () -> Unit, interrupt: () -> Unit, type: () -> Unit, end: () -> Unit
) {
    val speaking = status?.phase == LivePhase.SPEAKING
    Row(Modifier.widthIn(max = 430.dp).fillMaxWidth().glass(36).padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        if (tools != null) HudButton(SunaroIcons.Tiles, R.string.ui_omni_dock, enabled = status != null, click = tools)
        HudButton(SunaroIcons.Camera, R.string.live_camera_close, click = cameraOff)
        val action = when {
            paused -> R.string.voice_resume
            speaking -> R.string.ui_omni_mic_hint
            status?.muted != false -> R.string.voice_unmute
            else -> R.string.voice_mute
        }
        HudButton(when { paused -> SunaroIcons.Play; speaking -> SunaroIcons.Waveform; else -> SunaroIcons.Mic },
            action, selected = speaking || status?.muted == false, click = if (speaking) interrupt else mute)
        HudButton(SunaroIcons.Keyboard, when {
            keyboard -> R.string.live_close_keyboard
            status?.transcript.isNullOrBlank() -> R.string.live_keyboard
            else -> R.string.ui_omni_ask
        },
            selected = keyboard, enabled = status != null, click = type)
        HudButton(SunaroIcons.Handset, R.string.ui_call_presentation_hang_up, hangUp = true, click = end)
    }
}

@Composable
internal fun CallConversionStrip(text: String, conversion: VisionConversionState) {
    MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(primary = ember, outline = ember.copy(.42f))) {
        VisionConversionBar(text, conversion, Modifier.glass().padding(horizontal = 6.dp))
    }
}

@Composable
internal fun LiveCaptionCapsule(status: LiveStatus, captions: Boolean, interrupt: () -> Unit) {
    status.voiceFault?.let {
        Text(stringResource(it.description), Modifier.glass().padding(12.dp), color = ivory,
            style = MaterialTheme.typography.bodySmall)
    }
    val text = status.transcript
    if (!captions || text.isBlank()) return
    val scroll = rememberScrollState()
    LaunchedEffect(text, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    val active = status.phase == LivePhase.ANSWERING || status.phase == LivePhase.SPEAKING ||
        status.phase == LivePhase.TOOL_RUNNING
    Text(text, Modifier.widthIn(max = 520.dp).heightIn(min = 48.dp, max = 144.dp)
        .then(if (rememberReduceMotion()) Modifier else Modifier.animateContentSize(SunaroMotion.expressiveSpring()))
        .glass(24).clickable(enabled = active, role = Role.Button,
            onClickLabel = stringResource(R.string.live_interrupt), onClick = interrupt)
        .verticalScroll(scroll).padding(horizontal = 18.dp, vertical = 13.dp),
        style = MaterialTheme.typography.bodyLarge, color = if (status.speaker == LiveSpeaker.USER) ember else ivory)
}
