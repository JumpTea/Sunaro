// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.shell.SunaroViewModel
import kotlinx.coroutines.*
import androidx.compose.ui.res.stringArrayResource
import io.sunaro.app.ui.mail.MailAssistant
import java.text.DateFormat
import java.util.Date

import io.sunaro.app.core.hub.Scene
import io.sunaro.app.core.digest.InboxAccess

@Composable
internal fun WorkflowInputs(vm: SunaroViewModel, box: Mailbox, use: (String) -> Unit, add: (AppStep) -> Unit) {
    var show by remember { mutableStateOf(false) }
    TextButton({ show = !show }) { Text(stringResource(R.string.nw_inputs)) }
    if (!show) return
    val reports = box.tasks.filter { it.hasReviewedReport(null) }
    val context = LocalContext.current
    val items by vm.core.infoBuffer.itemsFlow.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val access = InboxAccess.read(context, settings)
    val meetings = remember(items, access) {
        MeetingSource.drafts(items, access, System.currentTimeMillis()).take(5)
    }
    if (reports.isEmpty() && meetings.isEmpty()) Text(stringResource(R.string.nw_empty))
    meetings.forEach { step ->
        Text(step.text)
        MeetingStatus(vm, requireNotNull(step.start))
        TextButton({ add(step) }) { Text(stringResource(R.string.nw_meeting)) }
    }
    reports.forEach { report ->
        TextButton({
            if (report in vm.core.letters.state.value.tasks) {
                use(report.output)
                show = false
            }
        }) { Text(stringResource(R.string.nw_report, report.goal.take(48))) }
    }
}

@Composable
internal fun MeetingStatus(vm: SunaroViewModel, start: Long) {
    val hub by vm.core.mobileHub.state.collectAsStateWithLifecycle()
    val slots = hub.context.slots.takeIf { hub.config.allows(Scene.CALENDAR) && hub.context.calendarPermission }
    val status = when (ToolPlan.conflict(start, slots)) {
        true -> R.string.nw_busy
        false -> R.string.nw_no_match
        null -> R.string.nw_unchecked
    }
    Text(stringResource(R.string.nw_meeting_time, DateFormat.getDateTimeInstance().format(Date(start)),
        stringResource(status)))
}

@Composable
internal fun ChecklistInput(service: LetterBox, text: String) {
    val lines = remember(text) { ToolPlan.checklist(text) }
    if (lines.isEmpty()) return
    val errand = remember(lines) { NimErrand(TaskKind.CHECKLIST, lines.joinToString("\n")) }
    val preview = remember(errand) { errand.proposal(System.currentTimeMillis()) } ?: return
    val scope = rememberCoroutineScope()
    var saved by remember(errand) { mutableStateOf<AgentTaskState?>(null) }
    var status by remember(errand) { mutableIntStateOf(0) }
    fun save(follow: Boolean) {
        if (status == R.string.nw_adding || saved != null) return
        status = R.string.nw_adding
        scope.launch {
            saved = service.tasks.saveChecklist(errand, follow)
            status = when {
                saved == null -> R.string.nt_save_failed
                follow -> R.string.nw_list_saved
                else -> R.string.nw_created
            }
        }
    }
    Text(preview.goal)
    val receipt = saved
    if (receipt == null) {
        Button({ save(false) }, enabled = status != R.string.nw_adding) { Text(stringResource(R.string.nw_checklist)) }
        TextButton({ save(true) }, enabled = status != R.string.nw_adding) {
            Text(stringResource(R.string.nw_watch_checklist))
        }
    } else TextButton({
        scope.launch {
            if (withContext(Dispatchers.IO) { service.tasks.remove(receipt) }) {
                saved = null
                status = 0
            } else status = R.string.nt_save_failed
        }
    }) { Text(stringResource(R.string.nw_undo_list)) }
    if (status != 0) Text(stringResource(status))
}

@Composable
internal fun ToolHistory(service: LetterBox, box: Mailbox) {
    val state = box.workflow
    val names = stringArrayResource(R.array.nt_tools)
    val events = stringArrayResource(R.array.nw_events)
    val scope = rememberCoroutineScope()
    fun update(action: WorkflowAction) {
        scope.launch { service.tools.update(state, action) }
    }
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(stringResource(R.string.nw_learn), Modifier.weight(1f))
        Switch(state.learning, { update(WorkflowAction.LEARN) }, enabled = !box.paused)
    }
    if (state.suggestion.isNotEmpty()) {
        Text(stringResource(R.string.nw_suggest, state.suggestion.joinToString(" → ") { names[it.ordinal] }))
        TextButton({ update(WorkflowAction.DISMISS) }) { Text(stringResource(R.string.nw_dismiss)) }
        TextButton({ update(WorkflowAction.ACCEPT) }) { Text(stringResource(R.string.nw_accept)) }
    }
    if (state.template.isNotEmpty()) {
        Text(state.template.joinToString(" → ") { names[it.ordinal] })
        TextButton({ update(WorkflowAction.ROLLBACK) }) { Text(stringResource(R.string.nw_rollback)) }
    }
    val formats = stringArrayResource(R.array.nr_formats)
    val alerts = stringArrayResource(R.array.nw_cadence)
    val kinds = stringArrayResource(R.array.nw_kinds)
    var failed by remember { mutableStateOf(false) }
    state.defaults.forEach { (kind, choice) ->
        val proposed = choice.suggestion?.takeIf { state.learning && kind.accepts(it) }
        val selected = choice.selected?.takeIf(kind::accepts)
        if (proposed != null || selected != null) {
            val value = proposed ?: requireNotNull(selected)
            val label = when (kind) {
                ChoiceKind.FORMAT -> formats[value]
                ChoiceKind.DEPTH -> stringResource(R.string.nw_depth, value)
                ChoiceKind.ALERT -> alerts[value]
            }
            Text(stringResource(if (proposed != null) R.string.nw_proposal else R.string.nw_default,
                kinds[kind.ordinal], label))
            fun decide(action: DefaultAction) {
                scope.launch { failed = !service.tools.preference(kind, action, value, state) }
            }
            if (proposed != null) {
                TextButton({ decide(DefaultAction.ACCEPT) }) { Text(stringResource(R.string.nw_default_yes)) }
                TextButton({ decide(DefaultAction.REJECT) }) { Text(stringResource(R.string.nw_dismiss)) }
            }
            if (selected != null) TextButton({ decide(DefaultAction.ROLLBACK) }) {
                Text(stringResource(R.string.nw_rollback))
            }
        }
    }
    if (failed) Text(stringResource(R.string.nt_save_failed))
    if (state.history.isNotEmpty() || state.template.isNotEmpty() || state.learning || state.defaults.isNotEmpty()) {
        Text(stringResource(R.string.nw_history))
        state.history.asReversed().forEach {
            Text(stringResource(R.string.nw_record, DateFormat.getDateTimeInstance().format(Date(it.at)),
                names[it.tool.ordinal], events[it.event.ordinal]), style = MaterialTheme.typography.bodySmall)
        }
        TextButton({ update(WorkflowAction.FORGET) }) { Text(stringResource(R.string.nw_forget)) }
    }
}
