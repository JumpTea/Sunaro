// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.vision

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.vision.LivePhase
import io.sunaro.app.core.vision.LiveStatus
import io.sunaro.app.ui.shell.rememberReduceMotion
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.core.vision.LiveVisionSession
import io.sunaro.app.core.vision.OmnimodalCallEngine
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.delay

@Composable
internal fun LensControls(
    ready: Boolean, front: Boolean, canFlip: Boolean, status: LiveStatus?, session: LiveVisionSession?,
    camera: LiveCamera?, paused: Boolean, needsModel: Boolean, configure: () -> Unit, flip: () -> Unit,
    mute: () -> Unit, cameraOff: () -> Unit, pause: () -> Unit, end: () -> Unit, history: (() -> Unit)?,
    captions: Boolean, onCaptions: (Boolean) -> Unit, onMinimize: (() -> Unit)?, tools: (() -> Unit)?,
    warning: @Composable () -> Unit, conversions: @Composable () -> Unit, card: (@Composable () -> Unit)?,
    editRequest: String?, consumeEdit: () -> Unit, startedAt: Long, pausedContent: @Composable () -> Unit
) {
    var keyboard by remember(session) { mutableStateOf(false) }
    var question by remember(session) { mutableStateOf("") }
    LaunchedEffect(editRequest) {
        if (editRequest != null) {
            question = editRequest
            keyboard = true
            consumeEdit()
        }
    }
    BackHandler(keyboard) { keyboard = false }
    val elapsed by produceState("00:00", startedAt) {
        while (true) {
            value = OmnimodalCallEngine.formatElapsed(SystemClock.elapsedRealtime() - startedAt)
            delay(1000)
        }
    }
    val phase = if (status?.phase == LivePhase.WATCHING && !status.muted) LivePhase.LISTENING
        else status?.phase ?: LivePhase.STARTING
    if (!paused) AcousticFrameHalo(phase, status?.level ?: 0f, rememberReduceMotion(), Modifier.fillMaxSize())
    val shade = Color.Black.copy(alpha = .45f)
    BoxWithConstraints(
        Modifier.fillMaxSize().then(if (paused) Modifier else Modifier.background(
            Brush.verticalGradient(0f to shade, .25f to Color.Transparent, .68f to Color.Transparent, 1f to shade)
        )).windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
            .imePadding().padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        val tight = maxHeight < 430.dp
        val interrupt = { session?.interrupt(); Unit }
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!paused && !keyboard && (card == null || !tight)) {
                OmnimodalTopBar(ready, status, elapsed, camera, front, canFlip, onMinimize,
                    history, flip, freeze = {
                        if (camera != null && session != null) {
                            camera.setFrozen(!camera.frozen)
                            session.setFrozen(camera.frozen)
                        }
                    }, captions, onCaptions, pause)
                if (card == null) {
                    if (session != null && status != null && !tight) FocusToolbar(session, status)
                    warning()
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                when {
                    paused -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { pausedContent() }
                    needsModel -> Surface(shape = RoundedCornerShape(24.dp)) {
                        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(stringResource(R.string.live_no_model))
                            PillButton(stringResource(R.string.live_configure), configure, emphasized = true)
                        }
                    }
                    card != null && !keyboard -> card()
                    status != null -> Column(horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!keyboard && !tight) conversions()
                        LiveCaptionCapsule(status, captions, interrupt)
                    }
                }
            }
            if (keyboard && session != null) {
                LiveQuestion(question, { question = it }) {
                    if (session.ask(question)) {
                        question = ""
                        keyboard = false
                    }
                }
            } else if (session != null && status != null && card == null) {
                LensModeRibbon(status.lensMode, session::setLensMode)
            }
            OmnimodalLiquidDock(status, paused, keyboard, tools, cameraOff, mute, interrupt,
                type = { keyboard = !keyboard }, end)
        }
    }
}

@Composable
private fun LiveQuestion(question: String, change: (String) -> Unit, send: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TextField(
        question, { change(it.take(400)) },
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
        shape = RoundedCornerShape(24.dp), singleLine = true,
        placeholder = { Text(stringResource(R.string.live_question), maxLines = 1) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { send() }),
        trailingIcon = {
            IconButton(onClick = send, enabled = question.isNotBlank()) {
                SunaroIcon(SunaroIcons.ArrowUp, stringResource(R.string.action_send))
            }
        },
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent
        )
    )
}
