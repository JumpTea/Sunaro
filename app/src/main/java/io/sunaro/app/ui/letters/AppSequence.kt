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

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner

private fun toolName(names: Array<String>, tool: NimTool): String =
    names.getOrNull(tool.ordinal)?.takeIf { it.isNotBlank() } ?: tool.name

@Composable
internal fun AppSequence(vm: SunaroViewModel, draft: String, close: () -> Unit) {
    val context = LocalContext.current
    val service = vm.core.letters
    val box by service.state.collectAsStateWithLifecycle()
    val flow = box.workflow
    val names = stringArrayResource(R.array.nt_tools)
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var tool by remember { mutableStateOf(NimTool.CALENDAR) }
    var target by remember { mutableStateOf("") }
    var text by remember { mutableStateOf(draft) }
    var editing by remember { mutableStateOf(flow.steps.isEmpty()) }
    var failure by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var away by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        away = false
    }

    fun applyChange(action: WorkflowAction? = null, additions: List<AppStep> = emptyList(),
        review: CalendarReview? = null) {
        if (busy) return
        busy = true
        failure = 0
        scope.launch {
            try {
                var stale = false
                fun currentMail(step: AppStep): Boolean {
                    if (vm.core.mailAccounts.meetings.current(step, System.currentTimeMillis())) return true
                    val access = io.sunaro.app.core.digest.InboxAccess.read(context, vm.settings.value)
                    val current = MeetingSource.current(step, vm.core.infoBuffer.all(), access, System.currentTimeMillis())
                    stale = !current
                    return current
                }
                val updated = service.tools.update(flow, action, additions, review, ::currentMail)
                if (updated == null) {
                    failure = if (stale) R.string.nw_mail_changed else R.string.nt_save_failed
                    return@launch
                }
                if (action == WorkflowAction.RESERVE) {
                    val head = updated.steps.first()
                    if (head.mailVersion != null && !withContext(Dispatchers.IO) { currentMail(head) }) {
                        service.tools.update(updated, WorkflowAction.UNAVAILABLE)
                        failure = R.string.nw_mail_changed
                        return@launch
                    }
                    val live = service.state.value
                    if (live.paused || live.workflow != updated ||
                        !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                    away = true
                    try {
                        launcher.launch(updated.steps.first().intent())
                    } catch (_: RuntimeException) {
                        away = false
                        failure = if (service.tools.update(updated, WorkflowAction.UNAVAILABLE) == null)
                            R.string.nt_save_failed else R.string.nt_missing
                    }
                }
                if (additions.isNotEmpty()) {
                    target = ""
                    editing = false
                }
                if (updated.steps.isEmpty()) {
                    editing = true
                    if (action == WorkflowAction.VERIFY) close()
                }
            } finally {
                busy = false
            }
        }
    }

    SunaroSheet(stringResource(R.string.nt_sequence), close) {
        Text(stringResource(R.string.nt_sequence_info))
        if (box.paused) { Text(stringResource(R.string.task_pause_hint)); return@SunaroSheet }
        val first = flow.steps.firstOrNull()
        flow.steps.forEachIndexed { i, step ->
            Text(stringResource(R.string.nt_step, i + 1, toolName(names, step.tool), step.target),
                style = MaterialTheme.typography.titleMedium)
            if (step.text.isNotBlank()) Text(step.text)
            step.start?.let { MeetingStatus(vm, it) }
            if (!flow.pending) StepEditor(flow, i, busy) { body, dependencies ->
                busy = true
                failure = 0
                scope.launch {
                    try {
                        if (!service.tools.edit(flow, i, body, dependencies)) failure = R.string.nt_save_failed
                    } finally {
                        busy = false
                    }
                }
            }
            if (flow.move(i, 0) != null) TextButton({
                scope.launch { if (!service.tools.prioritize(flow, i)) failure = R.string.nt_save_failed }
            }, enabled = !busy) { Text(stringResource(R.string.nw_first)) }
        }
        if (failure != 0) Text(stringResource(failure), color = MaterialTheme.colorScheme.error)
        if (first != null) {
            if (flow.pending) {
                Text(stringResource(R.string.nt_unknown))
                if (!away) key(flow) {
                    if (first.start != null) CalendarCheck(flow, busy) { action, review ->
                        applyChange(action, review = review)
                    } else DecisionButtons(busy, true, true) { applyChange(it) }
                }
            } else {
                val expired = first.start?.let { it <= System.currentTimeMillis() } == true
                val legacy = first.start != null && first.mailVersion == null
                if (legacy) Text(stringResource(R.string.nw_legacy_meeting))
                else if (expired) Text(stringResource(R.string.nw_past))
                Button({ applyChange(WorkflowAction.RESERVE) }, enabled = !busy && !expired && !legacy) {
                    Text(stringResource(R.string.nt_launch, toolName(names, first.tool)))
                }
                TextButton({ applyChange(WorkflowAction.REMOVE) }, enabled = !busy) {
                    Text(stringResource(R.string.nt_undo))
                }
            }
            if (flow.steps.size > 1 || flow.pending) TextButton({ applyChange(WorkflowAction.CANCEL) },
                enabled = !away && !busy) { Text(stringResource(R.string.nw_cancel)) }
        }
        if (!flow.pending && flow.steps.size < 5) {
            if (!editing) TextButton({ editing = true }) { Text(stringResource(R.string.nw_more)) }
            else {
                if (first == null) {
                    WorkflowInputs(vm, box, { text = it }, { applyChange(additions = listOf(it)) })
                }
                var choosing by remember { mutableStateOf(false) }
                Box {
                    TextButton({ choosing = true }) { Text(stringResource(R.string.nw_tool, toolName(names, tool))) }
                    DropdownMenu(choosing, { choosing = false }) {
                        NimTool.entries.forEach { choice ->
                            DropdownMenuItem({ Text(toolName(names, choice)) }, {
                                tool = choice
                                target = ""
                                choosing = false
                            })
                        }
                    }
                }
                if (tool in listOf(NimTool.EMAIL, NimTool.SMS, NimTool.PHONE))
                    DraftField(target, stringResource(R.string.nt_recipient), 254) { target = it }
                if (tool != NimTool.PHONE) {
                    DraftField(text, stringResource(R.string.nt_body), 2000, maxLines = 5) { text = it }
                    ImportMaterial(text) { text = it }
                    ChecklistInput(service, text)
                }
                val step = AppStep(tool, target.trim(), if (tool == NimTool.PHONE) "" else text)
                val plan = remember(text, tool, flow.template) {
                    if (tool == NimTool.PHONE) emptyList() else ToolPlan.parse(text)
                }
                if (plan.isNotEmpty() && first == null) {
                    plan.forEach { Text(toolName(names, it.tool) + " " + it.target + " " + it.text) }
                    Button({ applyChange(additions = plan) }, enabled = !busy) {
                        Text(stringResource(R.string.nw_plan, plan.size))
                    }
                } else {
                    Button({ applyChange(additions = listOf(step)) }, enabled = !busy && step.valid() &&
                        step !in flow.steps) { Text(stringResource(R.string.nt_add)) }
                    if (first == null) Text(stringResource(R.string.nw_example), style = MaterialTheme.typography.bodySmall)
                }
                if (flow.template.size > flow.steps.size &&
                    flow.steps.map { it.tool } == flow.template.take(flow.steps.size)) {
                    TextButton({ tool = flow.template[flow.steps.size]; target = "" }) {
                        Text(stringResource(R.string.nw_use, flow.template.joinToString(" → ") { toolName(names, it) }))
                    }
                }
            }
        }
        TextButton(close) { Text(stringResource(R.string.settings_back)) }
    }
}
