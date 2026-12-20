// Softea · GitHub @JumpTea. Visual assets and embedded artwork: see ASSETS.md and NOTICE.
package io.sunaro.app.ui.home

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import io.sunaro.app.core.brain.Mood
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import kotlin.math.cos
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import io.sunaro.app.core.brain.Ring
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlin.math.PI
import kotlin.math.sin

@Composable
internal fun CompanionAvatar(
    modifier: Modifier,
    mood: Mood = Mood.CALM,
    active: Boolean = false,
    energy: State<Float>? = null,
    miniature: Boolean = false
) {
    val visuals = LocalSunaroVisuals.current
    if (visuals.personalized) {
        PersonalPortrait(visuals.persona, modifier)
    } else if (visuals.ring != null) {
        SunaroHalo(modifier, visuals.ring)
    } else {
        ParticleSpirit(modifier, visuals.spirit, mood, active, energy, miniature)
    }
}

/** A folded loop drawn from cached contours. Only the transforms change while breathing. */
@Composable
internal fun SunaroHalo(modifier: Modifier, ring: Ring) {
    val visuals = LocalSunaroVisuals.current
    val fx = visuals.microFx
    val lively = ring == Ring.TIDE
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val phase = if (fx.breathingGlow && lifecycle.isAtLeast(Lifecycle.State.RESUMED)) {
        rememberInfiniteTransition(label = "halo").animateFloat(
            initialValue = 0f,
            targetValue = (2 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(((if (lively) 6800 else 10200) / fx.glowSpeed.coerceIn(0.4f, 2f)).toInt(), easing = LinearEasing)),
            label = "halo_fold"
        )
    } else null

    Box(modifier.drawWithCache {
        val warm = if (lively) Color(0xFF547CF5) else Color(0xFFE16D46)
        val cool = if (lively) Color(0xFF32CAB9) else Color(0xFFFFC451)
        val rose = lerp(warm, cool, 0.48f)
        val gradient = Brush.sweepGradient(listOf(cool, rose, warm, lerp(cool, Color.White, if (visuals.isDark) 0.58f else 0.14f), cool))
        val wash = Brush.radialGradient(listOf(rose.copy(alpha = 0.22f), rose.copy(alpha = 0f)))
        val tiny = size.minDimension < 40f * density
        val count = if (tiny) 12 else 26
        val stroke = Stroke(width = size.minDimension * (if (tiny) 0.016f else 0.007f))
        val contours = List(count) { index ->
            val t = index.toFloat() / (count - 1)
            val r = size.minDimension * 0.39f
            val x = size.width / 2f
            val y = size.height / 2f
            Path().apply {
                moveTo(x, y - r * (0.65f + 0.35f * t))
                cubicTo(x + r * 0.58f, y - r, x + r * 1.18f, y - r * 0.45f, x + r * (1f - 0.42f * t), y)
                cubicTo(x + r * 0.38f, y + r * 0.66f, x + r * 0.32f, y + r, x - r * 0.16f, y + r * (1f - 0.38f * t))
                cubicTo(x - r, y + r * 0.74f, x - r * 1.14f, y - r * 0.18f, x - r * (0.65f + 0.18f * t), y - r * 0.42f)
                cubicTo(x - r * 0.46f, y - r * 0.72f, x - r * 0.23f, y - r * (0.51f + 0.35f * t), x, y - r * (0.65f + 0.35f * t))
                close()
            }
        }
        onDrawBehind {
            val time = phase?.value ?: 0f
            drawCircle(wash)
            if (!tiny) {
                val orbit = size.minDimension * 0.38f
                repeat(2) { index ->
                    val angle = time * (if (lively) 1f else -1f) + index * 2.4f
                    val point = center + Offset(cos(angle), sin(angle)) * (orbit * (1f + sin(3f * angle) * 0.09f))
                    val radius = size.minDimension * (0.006f + 0.003f * cos(angle))
                    drawCircle(rose, radius * 2.5f, point, alpha = 0.14f)
                    drawCircle(if (index % 2 == 0) warm else cool, radius, point, alpha = 0.92f)
                }
            }
            scale(0.96f + 0.04f * sin(time)) {
                contours.forEachIndexed { index, contour ->
                    val t = index.toFloat() / (count - 1)
                    val rotation = if (lively) 225f * t + 34f * sin(time + t * 4f)
                    else 134f * t + 16f * sin(time + t * 3f)
                    rotate(rotation) {
                        val ripple = sin(time + t * 5f)
                        scale(1f + 0.04f * ripple, if (lively) 0.64f + 0.17f * ripple else 0.94f + 0.05f * ripple) {
                            drawPath(contour, gradient, alpha = 0.63f, style = stroke)
                        }
                    }
                }
            }
        }
    })
}
