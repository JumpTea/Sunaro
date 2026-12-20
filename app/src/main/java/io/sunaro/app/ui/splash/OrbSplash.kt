// Softea · GitHub @JumpTea. Visual assets and embedded artwork: see ASSETS.md and NOTICE.
package io.sunaro.app.ui.splash

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.ui.theme.SunaroMotion
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun OrbSplash(brandLabel: String, tapToSkip: Boolean, onFinished: () -> Unit) {
    val progress = remember { Animatable(0f) }
    val finish by rememberUpdatedState(onFinished)
    var finished by remember { mutableStateOf(false) }
    val complete = {
        if (!finished) {
            finished = true
            finish()
        }
    }
    LaunchedEffect(Unit) {
        // Respect reduced motion without making slower system animations block launch.
        withTimeoutOrNull(1200L) {
            progress.animateTo(1f, tween(1200, easing = LinearEasing))
        }
        complete()
    }

    val skip = if (tapToSkip) Modifier.clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        onClickLabel = stringResource(R.string.splash_skip_hint),
        onClick = complete
    ) else Modifier

    val dark = LocalSunaroVisuals.current.isDark
    Box(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).then(skip),
        contentAlignment = Alignment.Center
    ) {
        val mask = remember { Path() }
        Canvas(Modifier.size(288.dp)) {
            val t = progress.value
            // The original two-disc animation is still available as a separate style.
            val open = SunaroMotion.Standard.transform((t / 0.31f).coerceAtMost(1f))
            val meet = SunaroMotion.Standard.transform(((t - 0.31f) / 0.46f).coerceIn(0f, 1f))
            val reveal = SunaroMotion.Standard.transform(((t - 0.36f) / 0.46f).coerceIn(0f, 1f))
            val unit = size.minDimension / 108f * (1f - open / 6f)
            val origin = center - Offset(0f, 11f * unit * reveal)
            val shift = Offset(6.5f, 5.5f) * (unit * (1f + 1.38f * (open - meet)))
            val warm = origin - shift
            val cool = origin + shift
            val radius = 18.5f * unit
            val diagonal = Offset(13f, 13f) * unit
            drawCircle(
                Brush.radialGradient(
                    listOf(Color(0xFFF2AA8C).copy(alpha = 0.20f * reveal), Color.Transparent),
                    center = origin, radius = radius * 2.6f
                ), radius * 2.6f, origin
            )
            drawCircle(
                Brush.linearGradient(listOf(Color(0xFFFFEDD3), Color(0xFFFF9359)), warm - diagonal, warm + diagonal),
                radius, warm
            )
            drawCircle(
                Brush.linearGradient(listOf(Color(0xFF655DCC), Color(0xFFD6C2FF)), cool - diagonal, cool + diagonal),
                radius, cool
            )
            mask.reset()
            mask.addOval(Rect(warm, radius))
            clipPath(mask) {
                val tint = if (dark) 0f else meet
                val overlap = listOf(
                    lerp(Color(0xFFFFE5CE), Color(0xFF9462B5), tint),
                    lerp(Color(0xFFFFBADF), Color(0xFFB25F85), tint)
                )
                drawCircle(Brush.linearGradient(overlap, origin - diagonal, origin + diagonal), radius, cool)
            }
        }
        Text(
            text = brandLabel.replace("|", "").trim().ifEmpty { "Sunaro" },
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.offset(y = 68.dp).graphicsLayer {
                alpha = SunaroMotion.Standard.transform(((progress.value - 0.44f) / 0.4f).coerceIn(0f, 1f))
                translationY = 10.dp.toPx() * (1f - alpha)
            }
        )
    }
}
