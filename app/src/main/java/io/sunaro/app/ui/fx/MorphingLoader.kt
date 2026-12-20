// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.fx

import android.graphics.Path as AndroidPath
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.circle
import androidx.graphics.shapes.star
import androidx.graphics.shapes.toPath
import io.sunaro.app.ui.theme.LocalSunaroVisuals

/**
 * Material 3 Expressive inspired organic polygon morphing indicator backed by
 * `androidx.graphics:graphics-shapes`.
 */
@Composable
fun MorphingLoader(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp
) {
    val microFx = LocalSunaroVisuals.current.microFx
    if (!microFx.morphLoader) {
        CircularProgressIndicator(
            modifier = modifier.size(size),
            color = color,
            strokeWidth = 2.dp
        )
        return
    }

    val morphs = remember {
        val hex = RoundedPolygon(numVertices = 6, rounding = CornerRounding(0.2f))
        val star = RoundedPolygon.star(numVerticesPerRadius = 8, innerRadius = 0.7f, rounding = CornerRounding(0.1f))
        val circle = RoundedPolygon.circle(numVertices = 8)
        listOf(
            Morph(hex, star),
            Morph(star, circle),
            Morph(circle, hex)
        )
    }

    val transition = rememberInfiniteTransition(label = "morph_loader")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2700, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "morph_phase"
    )
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "morph_rot"
    )

    val androidPath = remember { AndroidPath() }
    val composePath = remember(androidPath) { androidPath.asComposePath() }

    Canvas(modifier = modifier.size(size)) {
        val index = phase.toInt().coerceIn(0, morphs.lastIndex)
        val localProgress = (phase - index).coerceIn(0f, 1f)
        androidPath.rewind()
        morphs[index].toPath(localProgress, androidPath)
        val radius = this.size.minDimension * 0.44f

        translate(left = center.x, top = center.y) {
            rotate(degrees = rotation, pivot = Offset.Zero) {
                scale(scaleX = radius, scaleY = radius, pivot = Offset.Zero) {
                    drawPath(path = composePath, color = color)
                }
            }
        }
    }
}
