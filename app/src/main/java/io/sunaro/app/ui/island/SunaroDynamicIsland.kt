// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.island

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.sunaro.app.R
import io.sunaro.app.core.surface.*
import io.sunaro.app.core.vision.OmnimodalCallEngine
import io.sunaro.app.ui.shell.rememberReduceMotion
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.sin

private val Glass = Color(0xFF151418).copy(alpha = 0.94f)
private val Amber = Color(0xFFFFCD83)
private val Ink = Color(0xFFFAF6F1)

private fun IslandActivityKind.icon() = when (this) {
    IslandActivityKind.VIDEO_CALL -> SunaroIcons.Camera
    IslandActivityKind.VOICE_CALL -> SunaroIcons.Handset
    IslandActivityKind.TOOL_RUNNING -> SunaroIcons.Waveform
    IslandActivityKind.WORKFLOW_PENDING, IslandActivityKind.MORNING_BRIEF -> SunaroIcons.Note
    IslandActivityKind.STREAMING_REPLY -> SunaroIcons.Sparkle
}

@Composable
internal fun SunaroDynamicIsland(
    dynamicIslandEnabled: Boolean,
    snapshot: LiveIslandSnapshot,
    onCommand: (IslandCommand) -> Unit
) {
    if (!dynamicIslandEnabled || !snapshot.active) return
    val kind = snapshot.kind ?: return
    // Back, gestures and action callbacks must all belong to the same primary session.
    key(kind, snapshot.launchTarget, snapshot.startedAtMs) {
        IslandSurface(snapshot, kind, onCommand)
    }
}

@Composable
private fun IslandSurface(
    snapshot: LiveIslandSnapshot,
    kind: IslandActivityKind,
    onCommand: (IslandCommand) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val reduce = rememberReduceMotion()
    val haptic = rememberActionHaptic()
    val accent = lerp(MaterialTheme.colorScheme.primary, Amber, .76f)
    val collapse = stringResource(R.string.ui_island_collapse)
    val expand = stringResource(R.string.ui_island_expand)
    val duration = islandDuration(snapshot.startedAtMs, snapshot.elapsedMs)
    val phase = motionPhase(reduce || snapshot.muted)
    val shape = RoundedCornerShape(if (expanded) 28.dp else 24.dp)
    val morph = if (reduce) Modifier else Modifier.animateContentSize(
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        alignment = Alignment.TopCenter
    )
    fun close() { expanded = false }
    fun send(command: IslandCommand) {
        haptic()
        close()
        onCommand(command)
    }

    BackHandler(enabled = expanded) { expanded = false }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        if (expanded) {
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .36f))
                .clickable(onClickLabel = collapse, onClick = ::close))
        }
        Row(
            Modifier.windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
                .padding(horizontal = 12.dp, vertical = 2.dp).widthIn(max = 368.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val touch = if (expanded) Modifier.swipeUp(::close) else Modifier
                .clickable(role = Role.Button, onClickLabel = expand) { haptic(); expanded = true }
            Box(Modifier.weight(1f, fill = false).heightIn(min = 48.dp).then(touch),
                contentAlignment = Alignment.Center) {
                Box(Modifier.shadow(10.dp, shape, ambientColor = accent, spotColor = Color.Black)
                    .clip(shape).background(Glass)
                    .border(1.dp, Brush.linearGradient(listOf(
                        accent.copy(alpha = .60f), Ink.copy(alpha = .16f),
                        Color.Transparent, accent.copy(alpha = .25f)
                    )), shape).then(morph)) {
                    if (expanded) {
                        ExpandedIsland(snapshot, kind, duration, accent, phase, ::close, ::send)
                    } else {
                        Row(Modifier.heightIn(min = 38.dp).padding(horizontal = 13.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(kind.icon(), null, Modifier.size(19.dp), tint = accent)
                            Text(snapshot.title, Modifier.weight(1f, fill = false), color = Ink,
                                fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            ClockText(duration, accent)
                            Equalizer(snapshot, phase, accent)
                        }
                    }
                }
            }
            if (!expanded) snapshot.satellite?.let { Satellite(it, phase, accent) }
        }
    }
}

private fun Modifier.swipeUp(close: () -> Unit) = pointerInput(Unit) {
    var dy = 0f
    detectVerticalDragGestures(
        onDragStart = { dy = 0f },
        onDragEnd = { if (dy < -24.dp.toPx()) close() }
    ) { change, amount ->
        change.consume()
        dy += amount
    }
}

@Composable
private fun ExpandedIsland(
    snapshot: LiveIslandSnapshot, kind: IslandActivityKind, duration: String,
    accent: Color, phase: State<Float>?, close: () -> Unit, send: (IslandCommand) -> Unit
) {
    val collapse = stringResource(R.string.ui_island_collapse)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 10.dp, bottom = 16.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(
            role = Role.Button, onClickLabel = collapse, onClick = close
        ), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(kind.icon(), null, Modifier.size(23.dp), tint = accent)
            Text(snapshot.title, Modifier.weight(1f), color = Ink, fontSize = 16.sp,
                lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            ClockText(duration, accent)
            Icon(SunaroIcons.ChevronDown, null, Modifier.size(18.dp).rotate(180f), tint = Ink)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Equalizer(snapshot, phase, accent)
            Text(snapshot.subtitle.ifBlank { snapshot.safeLockscreenTitle }, color = Ink.copy(alpha = .8f),
                fontSize = 14.sp, lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            if (kind == IslandActivityKind.VOICE_CALL || kind == IslandActivityKind.VIDEO_CALL) {
                Action(SunaroIcons.ArrowUp, stringResource(R.string.ui_letters_screen_return_call),
                    accent, Glass.copy(alpha = 1f)) { send(IslandCommand.ExpandCall) }
            } else snapshot.launchTarget?.let {
                Action(SunaroIcons.ChevronRight, stringResource(R.string.ui_island_open),
                    accent, Glass.copy(alpha = 1f)) { send(IslandCommand.OpenTarget(it)) }
            }
            if (snapshot.canToggleCamera) {
                Action(SunaroIcons.Camera,
                    stringResource(if (snapshot.cameraOn) R.string.live_camera_close else R.string.live_camera),
                    crossed = !snapshot.cameraOn) { send(IslandCommand.ToggleCamera) }
            }
            if (snapshot.canToggleMute) {
                Action(SunaroIcons.Mic, stringResource(if (snapshot.muted) R.string.ui_dot_call_chrome_unmute_microphone
                    else R.string.ui_dot_call_chrome_mute_microphone),
                    crossed = snapshot.muted) { send(IslandCommand.ToggleMute) }
            }
            if (snapshot.canEndCall) {
                Action(SunaroIcons.Handset, stringResource(R.string.ui_dot_call_chrome_end_call),
                    Color(0xFFD73546), rotation = 135f) { send(IslandCommand.EndCall) }
            }
        }
    }
}

@Composable
private fun Action(
    icon: ImageVector, label: String, fill: Color = Ink.copy(alpha = .13f),
    tint: Color = Ink, crossed: Boolean = false, rotation: Float = 0f, click: () -> Unit
) {
    Box(Modifier.size(48.dp).clip(CircleShape).background(fill)
        .clickable(role = Role.Button, onClick = click)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(22.dp).rotate(rotation), tint = tint)
        if (crossed) Canvas(Modifier.size(21.dp)) {
            drawLine(tint, Offset.Zero, Offset(size.width, size.height), 2.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable
private fun islandDuration(start: Long, elapsed: Long): String {
    var tick by remember(start) { mutableLongStateOf(0L) }
    LaunchedEffect(start) {
        if (start > 0L) while (true) {
            tick = (SystemClock.elapsedRealtime() - start).coerceAtLeast(0)
            delay(1000L - tick % 1000L)
        }
    }
    val seconds = maxOf(tick, elapsed) / 1000L
    return remember(start, seconds) {
        if (start > 0L || seconds > 0) OmnimodalCallEngine.formatElapsed(seconds * 1000) else ""
    }
}

@Composable
private fun ClockText(duration: String, accent: Color) {
    if (duration.isEmpty()) return
    Text(duration, color = accent, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1,
        fontWeight = FontWeight.Medium, style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
}

@Composable
private fun motionPhase(still: Boolean): State<Float>? {
    if (still) return null
    val motion = rememberInfiniteTransition(label = "island")
    return motion.animateFloat(0f, 6.2831855f,
        infiniteRepeatable(tween(4800, easing = LinearEasing)), label = "orbit")
}

@Composable
private fun Equalizer(snapshot: LiveIslandSnapshot, phase: State<Float>?, accent: Color) {
    val power = if (phase == null) 0f else snapshot.audioEnergy
    Canvas(Modifier.size(24.dp, 20.dp)) {
        val step = size.width / 5
        repeat(5) { i ->
            val wave = .5f + .5f * sin((phase?.value ?: 0f) * (4 + i % 3) + i * 1.55f)
            val height = if (snapshot.muted) .14f else .16f + (.16f + power * .67f) * wave
            val half = size.height * height / 2
            val x = step * (i + .5f)
            drawLine(if (snapshot.muted) Ink.copy(alpha = .55f) else accent,
                Offset(x, center.y - half), Offset(x, center.y + half), step * .55f, StrokeCap.Round)
        }
    }
}

@Composable
private fun Satellite(satellite: IslandSatellite, phase: State<Float>?, accent: Color) {
    val title = satellite.safeTitle.ifBlank { stringResource(satellite.kind.islandLabel()) }
    val label = if (satellite.pendingCount > 0)
        stringResource(R.string.ui_island_badge, title, satellite.pendingCount) else title
    Box(Modifier.padding(start = 7.dp).size(40.dp).graphicsLayer {
        translationX = cos(phase?.value ?: 0f) * 1.5.dp.toPx()
        translationY = sin(phase?.value ?: 0f) * 2.dp.toPx()
    }.shadow(5.dp, CircleShape).background(Glass, CircleShape)
        .border(1.dp, accent.copy(alpha = .35f), CircleShape)
        .semantics(mergeDescendants = true) { contentDescription = label },
        contentAlignment = Alignment.Center) {
        if (satellite.badgeText.isBlank()) Icon(satellite.kind.icon(), null, Modifier.size(18.dp), tint = accent)
        else Text(satellite.badgeText, color = accent, fontWeight = FontWeight.SemiBold,
            fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1)
    }
}
