// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import io.sunaro.app.core.letters.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.*
import kotlin.math.roundToInt

@Immutable
internal data class CallPalette(
    val start: Color,
    val end: Color,
    val middle: Color,
    val bottom: Color,
    val ink: Color,
    val glow: Color,
    val control: Color,
    val controlInk: Color,
    val controlEdge: Color,
    val danger: Color,
    val onDanger: Color
)

internal sealed interface CallSetup {
    data class Message(val text: String) : CallSetup
    data object RestoreModel : CallSetup
    data object RequestMic : CallSetup
    data object Connecting : CallSetup
}

private fun callChroma(base: Color, minSaturation: Float, value: Float): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.RGBToHSV(
        (base.red * 255f).roundToInt().coerceIn(0, 255),
        (base.green * 255f).roundToInt().coerceIn(0, 255),
        (base.blue * 255f).roundToInt().coerceIn(0, 255), hsv
    )
    hsv[1] = maxOf(hsv[1], minSaturation)
    hsv[2] = value
    return Color(android.graphics.Color.HSVToColor(hsv))
}

private fun contrastRatio(a: Color, b: Color): Float {
    val first = a.luminance() + 0.05f
    val second = b.luminance() + 0.05f
    return maxOf(first, second) / minOf(first, second)
}

/** Picks the brighter or darker call ink across the whole gradient, including dynamic palettes. */
private fun callInk(start: Color, middle: Color, bottom: Color): Color {
    val dark = Color(0xFF141317)
    val light = Color(0xFFF7F5F2)
    fun worst(ink: Color) = minOf(contrastRatio(ink, start), contrastRatio(ink, middle), contrastRatio(ink, bottom))
    return if (worst(dark) >= worst(light)) dark else light
}

@Composable
internal fun rememberCallPalette(): CallPalette {
    val c = MaterialTheme.colorScheme
    val dark = LocalSunaroVisuals.current.isDark
    return remember(c.primary, c.tertiary, c.background, dark) {
        if (dark) {
            val start = callChroma(c.primary, 0.88f, 0.68f)
            val end = callChroma(c.tertiary, 0.80f, 0.56f)
            val bottom = lerp(end, c.background, 0.52f)
            val middle = lerp(start, end, 0.46f)
            CallPalette(
                start = start, end = end, middle = middle, bottom = bottom,
                ink = callInk(start, middle, bottom), glow = Color(0xFFFFD7B8),
                control = Color(0xFF24161A).copy(alpha = 0.72f), controlInk = Color(0xFFF7F5F2),
                controlEdge = Color(0xFFF7F5F2).copy(alpha = 0.24f),
                danger = Color(0xFFD9233C), onDanger = Color.White
            )
        } else {
            val start = callChroma(c.primary, 0.82f, 0.98f)
            val end = callChroma(c.tertiary, 0.72f, 0.96f)
            val middle = lerp(start, end, 0.42f)
            CallPalette(
                start = start, end = end, middle = middle, bottom = end,
                ink = callInk(start, middle, end), glow = Color(0xFFFFF4E6),
                control = Color(0xFFFFF8F1).copy(alpha = 0.90f), controlInk = Color(0xFF141317),
                controlEdge = Color(0xFF141317).copy(alpha = 0.14f),
                danger = Color(0xFFD9233C), onDanger = Color.White
            )
        }
    }
}

@Composable
internal fun CollapsedCallPill(palette: CallPalette, muted: Boolean, connected: Boolean, elapsed: String,
    onExpand: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().safeDrawingPadding().padding(top = 6.dp),
        contentAlignment = Alignment.TopCenter
    ) {
        val state = when {
            muted -> uiString(R.string.ui_dot_call_chrome_microphone_muted)
            connected -> uiString(R.string.ui_dot_call_chrome_call)
            else -> uiString(R.string.ui_dot_call_chrome_connecting)
        }
        Row(
            Modifier.heightIn(min = 48.dp).shadow(6.dp, CircleShape).clip(CircleShape)
                .background(Brush.horizontalGradient(listOf(palette.start, palette.end)))
                .border(1.dp, palette.ink.copy(alpha = 0.16f), CircleShape)
                .clickable(role = Role.Button, onClickLabel = uiString(R.string.ui_dot_call_chrome_expand_call), onClick = onExpand)
                .semantics { stateDescription = state }
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SunaroIcon(SunaroIcons.Handset, null, tint = palette.ink, size = 18.dp)
            Text(if (muted) uiString(R.string.ui_dot_call_chrome_muted, elapsed) else uiString(R.string.ui_dot_call_chrome_return_call, elapsed), color = palette.ink,
                style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun DotCallScreen(
    palette: CallPalette, started: Boolean, connected: Boolean, muted: Boolean, elapsed: String,
    active: Boolean, shape: Int, statusText: String?, engineLabel: String?, routeLabel: String,
    routeNote: String?, canSwitchRoute: Boolean, onSwitchRoute: () -> Unit, onCollapse: () -> Unit,
    onHangUp: () -> Unit, onToggleMute: () -> Unit, canToggle: Boolean, reduceMotion: Boolean,
    fontScale: Float, captionsNotice: String?, transcript: String, reply: String, setup: CallSetup?,
    onRestoreModel: () -> Unit, onRequestMic: () -> Unit, onEditText: () -> Unit, onClose: () -> Unit,
    onOpenVideo: (() -> Unit)? = null, onTools: (() -> Unit)? = null, overlay: (@Composable () -> Unit)? = null
) {
    val dark = LocalSunaroVisuals.current.isDark
    val ambient = LocalSunaroVisuals.current.microFx.breathingGlow && !reduceMotion
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(
                0f to palette.start, 0.46f to palette.middle, 1f to palette.bottom
            ))
            .drawBehind {
                if (size.minDimension <= 0f) return@drawBehind
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(palette.glow.copy(alpha = if (dark) 0.16f else 0.24f),
                            palette.glow.copy(alpha = 0f)),
                        center = Offset(size.width * 0.34f, size.height * 0.22f),
                        radius = size.minDimension * 0.82f
                    )
                )
                val veil = if (palette.ink.luminance() > 0.5f) Color.Black else Color.White
                drawRect(Brush.verticalGradient(
                    0f to veil.copy(alpha = 0.12f), 0.36f to veil.copy(alpha = 0.04f),
                    1f to veil.copy(alpha = 0.24f)
                ))
            }
            .safeDrawingPadding()
    ) {
        val landscape = maxWidth > maxHeight && maxWidth >= 440.dp
        val short = maxHeight < 560.dp
        val tight = landscape || short || fontScale > 1.2f
        val hasCaptions = transcript.isNotBlank() || reply.isNotBlank()
        val avatarSize = (maxHeight * when {
            landscape -> 0.32f
            hasCaptions -> 0.18f
            tight -> 0.22f
            else -> 0.26f
        }).coerceIn(76.dp, 208.dp)
        val spacing = if (tight) 8.dp else 16.dp
        val scrollHeader = maxHeight < 200.dp
        val header: @Composable () -> Unit = {
            if (started) CallTopBar(
                palette, routeLabel, canSwitchRoute, compactLabel = tight || fontScale > 1.15f,
                onSwitchRoute = onSwitchRoute, onCollapse = onCollapse
            )
        }
        Column(Modifier.fillMaxSize()) {
            if (!scrollHeader) header()
            if (overlay != null && started) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center) { overlay() }
                DotCallControls(palette, routeLabel, canSwitchRoute, onSwitchRoute, onHangUp, muted, canToggle,
                    onToggleMute, compact = true, iconsOnly = short, onOpenVideo = onOpenVideo, onTools = onTools,
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 4.dp))
            } else if (landscape) {
                Row(
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        Modifier.weight(0.82f).fillMaxHeight().verticalScroll(rememberScrollState())
                            .padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(spacing, Alignment.CenterVertically)
                    ) {
                        if (scrollHeader) header()
                        CallIdentity(palette, shape, active, started && !connected, avatarSize, started,
                            connected, elapsed, engineLabel, ambient)
                    }
                    Column(Modifier.weight(1.18f).fillMaxHeight()) {
                        Column(
                            Modifier.weight(1f).fillMaxWidth()
                                .verticalScroll(rememberScrollState(), reverseScrolling = started)
                                .padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)
                        ) {
                            CallDetails(palette, started, muted, statusText, routeNote, captionsNotice,
                                transcript, reply, setup, tight, onRestoreModel, onRequestMic,
                                onEditText = onEditText, onClose = onClose)
                        }
                        if (started) DotCallControls(
                            palette, routeLabel, canSwitchRoute, onSwitchRoute, onHangUp, muted, canToggle,
                            onToggleMute, compact = short, iconsOnly = scrollHeader, onOpenVideo = onOpenVideo, onTools = onTools,
                            modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 2.dp)
                        )
                    }
                }
            } else {
                Column(
                    // Keep the latest line visible while allowing manual scrollback.
                    Modifier.weight(1f).fillMaxWidth()
                        .verticalScroll(rememberScrollState(), reverseScrolling = started)
                        .padding(horizontal = 18.dp, vertical = spacing),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(spacing, Alignment.CenterVertically)
                ) {
                    if (scrollHeader) header()
                    CallIdentity(palette, shape, active, started && !connected, avatarSize, started,
                        connected, elapsed, engineLabel, ambient)
                    CallDetails(palette, started, muted, statusText, routeNote, captionsNotice,
                        transcript, reply, setup, tight, onRestoreModel, onRequestMic,
                        onEditText = onEditText, onClose = onClose)
                }
                if (started) DotCallControls(
                    palette, routeLabel, canSwitchRoute, onSwitchRoute, onHangUp, muted, canToggle,
                    onToggleMute, compact = short, iconsOnly = scrollHeader, onOpenVideo = onOpenVideo, onTools = onTools,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                        .padding(horizontal = 8.dp, vertical = if (short) 2.dp else 14.dp)
                )
            }
        }
    }
}

@Composable
private fun CallTopBar(palette: CallPalette, routeLabel: String, canSwitchRoute: Boolean,
    compactLabel: Boolean, onSwitchRoute: () -> Unit, onCollapse: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(
            onClick = onCollapse, modifier = Modifier.heightIn(min = 48.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = palette.ink),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
        ) {
            SunaroIcon(SunaroIcons.ChevronDown, null, size = 20.dp)
            Spacer(Modifier.width(4.dp))
            Text(if (compactLabel) uiString(R.string.ui_capture_sheet_collapse) else uiString(R.string.ui_dot_call_chrome_minimize_call), style = MaterialTheme.typography.labelLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            RouteBadge(palette, routeLabel, canSwitchRoute, onSwitchRoute)
        }
    }
}

@Composable
private fun RouteBadge(palette: CallPalette, routeLabel: String, canSwitch: Boolean, onSwitch: () -> Unit) {
    val interaction = if (canSwitch)
        Modifier.clickable(role = Role.Button, onClickLabel = uiString(R.string.ui_dot_call_chrome_switch_audio_output), onClick = onSwitch)
    else Modifier
    Row(
        Modifier.heightIn(min = 48.dp).clip(CircleShape).background(palette.control)
            .border(1.dp, palette.controlEdge, CircleShape).then(interaction)
            .semantics(mergeDescendants = true) {
                contentDescription = uiString(R.string.ui_dot_call_chrome_audio_output, routeLabel)
            }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        SunaroIcon(SunaroIcons.Waveform, null, size = 16.dp, tint = palette.controlInk)
        Text(uiString(R.string.ui_dot_call_chrome_audio_route, routeLabel), style = MaterialTheme.typography.labelMedium, color = palette.controlInk,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics {})
    }
}

@Composable
private fun CallIdentity(palette: CallPalette, shape: Int, active: Boolean, connecting: Boolean,
    avatarSize: Dp, started: Boolean, connected: Boolean, elapsed: String, engineLabel: String?,
    ambient: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DotCallAvatar(shape, active, connecting, avatarSize, palette, ambient)
        Text("Nim", style = MaterialTheme.typography.headlineMedium, color = palette.ink,
            fontWeight = FontWeight.SemiBold, maxLines = 1)
        if (started) {
            Text(if (connected) elapsed else uiString(R.string.ui_dot_call_chrome_connecting_2), style = MaterialTheme.typography.titleMedium,
                color = palette.ink, maxLines = 1)
            if (engineLabel != null) Text(engineLabel, style = MaterialTheme.typography.labelMedium,
                color = palette.ink.copy(alpha = 0.88f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun DotCallAvatar(shape: Int, active: Boolean, connecting: Boolean, diameter: Dp,
    palette: CallPalette, ambient: Boolean) {
    val animate = active && ambient
    val wave = if (animate) {
        val pulse = rememberInfiniteTransition(label = "dot_call_glow")
        pulse.animateFloat(
            0f, 1f,
            infiniteRepeatable(tween(if (connecting) 1350 else 2400, easing = FastOutSlowInEasing),
                RepeatMode.Reverse),
            label = "dot_call_radius"
        )
    } else null
    Box(Modifier.size(diameter), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val phase = wave?.value ?: 0.35f
            val radius = size.minDimension * (0.43f + 0.055f * phase)
            drawCircle(palette.glow.copy(alpha = 0.14f - 0.06f * phase), radius)
            drawCircle(palette.glow.copy(alpha = 0.34f - 0.16f * phase), radius,
                style = Stroke(1.dp.toPx()))
            drawCircle(palette.glow.copy(alpha = 0.22f), size.minDimension * 0.38f)
        }
        Jelly(shape, Modifier.fillMaxSize(0.72f), lively = animate, interactive = ambient)
    }
}

@Composable
private fun CallDetails(palette: CallPalette, started: Boolean, muted: Boolean, statusText: String?,
    routeNote: String?, captionsNotice: String?, transcript: String, reply: String, setup: CallSetup?,
    compact: Boolean, onRestoreModel: () -> Unit, onRequestMic: () -> Unit,
    onEditText: () -> Unit, onClose: () -> Unit) {
    Column(
        Modifier.widthIn(max = 520.dp).fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (routeNote != null) Text(
            routeNote, style = MaterialTheme.typography.bodySmall, color = palette.ink, textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        )
        if (captionsNotice != null) Text(
            captionsNotice, style = MaterialTheme.typography.bodySmall, color = palette.ink.copy(alpha = 0.9f),
            textAlign = TextAlign.Center
        )
        if (transcript.isNotBlank()) {
            CallCaptionCard(uiString(R.string.ui_dot_call_chrome_you), transcript, palette, compact)
            if (started) {
                TextButton(
                    onClick = onEditText,
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = palette.ink)
                ) { Text(stringResource(R.string.ui_dot_call_chrome_review_transcript)) }
            }
        }
        if (reply.isNotBlank()) CallCaptionCard("Nim", reply, palette, compact)
        if (started) {
            when {
                muted -> Text(
                    uiString(R.string.ui_dot_call_chrome_microphone_muted), style = MaterialTheme.typography.bodyMedium, color = palette.ink,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
                statusText != null -> Text(
                    statusText, style = MaterialTheme.typography.bodyMedium, color = palette.ink,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        } else {
            if (statusText != null) Text(
                statusText, style = MaterialTheme.typography.bodyMedium, color = palette.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
            when (setup) {
                is CallSetup.Message -> Text(
                    setup.text, style = MaterialTheme.typography.bodyMedium, color = palette.ink,
                    textAlign = TextAlign.Center
                )
                CallSetup.RestoreModel -> Column(
                    Modifier.widthIn(max = 360.dp).clip(RoundedCornerShape(28.dp))
                        .background(palette.control)
                        .border(1.dp, palette.controlEdge, RoundedCornerShape(28.dp))
                        .padding(horizontal = 20.dp, vertical = if (compact) 12.dp else 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(stringResource(R.string.ui_dot_call_chrome_model_chat_off), style = MaterialTheme.typography.titleMedium,
                        color = palette.controlInk, fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center)
                    Text(stringResource(R.string.ui_dot_call_chrome_you_can_also_resume_nim), style = MaterialTheme.typography.bodyMedium,
                        color = palette.controlInk.copy(alpha = 0.80f), textAlign = TextAlign.Center)
                    Button(onClick = onRestoreModel, modifier = Modifier.heightIn(min = 50.dp),
                        shape = CircleShape, colors = ButtonDefaults.buttonColors(
                            containerColor = palette.controlInk, contentColor = palette.control.copy(alpha = 1f)
                        )) {
                        SunaroIcon(SunaroIcons.Sparkle, null, size = 18.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.ui_dot_call_chrome_resume_model_chat), textAlign = TextAlign.Center)
                    }
                }
                CallSetup.RequestMic -> DotPillButton(uiString(R.string.ui_dot_call_chrome_request_microphone_access_again), palette, onRequestMic)
                CallSetup.Connecting -> if (statusText == null) Text(
                    uiString(R.string.ui_dot_call_chrome_connecting_2), style = MaterialTheme.typography.bodyMedium, color = palette.ink
                )
                null -> Unit
            }
            TextButton(
                onClick = onClose, modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = palette.ink)
            ) { Text(stringResource(R.string.ui_dot_call_chrome_back_chat)) }
        }
    }
}

@Composable
private fun CallCaptionCard(label: String, text: String, palette: CallPalette, compact: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
        color = palette.control, contentColor = palette.controlInk,
        border = BorderStroke(1.dp, palette.controlEdge)
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = if (compact) 8.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                color = palette.controlInk.copy(alpha = 0.80f), maxLines = 1)
            Text(text, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun DotPillButton(text: String, palette: CallPalette, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).clip(CircleShape).background(palette.control)
            .border(1.dp, palette.controlEdge, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = palette.controlInk, style = MaterialTheme.typography.labelLarge,
            maxLines = 2, textAlign = TextAlign.Center)
    }
}

@Composable
private fun DotCallControls(palette: CallPalette, routeLabel: String, canSwitch: Boolean,
    onSwitch: () -> Unit, onHangUp: () -> Unit, muted: Boolean, canToggle: Boolean,
    onToggle: () -> Unit, compact: Boolean, iconsOnly: Boolean, modifier: Modifier = Modifier,
    onOpenVideo: (() -> Unit)? = null, onTools: (() -> Unit)? = null) {
    val slot = if (iconsOnly) 48.dp else if (compact) 60.dp else 72.dp
    Row(
        modifier.widthIn(max = 376.dp).fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        if (onTools != null) DotAction(
            label = stringResource(R.string.ui_omni_tools_short), description = stringResource(R.string.ui_call_tools),
            icon = SunaroIcons.Tiles, enabled = true, container = palette.control, content = palette.controlInk,
            edge = palette.controlEdge, slot = slot, palette = palette, onClick = onTools
        )
        if (onOpenVideo != null) DotAction(
            label = stringResource(R.string.ui_omni_video), description = stringResource(R.string.ui_home_voice_video),
            icon = SunaroIcons.Camera, enabled = true, container = palette.control, content = palette.controlInk,
            edge = palette.controlEdge, slot = slot, palette = palette, onClick = onOpenVideo
        )
        // The route badge stays interactive in the header when both call actions are present.
        if (canSwitch && onTools == null) DotAction(
            label = routeLabel, description = uiString(R.string.ui_dot_call_chrome_switch_audio_output_currently, routeLabel),
            icon = if (routeLabel == uiString(R.string.ui_call_audio_and_session_earpiece)) SunaroIcons.Handset else SunaroIcons.Waveform,
            enabled = true, container = palette.control, content = palette.controlInk,
            edge = palette.controlEdge, slot = slot, palette = palette, onClick = onSwitch
        )
        DotAction(
            label = uiString(R.string.ui_call_presentation_hang_up), description = uiString(R.string.ui_dot_call_chrome_end_call), icon = SunaroIcons.Handset, enabled = true,
            container = palette.danger, content = palette.onDanger,
            edge = palette.onDanger.copy(alpha = 0.62f), slot = slot, palette = palette,
            hangUp = true, onClick = onHangUp
        )
        DotAction(
            label = if (muted) uiString(R.string.ui_call_presentation_resume) else uiString(R.string.ui_call_presentation_mute),
            description = if (muted) uiString(R.string.ui_dot_call_chrome_unmute_microphone) else uiString(R.string.ui_dot_call_chrome_mute_microphone),
            icon = if (muted) SunaroIcons.Play else SunaroIcons.Mic, enabled = canToggle,
            container = if (muted) palette.controlInk else palette.control,
            content = if (muted) palette.control.copy(alpha = 1f) else palette.controlInk,
            edge = palette.controlEdge, slot = slot, palette = palette, onClick = onToggle
        )
    }
}

@Composable
private fun RowScope.DotAction(label: String, description: String, icon: ImageVector, enabled: Boolean,
    container: Color, content: Color, edge: Color, slot: Dp, palette: CallPalette,
    hangUp: Boolean = false, onClick: () -> Unit) {
    val diameter = if (hangUp) slot else (slot - 8.dp).coerceAtLeast(48.dp)
    Column(Modifier.weight(1f).clip(RoundedCornerShape(24.dp))
        .clickable(enabled = enabled, role = Role.Button, onClickLabel = description, onClick = onClick)
        .semantics {
            contentDescription = label
            if (!enabled) disabled()
        }, horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.height(slot), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(diameter).clip(CircleShape)
                    .background(if (enabled) container else container.copy(alpha = 0.55f))
                    .border(1.dp, edge, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                SunaroIcon(
                    icon, null, modifier = if (hangUp) Modifier.rotate(135f) else Modifier,
                    tint = if (enabled) content else content.copy(alpha = 0.55f),
                    size = if (hangUp) 28.dp else 24.dp
                )
            }
        }
        if (slot > 48.dp) Text(label, style = MaterialTheme.typography.labelLarge, color = palette.ink, maxLines = 1,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            modifier = Modifier.clearAndSetSemantics {})
    }
}
