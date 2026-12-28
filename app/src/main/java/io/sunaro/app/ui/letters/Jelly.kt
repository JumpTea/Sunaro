// Softea · GitHub @JumpTea. Visual assets and embedded artwork: see ASSETS.md and NOTICE.
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import io.sunaro.app.ui.theme.rememberActionHaptic
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.R
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroMotion
import kotlinx.coroutines.delay

private val silhouettes = listOf(
    "M41 124 Q36 64 91 58 Q78 32 112 23 Q132 38 108 55 Q150 55 160 111 Q174 161 115 158 Q77 171 52 153 Q42 146 41 124Z",
    "M35 115 C29 54 96 24 137 63 C177 101 143 162 99 159 C66 164 38 149 35 115Z",
    "M79 56 Q102 9 122 57 Q127 72 148 74 Q190 78 159 111 Q147 122 153 142 Q160 181 121 158 Q101 146 82 157 Q38 181 47 140 Q51 118 38 108 Q7 70 54 72 Q73 72 79 56Z"
)
private val jellyColors = listOf(
    Color(0xFF88FFE0) to Color(0xFF387BCF),
    Color(0xFFFFCFA4) to Color(0xFFE55C84),
    Color(0xFFE3CEFF) to Color(0xFF7452D8)
)
private val ink = Color(0xFF182139)

private val smileStroke = Stroke(3f)
private val rimStroke = Stroke(2.2f)
private val greeting = keyframes<Float> {
    durationMillis = 840
    0f at 0 using SunaroMotion.Standard
    -.55f at 110 using SunaroMotion.Standard
    1f at 290 using SunaroMotion.Standard
    -.35f at 490 using SunaroMotion.Standard
    .28f at 650 using SunaroMotion.Standard
    0f at 840
}

@Composable
internal fun Jelly(
    index: Int,
    modifier: Modifier,
    lively: Boolean = false,
    arrival: Long? = null,
    interactive: Boolean = false
) {
    val shape = index.coerceIn(0, silhouettes.lastIndex)
    val path = remember(shape) { PathParser().parsePathString(silhouettes[shape]).toPath() }
    val (light, dark) = jellyColors[shape]
    val glaze = remember(shape) {
        Brush.radialGradient(listOf(Color.White, light, dark, light), Offset(81f, 70f), 114f)
    }
    val visuals = LocalSunaroVisuals.current
    val rim = if (visuals.isDark) Color.White.copy(.38f) else dark.copy(.60f)
    var poke by remember(shape) { mutableIntStateOf(0) }
    val touch = if (interactive) {
        val tap = rememberActionHaptic()
        Modifier.clickable(role = Role.Button, onClickLabel = uiString(R.string.ui_jelly_nudge_nim),
            interactionSource = remember { MutableInteractionSource() }, indication = null) {
            tap()
            poke++
        }.semantics { contentDescription = uiString(R.string.ui_jelly_nudge_nim) }
    } else Modifier
    // Animate only the drawing. A new letter greets once, then the badge carries the state.
    val motion = if ((lively || arrival != null || poke != 0) && visuals.microFx.breathingGlow) {
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
        val active = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
        val bounce = remember(shape, arrival, poke) { Animatable(0f) }
        var greeted by remember(shape, arrival, poke) { mutableStateOf(false) }
        LaunchedEffect(bounce, active, lively) {
            bounce.snapTo(0f)
            if (active && (lively || !greeted)) {
                do {
                    greeted = true
                    bounce.animateTo(0f, greeting)
                    if (lively) delay(3200)
                } while (lively)
            }
        }
        bounce
    } else null

    Canvas(modifier.then(touch)) {
        val jump = (motion?.value ?: 0f) * if (poke > 0) 1.45f else 1f
        val unit = size.minDimension / 200f
        scale(unit, unit, Offset.Zero) {
            translate(left = if (shape == 2) jump * 8f else 0f, top = -jump.coerceAtLeast(0f) * if (shape == 0) 14f else 8f) {
                scale(1f - .09f * jump, 1f + .08f * jump, Offset(100f, 162f)) {
                    drawPath(path, glaze)
                    drawPath(path, rim, style = rimStroke)
                    if (shape == 1) {
                        drawCircle(light, 13f, Offset(158f, 48f - 9f * jump))
                        drawCircle(light, 5f, Offset(172f, 78f - 6f * jump))
                    }
                    val lid = (-jump * 1.65f).coerceIn(0f, .8f)
                    val eyeSize = Size(12f, 20f * (1f - lid))
                    val y = 107f - eyeSize.height / 2f
                    drawOval(ink, Offset(76f, y), eyeSize)
                    drawOval(ink, Offset(110f, y), eyeSize)
                    drawArc(ink, 12f, 156f, false, Offset(92f, 112f), Size(15f, 11f), style = smileStroke)
                    drawCircle(Color.White.copy(.78f), 7f, Offset(75f, 75f))
                    drawCircle(Color.White.copy(.58f), 3f, Offset(87f, 68f))
                }
            }
        }
    }
}

@Composable
internal fun MailButton(shape: Int, unread: Boolean, onOpen: () -> Unit, latest: Long? = null) {
    val label = stringResource(R.string.mail_title)
    val status = stringResource(if (unread) R.string.nim_inbox_unread else R.string.nim_inbox_read)
    val interactions = remember { MutableInteractionSource() }
    val visuals = LocalSunaroVisuals.current
    IconButton(
        onClick = onOpen,
        modifier = Modifier.size(48.dp).semantics {
            contentDescription = label
            stateDescription = status
        },
        interactionSource = interactions
    ) {
        Box(
            Modifier.size(36.dp)
                .then(if (visuals.microFx.breathingGlow) Modifier.pressScale(interactions, .9f) else Modifier)
                .background(visuals.materials.chrome, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Jelly(shape, Modifier.fillMaxSize(), arrival = if (unread) latest ?: 0L else null)
            if (unread) {
                Box(
                    Modifier.align(Alignment.TopEnd).size(12.dp)
                        .background(MaterialTheme.colorScheme.error, CircleShape)
                        .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
                )
            }
        }
    }
}
