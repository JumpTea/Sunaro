// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.vision

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ImageAttachment
import io.sunaro.app.core.brain.isTemporaryChat
import io.sunaro.app.core.session.LiveMediaRef
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.brain.VisionTarget
import io.sunaro.app.core.vision.LiveFault
import io.sunaro.app.core.voice.LiveSpeechPlan
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val LiveFault.description get() = when (this) {
    LiveFault.DESTINATION -> R.string.live_error_change
    LiveFault.CAMERA -> R.string.live_error_camera
    LiveFault.RESPONSE -> R.string.live_error_response
    LiveFault.TIMEOUT -> R.string.live_error_timeout
    LiveFault.MICROPHONE -> R.string.live_error_mic
    LiveFault.SPEECH -> R.string.live_error_speech
}

@Composable
internal fun CameraNotice(denied: Boolean, onOpen: () -> Unit, dismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    SunaroSheet(stringResource(if (denied) R.string.live_denied else R.string.live_intro), dismiss) {
        Text(stringResource(if (denied) R.string.live_denied_note else R.string.live_privacy))
        PillButton(stringResource(R.string.live_open), onOpen, Modifier.fillMaxWidth(), emphasized = true)
        if (denied) {
            TextButton(onClick = {
                context.startActivity(android.content.Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    "package:${context.packageName}".toUri()
                ))
            }) { Text(stringResource(R.string.live_permissions)) }
        }
    }
}

@Composable
internal fun LensPaused(fault: LiveFault?, requests: Int, settings: () -> Unit, configure: () -> Unit) {
    val visual = LocalSunaroVisuals.current
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.size(86.dp).background(
                Brush.radialGradient(listOf(visual.edgeA.copy(alpha = 0.26f), Color.Transparent)), CircleShape
            ),
            contentAlignment = Alignment.Center
        ) { SunaroIcon(SunaroIcons.Camera, null, size = 32.dp) }
        Text(
            stringResource(if (fault != null) R.string.live_stopped else R.string.live_paused),
            style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center
        )
        Text(
            stringResource(fault?.description ?: R.string.live_paused_note), color = visual.muted,
            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center
        )
        if (requests > 0) Text(
            stringResource(R.string.live_usage, requests), color = visual.muted,
            style = MaterialTheme.typography.bodySmall
        )
        if (fault == LiveFault.CAMERA) {
            TextButton(onClick = settings) { Text(stringResource(R.string.live_permissions)) }
        } else if (fault != null) {
            TextButton(onClick = configure) { Text(stringResource(R.string.live_configure)) }
        }
    }
}

@Composable
internal fun LiveReviewSheet(
    vm: SunaroViewModel, router: BrainRouter,
    voice: Boolean, blockedMic: Boolean, micAllowed: Boolean, reference: LiveMediaRef?,
    onVoice: (Boolean) -> Unit,
    requestMic: () -> Unit,
    settings: () -> Unit,
    configure: () -> Unit,
    onConfirm: (VisionTarget, LiveSpeechPlan?, Pair<ImageAttachment, String>?) -> Unit,
    onDismiss: () -> Unit
) {
    val session by vm.activeSessionId.collectAsStateWithLifecycle()
    val config by vm.settings.collectAsStateWithLifecycle()
    val whale = config.persona == io.sunaro.app.core.brain.HomePersona.WHALE
    var image by remember(reference) { mutableStateOf<ImageAttachment?>(null) }
    var thumbnail by remember(reference) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    val compareQuestion = stringResource(R.string.history_compare_question)
    var detail by remember(reference) { mutableStateOf("") }
    LaunchedEffect(reference) {
        if (reference != null && !session.isTemporaryChat && !config.persona.isolated) {
            val decoded = withContext(Dispatchers.IO) {
                vm.core.liveArchive.read(reference)?.let { item ->
                    item.thumbnail(true)?.let { it to item.asFrame() }
                }
            }
            thumbnail = decoded?.first
            image = decoded?.second
        }
    }
    var choice by remember { mutableStateOf<Pair<VisionTarget?, LiveSpeechPlan?>?>(null) }
    LaunchedEffect(Unit) {
        choice = withContext(Dispatchers.IO) { router.visionTarget() to vm.core.voiceLive.visionSpeechPlan() }
    }
    SunaroSheet(stringResource(R.string.live_review), onDismiss) {
        val target = choice?.first?.takeIf { !whale || it.isAccount }
        val plan = choice?.second
        if (target == null) {
            Text(stringResource(if (choice == null) R.string.live_preparing else R.string.live_no_model))
            if (choice != null) PillButton(
                stringResource(R.string.live_configure), configure, Modifier.fillMaxWidth(), emphasized = true
            )
        } else {
            Text(
                stringResource(
                    if (target.isAccount) R.string.gallery_review_account else R.string.gallery_review_recipient,
                    target.origin, target.model
                ), style = MaterialTheme.typography.titleSmall
            )
            if (reference != null) {
                thumbnail?.let { frame ->
                    androidx.compose.foundation.Image(
                        frame, stringResource(R.string.history_full), Modifier.fillMaxWidth().heightIn(max = 166.dp)
                    )
                }
                Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(reference.time)),
                    style = MaterialTheme.typography.labelMedium)
                OutlinedTextField(detail, { detail = it.take(140) }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.focus_detail)) }, maxLines = 3)
                Text(stringResource(R.string.history_compare_hint), color = MaterialTheme.colorScheme.primary)
                LiveStorageNotice(vm)
            }
            Text(stringResource(R.string.history_live_scope), style = MaterialTheme.typography.bodyMedium)
            val explanation = when {
                session.isTemporaryChat -> R.string.history_temporary_help
                whale -> R.string.history_live_text
                config.saveLiveMedia == true -> R.string.history_live_saved
                else -> R.string.history_live_text
            }
            Text(stringResource(explanation), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(if (!config.persona.isolated && !session.isTemporaryChat && config.access.shares("MAIN"))
                R.string.history_live_context else R.string.history_live_context_off),
                style = MaterialTheme.typography.bodySmall)
            Text(
                stringResource(R.string.live_review_scope), style = MaterialTheme.typography.bodySmall,
                color = LocalSunaroVisuals.current.muted
            )
            Text(
                stringResource(R.string.live_flip_during), style = MaterialTheme.typography.bodySmall,
                color = LocalSunaroVisuals.current.muted
            )
            HorizontalDivider()
            if (plan != null) {
                ToggleRow(
                    stringResource(R.string.live_use_voice), voice, onVoice,
                    subtitle = stringResource(R.string.live_voice_note)
                )
                if (voice) {
                    val system = stringResource(R.string.live_system_audio)
                    val account = stringResource(R.string.live_account_audio)
                    Text(
                        stringResource(
                            R.string.live_review_audio,
                            if (plan.config.accountVoice) account else plan.listenOrigin ?: system,
                            if (plan.config.accountVoice) account else plan.speakOrigin ?: system
                        ), style = MaterialTheme.typography.bodySmall
                    )
                }
            } else Text(stringResource(R.string.live_voice_unavailable), style = MaterialTheme.typography.bodySmall)
            if (blockedMic && !micAllowed) {
                Text(stringResource(R.string.live_mic_denied), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = settings) { Text(stringResource(R.string.live_permissions)) }
            }
            val selected = plan.takeIf { voice }
            if (selected != null && !micAllowed) {
                PillButton(stringResource(R.string.live_enable_voice), requestMic, Modifier.fillMaxWidth(), emphasized = true)
            } else {
                PillButton(
                    stringResource(R.string.live_review_confirm), {
                        onConfirm(target, selected, image?.let { it to detail.trim().ifEmpty { compareQuestion } })
                    }, Modifier.fillMaxWidth(), emphasized = true, enabled = reference == null || image != null
                )
            }
        }
        PillButton(stringResource(R.string.action_cancel), onDismiss, Modifier.fillMaxWidth())
    }
}
