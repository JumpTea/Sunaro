// Softea · GitHub @JumpTea. Visual assets and embedded artwork: see ASSETS.md and NOTICE.
package io.sunaro.app.ui.splash

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun NeonBacklight(modifier: Modifier = Modifier) {
    val visuals = LocalSunaroVisuals.current
    val bg = MaterialTheme.colorScheme.background
    val aurora = visuals.aurora
    val c0 = aurora.getOrElse(0) { MaterialTheme.colorScheme.primary }
    val c1 = aurora.getOrElse(1) { visuals.edgeA }
    val c2 = aurora.getOrElse(2) { visuals.edgeB }
    val c3 = aurora.getOrElse(3) { c0 }

    val transition = rememberInfiniteTransition(label = "splash_neon")
    val drift by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 6800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "neon_drift"
    )
    val rainPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "rain_phase"
    )

    Canvas(modifier = modifier.fillMaxSize()) {
        drawRect(color = Color.Black)

        val w = size.width
        val h = size.height
        val glowStrength = (visuals.glow * 0.72f).coerceIn(0.32f, 0.88f)

        // Flowing neon backlight orbs inspired by rain-soaked night billboards
        // Positioned slightly right-of-center to rim-light Joi's leaning profile & pointing finger
        val centerA = Offset(
            x = w * (0.58f + 0.12f * cos(drift)),
            y = h * (0.34f + 0.05f * sin(drift))
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(c3.copy(alpha = glowStrength), c1.copy(alpha = glowStrength * 0.45f), Color.Transparent),
                center = centerA,
                radius = w * 0.88f
            ),
            radius = w * 0.88f,
            center = centerA
        )

        val centerB = Offset(
            x = w * (0.38f - 0.10f * sin(drift)),
            y = h * (0.58f + 0.06f * cos(drift))
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(c2.copy(alpha = glowStrength * 0.74f), c0.copy(alpha = glowStrength * 0.32f), Color.Transparent),
                center = centerB,
                radius = w * 0.80f
            ),
            radius = w * 0.80f,
            center = centerB
        )

        // Subtle warm amber counter-glow for dual color-temperature depth
        val centerAmber = Offset(
            x = w * (0.72f - 0.08f * cos(drift)),
            y = h * (0.64f - 0.04f * sin(drift))
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(visuals.comfortTint.copy(alpha = glowStrength * 0.34f), Color.Transparent),
                center = centerAmber,
                radius = w * 0.62f
            ),
            radius = w * 0.62f,
            center = centerAmber
        )

        // Subtle atmospheric rain streaks when microFx breathing glow is enabled
        if (visuals.microFx.breathingGlow) {
            val streakColor = visuals.edgeA.copy(alpha = 0.09f * visuals.microFx.intensity)
            val count = 22
            for (i in 0 until count) {
                val xFrac = ((i * 37) % 100) / 100f
                val offsetY = ((rainPhase + (i * 0.13f)) % 1f)
                val x = w * xFrac
                val yStart = h * offsetY - h * 0.08f
                val len = h * (0.04f + (i % 3) * 0.02f)
                drawLine(
                    color = streakColor,
                    start = Offset(x, yStart),
                    end = Offset(x - w * 0.008f, yStart + len),
                    strokeWidth = 1.4f
                )
            }
        }
    }
}
