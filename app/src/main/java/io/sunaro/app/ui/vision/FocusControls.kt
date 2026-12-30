// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.vision

import io.sunaro.app.ui.theme.rememberActionHaptic
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.vision.*

@Composable
internal fun FocusOverlay(focus: LiveFocus) {
    val state by focus.state.collectAsStateWithLifecycle()
    val tap = rememberActionHaptic()
    val accent = MaterialTheme.colorScheme.primaryContainer
    val shadow = MaterialTheme.colorScheme.scrim.copy(alpha = .65f)
    var handled by remember(focus) { mutableLongStateOf(state.alert) }
    LaunchedEffect(state.alert) {
        if (state.alert != handled && state.reminders) tap()
        handled = state.alert
    }
    Canvas(Modifier.fillMaxSize().pointerInput(focus) {
        detectTapGestures { focus.select(FocusPoint(it.x / size.width, it.y / size.height)) }
    }) {
        val p = state.point ?: return@Canvas
        val center = Offset(p.x * size.width, p.y * size.height)
        val r = size.minDimension * .075f
        for (dx in -1..1 step 2) for (dy in -1..1 step 2) {
            val corner = center + Offset(dx * r, dy * r)
            for (line in listOf(Offset(dx * r * .46f, 0f), Offset(0f, dy * r * .46f))) {
                drawLine(shadow, corner, corner - line, 4.dp.toPx(), StrokeCap.Round)
                drawLine(accent, corner, corner - line, 2.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}

@Composable
internal fun FocusToolbar(session: LiveVisionSession, status: LiveStatus) {
    val focus = session.focus
    val state by focus.state.collectAsStateWithLifecycle()
    var menu by remember(session) { mutableStateOf(false) }
    BackHandler(menu) { menu = false }
    val label = when (state.event.takeIf { state.reminders }) {
        FocusEvent.LOST -> R.string.focus_lost
        FocusEvent.WEAK -> R.string.focus_weak
        FocusEvent.UP -> R.string.focus_up
        FocusEvent.DOWN -> R.string.focus_down
        FocusEvent.LEFT -> R.string.focus_left
        FocusEvent.RIGHT -> R.string.focus_right
        null -> when {
            state.point != null -> R.string.focus_follow
            state.searching -> R.string.focus_seek
            state.automatic -> R.string.focus_auto
            else -> R.string.focus_off
        }
    }
    Box(Modifier.padding(top = 6.dp)) {
        Surface(onClick = { menu = true }, shape = CircleShape, modifier = Modifier.heightIn(min = 48.dp),
            color = Color(0xDD171410), contentColor = Color(0xFFFFE4BF)) {
            val suffix = status.pinnedAt?.let { stringResource(R.string.focus_pinned, it) }.orEmpty()
            Text(stringResource(R.string.focus_menu, stringResource(label), suffix),
                Modifier.wrapContentHeight().padding(horizontal = 16.dp, vertical = 10.dp), style = MaterialTheme.typography.labelMedium)
        }
        // Keep the live call window focused. Back is handled by the host instead of the popup.
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false },
            properties = PopupProperties(focusable = false)) {
            DropdownMenuItem({ Text(stringResource(R.string.focus_restart)) },
                { menu = false; focus.select(null, automatic = true) })
            DropdownMenuItem({ Text(stringResource(R.string.focus_stop)) },
                { menu = false; focus.select(null) })
            DropdownMenuItem({ Text(stringResource(if (state.reminders) R.string.focus_silent else R.string.focus_notify)) },
                { menu = false; focus.reminders(!state.reminders) })
            DropdownMenuItem({
                Text(if (status.pinnedAt == null) stringResource(R.string.focus_pin, status.requests)
                    else stringResource(R.string.focus_unpin))
            }, { menu = false; session.pinLatest(status.pinnedAt == null, status.requests) }, enabled = status.requests > 0)
            if (status.pinnedAt != null) {
                val question = stringResource(R.string.focus_compare_query)
                DropdownMenuItem({ Text(stringResource(R.string.focus_compare)) },
                    { menu = false; session.ask(question) })
            }
        }
    }
}
