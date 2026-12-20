// Softea · GitHub @JumpTea. Visual assets and embedded artwork: see ASSETS.md and NOTICE.
package io.sunaro.app.ui.home

import androidx.core.graphics.withTranslation
import android.graphics.Paint
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.core.brain.Mood
import io.sunaro.app.core.brain.WindSpirit
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlin.math.PI
import kotlin.math.sin

internal enum class WindActivity { IDLE, WRITING, WAITING, RESPONDING, READING }

internal fun windActivity(reading: Boolean, writing: Boolean, busy: Boolean, streaming: Boolean) = when {
    reading -> WindActivity.READING
    busy && streaming -> WindActivity.RESPONDING
    busy -> WindActivity.WAITING
    writing -> WindActivity.WRITING
    else -> WindActivity.IDLE
}

internal val LocalWindActivity = androidx.compose.runtime.compositionLocalOf { WindActivity.IDLE }

/** Translucent graphite on light surfaces, silver on dark ones. */
@Composable
internal fun ParticleSpirit(
    modifier: Modifier,
    spirit: WindSpirit,
    mood: Mood,
    active: Boolean = false,
    energy: State<Float>? = null,
    miniature: Boolean = false,
    ambient: Boolean = false,
    roaming: Boolean = false
) {
    val style = LocalSunaroVisuals.current
    val fx = style.microFx
    val trace = style.growth[spirit]
    val lively = spirit == WindSpirit.REFOLO
    val inkOnly = style.lookOf(spirit) == io.sunaro.app.appearance.SpiritLook.INK
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val animate = fx.breathingGlow && lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val speed = fx.glowSpeed.coerceIn(0.4f, 2f) * (1f + trace.tilt * 0.16f)
    val phase = if (animate) rememberInfiniteTransition(label = "wind").animateFloat(
        0f, 1f, infiniteRepeatable(tween(((if (lively) 14500 else 19200) / speed).toInt(),
            easing = LinearEasing)), label = "current"
    ) else null
    val activity = LocalWindActivity.current
    val listening = activity == WindActivity.WRITING
    val excursion = remember(spirit) { Animatable(0f) }
    LaunchedEffect(animate, roaming, active, spirit, listening) {
        if (!animate || !roaming) {
            excursion.snapTo(0f)
            return@LaunchedEffect
        }
        if (listening) {
            excursion.animateTo(if (lively) 0.24f else 0.15f, tween(if (lively) 280 else 460))
        } else if (active) {
            excursion.animateTo(-0.09f, tween(150))
            excursion.animateTo(1f, tween(if (lively) 320 else 480, easing = FastOutSlowInEasing))
            excursion.animateTo(0.68f, tween(450))
        } else {
            excursion.animateTo(0f, androidx.compose.animation.core.spring(
                dampingRatio = if (lively) 0.52f else 0.75f, stiffness = if (lively) 130f else 65f))
            var side = -1f
            while (true) {
                delay(if (lively) 7200L else 11000L)
                excursion.animateTo(side * (if (lively) 0.5f else 0.34f), tween(if (lively) 480 else 850))
                excursion.animateTo(0f, tween(1150))
                side = -side
            }
        }
    }
    val attention = if (animate && !roaming) animateFloatAsState(if (listening) 1f else 0f,
        tween(if (lively) 320 else 560), label = "wind-attention") else null
    val focus = if (animate && energy == null) animateFloatAsState(when {
        activity == WindActivity.RESPONDING -> 0.44f
        active -> 1f
        listening -> 0.34f
        else -> 0f
    }, tween(if (lively) 340 else 520), label = "concentrate") else null
    val spread = if (animate) animateFloatAsState(when (mood) {
        Mood.CONCERNED -> 0.79f
        Mood.FOCUSED -> 0.85f
        Mood.PLAYFUL -> 1.14f
        Mood.CURIOUS -> 1.07f
        else -> 1f
    }, tween(1000), label = "spread") else null
    val targetTint = if (mood != Mood.CALM) style.moodColor(mood)
        else if (inkOnly) Color(0xFFCAD2DE)
        else if (lively) Color(0xFF48D9ED) else Color(0xFFFFB240)
    val tint = if (animate) animateColorAsState(targetTint, tween(1000), label = "wind_tint") else null
    val count = when {
        ambient -> 360
        miniature -> 158
        else -> 485 + trace.stage * 26
    }
    val field = remember(count, lively) { WindField(count, lively) }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND } }
    Canvas(modifier) {
        if (size.isEmpty()) return@Canvas
        val t = phase?.value ?: 0.12f
        val pulse = sin(t * (6 * PI).toFloat())
        val response = if (animate) energy?.value ?: focus?.value ?: 0f else 0f
        val accent = tint?.value ?: targetTint
        val diameter = if (ambient) size.width * 1.36f else size.minDimension
        val excursionFraction = if (animate && roaming) excursion.value else 0f
        val travel = ((size.width - diameter) * 0.44f).coerceIn(0f, diameter * 1.15f)
        val lean = (attention?.value ?: 0f) * (if (lively) 0.07f else 0.04f)
        val arc = (sin(excursionFraction * PI.toFloat()) * 0.13f + lean) * diameter
        val anchor = if (ambient) Offset(center.x,
            if (fx.glowPosition.atBottom(style.isDark, style.ambient)) size.height else 0f)
            else center + Offset(excursionFraction * travel, arc)
        val neutral = inkOnly && mood == Mood.CALM
        if (!ambient && !neutral) {
            val opacity = if (inkOnly) 0.17f else 0.26f
            val glowRadius = diameter * (0.48f + 0.035f * pulse)
            drawCircle(Brush.radialGradient(
                0f to accent.copy(alpha = opacity),
                0.56f to accent.copy(alpha = opacity * 0.46f),
                1f to Color.Transparent, center = anchor, radius = glowRadius
            ), radius = glowRadius, center = anchor)
        }
        val trail = if (animate && roaming) (excursion.velocity / 6f).coerceIn(-0.65f, 0.65f) else 0f
        field.update(t, response, trace.growth, trace.tilt, spread?.value ?: 1f, trail)
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            native.withTranslation(anchor.x, anchor.y) {
                native.scale(diameter, if (ambient) diameter * 0.72f else diameter)
                val graphite = if (style.isDark) Color(0xFFECEDF1) else Color(0xFF17191C)
                val silver = if (style.isDark) Color(0xFFB6BCC6) else Color(0xFF51565D)
                val origin = when {
                    inkOnly -> graphite
                    lively && style.isDark -> Color(0xFF7EE7E8)
                    lively -> Color(0xFF175B9A)
                    style.isDark -> Color(0xFFFFCB7B)
                    else -> Color(0xFFBA5319)
                }
                val mid = if (neutral) silver else lerp(origin, accent, if (inkOnly) 0.33f else 0.62f)
                val rim = if (neutral) graphite else accent
                val base = if (miniature) 0.037f else 0.022f
                val end = count * 2
                val first = (count * 0.25f).toInt() * 2
                val second = (count * 0.56f).toInt() * 2
                val third = (count * 0.86f).toInt() * 2
                fun dots(start: Int, stop: Int, color: Color, alpha: Float, width: Float) {
                    paint.color = color.copy(alpha = alpha.coerceIn(0f, 1f)).toArgb()
                    paint.strokeWidth = width
                    native.drawPoints(field.points, start, stop - start, paint)
                }
                if (ambient) {
                    dots(0, end, if (neutral) silver else accent, 0.16f * fx.glowIntensity, 0.0035f)
                } else {
                    // Back to front. Overlap makes the core luminous without a solid disc.
                    dots(0, first, mid, 0.26f, base * 1.48f)
                    dots(first, second, origin, 0.58f, base * 1.04f)
                    dots(second, third, mid, 0.73f, base * 0.70f)
                    dots(third, end, rim, 0.90f, base * 0.55f)
                }
            }
        }
    }
}
