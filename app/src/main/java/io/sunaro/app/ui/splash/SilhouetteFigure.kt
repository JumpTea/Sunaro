// Softea · GitHub @JumpTea. Visual assets and embedded artwork: see ASSETS.md and NOTICE.
package io.sunaro.app.ui.splash

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.appearance.SilhouetteRim
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.hexColor
import kotlin.math.PI
import kotlin.math.sin

/**
 * Portrait-framed pure negative-space silhouette inspired by the leaning, outstretched-finger posture.
 * Strictly width-fitted (3:4 portrait aspect ratio) so her full bob crown, delicate profile,
 * slender shoulders, and pointing finger always read unmistakably on any phone screen aspect ratio.
 */
@Composable
fun SilhouetteFigure(
    leanProgress: Float,
    silhouetteHex: String,
    rim: SilhouetteRim,
    modifier: Modifier = Modifier
) {
    val visuals = LocalSunaroVisuals.current
    val fillTint = hexColor(silhouetteHex)

    val infinite = rememberInfiniteTransition(label = "silhouette_micro_motion")
    val breathPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "silhouette_breath"
    )
    val rimPulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "silhouette_rim_pulse"
    )

    val breathSin = sin(breathPhase)
    val clampedLean = leanProgress.coerceIn(0f, 1f)

    // Tender cinematic lean-in & gentle breath anchored at lower-left hip/torso
    val scale = 0.985f + 0.032f * clampedLean + 0.007f * breathSin
    val rotationDeg = -2.6f + 3.0f * clampedLean + 0.35f * breathSin
    val translateXFraction = -0.05f * (1f - clampedLean) + 0.004f * breathSin
    val translateYFraction = 0.025f * (1f - clampedLean) - 0.005f * breathSin

    val figureModifier = Modifier
        .fillMaxWidth(0.94f)
        .aspectRatio(0.75f)
        .graphicsLayer {
            transformOrigin = TransformOrigin(0.18f, 0.95f)
            scaleX = scale
            scaleY = scale
            rotationZ = rotationDeg
            translationX = size.width * translateXFraction
            translationY = size.height * translateYFraction
        }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(bottom = 112.dp),
        contentAlignment = Alignment.BottomStart
    ) {
        if (rim == SilhouetteRim.BLUE_VIOLET_RIM) {
            val rimColor = lerp(
                visuals.edgeA,
                lerp(visuals.edgeB, visuals.comfortTint, 0.38f),
                rimPulse
            )
            val rimAlpha = 0.36f + 0.18f * rimPulse
            Image(
                painter = painterResource(id = R.drawable.splash_joi_rim),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                alignment = Alignment.BottomStart,
                colorFilter = ColorFilter.tint(rimColor.copy(alpha = rimAlpha), BlendMode.SrcIn),
                modifier = figureModifier
            )
        }

        Image(
            painter = painterResource(id = R.drawable.splash_joi_silhouette),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            alignment = Alignment.BottomStart,
            colorFilter = ColorFilter.tint(fillTint, BlendMode.SrcIn),
            modifier = figureModifier
        )
    }
}
