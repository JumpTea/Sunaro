// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.onboarding

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import io.sunaro.app.R
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlin.math.roundToInt

@Composable
internal fun InitiativeSlider(level: Int, change: (Int) -> Unit) {
    var selected by remember(level) { mutableIntStateOf(level.coerceIn(0, 2)) }
    val tap = rememberActionHaptic()
    val title = stringResource(R.string.nim_level)
    val labels = listOf(stringResource(R.string.nim_quiet), stringResource(R.string.nim_remind),
        stringResource(R.string.nim_level_active))
    Column(Modifier.fillMaxWidth().padding(vertical = SunaroSpace.sm)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
            StarTrack(selected)
            val clear = Color.Transparent
            Slider(value = selected.toFloat(), colors = SliderDefaults.colors(
                thumbColor = clear, activeTrackColor = clear, inactiveTrackColor = clear,
                activeTickColor = clear, inactiveTickColor = clear
            ), onValueChange = {
                val next = it.roundToInt()
                if (next != selected) {
                    selected = next
                    tap()
                }
            }, steps = 1, valueRange = 0f..2f, onValueChangeFinished = {
                if (level != selected) change(selected)
            }, modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = title
                stateDescription = labels[selected]
            })
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            labels.forEachIndexed { index, label ->
                Text(label, style = MaterialTheme.typography.labelLarge,
                    color = if (index == selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(stringResource(when (selected) {
            0 -> R.string.nim_quiet_detail
            1 -> R.string.nim_remind_detail
            else -> R.string.nim_level_active_detail
        }), Modifier.padding(top = SunaroSpace.sm), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun StarTrack(level: Int) {
    val fx = LocalSunaroVisuals.current
    val motion = fx.microFx.breathingGlow && fx.microFx.intensity > 0f
    val phase by animateFloatAsState(level / 2f, tween(if (motion) 340 else 0), label = "star")
    val sky = remember(fx.edgeA, fx.edgeB) {
        Brush.horizontalGradient(listOf(lerp(Color.Black, fx.edgeA, .22f),
            lerp(Color.Black, fx.edgeB, .45f), lerp(Color.Black, fx.edgeA, .34f)))
    }
    Canvas(Modifier.fillMaxWidth().height(36.dp).clip(CircleShape)) {
        drawRect(sky)
        val p = if (layoutDirection == LayoutDirection.Rtl) 1f - phase else phase
        val x = center.y + (size.width - size.height) * p
        val planet = Offset(x, center.y)
        val glow = lerp(fx.edgeA, fx.edgeB, phase)
        drawCircle(Brush.radialGradient(listOf(glow, Color.Transparent), planet, 66.dp.toPx()),
            66.dp.toPx(), planet)
        repeat(62) { i ->
            val px = ((i * 67 % 101) / 101f + p * (.04f + i % 4 * .025f)) % 1f * size.width
            val point = Offset(px, (i * 43 % 97) / 97f * size.height)
            val radius = (.45f + i % 5 * .16f).dp.toPx()
            drawCircle(Color.White.copy(alpha = .38f + i % 4 * .18f), radius, point)
            if (i % 7 == 0) {
                val h = Offset(2.6f * radius, 0f)
                val v = Offset(0f, 3.6f * radius)
                drawLine(Color.White, point - h, point + h, radius)
                drawLine(Color.White, point - v, point + v, radius)
            }
        }
        for (stop in listOf(center.y, center.x, size.width - center.y))
            drawCircle(Color.White, 3.dp.toPx(), Offset(stop, center.y), style = Stroke(1.dp.toPx()))
        drawCircle(Color.White.copy(alpha = .55f), 14.dp.toPx(), planet, style = Stroke(1.dp.toPx()))
        drawCircle(Brush.radialGradient(listOf(Color.White, lerp(Color.White, glow, .55f)),
            planet - Offset(3.dp.toPx(), 4.dp.toPx()), 15.dp.toPx()), 11.dp.toPx(), planet)
    }
}
