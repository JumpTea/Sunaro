// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import android.app.KeyguardManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.R
import io.sunaro.app.core.brain.ConversationEngine
import io.sunaro.app.core.letters.ProjectOpening
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.launch
import kotlin.math.abs

internal class ProjectSuggestion(val card: ProjectOpening, val accept: () -> Unit, val skip: () -> Unit)

@Composable
internal fun rememberProjectSuggestion(
    engine: ConversationEngine?, session: String, active: Boolean, blocked: Boolean, draftEmpty: () -> Boolean
): ProjectSuggestion? {
    if (engine == null || session.isEmpty()) return null
    val context = LocalContext.current
    val guard = remember(context) { context.getSystemService(KeyguardManager::class.java) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val visible = active && lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val allowed by rememberUpdatedState(visible && !blocked)
    val clean by rememberUpdatedState(draftEmpty)
    fun ready() = allowed && guard?.isDeviceLocked == false && !guard.isKeyguardLocked && clean()
    var card by remember(engine, session) { mutableStateOf<ProjectOpening?>(null) }
    var attempted by remember(engine, session) { mutableStateOf(false) }
    var accepting by remember(engine, session) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun dismissCard() {
        card?.let(engine::dismissProjectOpening)
        card = null
    }
    LaunchedEffect(engine, session, blocked, visible) {
        if (blocked || attempted && !visible) {
            engine.skipProjectOpening(session)
            attempted = true
            dismissCard()
        } else if (visible && !attempted) {
            attempted = true
            if (ready()) card = engine.projectOpening(session)?.takeIf { ready() }
            else engine.skipProjectOpening(session)
        }
    }
    DisposableEffect(engine, session) {
        onDispose {
            if (attempted) engine.skipProjectOpening(session)
            dismissCard()
        }
    }
    val selected = card ?: return null
    LaunchedEffect(engine, selected, accepting) {
        if (!accepting) engine.projectInvalidations.collect {
            if (!engine.projectOpeningCurrent(selected)) dismissCard()
        }
    }
    if (!visible || blocked) return null
    return ProjectSuggestion(selected, accept = {
        if (!accepting && ready()) {
            accepting = true
            scope.launch {
                try {
                    engine.acceptProjectOpening(selected) { card === selected && ready() }
                } finally {
                    dismissCard()
                    accepting = false
                }
            }
        }
    }, skip = { if (!accepting) dismissCard() })
}

@Composable
internal fun ProjectOpeningCard(suggestion: ProjectSuggestion) {
    val offer = suggestion.card
    val skip by rememberUpdatedState(suggestion.skip)
    val skipLabel = stringResource(R.string.follow_skip)
    val haptic = rememberActionHaptic()
    var drag by remember(offer) { mutableFloatStateOf(0f) }
    val offset by animateFloatAsState(drag, label = "project swipe")
    Column(Modifier.padding(horizontal = SunaroSpace.xxl).widthIn(max = 400.dp).fillMaxWidth()
        .graphicsLayer {
            translationX = offset
            alpha = 1f - (abs(offset) / size.width.coerceAtLeast(1f)).coerceAtMost(.8f)
        }
        .lensSurface(SunaroRadius.Xl)
        .semantics(mergeDescendants = true) { dismiss(skipLabel) { skip(); true } }
        .pointerInput(offer) {
            detectHorizontalDragGestures(
                onDragCancel = { drag = 0f },
                onDragEnd = { if (abs(drag) > size.width * .26f) skip() else drag = 0f }
            ) { change, amount ->
                change.consume()
                drag += amount
            }
        }
        .clickable(role = Role.Button) { haptic(); suggestion.accept() }
    ) {
        if (!offer.sensitive) ProjectIllustration(offer.landscape)
        Column(Modifier.padding(SunaroSpace.xl), verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
            if (!offer.sensitive) Text(stringResource(R.string.follow_tracking, offer.title),
                style = MaterialTheme.typography.labelLarge, color = lensSecondary(),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(offer.question, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface)
            if (!offer.sensitive) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(offer.source, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = lensSecondary())
                SunaroIcon(SunaroIcons.ArrowUp, null, modifier = Modifier.rotate(45f), tint = lensAccent(), size = 22.dp)
            }
        }
    }
}

@Composable
private fun ProjectIllustration(landscape: Boolean) {
    val accent = lensAccent()
    Canvas(Modifier.fillMaxWidth().aspectRatio(2.56f).clipToBounds()) {
        val w = size.width
        val h = size.height
        fun shape(color: Color, vararg points: Pair<Float, Float>) {
            val path = Path()
            points.forEachIndexed { i, (x, y) ->
                if (i == 0) path.moveTo(w * x, h * y) else path.lineTo(w * x, h * y)
            }
            path.close()
            drawPath(path, color)
        }
        fun hill(color: Color, a: Float, b: Float, c: Float, d: Float) {
            drawPath(Path().apply {
                moveTo(0f, h * a)
                cubicTo(w * .36f, h * b, w * .65f, h * c, w, h * d)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }, color)
        }
        val pine = lerp(Color(0xFF244642), accent, .14f)
        val jade = lerp(Color(0xFF648981), accent, .15f)
        val sky = lerp(Color(0xFFB7D0CB), accent, .1f)
        val sand = Color(0xFFF3DCBA)
        drawRect(Brush.linearGradient(listOf(if (landscape) jade else sky, sky, sand)))
        drawCircle(sand, .265f * h, Offset(.31f * w, .32f * h))
        hill(lerp(sky, jade, .46f), .67f, .15f, 1.02f, .76f)
        if (landscape) {
            hill(jade, 1.25f, .29f, 1.33f, .46f)
            hill(pine, .77f, .65f, 1.7f, .75f)
            hill(pine.copy(alpha = .72f), 1.55f, 1.17f, 1.36f, .66f)
        } else {
            hill(Color(0xFFC3B195), .81f, .63f, .85f, .72f)
            shape(pine, .14f to .42f, .86f to .28f, .86f to .77f, .39f to .93f, .14f to .8f)
            repeat(10) {
                val x = .17f + it * .074f
                drawLine(jade, Offset(w*x, h*.32f), Offset(w*x, h*.78f), 1.dp.toPx())
            }
            shape(sand, .03f to .38f, .63f to .13f, .9f to .23f, .9f to .36f, .03f to .5f)
            shape(Color(0xFF8D432D), .28f to .12f, .43f to .01f, .43f to .93f, .28f to .82f)
            shape(Color(0xFFBD5736), .43f to .01f, .68f to .10f, .68f to .85f, .43f to .93f)
            shape(Color(0xFF572D22), .48f to .29f, .63f to .31f, .63f to .86f, .48f to .91f)
            shape(sand, .43f to .94f, .68f to .85f, .85f to 1f, .31f to 1f)
            hill(pine, .69f, 1.06f, 1.55f, .63f)
            drawCircle(pine, .25f * h, Offset(w, .35f * h))
            drawLine(pine, Offset(.96f*w, h*.4f), Offset(.95f*w, h*.89f), 3.dp.toPx())
        }
    }
}
