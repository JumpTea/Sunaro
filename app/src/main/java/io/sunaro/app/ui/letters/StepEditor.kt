// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import kotlinx.coroutines.launch

@Composable
internal fun StepEditor(flow: ToolWorkflow, index: Int, busy: Boolean, save: (String, Set<Int>) -> Unit) {
    val step = flow.steps[index]
    if (step.requires.isNotEmpty()) {
        Text(stringResource(R.string.nw_depends, step.requires.sorted().joinToString("、")))
    }
    if (index == 0 && step.tool == NimTool.PHONE) return
    var open by remember(flow) { mutableStateOf(false) }
    TextButton({ open = !open }, enabled = !busy) { Text(stringResource(R.string.nw_edit)) }
    if (!open) return
    var text by remember(flow) { mutableStateOf(step.text) }
    var requires by remember(flow) { mutableStateOf(step.requires) }
    if (step.tool != NimTool.PHONE) {
        DraftField(text, stringResource(R.string.nt_body), 2000, maxLines = 5) { text = it }
        Text(stringResource(R.string.nw_snapshot), style = MaterialTheme.typography.bodySmall)
    }
    for (n in 1..index) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Checkbox(n in requires, { requires = if (it) requires + n else requires - n })
            Text(stringResource(R.string.nw_depends, n.toString()))
        }
    }
    Button({ save(text, requires) }, enabled = !busy && flow.edit(index, text, requires) != null) {
        Text(stringResource(R.string.nw_save_step))
    }
}

@Composable
internal fun DecisionButtons(busy: Boolean, verify: Boolean, retry: Boolean, decide: (WorkflowAction) -> Unit) {
    Button({ decide(WorkflowAction.VERIFY) }, enabled = !busy && verify) {
        Text(stringResource(R.string.nt_continue))
    }
    TextButton({ decide(WorkflowAction.NOT_DONE) }, enabled = !busy && retry) {
        Text(stringResource(R.string.nw_not_done))
    }
}

@Composable
internal fun CalendarCheck(flow: ToolWorkflow, busy: Boolean, decide: (WorkflowAction, CalendarReview) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var result by remember(flow) { mutableStateOf<CalendarMatch?>(null) }
    var manual by remember(flow) { mutableStateOf(false) }
    var running by remember(flow) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    LifecycleResumeEffect(flow) {
        onPauseOrDispose {
            running?.cancel()
            running = null
            result = null
            manual = false
        }
    }
    var requestedFor by remember(flow.reservation) { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (requestedFor != flow.reservation) return@rememberLauncherForActivityResult
        requestedFor = null
        if (!allowed) result = CalendarMatch.DENIED
        else running = scope.launch {
            result = checkCalendar(context, flow)
            running = null
        }
    }
    val checking = busy || running != null || requestedFor != null
    OutlinedButton({
        result = null
        manual = false
        requestedFor = flow.reservation
        permission.launch(Manifest.permission.READ_CALENDAR)
    }, enabled = !checking) {
        Text(stringResource(R.string.nw_calendar_check))
    }
    Text(stringResource(when (result) {
        CalendarMatch.ONE -> R.string.nw_calendar_match
        CalendarMatch.NONE -> R.string.nw_calendar_none
        CalendarMatch.MANY -> R.string.nw_calendar_many
        CalendarMatch.DENIED -> R.string.nw_calendar_denied
        CalendarMatch.ERROR -> R.string.nw_calendar_error
        null -> R.string.nw_check_needed
    }))
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Checkbox(manual, { manual = it }, enabled = !checking)
        Text(stringResource(R.string.nw_manual_check))
    }
    val review = CalendarReview(flow.reservation, result, manual)
    DecisionButtons(checking, review.permits(flow, WorkflowAction.VERIFY),
        review.permits(flow, WorkflowAction.NOT_DONE)) { decide(it, review) }
}
