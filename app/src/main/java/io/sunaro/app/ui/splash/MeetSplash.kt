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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.sunaro.app.R
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** The same frame is used for cold launch, reduced motion and the settings preview. */
@Composable
internal fun MeetSplash(brandLabel: String, tapToSkip: Boolean, onFinished: () -> Unit) {
    val finished by rememberUpdatedState(onFinished)
    var closed by remember { mutableStateOf(false) }
    fun finish() {
        if (closed) return
        closed = true
        finished()
    }

    val fx = LocalSunaroVisuals.current.microFx
    val moving = fx.breathingGlow && fx.intensity > 0
    val time = remember { Animatable(if (moving) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (!moving || coroutineContext[MotionDurationScale]?.scaleFactor == 0f) {
            time.snapTo(1f)
            delay(360)
        } else {
            withTimeoutOrNull(1200L) { time.animateTo(1f, tween(1200, easing = LinearEasing)) }
        }
        finish()
    }
    val skip = if (tapToSkip) Modifier.clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null, onClickLabel = stringResource(R.string.splash_skip_hint), onClick = ::finish
    ) else Modifier
    val ink = colorResource(R.color.meet_ink)
    val peach = meetBrush(colorResource(R.color.meet_peach))
    val violet = meetBrush(colorResource(R.color.meet_lilac))
    Box(Modifier.fillMaxSize().background(colorResource(R.color.window_boot_background)).then(skip)) {
        Canvas(Modifier.fillMaxSize()) {
            val t = time.value
            val approach = SunaroMotion.Standard.transform((t / .76f).coerceAtMost(1f))
            val separation = 1f - approach
            val opacity = .38f + .62f * approach
            val w = size.width * 1.10f
            val h = size.height * 1.16f
            val origin = Offset(center.x, size.height * .511f)
            // Ellipses rotate around the artboard centre, not around their own focal points.
            field(peach, origin, 34f - 12f * separation,
                Offset(-w * .05f, h * .10f * separation), w * .27f, h * .25f, opacity)
            field(violet, origin, -24f + 9f * separation,
                Offset(w * .06f, -h * (.03f + .105f * separation)), w * .31f, h * .26f, opacity)
        }
        BoxWithConstraints(
            Modifier.fillMaxSize().padding(horizontal = 22.dp),
            contentAlignment = Alignment.Center
        ) {
            val fontScale = LocalDensity.current.fontScale
            val size = minOf(44f, maxWidth.value / (3.5f * fontScale))
            val brand = brandLabel.replace("|", "").trim().ifBlank { stringResource(R.string.app_name) }
            Text(
                brand, color = ink, style = MaterialTheme.typography.displayMedium,
                fontSize = size.sp, lineHeight = (size * 1.15f).sp,
                fontWeight = FontWeight.Bold, letterSpacing = (-.06f).em,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.offset(y = 5.dp).graphicsLayer {
                    val a = reveal(time.value, .04f, .37f)
                    alpha = a
                    translationY = 9.dp.toPx() * (1f - a)
                }
            )
            if (tapToSkip) Text(
                stringResource(R.string.splash_meet_skip), color = ink,
                style = MaterialTheme.typography.labelMedium, fontSize = 13.sp, lineHeight = 18.sp,
                modifier = Modifier.offset(y = (34f + .6f * size * fontScale).dp).graphicsLayer {
                    alpha = reveal(time.value, .24f, .54f)
                }
            )
        }
    }
}

private fun reveal(t: Float, start: Float, end: Float) =
    SunaroMotion.Standard.transform(((t - start) / (end - start)).coerceIn(0f, 1f))

@Composable
private fun meetBrush(tint: Color): Brush = remember(tint) {
    Brush.radialGradient(listOf(tint, tint.copy(alpha = 0f)), Offset.Zero, 1f)
}

private fun DrawScope.field(
    brush: Brush, origin: Offset, angle: Float, focus: Offset, rx: Float, ry: Float, opacity: Float
) = withTransform({
    translate(origin.x, origin.y)
    rotate(angle, Offset.Zero)
    translate(focus.x, focus.y)
    scale(rx, ry, Offset.Zero)
}) {
    drawCircle(brush, radius = 1f, center = Offset.Zero, alpha = opacity)
}
