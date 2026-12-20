// Softea · GitHub @JumpTea. Visual assets and embedded artwork: see ASSETS.md and NOTICE.
package io.sunaro.app.ui.splash

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.brain.Ring
import io.sunaro.app.ui.home.SunaroHalo
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The launcher ring opens into Solano. No player, audio, bitmaps or background work. */
@Composable
internal fun CoronaSplash(label: String, tapToSkip: Boolean, onFinished: () -> Unit) {
    val finish by rememberUpdatedState(onFinished)
    var complete by remember { mutableStateOf(false) }
    fun stop() {
        if (complete) return
        complete = true
        finish()
    }
    val v = LocalSunaroVisuals.current
    val motion = v.microFx.breathingGlow && v.microFx.intensity > 0
    val reveal = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (motion) withTimeoutOrNull(1120) {
            reveal.animateTo(1f, tween(1060, easing = SunaroMotion.Standard))
        }
        stop()
    }
    val skip = if (tapToSkip) Modifier.clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null, onClickLabel = stringResource(R.string.splash_skip_hint), onClick = ::stop
    ) else Modifier
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).dawnLight().then(skip),
        contentAlignment = Alignment.Center) {
        val ember = v.aurora.firstOrNull() ?: v.edgeA
        val rim = if (v.isDark) Color.White else v.edgeA
        Canvas(Modifier.size(294.dp)) {
            val t = reveal.value
            val r = size.minDimension * (.13f + .28f * t)
            val glow = Brush.radialGradient(
                listOf(ember.copy(alpha = .34f), ember.copy(alpha = .12f), ember.copy(alpha = 0f)),
                center, r * 1.32f
            )
            drawCircle(glow, r * 1.32f, alpha = 1f - t * .75f)
            drawCircle(ember, r, alpha = (1f - t) * .64f, style = Stroke(width = .65.dp.toPx()))
            // Separate trajectories leave the ring at different speeds and dissolve into the glow.
            repeat(32) { i ->
                val a = i * 2.39996f + t * .67f
                val d = size.minDimension * (.105f + (.18f + i % 7 * .029f) * t)
                val alpha = sin(t * PI).toFloat().coerceIn(0f, 1f)
                val p = center + Offset(cos(a), sin(a)) * d
                drawCircle(if (i % 3 == 0) rim else ember,
                    (.5f + (i % 4) * .36f).dp.toPx(), p, alpha)
            }
        }
        SunaroHalo(Modifier.size(172.dp).graphicsLayer {
            val x = reveal.value
            scaleX = .42f + .58f * x
            scaleY = scaleX
            rotationZ = -104f * (1f - x)
        }, Ring.CORONA)
        Text(label, Modifier.offset(y = 112.dp).graphicsLayer {
            val shown = ((reveal.value - .48f) / .47f).coerceIn(0f, 1f)
            alpha = shown
            translationY = 12.dp.toPx() * (1 - shown)
        }, style = MaterialTheme.typography.headlineLarge, color = v.materials.ink)
    }
}
