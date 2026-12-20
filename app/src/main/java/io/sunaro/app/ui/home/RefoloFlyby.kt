// Softea · GitHub @JumpTea. Visual assets and embedded artwork: see ASSETS.md and NOTICE.
package io.sunaro.app.ui.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.core.brain.RefoloVisits
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

private const val DURATION_MS = 6_800

// Measured from the avatar centre. An ellipse keeps both passes clear of the greeting.
internal fun flightPosition(t: Float, edge: Float, radius: Float, side: Float): Offset {
    fun ease(x: Float) = x * x * (3f - 2f * x)
    val x: Float
    val y: Float
    when {
        t < 0.18f -> {
            val peek = sin(PI.toFloat() * t / 0.18f)
            x = edge - radius * (0.16f + 0.26f * peek)
            y = -radius * 0.34f * peek
        }
        t < 0.34f -> {
            val u = (t - 0.18f) / 0.16f
            x = (edge - radius * 0.16f) * (1f - ease(u)) + radius * ease(u)
            y = radius * 0.34f * sin(PI.toFloat() * u)
        }
        t < 0.84f -> {
            val u = (t - 0.34f) / 0.5f
            val angle = (4 * PI * u).toFloat()
            x = radius * cos(angle)
            y = -radius * 0.77f * sin(angle)
        }
        else -> {
            val u = (t - 0.84f) / 0.16f
            x = radius + (edge - radius) * ease(u)
            y = -radius * 0.42f * sin(PI.toFloat() * u)
        }
    }
    return Offset(side * x, y)
}

@Composable
internal fun RefoloFlyby(modifier: Modifier, visits: RefoloVisits, width: Dp, idle: Boolean) {
    val wait = remember(visits) { visits.idleDelay() } ?: return
    val style = LocalSunaroVisuals.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (!idle || !style.microFx.breathingGlow || !LocalWindowInfo.current.isWindowFocused ||
        !lifecycle.isAtLeast(Lifecycle.State.RESUMED)) return

    val side = remember { if (Random.nextBoolean()) 1f else -1f }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(visits, width, style.formName) {
        progress.snapTo(0f)
        delay(wait)
        if (visits.claim()) {
            progress.animateTo(1f, tween(DURATION_MS, easing = LinearEasing))
        }
    }
    val accent = MaterialTheme.colorScheme.primary
    val light = MaterialTheme.colorScheme.tertiary
    val core = MaterialTheme.colorScheme.onPrimary
    Canvas(modifier) {
        val t = progress.value
        if (t <= 0f || t >= 1f) return@Canvas
        val edge = width.toPx() / 2f
        val radius = minOf(size.width * 0.56f, edge * 0.68f)
        val dot = (radius * 0.12f).coerceIn(5.dp.toPx(), 9.dp.toPx())
        val fade = minOf(t / 0.045f, (1f - t) / 0.075f, 1f)
        val head = center + flightPosition(t, edge, radius, side)
        clipRect(center.x - edge, 0f, center.x + edge, size.height) {
            drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.4f * fade),
                accent.copy(alpha = 0f)), head, dot * 3f), dot * 3f, head)
            for (i in 1..22) {
                val f = i / 23f
                val point = center + flightPosition((t - f * 0.045f).coerceAtLeast(0f), edge, radius, side)
                drawCircle(lerp(accent, light, f), dot * (0.56f - f * 0.43f), point, fade * (1f - f))
            }
            drawCircle(accent, dot, head, fade)
            drawCircle(core, dot * 0.43f, head, fade)
        }
    }
}
