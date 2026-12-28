// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.vision

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.vision.LivePhase
import io.sunaro.app.core.vision.LiveStatus
import io.sunaro.app.ui.home.LiveDock
import io.sunaro.app.core.voice.VoiceLiveState
import io.sunaro.app.core.voice.VoicePhase
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.theme.*

@Composable
internal fun LensControls(
    ready: Boolean, front: Boolean, canFlip: Boolean, status: LiveStatus?, session: io.sunaro.app.core.vision.LiveVisionSession?,
    paused: Boolean, voice: VoiceLiveState?, review: () -> Unit, flip: () -> Unit, mute: () -> Unit,
    ask: (String) -> Boolean, interrupt: () -> Unit, cameraOff: () -> Unit, pause: () -> Unit, end: () -> Unit,
    history: (() -> Unit)?, warning: @Composable () -> Unit, conversions: @Composable () -> Unit,
    pausedContent: @Composable () -> Unit
) {
    var captions by remember { mutableStateOf(true) }
    var keyboard by remember(status == null) { mutableStateOf(false) }
    var question by remember(status == null) { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    val surface = colors.surface.copy(alpha = 0.94f)
    val shade = colors.scrim.copy(alpha = 0.44f)
    Column(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(0f to shade, 0.2f to Color.Transparent, 0.68f to Color.Transparent, 1f to shade)
        ).windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
            .imePadding().padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (!paused) Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val description = status?.let { stringResource(R.string.history_live_counts, it.requests, it.images) }
            Box(Modifier.weight(1f)) {
                Surface(shape = CircleShape, color = surface) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(Modifier.size(8.dp).background(
                        if (status == null) LocalSunaroVisuals.current.muted else LocalSunaroVisuals.current.telemetry,
                        CircleShape
                    ))
                    Text(
                        when {
                            !ready -> stringResource(R.string.live_wait)
                            status == null -> stringResource(R.string.live_local)
                            else -> stringResource(R.string.history_live_short, status.requests)
                        }, modifier = if (description == null) Modifier else
                            Modifier.semantics { contentDescription = description },
                        style = MaterialTheme.typography.labelLarge, maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            }
            if (status == null && history != null) LensIcon(
                SunaroIcons.History, R.string.history_pick_label, surface, history
            )
            if (status != null) LensIcon(
                SunaroIcons.Keyboard,
                if (keyboard) R.string.live_close_keyboard else R.string.live_keyboard,
                if (keyboard) colors.primaryContainer else surface,
                onClick = { keyboard = !keyboard }
            )
            if (status != null) LensIcon(
                SunaroIcons.Captions, if (captions) R.string.live_captions_hide else R.string.live_captions_show,
                if (captions) colors.primaryContainer else surface,
                onClick = { captions = !captions }
            )
            if (canFlip) LensIcon(
                SunaroIcons.FlipLens, if (front) R.string.live_flip_back else R.string.live_flip_front, surface, flip
            )
        }
        if (session != null && status != null && !keyboard) FocusToolbar(session, status)
        warning()
        Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.BottomCenter) {
            if (paused) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { pausedContent() }
            } else if (status != null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LensCaption(status, captions, interrupt)
                    Spacer(Modifier.height(8.dp))
                }
            } else if (ready) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (voice?.phase == VoicePhase.SPEAKING && voice.assistantTranscript.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(20.dp), color = surface,
                            onClick = interrupt, modifier = Modifier.widthIn(max = 520.dp)
                        ) {
                            Text(
                                voice.assistantTranscript.takeLast(96), Modifier.padding(12.dp), maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Surface(shape = RoundedCornerShape(18.dp), color = surface) {
                        val talking = voice != null && !voice.muted && !voice.paused
                        Text(
                            stringResource(if (talking) R.string.live_local_talking else R.string.live_preview_hint),
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall
                        )
                    }
                    PillButton(stringResource(R.string.live_start), review, emphasized = true)
                }
            }
        }
        conversions()
        if (keyboard && status != null) {
            fun send() {
                if (ask(question)) {
                    question = ""
                    keyboard = false
                    captions = true
                }
            }
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            TextField(
                question, { question = it.take(400) },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                shape = RoundedCornerShape(24.dp), singleLine = true,
                placeholder = { Text(stringResource(R.string.live_question), maxLines = 1) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                trailingIcon = {
                    IconButton(onClick = ::send, enabled = question.isNotBlank()) {
                        SunaroIcon(SunaroIcons.ArrowUp, stringResource(R.string.action_send))
                    }
                },
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent
                )
            )
            Spacer(Modifier.height(8.dp))
        }

        LiveDock(
            camera = true, muted = status?.muted ?: (voice == null || voice.muted || voice.paused),
            paused = paused, onCamera = cameraOff, onMic = mute, onPause = pause, onEnd = end
        )
    }
}

@Composable
private fun LensIcon(
    icon: ImageVector, label: Int, background: Color, onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onSurface
) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp).background(background, CircleShape)) {
        SunaroIcon(icon, stringResource(label), tint = tint, size = 23.dp)
    }
}

@Composable
private fun LensCaption(status: LiveStatus, captions: Boolean, interrupt: () -> Unit) {
    val label = when (status.phase) {
        LivePhase.ANSWERING -> R.string.live_answering
        LivePhase.SPEAKING -> R.string.live_speaking
        LivePhase.DESCRIBING -> R.string.live_describing
        else -> if (status.muted) R.string.live_observing else R.string.live_listening
    }
    val canInterrupt = status.phase == LivePhase.ANSWERING || status.phase == LivePhase.SPEAKING
    val scroll = rememberScrollState()
    LaunchedEffect(status.caption, status.question) { scroll.scrollTo(scroll.maxValue) }
    Surface(
        modifier = Modifier.widthIn(max = 580.dp).heightIn(max = 210.dp),
        shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)
    ) {
        Column(
            Modifier.verticalScroll(scroll).clickable(
                enabled = canInterrupt, onClickLabel = stringResource(R.string.live_interrupt),
                role = Role.Button, onClick = interrupt
            ).padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(stringResource(label), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            status.voiceFault?.let {
                Text(stringResource(it.description), style = MaterialTheme.typography.bodySmall)
            }
            if (captions) {
                if (status.question.isNotBlank()) Text(
                    status.question, style = MaterialTheme.typography.bodySmall, color = LocalSunaroVisuals.current.muted
                )
                if (status.caption.isNotBlank()) Text(status.caption, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
