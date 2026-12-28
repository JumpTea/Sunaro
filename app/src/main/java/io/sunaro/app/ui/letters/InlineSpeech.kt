// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.sunaro.app.R
import io.sunaro.app.core.letters.VoiceDraft
import io.sunaro.app.ui.components.glassSurface
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.delay

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun SpeechMic(enabled: Boolean, start: () -> Unit, more: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer)
        .combinedClickable(enabled = enabled, role = Role.Button, onLongClickLabel = uiString(R.string.ui_inline_speech_send_voice_message),
            onLongClick = more, onClick = start), contentAlignment = Alignment.Center) {
        SunaroIcon(SunaroIcons.Mic, uiString(R.string.ui_inline_speech_voice_input), size = 22.dp,
            tint = if (enabled) MaterialTheme.colorScheme.onSecondaryContainer
                else MaterialTheme.colorScheme.onSurface.copy(alpha = .38f))
    }
}

@Composable
internal fun InlineSpeech(
    route: SpeechRoute, approved: Boolean, allow: () -> Unit,
    close: () -> Unit, allowPause: Boolean = true, appendToDraft: Boolean = false,
    result: (VoiceDraft.Result) -> Unit
) {
    val context = LocalContext.current.applicationContext
    val speech = LocalSpeechInput.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val window = LocalWindowInfo.current
    var session by remember { mutableStateOf(VoiceDraft()) }
    val latest by rememberUpdatedState(result)
    var listener by remember { mutableStateOf<SpeechSession?>(null) }
    var paused by remember { mutableStateOf(false) }
    var waiting by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(false) }
    var granted by remember { mutableStateOf(context.micGranted()) }
    var issue by remember { mutableStateOf(route.issue) }
    var localRetry by remember { mutableStateOf(false) }
    var status by remember { mutableIntStateOf(R.string.nim_dictation_wait) }
    val samples = remember { mutableStateListOf<Float>() }
    var partial by remember { mutableStateOf("") }
    fun foreground() = lifecycle.currentState == Lifecycle.State.RESUMED && window.isWindowFocused
    fun release() {
        session.cancel()
        val old = listener
        listener = null
        old?.close()
    }
    fun cancel() { release(); close() }
    DisposableEffect(Unit) { onDispose { release() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { if (started) cancel() }
    BackHandler { cancel() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it && context.micGranted()
        if (!granted) issue = R.string.nim_dictation_denied
    }
    fun deliver(value: VoiceDraft.Result?) {
        if (value != null && foreground() && context.micGranted()) latest(value)
        cancel()
    }
    fun listen() {
        if (listener != null || !foreground() || !context.micGranted()) return
        val attempt = session
        val id = attempt.begin()
        paused = false
        waiting = false
        partial = ""
        started = true
        status = R.string.nim_dictation_wait
        val next = speech.create({ status = it }, { partial = it }, { rms ->
            samples.add(rms)
            if (samples.size > 96) samples.removeAt(0)
        }) { text, error ->
            if (session === attempt && session.token == id && listener != null) {
                val current = listener
                listener = null
                current?.close()
                waiting = false
                if (!foreground() || !context.micGranted()) cancel()
                else {
                    val value = session.finish(id, text.takeIf { error == null })
                    when {
                        value != null -> deliver(value)
                        error != null || text.isNullOrBlank() -> issue = error ?: R.string.nim_dictation_empty
                        text.length > 600 -> issue = R.string.nim_dictation_full
                        else -> paused = true
                    }
                }
            }
        }
        listener = next
        next.start(context, if (localRetry) SpeechRoute(mandarin = true) else route)
    }
    fun finish(action: VoiceDraft.Action) {
        if (paused) deliver(session.review(action == VoiceDraft.Action.SEND))
        else if (session.request(action)) {
            waiting = true
            status = R.string.nim_dictation_processing
            listener?.stop()
        }
    }
    val focused = window.isWindowFocused
    val resumed by lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(focused, resumed, granted, approved, issue) {
        if (started && !focused) cancel()
        else if (!started && issue == null && (approved || localRetry) && foreground()) {
            if (context.micGranted()) listen()
            else try { permission.launch(Manifest.permission.RECORD_AUDIO) }
            catch (_: RuntimeException) { issue = R.string.nim_dictation_denied }
        }
    }
    LaunchedEffect(listener, waiting) {
        val current = listener ?: return@LaunchedEffect
        delay(if (route.cloud != null && !localRetry) 60000 else if (waiting) 6500 else 30000)
        if (listener === current) {
            release()
            issue = R.string.nim_dictation_interrupted
        }
    }
    val c = MaterialTheme.colorScheme
    val visual = LocalSunaroVisuals.current
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).glassSurface(visual.shapes.input)
        .padding(horizontal = 6.dp, vertical = 6.dp)) {
        when {
            issue != null -> {
                Text(stringResource(requireNotNull(issue)), Modifier.padding(10.dp).semantics { liveRegion = LiveRegionMode.Polite })
                Row {
                    TextButton(::cancel) { Text(stringResource(R.string.ui_inline_speech_back_typing)) }
                    if (!route.mandarin && !localRetry && issue != R.string.nim_dictation_denied) {
                        TextButton({
                            session = VoiceDraft()
                            started = false
                            localRetry = true
                            issue = null
                        }) { Text(stringResource(R.string.ui_inline_speech_use_local_chinese_dictation)) }
                    } else if (issue == R.string.nim_dictation_denied) {
                        TextButton({
                            val settings = android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.fromParts("package", context.packageName, null))
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            cancel()
                            runCatching { context.startActivity(settings) }
                        }) { Text(stringResource(R.string.ui_inline_speech_permission_settings)) }
                    }
                }
            }
            !approved && !localRetry -> {
                Text(stringResource(R.string.ui_inline_speech_transcribe) + route.label + uiString(R.string.ui_inline_speech_service_may_process_audio_online),
                    Modifier.padding(10.dp), style = MaterialTheme.typography.bodyMedium)
                Row {
                    TextButton(::cancel) { Text(stringResource(R.string.ui_capture_sheet_cancel)) }
                    FilledTonalButton(allow) { Text(stringResource(R.string.ui_inline_speech_allow_dictate)) }
                }
            }
            else -> {
                if (appendToDraft) Text(
                    uiString(R.string.ui_inline_speech_appends_draft_no_hands_free),
                    Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium, color = lensSecondary()
                )
                if (route.cloud != null && !localRetry && !paused && !waiting) Text(
                    if (status == R.string.nim_dictation_processing) uiString(R.string.ui_inline_speech_transcribing) else uiString(R.string.ui_inline_speech_cloud_dictation) + route.label.removePrefix("https://"),
                    Modifier.padding(horizontal = 12.dp), maxLines = 1, style = MaterialTheme.typography.labelMedium)
                if (partial.isNotBlank() || waiting || paused) Text(
                    when {
                        waiting -> stringResource(R.string.nim_dictation_processing)
                        paused -> uiString(R.string.ui_connected_apps_paused)
                        else -> partial
                    }, Modifier.padding(horizontal = 12.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall)
                val waveColor = if (paused || waiting) lensSecondary() else lensAccent()
                val controls = IconButtonDefaults.iconButtonColors(contentColor = c.onSurface)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ finish(VoiceDraft.Action.EDIT) }, modifier = Modifier.size(48.dp),
                        enabled = !waiting && started, colors = controls) {
                        SunaroIcon(SunaroIcons.Stop, uiString(R.string.ui_inline_speech_stop_edit), size = 18.dp)
                    }
                    val description = if (paused) uiString(R.string.ui_connected_apps_paused) else stringResource(
                        if ((route.mandarin || localRetry) && status == R.string.nim_dictation_listening)
                            R.string.nim_local_listening else status)
                    Canvas(Modifier.weight(1f).height(40.dp).semantics { contentDescription = description }) {
                        val step = 5.dp.toPx()
                        val count = (size.width / step).toInt()
                        val start = (size.width - count * step) / 2f
                        val stroke = 2.5.dp.toPx()
                        val baseline = 1.dp.toPx()
                        repeat(count) { index ->
                            val volume = samples.getOrNull(samples.size - count + index) ?: 0f
                            val height = baseline + volume.coerceIn(0f, 1f) * size.height * .42f
                            val x = start + (index + .5f) * step
                            drawLine(waveColor, Offset(x, center.y - height),
                                Offset(x, center.y + height), stroke, StrokeCap.Round)
                        }
                    }
                    if (allowPause) IconButton({ if (paused) listen() else finish(VoiceDraft.Action.PAUSE) },
                        modifier = Modifier.size(48.dp), enabled = !waiting && started, colors = controls) {
                        SunaroIcon(if (paused) SunaroIcons.Play else SunaroIcons.Pause,
                            if (paused) uiString(R.string.ui_inline_speech_resume_recording) else uiString(R.string.ui_inline_speech_pause_recording), size = 22.dp)
                    }
                    FilledIconButton({ finish(VoiceDraft.Action.SEND) }, modifier = Modifier.size(48.dp),
                        enabled = !waiting && started,
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = visual.materials.ink,
                            contentColor = visual.materials.onInk)) {
                        SunaroIcon(SunaroIcons.ArrowUp, uiString(R.string.ui_inline_speech_send_transcript), size = SunaroSpace.xxl)
                    }
                }
            }
        }
    }
}
