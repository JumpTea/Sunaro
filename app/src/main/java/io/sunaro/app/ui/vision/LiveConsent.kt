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
import io.sunaro.app.core.brain.ImageAttachment
import io.sunaro.app.core.brain.isTemporaryChat
import io.sunaro.app.core.session.LiveMediaRef
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.vision.LiveFault
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SunaroSheet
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
internal fun HistoryComparison(
    vm: SunaroViewModel, reference: LiveMediaRef,
    onConfirm: (Pair<ImageAttachment, String>) -> Unit,
    onDismiss: () -> Unit
) {
    val session by vm.activeSessionId.collectAsStateWithLifecycle()
    val config by vm.settings.collectAsStateWithLifecycle()
    var image by remember(reference) { mutableStateOf<ImageAttachment?>(null) }
    var thumbnail by remember(reference) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    val compareQuestion = stringResource(R.string.history_compare_question)
    var detail by remember(reference) { mutableStateOf("") }
    LaunchedEffect(reference) {
        if (!session.isTemporaryChat && !config.persona.isolated) {
            val decoded = withContext(Dispatchers.IO) {
                vm.core.liveArchive.read(reference)?.let { item ->
                    item.thumbnail(true)?.let { it to item.asFrame() }
                }
            }
            thumbnail = decoded?.first
            image = decoded?.second
        }
    }
    SunaroSheet(stringResource(R.string.history_pick_label), onDismiss) {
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
        PillButton(stringResource(R.string.focus_compare), {
            image?.let { onConfirm(it to detail.trim().ifEmpty { compareQuestion }) }
        }, Modifier.fillMaxWidth(), emphasized = true, enabled = image != null)
        PillButton(stringResource(R.string.action_cancel), onDismiss, Modifier.fillMaxWidth())
    }
}
