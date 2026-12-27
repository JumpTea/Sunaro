// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.onboarding

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.sunaro.app.R
import io.sunaro.app.ui.theme.SunaroSpace
import kotlin.math.roundToInt

@Composable
internal fun InitiativeSlider(level: Int, change: (Int) -> Unit, onTurn: ((Float?) -> Unit)? = null) {
    var selected by remember(level) { mutableIntStateOf(level.coerceIn(0, 2)) }
    var drag by remember { mutableStateOf<InitiativePosition?>(null) }
    var focused by remember { mutableStateOf(false) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // The ongoing pointer handler must see the current selection after every commit.
    // References to a local function can compare equal across different captured levels.
    val choose: (Int) -> Unit = { next ->
        selected = next.coerceIn(0, 2)
        if (level != selected) change(selected)
    }
    val previewLevel = drag?.level ?: selected
    val title = stringResource(R.string.nim_level)
    val labels = listOf(stringResource(R.string.nim_quiet), stringResource(R.string.nim_remind),
        stringResource(R.string.nim_level_active))
    Column(Modifier.fillMaxWidth().padding(vertical = SunaroSpace.sm)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
            // Material supplies focus and range semantics. Only the star track
            // handles touch, so vertical drift cannot make a second recognizer save a tap.
            val clear = Color.Transparent
            Slider(
                value = selected.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = clear, activeTrackColor = clear, inactiveTrackColor = clear,
                    activeTickColor = clear, inactiveTickColor = clear
                ),
                onValueChange = { selected = it.roundToInt() },
                steps = 1, valueRange = 0f..2f,
                onValueChangeFinished = { choose(selected) },
                modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
                    .onPreviewKeyEvent { event ->
                        val next = when (event.key) {
                            Key.DirectionLeft -> selected + if (rtl) 1 else -1
                            Key.DirectionRight -> selected + if (rtl) -1 else 1
                            Key.DirectionUp -> selected + 1
                            Key.DirectionDown -> selected - 1
                            Key.MoveHome -> 0
                            Key.MoveEnd -> 2
                            else -> return@onPreviewKeyEvent false
                        }
                        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0 &&
                            drag == null && next in 0..2 && next != selected) choose(next)
                        true
                    }.semantics {
                        contentDescription = title
                        stateDescription = labels[selected]
                    }
            )
            Box(Modifier.matchParentSize().initiativeDrag({ drag = it }, onTurn, choose),
                contentAlignment = androidx.compose.ui.Alignment.Center) {
                StarTrack(selected, drag?.star, focused)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val style = MaterialTheme.typography.labelLarge
            val measurer = rememberTextMeasurer()
            val gap = SunaroSpace.sm
            val needed = labels.maxOf { measurer.measure(it, style, softWrap = false).size.width }
            val wrap = with(androidx.compose.ui.platform.LocalDensity.current) {
                3 * needed + 2 * gap.roundToPx() > constraints.maxWidth
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                labels.forEachIndexed { index, label ->
                    val caption = if (wrap && label.length == 4) label.chunked(2).joinToString("\n") else label
                    Text(caption, Modifier.weight(1f), style = style,
                        textAlign = when (index) { 0 -> TextAlign.Start; 1 -> TextAlign.Center; else -> TextAlign.End },
                        color = if (index == previewLevel) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        // Preview the next level inside the committed description's bounds. Expanding the
        // longer text during a drag would move the track away from the finger on first run.
        val committed = level.coerceIn(0, 2)
        val preview = previewLevel != committed
        val body = MaterialTheme.typography.bodyMedium
        Box(Modifier.fillMaxWidth().padding(top = SunaroSpace.sm).animateContentSize(tween(190))) {
            Text(stringResource(initiativeDetail(committed)),
                if (preview) Modifier.clearAndSetSemantics {}.alpha(0f) else Modifier, style = body)
            if (preview) Text(stringResource(initiativeDetail(previewLevel)), Modifier.matchParentSize(),
                style = body, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun initiativeDetail(level: Int) = when (level) {
    0 -> R.string.nim_quiet_detail
    1 -> R.string.nim_remind_detail
    else -> R.string.nim_level_active_detail
}

internal val StarTrackHeight = 36.dp

@Composable
private fun StarTrack(level: Int, dragging: Float?, focused: Boolean) {
    val fx = LocalSunaroVisuals.current
    val motion = fx.microFx.breathingGlow && fx.microFx.intensity > 0f
    // Ease the star over the edge of each detent. Haptics and logo rotation still follow
    // the pointer immediately, independent of this visual settling.
    val phase by animateFloatAsState(dragging ?: (level / 2f), when {
        !motion -> tween(0)
        dragging != null -> spring(stiffness = 2_600f, visibilityThreshold = .0006f)
        else -> tween(340)
    }, label = "star")
    val sky = remember(fx.edgeA, fx.edgeB) {
        Brush.horizontalGradient(listOf(lerp(Color.Black, fx.edgeA, .22f),
            lerp(Color.Black, fx.edgeB, .45f), lerp(Color.Black, fx.edgeA, .34f)))
    }
    val outline = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.fillMaxWidth().height(StarTrackHeight).drawBehind {
        if (focused) {
            val pad = 3.dp.toPx()
            drawRoundRect(outline, Offset(-pad, -pad), Size(size.width + 2 * pad, size.height + 2 * pad),
                CornerRadius(center.y + pad), style = Stroke(1.5.dp.toPx()))
        }
    }.clip(CircleShape)) {
        drawRect(sky)
        val p = if (layoutDirection == LayoutDirection.Rtl) 1f - phase else phase
        val x = center.y + (size.width - size.height) * p
        val planet = Offset(x, center.y)
        val glow = lerp(fx.edgeA, fx.edgeB, phase)
        drawCircle(Brush.radialGradient(listOf(glow, Color.Transparent), planet, 66.dp.toPx()),
            66.dp.toPx(), planet)
        repeat(62) { i ->
            val px = ((i * 67 % 101) / 101f + p * (.04f + i % 4 * .025f)) % 1f * size.width
            val point = Offset(px, (i * 43 % 97) / 97f * size.height)
            val radius = (.45f + i % 5 * .16f).dp.toPx()
            drawCircle(Color.White.copy(alpha = .38f + i % 4 * .18f), radius, point)
            if (i % 7 == 0) {
                val h = Offset(2.6f * radius, 0f)
                val v = Offset(0f, 3.6f * radius)
                drawLine(Color.White, point - h, point + h, radius)
                drawLine(Color.White, point - v, point + v, radius)
            }
        }
        for (stop in listOf(center.y, center.x, size.width - center.y))
            drawCircle(Color.White, 3.dp.toPx(), Offset(stop, center.y), style = Stroke(1.dp.toPx()))
        drawCircle(Color.White.copy(alpha = .55f), 14.dp.toPx(), planet, style = Stroke(1.dp.toPx()))
        drawCircle(Brush.radialGradient(listOf(Color.White, lerp(Color.White, glow, .55f)),
            planet - Offset(3.dp.toPx(), 4.dp.toPx()), 15.dp.toPx()), 11.dp.toPx(), planet)
    }
}
