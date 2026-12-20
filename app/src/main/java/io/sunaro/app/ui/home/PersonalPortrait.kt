// Softea · GitHub @JumpTea. Visual assets and embedded artwork: see ASSETS.md and NOTICE.
package io.sunaro.app.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.brain.Ring
import io.sunaro.app.ui.theme.*

@Composable
internal fun PersonalPortrait(persona: HomePersona, modifier: Modifier) {
    val v = LocalSunaroVisuals.current
    val photo = v.portraits[persona]
    if (photo != null) {
        Image(photo.asImageBitmap(), null, modifier.clip(CircleShape), contentScale = ContentScale.Crop)
        return
    }
    when (persona) {
        HomePersona.SOLANO -> if (v.ring != null) SunaroHalo(modifier, v.ring)
            else ParticleSpirit(modifier, v.spirit, io.sunaro.app.core.brain.Mood.CALM, miniature = true)
        HomePersona.WHALE -> WhalePortrait(modifier)
        HomePersona.NATIVE -> Box(
            modifier.clip(CircleShape).background(
                Brush.linearGradient(listOf(v.materials.ink, MaterialTheme.colorScheme.onSurfaceVariant))
            ), contentAlignment = Alignment.Center
        ) {
            Image(SunaroIcons.Sparkle, null, Modifier.fillMaxSize(.58f),
                colorFilter = ColorFilter.tint(v.materials.onInk))
        }
    }
}

private object Sea {
    val sky = Color(0xffbcefff)
    val deep = Color(0xff2355b1)
    val crest = Color(0xff46cef5)
    val blue = Color(0xff3379ef)
    val dark = Color(0xff122956)
}

/** An original small blue whale, drawn at the target density. */
@Composable
private fun WhalePortrait(modifier: Modifier) {
    Canvas(modifier.clip(CircleShape)) {
        val unit = size.minDimension / 100f
        drawCircle(Brush.linearGradient(listOf(Sea.sky, Sea.crest, Sea.deep)))
        withTransform({
            translate(center.x - 50 * unit, center.y - 50 * unit)
            scale(unit, unit, Offset.Zero)
        }) {
            val whale = Path().apply {
                moveTo(13f, 55f)
                cubicTo(13f, 26f, 53f, 15f, 69f, 48f)
                cubicTo(75f, 60f, 83f, 47f, 80f, 42f)
                cubicTo(71f, 41f, 67f, 33f, 69f, 26f)
                quadraticTo(81f, 27f, 84f, 36f)
                quadraticTo(89f, 29f, 98f, 31f)
                quadraticTo(96f, 42f, 86f, 44f)
                cubicTo(90f, 70f, 67f, 84f, 38f, 80f)
                quadraticTo(13f, 76f, 13f, 55f)
                close()
            }
            drawPath(whale, Brush.verticalGradient(listOf(Sea.crest, Sea.blue, Sea.deep), 20f, 77f))
            val belly = Path().apply {
                moveTo(14f, 61f)
                cubicTo(33f, 67f, 43f, 54f, 61f, 66f)
                quadraticTo(70f, 72f, 79f, 65f)
                cubicTo(64f, 89f, 19f, 82f, 14f, 61f)
            }
            drawPath(belly, Color.White.copy(alpha = .92f))
            drawPath(Path().apply {
                moveTo(49f, 57f)
                quadraticTo(66f, 54f, 65f, 72f)
                quadraticTo(51f, 73f, 49f, 57f)
            }, Sea.blue)
            drawCircle(Sea.dark, 3.2f, Offset(32f, 51f))
            drawCircle(Color.White, 1f, Offset(31f, 50f))
            drawCircle(Color.White, 2f, Offset(29f, 20f), .86f)
            drawCircle(Color.White, 3f, Offset(40f, 14f), .9f)
            drawPath(Path().apply {
                moveTo(21f, 44f)
                quadraticTo(27f, 35f, 37f, 34f)
            }, Color.White, alpha = .68f, style = Stroke(2.6f, cap = StrokeCap.Round))
        }
    }
}
