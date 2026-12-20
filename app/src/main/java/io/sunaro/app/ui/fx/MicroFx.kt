// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.fx

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.actuator.ComfortState
import io.sunaro.app.ui.theme.SunaroMotion
import io.sunaro.app.ui.theme.LocalSunaroVisuals

fun Modifier.scanlines(enabled: Boolean, intensity: Float, lineColor: Color): Modifier {
    if (!enabled || intensity <= 0.01f) return this
    return drawWithContent {
        drawContent()
        val stepPx = 4.dp.toPx().coerceAtLeast(3f)
        val alpha = (0.045f * intensity).coerceIn(0.01f, 0.08f)
        val tint = lineColor.copy(alpha = alpha)
        var y = 0f
        while (y < size.height) {
            drawLine(
                color = tint,
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = 1f
            )
            y += stepPx
        }
    }
}

@Composable
fun ChromaticEdge(modifier: Modifier = Modifier) {
    val visuals = LocalSunaroVisuals.current
    if (!visuals.microFx.chromaticEdge) return
    val alpha = (0.28f * visuals.microFx.intensity).coerceIn(0.05f, 0.45f)

    Canvas(modifier = modifier.fillMaxSize()) {
        val edgeWidth = 2.dp.toPx()
        drawRect(
            brush = Brush.horizontalGradient(
                colors = listOf(visuals.edgeA.copy(alpha = alpha), Color.Transparent),
                startX = 0f,
                endX = edgeWidth * 4f
            ),
            topLeft = Offset.Zero,
            size = Size(edgeWidth * 4f, size.height)
        )
        drawRect(
            brush = Brush.horizontalGradient(
                colors = listOf(Color.Transparent, visuals.edgeB.copy(alpha = alpha)),
                startX = size.width - edgeWidth * 4f,
                endX = size.width
            ),
            topLeft = Offset(size.width - edgeWidth * 4f, 0f),
            size = Size(edgeWidth * 4f, size.height)
        )
    }
}

@Composable
fun ComfortOverlay(
    comfort: ComfortState,
    modifier: Modifier = Modifier
) {
    if (comfort.dim <= 0.005f && comfort.warmth <= 0.005f) return
    val visuals = LocalSunaroVisuals.current
    val bgTint = MaterialTheme.colorScheme.background

    Box(modifier = modifier.fillMaxSize()) {
        if (comfort.dim > 0.005f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(bgTint.copy(alpha = comfort.dim.coerceIn(0f, 0.65f)))
            )
        }
        if (comfort.warmth > 0.005f) {
            val maxAlpha = if (visuals.isDark) 0.045f else 0.06f
            val scaled = (comfort.warmth * if (visuals.isDark) 0.10f else 0.14f).coerceIn(0f, maxAlpha)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(visuals.comfortTint.copy(alpha = scaled))
            )
        }
    }
}

fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.96f
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = SunaroMotion.tactileSpring(),
        label = "press_scale"
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
