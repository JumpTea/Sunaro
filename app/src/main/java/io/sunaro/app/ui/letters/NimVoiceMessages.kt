// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.lerp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.sunaro.app.core.voice.VoiceAudioRecorder
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.shell.rememberReduceMotion
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

/** VoiceAudioRecorder emits 16 kHz, mono, 16-bit PCM with a 44 byte WAV header. */
internal class VoiceClip(val wav: ByteArray, val at: Long = System.currentTimeMillis()) {
    val samples = (wav.size - 44) / 2
    val seconds = (samples + 15999) / 16000
}

internal class VoiceMessages {
    val clips = mutableStateListOf<VoiceClip>()
    var playing by mutableStateOf<VoiceClip?>(null)
        private set
    var failed by mutableStateOf<VoiceClip?>(null)
        private set
    private var player: AudioTrack? = null
    fun stop() {
        val current = player
        player = null
        playing = null
        current?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
    }
    fun remove(clip: VoiceClip) {
        if (playing === clip) stop()
        if (failed === clip) failed = null
        clips.remove(clip)
        clip.wav.fill(0)
    }
    fun clear() {
        stop()
        clips.toList().forEach(::remove)
        failed = null
    }
    fun toggle(clip: VoiceClip) {
        val wasPlaying = playing === clip
        stop()
        if (wasPlaying || clip !in clips) return
        failed = null
        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(16000)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(clip.samples * 2).build()
            player = track
            check(track.write(clip.wav, 44, clip.samples * 2) == clip.samples * 2)
            track.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                override fun onMarkerReached(t: AudioTrack) { if (player === t) stop() }
                override fun onPeriodicNotification(t: AudioTrack) = Unit
            })
            check(track.setNotificationMarkerPosition(clip.samples - 1) == AudioTrack.SUCCESS)
            playing = clip
            track.play()
        } catch (_: RuntimeException) {
            stop()
            failed = clip
        }
    }
}

@Composable
private fun VoicePlaybackButton(
    messages: VoiceMessages,
    clip: VoiceClip,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    val active = messages.playing === clip
    val failed = messages.failed === clip
    val action = when {
        active -> uiString(R.string.ui_nim_voice_messages_stop)
        failed -> uiString(R.string.ui_nim_voice_messages_playback_failed_retry)
        else -> uiString(R.string.ui_nim_voice_messages_play_audio)
    }
    val description = when {
        active -> uiString(R.string.ui_nim_voice_messages_stop_playback_seconds, clip.seconds)
        failed -> uiString(R.string.ui_nim_voice_messages_playback_failed_retry_seconds, clip.seconds)
        else -> uiString(R.string.ui_nim_voice_messages_play_voice_message_seconds, clip.seconds)
    }
    Button({ messages.toggle(clip) }, modifier = modifier.heightIn(min = 48.dp)
        .semantics { contentDescription = description }, enabled = enabled,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
        SunaroIcon(if (active) SunaroIcons.Stop else SunaroIcons.Waveform, null)
        Spacer(Modifier.width(9.dp))
        Text(uiString(R.string.ui_nim_voice_messages_seconds, action, clip.seconds), modifier = Modifier.weight(1f, fill = false),
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Start)
    }
}

@Composable
internal fun VoiceMessageRow(messages: VoiceMessages, clip: VoiceClip, enabled: Boolean) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 320.dp || fontScale > 1.2f
        val delete: @Composable () -> Unit = {
            TextButton({ messages.remove(clip) }, Modifier.heightIn(min = 48.dp)
                .semantics { contentDescription = uiString(R.string.ui_nim_voice_messages_delete_voice_message) }) { Text(stringResource(R.string.ui_nim_message_actions_delete)) }
        }
        if (stacked) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                VoicePlaybackButton(messages, clip, enabled, Modifier.fillMaxWidth())
                delete()
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically) {
                delete()
                VoicePlaybackButton(messages, clip, enabled, Modifier.weight(1f, fill = false))
            }
        }
    }
}

@Composable
private fun VoiceOption(icon: ImageVector, title: String, detail: String, accent: Boolean, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val compact = LocalDensity.current.fontScale > 1.3f
    val container = if (accent) colors.primaryContainer else colors.surfaceContainerHigh
    Surface(onClick = click, interactionSource = interactions, shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 84.dp).semantics { role = Role.Button },
        color = if (pressed) lerp(container, colors.primary, .12f) else container,
        contentColor = colors.onSurface) {
        Row(Modifier.padding(horizontal = if (compact) 12.dp else 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(if (compact) 40.dp else 44.dp)
                .background(if (accent) colors.primary else colors.surface, CircleShape),
                contentAlignment = Alignment.Center) {
                SunaroIcon(icon, null, tint = if (accent) colors.onPrimary else colors.onSurface,
                    size = if (compact) 22.dp else 24.dp)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun VoiceMessageSheet(dismiss: () -> Unit, dictate: () -> Unit, post: (VoiceClip) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val reduceMotion = rememberReduceMotion()
    var granted by remember { mutableStateOf(context.micGranted()) }
    var capture by remember { mutableStateOf<Job?>(null) }
    val finish = remember { AtomicBoolean(false) }
    val preview = remember { VoiceMessages() }
    var seconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(capture) {
        seconds = 0
        if (capture != null) while (isActive) {
            delay(1000)
            seconds++
        }
    }
    var review by remember { mutableStateOf<VoiceClip?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it && context.micGranted()
        if (!granted) error = uiString(R.string.ui_nim_voice_messages_microphone_access_denied)
    }
    fun cancel() {
        capture?.cancel()
        capture = null
        preview.clear()
        review?.wav?.fill(0)
        review = null
    }
    DisposableEffect(Unit) { onDispose { cancel() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { cancel() }
    SunaroSheet(uiString(R.string.ui_nim_voice_messages_send_audio), dismiss) {
        Text(stringResource(R.string.ui_nim_voice_messages_recordings_stay_chat_are_cleared),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        val clip = review
        when {
            capture != null -> {
                Text(uiString(R.string.ui_nim_voice_messages_recording_seconds_stops_after_pause, seconds))
                if (reduceMotion) {
                    Box(Modifier.fillMaxWidth().height(4.dp).background(
                        MaterialTheme.colorScheme.primary.copy(alpha = .35f), RoundedCornerShape(2.dp)))
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                Button({ finish.set(true) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_nim_voice_messages_finish_recording)) }
            }
            clip != null -> {
                val previewing = preview.playing === clip
                OutlinedButton({ preview.toggle(clip) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .semantics { contentDescription = if (previewing) uiString(R.string.ui_nim_voice_messages_stop_preview) else uiString(R.string.ui_nim_voice_messages_preview_audio_seconds, clip.seconds) }) {
                    SunaroIcon(SunaroIcons.Waveform, null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (previewing) uiString(R.string.ui_nim_voice_messages_stop_preview) else uiString(R.string.ui_nim_voice_messages_preview) + clip.seconds + uiString(R.string.ui_nim_voice_messages_seconds_2),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (preview.failed === clip) Text(stringResource(R.string.ui_nim_voice_messages_playback_failed_record_again),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Button({
                    if (review === clip) {
                        preview.stop()
                        preview.clips.remove(clip)
                        review = null
                        post(clip)
                    }
                }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_nim_voice_messages_send_audio)) }
                TextButton({ cancel() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_nim_voice_messages_record_again)) }
            }
            else -> {
                VoiceOption(SunaroIcons.Waveform, if (granted) uiString(R.string.ui_nim_voice_messages_start_recording) else uiString(R.string.ui_nim_voice_messages_allow_microphone_access),
                    uiString(R.string.ui_nim_voice_messages_send_audio_you_can_preview), true) {
                    if (!granted || !context.micGranted()) {
                        permission.launch(Manifest.permission.RECORD_AUDIO)
                        return@VoiceOption
                    }
                    error = null
                    finish.set(false)
                    capture = scope.launch {
                        try {
                            val bytes = VoiceAudioRecorder(context).captureUtterance(2400, {}, finish::get)
                            ensureActive()
                            if (bytes != null && context.micGranted()) {
                                val captured = VoiceClip(bytes)
                                preview.clips.add(captured)
                                review = captured
                            } else {
                                bytes?.fill(0)
                                error = uiString(R.string.ui_nim_voice_messages_no_usable_audio_check_permissions)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            error = uiString(R.string.ui_nim_voice_messages_recording_failed_check_microphone)
                        } finally {
                            if (capture === coroutineContext.job) capture = null
                        }
                    }
                }
                VoiceOption(SunaroIcons.Captions, uiString(R.string.ui_nim_voice_messages_transcribe_edit_before_sending), uiString(R.string.ui_nim_voice_messages_dictate_device_confirm_before_sending), false, dictate)
            }
        }
        TextButton({ cancel(); dismiss() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.ui_capture_sheet_cancel)) }
    }
}
