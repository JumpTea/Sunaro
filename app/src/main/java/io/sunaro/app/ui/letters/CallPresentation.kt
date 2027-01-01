// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import android.media.AudioManager
import android.media.ToneGenerator
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import kotlinx.coroutines.delay

/** The first recorder-ready signal, cancellation or leaving the screen stops the cadence. */
@Composable
internal fun Ringback(connecting: Boolean) {
    val context = LocalContext.current
    LaunchedEffect(connecting) {
        if (!connecting) return@LaunchedEffect
        val audio = context.getSystemService(AudioManager::class.java) ?: return@LaunchedEffect
        val stream = AudioManager.STREAM_MUSIC
        fun audible() = audio.ringerMode == AudioManager.RINGER_MODE_NORMAL && !audio.isStreamMute(stream)
        if (!audible()) return@LaunchedEffect
        val tone = runCatching { ToneGenerator(stream, 16) }.getOrNull() ?: return@LaunchedEffect
        try {
            repeat(6) {
                if (!audible()) return@LaunchedEffect
                tone.startTone(ToneGenerator.TONE_SUP_RINGTONE, 570)
                delay(2600)
            }
        } finally {
            tone.stopTone()
            tone.release()
        }
    }
}

@Composable
internal fun CallReceipt(summary: String) {
    val lines = remember(summary) { visibleCallLines(summary) }
    val video = lines.firstOrNull()?.startsWith("视频通话 · ") == true
    val duration = lines.firstOrNull()?.substringAfter(" · ") ?: return
    val details = lines.drop(1).filterNot { it == "通话重点 · 本机摘录" }
    var open by remember(summary) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val muted = colors.onSurfaceVariant
    val incomplete = details.isEmpty() || lines.getOrNull(1) != "通话重点 · 本机摘录"
    val issue = when {
        duration == "未接通" -> details.firstOrNull()
        incomplete -> details.firstOrNull()
        else -> null
    }
    val (pill, ink) = when {
        issue != null && !issue.startsWith("已转") && !issue.contains("取消") && !issue.contains("核对") ->
            colors.errorContainer to colors.onErrorContainer
        incomplete || duration == "00:00" || duration == "未接通" ->
            colors.surfaceContainerHigh to colors.onSurface
        else -> colors.secondaryContainer to colors.onSecondaryContainer
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.heightIn(min = 48.dp).clip(CircleShape)
            .clickable(enabled = details.isNotEmpty(), role = Role.Button,
                onClickLabel = if (open) uiString(R.string.ui_call_presentation_collapse_call_summary) else uiString(R.string.ui_call_presentation_view_call_summary)) { open = !open },
            verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.clip(CircleShape).background(pill)
                .padding(horizontal = 15.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically) {
                SunaroIcon(if (video) SunaroIcons.Camera else SunaroIcons.Handset, null, size = 15.dp, tint = ink)
                val label = if (video) R.string.ui_call_presentation_video_call else R.string.ui_call_presentation_voice_call
                Text(stringResource(label) + duration, color = ink, style = MaterialTheme.typography.labelLarge)
            }
        }
        val headline = callHeadline(lines)
        if (headline != null) Text(if (open) details.joinToString("\n") else headline,
            color = muted, style = MaterialTheme.typography.bodyMedium,
            maxLines = if (open) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Keep the duration and any actual issue. An empty summary is not a disclosure button. */
internal fun visibleCallLines(summary: String): List<String> = summary.lineSequence()
    .filter { it.isNotBlank() }
    .filterIndexed { index, line -> index != 1 || line != "没有完整的对话可供总结" }
    .toList()

/** Support the existing local call records without rewriting or uploading transcripts. */
internal fun callHeadline(lines: List<String>): String? {
    if (lines.getOrNull(1) != "通话重点 · 本机摘录") return lines.getOrNull(1)
    val points = lines.drop(2)
    val validPoint = points.asReversed().firstNotNullOfOrNull { line ->
        if (" · " in line) line.substringAfter(" · ").trim().takeIf { it.isNotEmpty() } else null
    }
    val point = validPoint ?: points.firstOrNull { it.isNotBlank() }?.trim() ?: return lines.getOrNull(2)
    val clipped = point.take(60).dropLastWhile(Char::isHighSurrogate).ifEmpty { "\uFFFD" }
    return clipped + if (point.length > 60) "…" else ""
}

@Composable
internal fun CallAvatar(shape: Int, active: Boolean, connecting: Boolean) {
    val color = MaterialTheme.colorScheme.primary
    val compact = LocalWindowInfo.current.containerSize.height < with(LocalDensity.current) { 560.dp.roundToPx() }
    val animate = active && LocalSunaroVisuals.current.microFx.breathingGlow
    val wave = if (animate) {
        val pulse = rememberInfiniteTransition(label = "call_glow")
        pulse.animateFloat(0f, 1f, infiniteRepeatable(tween(if (connecting) 1350 else 2400,
            easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "call_radius")
    } else null
    Box(Modifier.size(if (compact) 112.dp else 196.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val phase = wave?.value ?: 0f
            val radius = size.minDimension * (.41f + .065f * phase)
            drawCircle(color.copy(alpha = .055f), radius)
            drawCircle(color.copy(alpha = .14f), radius, style = Stroke(1.dp.toPx()))
            drawCircle(color.copy(alpha = .10f), radius * .82f)
        }
        Jelly(shape, Modifier.fillMaxSize(.64f), lively = active, interactive = true)
    }
}

@Composable
internal fun CallControls(route: String, switch: (() -> Unit)?, hangUp: () -> Unit,
    muted: Boolean, canToggle: Boolean, toggle: () -> Unit) {
    Row(Modifier.widthIn(max = 440.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.Top) {
        if (switch != null) ActionCircle(route, SunaroIcons.Waveform, true, action = switch)
        ActionCircle(uiString(R.string.ui_call_presentation_hang_up), SunaroIcons.Handset, true, end = true, action = hangUp)
        ActionCircle(if (muted) uiString(R.string.ui_call_presentation_resume) else uiString(R.string.ui_call_presentation_mute), if (muted) SunaroIcons.Play else SunaroIcons.Mic,
            canToggle, action = toggle)
    }
}

@Composable
private fun RowScope.ActionCircle(label: String, icon: ImageVector, enabled: Boolean, end: Boolean = false,
    action: () -> Unit) {
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        FilledIconButton(action, Modifier.size(60.dp), enabled = enabled,
            colors = if (end) IconButtonDefaults.filledIconButtonColors(
                containerColor = Color(0xFFC32C40), contentColor = Color.White)
            else IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface)) {
            SunaroIcon(icon, label, Modifier.rotate(if (end) 135f else 0f), size = 25.dp)
        }
        Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
