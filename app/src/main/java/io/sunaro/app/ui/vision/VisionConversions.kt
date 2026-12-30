// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.vision

import io.sunaro.app.uiString
import io.sunaro.app.R
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.core.mail.CaptureDraft
import io.sunaro.app.core.mail.CaptureKind
import io.sunaro.app.core.vision.VisionConversionFlow
import io.sunaro.app.core.vision.VisionTargetKind
import io.sunaro.app.ui.shell.SunaroViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

internal val visionPillPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)

// Keep a single frozen selection per screen, independent of streaming captions and recycled rows.
internal class VisionConversionState {
    class Request(val kind: VisionTargetKind, val text: String)
    var pending by mutableStateOf<Request?>(null)
    var saving by mutableStateOf(false)
}

@Composable
internal fun VisionConversionBar(text: String, state: VisionConversionState, modifier: Modifier = Modifier) {
    if (text.isBlank()) return
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((kind, label) in listOf(
            VisionTargetKind.NOTE to uiString(R.string.ui_vision_conversions_save_note), VisionTargetKind.CHECKLIST to uiString(R.string.ui_vision_conversions_extract_tasks),
            VisionTargetKind.CALENDAR_DRAFT to uiString(R.string.ui_vision_conversions_event_draft), VisionTargetKind.PLAN_CARD to uiString(R.string.ui_vision_conversions_save_plan_card)
        )) {
            OutlinedButton(
                onClick = { state.pending = VisionConversionState.Request(kind, text) },
                enabled = !state.saving && state.pending == null,
                contentPadding = visionPillPadding
            ) { Text(label, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

@Composable
internal fun VisionConversionDialog(vm: SunaroViewModel, state: VisionConversionState, inCall: Boolean = false) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val request = state.pending ?: return
    val session = remember(request) { vm.activeSessionId.value }
    LifecycleResumeEffect(request) {
        onPauseOrDispose { if (state.pending === request) state.pending = null }
    }
    fun feedback(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    fun save(success: String, failure: String, write: suspend () -> Boolean) {
        state.saving = true
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { vm.activeSessionId.value == session && write() }
                feedback(if (saved) success else failure)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                feedback(failure)
            } finally {
                state.saving = false
            }
        }
    }

    val title: String
    val message: String
    val action: String
    val confirm: (() -> Unit)?
    when (request.kind) {
        VisionTargetKind.NOTE -> {
            val (name, body) = remember(request) { VisionConversionFlow.toNoteDraft(request.text) }
            title = uiString(R.string.ui_vision_conversions_save_as_local_note)
            message = "$name\n\n$body"
            action = uiString(R.string.ui_vision_conversions_confirm_save)
            confirm = { save(uiString(R.string.ui_vision_conversions_saved_notebook), uiString(R.string.ui_vision_conversions_could_not_save_note)) { vm.core.notes.importDraft(name, body) } }
        }
        VisionTargetKind.CHECKLIST -> {
            val paused = vm.core.letters.state.collectAsStateWithLifecycle().value.paused
            val lines = remember(request) { VisionConversionFlow.toChecklistLines(request.text) }
            val problem = remember(lines, paused) {
                when {
                    paused -> uiString(R.string.ui_vision_conversions_resume_nim_save_checklist)
                    lines.isEmpty() -> uiString(R.string.ui_vision_conversions_no_tasks_found_save)
                    else -> CaptureDraft(CaptureKind.CHECKLIST, "", lines.joinToString("\n")).problem()
                }
            }
            title = uiString(R.string.ui_vision_conversions_create_nim_tasks)
            message = problem ?: lines.joinToString("\n") { "• $it" }
            action = uiString(R.string.ui_vision_conversions_save_checklist)
            confirm = if (problem != null) null else ({
                save(uiString(R.string.ui_vision_conversions_saved) + lines.size + uiString(R.string.ui_vision_conversions_tasks), uiString(R.string.ui_vision_conversions_could_not_save_checklist)) {
                    vm.core.letters.tasks.saveChecklistLines(lines) { vm.activeSessionId.value == session }
                }
            })
        }
        VisionTargetKind.CALENDAR_DRAFT -> {
            val draft = remember(request) { VisionConversionFlow.toCalendarDraft(request.text) }
            title = uiString(R.string.ui_vision_conversions_event_draft)
            action = uiString(R.string.ui_vision_conversions_open_calendar)
            if (draft == null) {
                message = uiString(R.string.ui_vision_conversions_enter_date_24_hour_time)
                confirm = null
            } else {
                val step = draft.calendarStep()
                val start = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(draft.start))
                message = "$start · " + step.durationMinutes + uiString(R.string.ui_vision_conversions_minutes_nreview_save_these_details) + draft.description
                confirm = {
                    try {
                        context.startActivity(step.intent())
                    } catch (_: RuntimeException) {
                        feedback(uiString(R.string.ui_vision_conversions_cannot_open_calendar_check_calendar))
                    }
                }
            }
        }
        VisionTargetKind.PLAN_CARD -> {
            val offer = remember(request) { VisionConversionFlow.toPlanOffer(request.text, session) }
            title = uiString(R.string.ui_vision_conversions_save_plan_cards)
            action = uiString(R.string.ui_vision_conversions_confirm_card)
            if (offer == null) {
                message = uiString(R.string.ui_vision_conversions_include_at_least_two_lines)
                confirm = null
            } else {
                message = offer.title + "\n\n" + offer.body +
                    uiString(R.string.ui_vision_conversions_n_nif_configured_image_model)
                confirm = {
                    save(uiString(R.string.ui_vision_conversions_saved_plan_cards), uiString(R.string.ui_vision_conversions_already_saved_skipped_unavailable)) {
                        vm.core.planCards.resolve(offer, accept = true) { vm.activeSessionId.value == offer.session }
                    }
                }
            }
        }
    }
    val window = LocalWindowInfo.current
    val dismiss = { state.pending = null }
    val dismissButton: @Composable () -> Unit = {
        TextButton(dismiss) {
            Text(uiString(if (confirm == null) R.string.ui_vision_conversions_got else R.string.ui_local_card_pack_panel_cancel))
        }
    }
    val confirmButton: @Composable () -> Unit = {
        if (confirm != null) FilledTonalButton(onClick = {
            if (state.pending === request && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                (!inCall || window.isWindowFocused)) {
                dismiss()
                if (vm.activeSessionId.value == session) confirm() else feedback(uiString(R.string.ui_vision_conversions_chat_changed_confirm_again))
            }
        }) { Text(action) }
    }
    if (inCall) {
        CallReviewPanel(title, dismiss) {
            Text(message)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                dismissButton()
                confirmButton()
            }
        }
    } else AlertDialog(
        onDismissRequest = dismiss, title = { Text(title) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        dismissButton = dismissButton, confirmButton = confirmButton
    )
}

/** Keep foreground focus on the call while reviewing a frozen selection or configuring vision. */
@Composable
internal fun CallReviewPanel(title: String, dismiss: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = dismiss)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .55f))
            .clickable(onClickLabel = uiString(R.string.action_close), onClick = dismiss))
        Surface(Modifier.safeDrawingPadding().imePadding().widthIn(max = 520.dp).fillMaxWidth().padding(16.dp),
            shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                body()
            }
        }
    }
}
