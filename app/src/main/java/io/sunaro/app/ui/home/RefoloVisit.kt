// Softea · GitHub @JumpTea. Visual assets and embedded artwork: see ASSETS.md and NOTICE.
package io.sunaro.app.ui.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.R
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.authorName
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun RefoloVisit(line: ChatLine) {
    val visuals = LocalSunaroVisuals.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val animate = visuals.microFx.breathingGlow && lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val turn = remember(line.id) { Animatable(1f) }
    var visits by remember(line.id) { mutableIntStateOf(0) }
    LaunchedEffect(line.id, visits, animate) {
        val fresh = System.currentTimeMillis() - line.createdAt in 0L..1800L
        if (animate && (visits > 0 || fresh)) {
            turn.snapTo(0f)
            turn.animateTo(1f, tween(if (visits == 0) 1700 else 1050))
        } else turn.snapTo(1f)
    }
    val accent = MaterialTheme.colorScheme.primary
    val light = MaterialTheme.colorScheme.tertiary
    val label = stringResource(R.string.refolo_tap)
    Row(
        Modifier.clickable(role = Role.Button, onClickLabel = label) { visits++ },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Canvas(Modifier.size(64.dp, 56.dp)) {
            val r = size.minDimension
            val phase = turn.value * (2 * PI).toFloat()
            val lift = sin(phase * 0.5f)
            val orbit = r * (0.15f + lift * 0.12f)
            val head = center + Offset(sin(phase) * orbit, -lift * r * 0.12f)
            drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.25f),
                accent.copy(alpha = 0f)), head, r * 0.32f), r * 0.32f, head)
            for (i in 0..23) {
                val t = i / 24f
                val a = phase - t * 4.9f
                val pos = head + Offset(cos(a) * orbit * t, sin(a) * orbit * t)
                drawCircle(lerp(light, accent, t), r * (0.055f - 0.035f * t), pos, 1f - t * 0.72f)
            }
            drawCircle(accent, r * 0.09f, head)
            drawCircle(visuals.materials.onInk, r * 0.035f, head)
        }
        Text(
            when {
                visits == 0 -> line.authorName
                visits % 2 == 1 -> stringResource(R.string.refolo_wave)
                else -> stringResource(R.string.refolo_again)
            },
            style = MaterialTheme.typography.labelLarge,
            color = accent
        )
    }
}
