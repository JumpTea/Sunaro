// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.appearance.SpiritMotion
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.Mood
import io.sunaro.app.core.brain.WindSpirit
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal fun windFlightTarget(edge: Boolean, busy: Boolean, writing: Boolean, reading: Boolean, keyboard: Boolean) =
    when {
        reading || keyboard -> 0f
        busy -> 1f
        writing -> if (edge) 0.38f else 0.6f
        else -> 0f
    }

/** Lazy item offsets are relative to the area after top padding. */
internal fun windReplyY(offset: Int?, padding: Int, height: Float, margin: Float): Float {
    if (height <= 2 * margin) return height.coerceAtLeast(0f) / 2
    val start = offset?.let { it.toFloat() + padding } ?: (height * 0.25f)
    return (start + margin).coerceIn(margin, height - margin)
}

/** A passive layer below text, clipped to the viewport between header and composer. */
@Composable
internal fun RoamingSpirit(list: LazyListState, lines: List<ChatLine>, mood: Mood, busy: Boolean, reading: Boolean) {
    val visuals = LocalSunaroVisuals.current
    val spirit = visuals.spirit
    val edge = visuals.spiritMotion == SpiritMotion.EDGE
    val lively = spirit == WindSpirit.REFOLO
    val life by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (!life.isAtLeast(Lifecycle.State.RESUMED) || !visuals.microFx.breathingGlow) return
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val parked = reading || keyboard
    val rest = animateFloatAsState(if (parked) 1f else 0f, tween(360), label = "settle")
    val listening = LocalWindActivity.current == WindActivity.WRITING
    val flight = remember(spirit, edge) { Animatable(0f) }
    val target = windFlightTarget(edge, busy, listening, reading, keyboard)
    LaunchedEffect(flight, target, parked) {
        flight.animateTo(target, tween(if (parked) 360 else if (lively) 720 else 1120))
    }
    val cycle = if (!edge) rememberInfiniteTransition(label = "drift").animateFloat(
        0f, (PI * 2).toFloat(),
        infiniteRepeatable(tween(if (lively) 12200 else 19800, easing = LinearEasing)),
        label = "drift-cycle"
    ) else null
    val replyId = lines.lastOrNull { it.role == ChatRole.ASSISTANT && it.kind == io.sunaro.app.core.brain.ChatLineKind.TEXT }?.id
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        if (constraints.maxWidth == 0 || constraints.maxHeight == 0) return@BoxWithConstraints
        val viewportWidth = constraints.maxWidth.toFloat()
        val viewportHeight = constraints.maxHeight.toFloat()
        ParticleSpirit(
            modifier = Modifier.size(74.dp).graphicsLayer {
                val info = list.layoutInfo
                val visible = info.visibleItemsInfo
                val first = visible.firstOrNull()?.let { it.offset.toFloat() + info.beforeContentPadding } ?: 0f
                val last = visible.lastOrNull { it.key == replyId }
                val reply = windReplyY(last?.offset, info.beforeContentPadding, viewportHeight, 14.dp.toPx())
                val room = (first - size.height).coerceAtLeast(0f)
                val glide = flight.value * (1f - rest.value)
                val settled = rest.value
                val t = if (settled >= 1f) 0f else cycle?.value ?: 0f
                val margin = minOf(12.dp.toPx(), viewportWidth / 2, viewportHeight / 2)
                val space = (room / size.height).coerceIn(0f, 1f)
                val wander = (1f - settled) * space * (1f - glide)
                val x = if (edge) {
                    margin + (viewportWidth - 2 * margin) * (glide * 3f - 2f).coerceIn(0f, 1f)
                } else {
                    val centre = viewportWidth * (0.5f + 0.32f * sin(t + 0.32f * cos(3f * t)))
                    margin + (centre - margin) * wander
                }
                val y = if (edge) {
                    reply + (viewportHeight - margin - reply) * (glide * 1.5f).coerceAtMost(1f)
                } else {
                    val driftY = size.height * 0.5f + room * (0.53f + 0.39f * sin(2f * t))
                    val side = viewportHeight * (0.43f + 0.34f * cos(t) * (1f - settled))
                    side + (driftY - side) * wander
                }
                translationX = (x + (margin - x) * settled) - size.width / 2
                translationY = (y + (viewportHeight * 0.43f - y) * settled).coerceIn(margin, viewportHeight - margin) - size.height / 2
                val expansion = if (edge) 0f else wander
                scaleX = 0.68f + expansion * 0.32f
                scaleY = scaleX
                alpha = 0.82f + 0.18f * expansion - 0.56f * settled
            },
            spirit = spirit, mood = mood, active = busy && !parked, miniature = true
        )
    }
}
