// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.live

import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.R
import io.sunaro.app.core.live.*
import io.sunaro.app.core.brain.MoodTagParser
import io.sunaro.app.ui.components.SimpleMarkdownView
import io.sunaro.app.ui.home.HomeLiveCaption
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.rememberReduceMotion
import io.sunaro.app.ui.theme.*
import io.sunaro.app.ui.vision.LiveCamera

@Composable internal fun FullCall(vm: SunaroViewModel, call: CallState) {
    val calls = vm.core.liveCalls
    val theme = LocalSunaroVisuals.current
    val m = theme.materials
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val camera = call.camera && foreground && call.connected && !call.locked
    var lens by remember(call.id) { mutableStateOf<LiveCamera?>(null) }
    var menu by remember(call.id) { mutableStateOf(false) }
    var typing by remember(call.id) { mutableStateOf(false) }
    var frozen by remember(call.id, lens) { mutableStateOf(false) }
    var flash by remember(call.id, lens) { mutableStateOf(false) }
    val reduced = rememberReduceMotion()
    val short = shortCallWindow()
    LaunchedEffect(call.editSuggestion) { if (call.editSuggestion != null) typing = true }
    LaunchedEffect(call.locked) {
        if (call.locked) {
            typing = false
            menu = false
        }
    }
    BackHandler {
        when {
            typing -> typing = false
            call.video -> calls.voiceOnly()
            else -> calls.end()
        }
    }
    val role = stringResource(if (call.role == CallRole.CHAT) R.string.live_call_chat else R.string.live_call_nim)
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        .background(Brush.linearGradient(listOf(theme.edgeA.copy(alpha = .15f), Color.Transparent,
            theme.edgeB.copy(alpha = .17f)))).clickable(enabled = true, indication = null,
            interactionSource = null) { if (typing) typing = false }.semantics { isTraversalGroup = true }) {
        if (camera) key(call.id, call.front) {
            Preview(calls, call, frozen, { lens = it }) { menu = true }
        }
        if (typing && !call.locked && short) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 8.dp),
                contentAlignment = Alignment.BottomCenter) {
                CompactCallEditor(calls, call) { typing = false }
            }
            return@Box
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Box {
                val bg = if (camera) m.glass.copy(alpha = .9f) else Color.Transparent
                Row(Modifier.padding(top = 8.dp).heightIn(min = 48.dp).clip(CircleShape).background(bg)
                    .clickable(enabled = call.connected, onClickLabel = stringResource(R.string.live_options)) { menu = true }
                    .padding(horizontal = 15.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Box(Modifier.size(7.dp).background(if (call.connected) theme.telemetry else theme.muted, CircleShape))
                    Text(role, fontWeight = FontWeight.Medium, color = m.ink, maxLines = 1)
                    LiveTime(call, m.ink.copy(alpha = .74f))
                    SunaroIcon(SunaroIcons.ChevronDown, null, size = 16.dp, tint = m.ink.copy(alpha = .7f))
                }
                DropdownMenu(expanded = menu && call.connected, onDismissRequest = { menu = false }) {
                    if (call.video) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.live_lens_change)) },
                            onClick = { menu = false; calls.voiceOnly() })
                        if (camera) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.live_call_flip)) },
                                onClick = { menu = false; calls.flip() })
                            if (lens?.hasTorch == true) DropdownMenuItem(
                                text = { Text(stringResource(R.string.live_lens_flash)) },
                                trailingIcon = { if (flash) SunaroIcon(SunaroIcons.Check, null) },
                                onClick = { menu = false; if (lens?.setTorch(!flash) == true) flash = !flash })
                            DropdownMenuItem(text = { Text(stringResource(if (frozen) R.string.live_lens_resume
                                else R.string.live_lens_freeze)) }, onClick = {
                                menu = false
                                lens?.setFrozen(!frozen)
                                frozen = lens?.frozen == true
                            })
                        }
                    }
                    ScreenOptions(calls, call) { menu = false }
                }
            }
            // Keep the call controls on screen even when a long reply, larger
            // system fonts or the keyboard leave little room for the artwork.
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val detail = remember(call.detail, call.phase) {
                    MoodTagParser.stripAll(call.detail).second.visibleLiveDetail(call.phase != CallPhase.LISTENING)
                }
                if (!typing && !call.locked && call.card == null && detail.isNotBlank()) {
                    key(call.question) {
                        Box(Modifier.align(if (camera) Alignment.BottomCenter else Alignment.Center)
                            .padding(vertical = 10.dp).widthIn(max = 570.dp).fillMaxWidth()
                            .heightIn(max = if (camera) 220.dp else 370.dp)
                            .clip(RoundedCornerShape(24.dp)).background(m.card.copy(alpha = .96f))
                            .verticalScroll(rememberScrollState()).padding(18.dp)) {
                            SimpleMarkdownView(detail, textColor = m.ink)
                        }
                    }
                } else if (!camera && !typing) {
                    val available = maxHeight
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (available >= 180.dp) {
                            val second = theme.edgeB
                            Box(Modifier.sizeIn(maxWidth = 210.dp, maxHeight = minOf(210.dp, available * .52f))
                                .fillMaxWidth(.54f).aspectRatio(1f)
                                .background(Brush.radialGradient(listOf(theme.edgeA.copy(alpha = .32f),
                                    second.copy(alpha = .12f), Color.Transparent)), CircleShape),
                                contentAlignment = Alignment.Center) {
                                val amplitude = if (reduced) 0f else call.level.coerceIn(0f, 1f)
                                Box(Modifier.fillMaxSize(.56f + amplitude * .07f).clip(CircleShape)
                                    .background(Brush.linearGradient(listOf(m.glass.copy(alpha = .98f),
                                        second.copy(alpha = .31f)))).border(1.dp, m.specular, CircleShape),
                                    contentAlignment = Alignment.Center) {
                                    SunaroIcon(if (call.role == CallRole.NIM) SunaroIcons.NavNim else SunaroIcons.Waveform,
                                        null, size = 44.dp, tint = m.ink)
                                }
                            }
                        }
                        if (available >= 100.dp) {
                            Text(if (call.videoPaused) stringResource(R.string.live_call_camera_paused) else role,
                                style = MaterialTheme.typography.headlineSmall, color = m.ink)
                            Spacer(Modifier.height(10.dp))
                        }
                        Text(callStatus(call), style = MaterialTheme.typography.bodyMedium, color = theme.muted)
                    }
                }
            }
            if (frozen || call.hint.isNotBlank()) {
                Text(when {
                    frozen -> stringResource(R.string.live_lens_paused)
                    else -> call.hint
                }, Modifier.padding(bottom = 10.dp).clip(RoundedCornerShape(24.dp))
                    .background(m.card.copy(alpha = .95f))
                    .clickable(enabled = frozen) { lens?.setFrozen(false); frozen = false }
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                    color = m.ink, maxLines = if (short) 1 else 3, overflow = TextOverflow.Ellipsis)
            }
            if (call.sharing) SharingControl(calls)
            HomeLiveCaption(call.partial, !call.muted && !call.locked, reduced)
            if (typing && !call.locked) LiveEditor(calls, call) { typing = false }
            else {
                Row(Modifier.widthIn(max = 570.dp).fillMaxWidth().clip(RoundedCornerShape(26.dp))
                    .background(m.card.copy(alpha = .95f)).clickable(enabled = call.connected,
                        onClickLabel = stringResource(R.string.live_call_type)) { typing = true }
                    .padding(horizontal = 18.dp, vertical = if (short) 8.dp else 14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val text = call.caption.ifBlank { call.question.ifBlank { stringResource(R.string.live_call_mic_hint) } }
                    Text(text, Modifier.weight(1f).heightIn(max = if (short) 48.dp else 122.dp)
                        .verticalScroll(rememberScrollState(), reverseScrolling = true),
                        style = MaterialTheme.typography.bodyLarge, color = m.ink)
                    SunaroIcon(SunaroIcons.Keyboard, null, tint = m.ink.copy(alpha = .66f))
                }
            }
            Row(Modifier.padding(vertical = if (short) 6.dp else 18.dp)
                .background(if (short && camera) m.card.copy(alpha = .95f) else Color.Transparent, CircleShape),
                horizontalArrangement = Arrangement.spacedBy(22.dp),
                verticalAlignment = Alignment.CenterVertically) {
                MicrophoneButton(calls, call, compact = short)
                CameraButton(calls, call, compact = short)
                EndButton(calls, compact = short)
            }
        }
    }
}

@Composable private fun Preview(calls: LiveCalls, call: CallState, frozen: Boolean,
    bound: (LiveCamera?) -> Unit, open: () -> Unit) {
    var camera by remember { mutableStateOf<LiveCamera?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    val callback = remember { { camera?.close(); Unit } }
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val label = stringResource(R.string.live_lens_access)
    val action = stringResource(R.string.live_call_flip)
    val options = stringResource(R.string.live_options)
    DisposableEffect(Unit) {
        onDispose {
            calls.lensReleased(callback)
            callback()
            camera = null
            bound(null)
        }
    }
    AndroidView(
        factory = { context ->
            TextureView(context).also { view ->
                val lens = LiveCamera(view, call.front,
                    onReady = { _, _ -> bound(camera) },
                    onFrame = { source, at -> calls.preview(call.id, source, at) },
                    onError = {
                        // TextureView may disappear before Compose disposes the old
                        // preview. Only the replacement Activity may bind a new lens.
                        if (activity?.isChangingConfigurations == true) calls.lensReleased(callback)
                        else calls.lensFailed(call.id, callback, lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                    })
                camera = lens
                calls.lensBound(call.id, callback)
                lens.attach()
            }
        },
        modifier = Modifier.fillMaxSize().drawWithContent { drawContent(); if (frozen) camera?.drawFrozen(this) }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { calls.flip() }, onLongPress = { open() }) }
            .pointerInput(Unit) {
                detectTransformGestures { _, _, factor, _ ->
                    if (factor != 1f) zoom = camera?.setZoom(zoom * factor) ?: zoom
                }
            }.semantics {
                contentDescription = label
                customActions = listOf(CustomAccessibilityAction(action) { calls.flip(); true },
                    CustomAccessibilityAction(options) { open(); true })
            }
    )
}
