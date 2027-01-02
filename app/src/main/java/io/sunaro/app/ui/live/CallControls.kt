// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.live

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.live.*
import io.sunaro.app.ui.home.HomeLiveCaption
import io.sunaro.app.ui.settings.title
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.rememberReduceMotion
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.delay
import java.util.Locale

@Composable internal fun LiveTime(call: CallState, color: Color = LocalSunaroVisuals.current.muted) {
    val elapsed by produceState(0L, call.startedAt) {
        if (call.startedAt != 0L) while (true) {
            value = ((SystemClock.elapsedRealtime() - call.startedAt) / 1000).coerceAtLeast(0)
            delay(1000)
        }
    }
    val status = when {
        !call.realtime -> stringResource(R.string.live_call_standard)
        call.video || call.sharing -> LiveMode.FULL.title()
        else -> call.mode.title()
    }
    val duration = String.format(Locale.ROOT, "%02d:%02d", elapsed / 60, elapsed % 60)
    val selected = if (call.connected && call.realtime && !call.video && !call.sharing && call.mode == LiveMode.SMART)
        (if (call.duplex) LiveMode.FULL else LiveMode.HALF).title() else null
    Text("$status   $duration", modifier = Modifier.semantics { if (selected != null) stateDescription = selected },
        style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1,
        overflow = TextOverflow.Ellipsis)
}

@Composable internal fun callStatus(call: CallState) = stringResource(when {
    call.locked || call.phase == CallPhase.PAUSED -> R.string.live_call_paused
    call.phase == CallPhase.CONNECTING && call.startedAt != 0L -> R.string.live_call_reconnecting
    call.phase == CallPhase.CONNECTING -> R.string.live_call_wait
    call.phase == CallPhase.SPEAKING -> R.string.live_call_speaking
    call.phase == CallPhase.WRITING -> R.string.live_call_writing
    call.phase == CallPhase.THINKING -> R.string.live_call_thinking
    call.muted -> R.string.live_call_mic_off
    else -> R.string.live_call_listening
})

@Composable internal fun ChatCallOptions(calls: LiveCalls, call: CallState) {
    var open by remember(call.id) { mutableStateOf(false) }
    Box {
        Row(Modifier.heightIn(min = 48.dp).clip(CircleShape)
            .clickable(enabled = call.connected, role = Role.Button,
                onClickLabel = stringResource(R.string.live_options)) { open = true }
            .padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            LiveTime(call)
            Spacer(Modifier.width(4.dp))
            SunaroIcon(SunaroIcons.ChevronDown, null, size = 16.dp, tint = LocalSunaroVisuals.current.muted)
        }
        DropdownMenu(expanded = open && call.connected, onDismissRequest = { open = false }) {
            ScreenOptions(calls, call) { open = false }
        }
    }
}

@Composable internal fun ScreenOptions(calls: LiveCalls, call: CallState, close: () -> Unit) {
    if (call.realtime && !call.sharing) DropdownMenuItem(
        text = { Text(stringResource(R.string.live_call_screen)) },
        enabled = call.connected, onClick = { close(); calls.share(true) })
    DropdownMenuItem(text = { Text(stringResource(R.string.live_lens_share_still)) },
        enabled = call.connected, onClick = { close(); calls.snapshot() })
}

@Composable internal fun SharingControl(calls: LiveCalls) {
    val m = LocalSunaroVisuals.current.materials
    Row(Modifier.padding(bottom = 6.dp).clip(CircleShape).background(m.card.copy(alpha = .97f))
        .clickable(role = Role.Button) { calls.share(false) }.heightIn(min = 48.dp)
        .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).background(MaterialTheme.colorScheme.error, CircleShape))
        Spacer(Modifier.width(7.dp))
        Text(stringResource(R.string.live_call_sharing), color = m.ink, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.width(12.dp))
        Text(stringResource(R.string.live_call_stop_share), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.labelLarge)
    }
}

@Composable internal fun shortCallWindow(): Boolean {
    val window = LocalWindowInfo.current.containerSize
    return window.width > window.height || window.height < with(LocalDensity.current) { 480.dp.roundToPx() }
}

/** A landscape keyboard can leave as little as one row for the entire call. */
@Composable internal fun CompactCallEditor(calls: LiveCalls, call: CallState, close: () -> Unit) {
    Row(Modifier.widthIn(max = 820.dp).fillMaxWidth()
        .background(LocalSunaroVisuals.current.materials.card, RoundedCornerShape(28.dp))
        .padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { LiveEditor(calls, call, compact = true, close = close) }
        if (call.sharing) {
            IconButton(onClick = { calls.share(false) }) {
                SunaroIcon(SunaroIcons.Stop, stringResource(R.string.live_call_stop_share),
                    tint = MaterialTheme.colorScheme.error)
            }
        } else if (call.camera) CameraButton(calls, call, compact = true)
        MicrophoneButton(calls, call, compact = true)
        EndButton(calls, compact = true)
    }
}

@Composable internal fun ChatLiveDock(vm: SunaroViewModel, call: CallState) {
    val calls = vm.core.liveCalls
    var typing by remember(call.id) { mutableStateOf(false) }
    val visuals = LocalSunaroVisuals.current
    val material = visuals.materials
    val reduced = rememberReduceMotion()
    BackHandler { if (typing) typing = false else calls.end() }
    LaunchedEffect(call.editSuggestion) { if (call.editSuggestion != null) typing = true }
    LaunchedEffect(call.locked) { if (call.locked) typing = false }
    if (typing && !call.locked && shortCallWindow()) {
        CompactCallEditor(calls, call) { typing = false }
        return
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        if (call.hint.isNotBlank()) Text(call.hint, Modifier.padding(bottom = 6.dp),
            style = MaterialTheme.typography.bodySmall, color = visuals.muted, maxLines = 3,
            overflow = TextOverflow.Ellipsis)
        if (call.sharing) SharingControl(calls)
        val userCaption = call.liveUserCaption(stringResource(R.string.voice_live_phase_transcribing))
        HomeLiveCaption(userCaption, !call.muted && !call.locked, reduced)
        if (typing && !call.locked) LiveEditor(calls, call) { typing = false }
        val canInterrupt = !call.locked && (call.phase == CallPhase.SPEAKING || call.phase == CallPhase.THINKING)
        Row(Modifier.widthIn(max = 680.dp).fillMaxWidth().clip(RoundedCornerShape(36.dp))
            .background(material.glass.copy(alpha = .95f))
            .border(1.dp, material.hairline, RoundedCornerShape(36.dp)).padding(5.dp),
            verticalAlignment = Alignment.CenterVertically) {
            CameraButton(calls, call, compact = true)
            Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape)
                .clickable(enabled = call.connected, role = Role.Button,
                    onClickLabel = stringResource(if (canInterrupt && !typing) R.string.live_interrupt else R.string.live_call_type)) {
                    if (canInterrupt && !typing) calls.interrupt() else typing = !typing
                },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                SunaroIcon(SunaroIcons.Waveform, null, tint = material.ink, size = 20.dp)
                Spacer(Modifier.width(6.dp))
                Text(if (canInterrupt && !typing) stringResource(R.string.live_interrupt) else callStatus(call),
                    color = material.ink, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            MicrophoneButton(calls, call, compact = true)
            EndButton(calls, compact = true)
        }
    }
}

@Composable internal fun LiveEditor(calls: LiveCalls, call: CallState, compact: Boolean = false, close: () -> Unit) {
    val focus = remember { FocusRequester() }
    var text by remember(call.id, call.editSuggestion) { mutableStateOf(call.editSuggestion.orEmpty()) }
    fun submit() {
        if (text.isBlank() || !call.connected) return
        calls.change(call.id) { it.copy(editSuggestion = null) }
        calls.typed(text)
        close()
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TextField(
        value = text, onValueChange = { if (it.length <= 4096) text = it },
        modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(bottom = if (compact) 0.dp else 8.dp)
            .focusRequester(focus),
        singleLine = compact, maxLines = if (compact) 1 else 3, shape = RoundedCornerShape(24.dp),
        placeholder = { Text(stringResource(R.string.live_call_type), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = {
            IconButton(onClick = close) {
                SunaroIcon(SunaroIcons.Close, stringResource(R.string.live_call_collapse))
            }
        },
        trailingIcon = {
            IconButton(onClick = ::submit, enabled = text.isNotBlank() && call.connected) {
                SunaroIcon(SunaroIcons.ArrowUp, stringResource(R.string.live_call_submit))
            }
        },
        colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { submit() })
    )
}

@Composable internal fun MicrophoneButton(calls: LiveCalls, call: CallState, compact: Boolean = false) {
    val m = LocalSunaroVisuals.current.materials
    val tint = if (call.muted) m.onInk else m.ink
    IconButton(onClick = { calls.mute(!call.muted) }, enabled = !call.locked,
        modifier = Modifier.size(if (compact) 48.dp else 64.dp)
            .background(if (call.muted) m.ink else if (compact) Color.Transparent else m.card.copy(alpha = .97f),
                CircleShape)) {
        SunaroIcon(SunaroIcons.Mic, stringResource(if (call.muted) R.string.live_call_unmute else R.string.live_call_mute),
            Modifier.drawWithContent {
                drawContent()
                if (call.muted) drawLine(tint, Offset(0f, 0f), Offset(size.width, size.height),
                    strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }, tint = tint, size = if (compact) 22.dp else 26.dp)
    }
}

@Composable internal fun CameraButton(calls: LiveCalls, call: CallState, compact: Boolean = false) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        if (calls.state.value?.id == call.id) {
            if (granted) calls.camera(true) else calls.hint(R.string.live_call_camera_permission)
        }
    }
    val m = LocalSunaroVisuals.current.materials
    IconButton(onClick = {
        when {
            call.camera -> calls.camera(false)
            context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> calls.camera(true)
            else -> permission.launch(Manifest.permission.CAMERA)
        }
    }, enabled = call.connected,
        modifier = Modifier.size(if (compact) 48.dp else 64.dp).background(
            if (call.camera) m.ink else if (compact) Color.Transparent else m.card.copy(alpha = .97f), CircleShape)) {
        SunaroIcon(SunaroIcons.Camera,
            stringResource(if (call.camera) R.string.live_call_camera_off else R.string.live_call_camera_on),
            tint = if (call.camera) m.onInk else m.ink, size = if (compact) 23.dp else 26.dp)
    }
}

@Composable internal fun EndButton(calls: LiveCalls, compact: Boolean = false) {
    val palette = MaterialTheme.colorScheme
    IconButton(onClick = calls::end, modifier = Modifier.size(if (compact) 52.dp else 64.dp)
        .background(palette.error, CircleShape)) {
        SunaroIcon(SunaroIcons.Handset, stringResource(R.string.live_call_end), Modifier.rotate(135f),
            tint = palette.onError, size = if (compact) 23.dp else 26.dp)
    }
}
