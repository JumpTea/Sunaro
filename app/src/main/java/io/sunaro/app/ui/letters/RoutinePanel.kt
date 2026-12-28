// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.letters.BriefKind
import io.sunaro.app.core.letters.LetterBox
import io.sunaro.app.core.letters.NimRoutine
import io.sunaro.app.core.letters.NimRoutines
import io.sunaro.app.core.letters.NimTools
import io.sunaro.app.core.letters.RoutineConfirmation
import io.sunaro.app.core.letters.RoutineDryRunReport
import io.sunaro.app.core.letters.RoutineRollbackKind
import io.sunaro.app.core.letters.RoutineRollbackState
import io.sunaro.app.core.letters.RoutineRunMode
import io.sunaro.app.core.letters.RoutineRunRecord
import io.sunaro.app.core.letters.RoutineSchedule
import io.sunaro.app.core.letters.RoutineStepKind
import io.sunaro.app.core.letters.RoutineTrustGrant
import io.sunaro.app.core.letters.RoutineTrustStatus
import io.sunaro.app.core.letters.effectiveRoutineTier
import io.sunaro.app.core.letters.routineTierLabel
import io.sunaro.app.core.letters.routineWriteAccess
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun RoutinePanel(
    vm: SunaroViewModel,
    onHandoffStep: ((String) -> Unit)? = null,
    close: () -> Unit
) = RoutinePanel(vm.core.letters, vm.core.settings, vm.core.notes, System::currentTimeMillis, onHandoffStep, close)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoutinePanel(
    service: LetterBox,
    settings: CoreSettingsRepository,
    notes: NoteRepository,
    clock: () -> Long,
    onHandoffStep: ((String) -> Unit)? = null,
    close: () -> Unit
) {
    val tools = service.tools
    val briefs = service.briefings
    val sources = briefs?.state?.collectAsStateWithLifecycle()?.value
    var scopeRule by remember { mutableStateOf<String?>(null) }
    val box by service.state.collectAsStateWithLifecycle()
    val config by settings.settings.collectAsStateWithLifecycle()
    val noteIssue by notes.loadIssue.collectAsStateWithLifecycle()
    val access = config.letters
    val tier = effectiveRoutineTier(access)
    val offline = !access.routineWriteAccess(clock())
    val scope = rememberCoroutineScope()
    val tap = rememberActionHaptic()
    val colors = MaterialTheme.colorScheme
    val chosen = box.routines.firstOrNull { it.id == scopeRule }
    if (chosen != null && briefs != null && sources != null) {
        RoutineSources(briefs, sources, chosen, !box.paused && tier > 0) { scopeRule = null }
        return
    }
    var preview by remember(access, box.paused) { mutableStateOf<RoutineDryRunReport?>(null) }
    var historyId by remember { mutableStateOf<String?>(null) }
    var trustId by remember(access, box.paused, box.routines) { mutableStateOf<String?>(null) }
    var editingId by remember(box.paused) { mutableStateOf<String?>(null) }
    var newRoutine by remember(box.paused) { mutableStateOf<NimRoutine?>(null) }
    var savingEdit by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var executing by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(clock()) }
    LaunchedEffect(service) {
        while (true) {
            now = clock()
            delay(1_000)
        }
    }
    val editingRoutine = newRoutine ?: box.routines.firstOrNull { it.id == editingId }
    if (editingRoutine != null && !box.paused) {
        val creating = newRoutine != null
        val hadTrust = editingRoutine.trustGrant != null
        var saveFailed by remember(editingRoutine.id) { mutableStateOf(false) }
        RoutineEditorSheet(
            routine = editingRoutine,
            hasTrust = hadTrust,
            saving = savingEdit,
            onDismiss = { if (!savingEdit) { editingId = null; newRoutine = null } },
            onSave = { title, schedule, steps, customMinute ->
                if (savingEdit) return@RoutineEditorSheet
                savingEdit = true
                scope.launch {
                    try {
                        val ok = if (creating) tools.saveRoutine(editingRoutine.copy(
                            title = title, schedule = schedule, steps = steps,
                            customMinute = customMinute, createdAt = clock()
                        )) else tools.updateRoutine(editingRoutine.id, title, schedule, steps, customMinute)
                        if (ok) {
                            notice = when {
                                creating -> uiString(R.string.ui_routine_panel_saved_routine, title)
                                hadTrust -> uiString(R.string.ui_routine_panel_changes_saved_previous_7_day)
                                else -> uiString(R.string.ui_routine_panel_updated_routine, title)
                            }
                            preview = null
                            editingId = null
                            newRoutine = null
                        } else saveFailed = true
                    } finally {
                        savingEdit = false
                    }
                }
            }
        )
        if (saveFailed) AlertDialog(
            onDismissRequest = { saveFailed = false },
            title = { Text(stringResource(R.string.ui_routine_panel_could_not_save_routine)) },
            text = { Text(stringResource(R.string.ui_routine_panel_check_duplicate_names_invalid_times)) },
            confirmButton = { TextButton({ saveFailed = false }) { Text(stringResource(R.string.ui_routine_panel_keep_editing)) } }
        )
        return
    }
    SunaroSheet(uiString(R.string.ui_connected_apps_routines), close, stableHeight = true) {
        Surface(shape = SunaroRadius.Md, color = colors.primaryContainer) {
            Text(uiString(R.string.ui_routine_panel_current_level, routineTierLabel(tier)), Modifier.padding(SunaroSpace.sm),
                style = MaterialTheme.typography.labelMedium, color = colors.onPrimaryContainer)
        }
        Text(
            uiString(R.string.ui_routine_panel_save_repeated_workflows_as_rules) +
                if (offline && tier > 0) uiString(R.string.ui_routine_panel_model_disconnected_authorized_local_reads) else "",
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
        )
        notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.primary) }
        Button(onClick = {
            tap()
            newRoutine = NimRoutine(title = "", schedule = RoutineSchedule.MANUAL_ONLY, steps = emptyList())
        }, modifier = Modifier.fillMaxWidth(), enabled = !box.paused && box.routines.size < NimRoutines.LIMIT) {
            SunaroIcon(SunaroIcons.Plus, null, size = 18.dp)
            Text(stringResource(R.string.ui_routine_panel_create_custom_routine), Modifier.padding(start = SunaroSpace.sm))
        }
        val presets = remember { listOf(NimRoutines.weekdayMorningPreset(clock()), NimRoutines.mailTodoSlotPreset(clock())) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            presets.forEach { preset ->
                val exists = box.routines.any { it.title.equals(preset.title, ignoreCase = true) }
                OutlinedButton(
                    onClick = {
                        tap()
                        scope.launch {
                            notice = if (tools.saveRoutine(preset.copy(createdAt = clock()))) uiString(R.string.ui_routine_panel_saved_routine, preset.title)
                            else uiString(R.string.ui_routine_panel_could_not_save_check_name)
                        }
                    },
                    enabled = !box.paused && box.routines.size < NimRoutines.LIMIT && !exists
                ) { Text(uiString(R.string.ui_routine_panel_add, preset.title)) }
            }
        }
        if (box.routines.isEmpty()) {
            Text(stringResource(R.string.ui_routine_panel_no_routines_yet_choose_steps))
        }
        box.routines.forEach { routine ->
            val paused = box.paused || routine.paused
            val status = routine.trustStatus(now, tier, box.paused, offline)
            var current by remember(routine, access, paused) { mutableStateOf<Boolean?>(null) }
            // Verification reads the separate encrypted authority. Never perform it on the UI thread.
            LaunchedEffect(routine, access, status, now / 60_000L) {
                current = status == RoutineTrustStatus.ACTIVE && withContext(Dispatchers.IO) {
                    tools.isRoutineTrustCurrent(routine)
                }
            }
            val active = status == RoutineTrustStatus.ACTIVE && current == true
            val canConfigure = tier == 2 && !offline && !paused && routine.steps.any { it.kind.canTrust }
            val canWrite = noteIssue == null && canConfigure
            Surface(Modifier.fillMaxWidth(), shape = SunaroRadius.Lg, color = colors.surfaceVariant.copy(alpha = 0.55f)) {
                Column(Modifier.padding(SunaroSpace.md), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(routine.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        Text(if (paused) uiString(R.string.ui_connected_apps_paused) else uiString(R.string.ui_connector_inline_cards_running), style = MaterialTheme.typography.labelMedium,
                            color = if (paused) colors.onSurfaceVariant else colors.primary)
                    }
                    Text(routine.scheduleDisplayLabel(), style = MaterialTheme.typography.bodySmall)
                    TrustBadge(routine, status, current, now)
                    routine.steps.forEach { step ->
                        val policy = when {
                            active && step.kind.canTrust -> uiString(R.string.ui_routine_panel_draft_creation_allowed_undo_until)
                            !step.kind.autoRunnable -> step.policyLabel()
                            tier == 0 || !step.effectiveAutoRun -> uiString(R.string.ui_routine_panel_manual_confirmation_required)
                            paused -> uiString(R.string.ui_routine_panel_currently_off, step.policyLabel())
                            step.kind == RoutineStepKind.READ_CALENDAR || step.kind == RoutineStepKind.READ_MAIL_SUMMARY -> {
                                val kind = BriefKind.entries.single { it.step == step.kind }
                                val count = sources?.sourceCount(routine, kind) ?: 0
                                if (count == 0) uiString(R.string.ui_routine_panel_no_sources_selected_skipped_automatic) else uiString(R.string.ui_routine_panel_automatic_read, count, kind.label)
                            }
                            else -> step.policyLabel()
                        }
                        Text("• ${step.kind.label} · $policy", style = MaterialTheme.typography.bodySmall)
                    }
                    if (canConfigure && !canWrite) Text(stringResource(R.string.ui_routine_panel_notes_unavailable_check_notebook), color = colors.error)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                        OutlinedButton(onClick = {
                            tap()
                            val at = clock()
                            val report = NimRoutines.dryRun(routine, box, at, tier = tier, boxPaused = box.paused,
                                cloudRevoked = offline, trustCurrent = active, sources = sources)
                            preview = report
                            val record = RoutineRunRecord(
                                at, RoutineRunMode.DRY_RUN, report.summaryLine,
                                report.autoPreviewLines.size - report.trustedAutoCount, report.confirmStepLabels.size,
                                pausedBlocked = paused, tierAtRun = tier, trustedAutoSteps = report.trustedAutoCount
                            )
                            val revision = box.pauseRevision
                            if (box.paused) notice = uiString(R.string.ui_routine_panel_preview_only_while_paused_test)
                            else scope.launch {
                                if (!tools.recordRoutineRun(routine.id, record, revision)) notice = uiString(R.string.ui_routine_panel_could_not_save_test_run)
                            }
                        }) { Text(stringResource(R.string.ui_routine_panel_test_run)) }
                        if (active) {
                            Button(onClick = {
                                if (executing) return@Button
                                tap()
                                executing = true
                                scope.launch {
                                    try {
                                        notice = if (tools.executeRoutine(routine.id)) uiString(R.string.ui_routine_panel_local_run_complete_see_history)
                                        else uiString(R.string.ui_routine_panel_run_failed_check_permissions_notebook)
                                    } finally {
                                        executing = false
                                    }
                                }
                            }, enabled = canWrite && !executing) { Text(stringResource(R.string.ui_routine_panel_run_now)) }
                        } else if (canConfigure && (status != RoutineTrustStatus.ACTIVE || current == false)) {
                            TextButton(onClick = {
                                tap()
                                trustId = if (trustId == routine.id) null else routine.id
                            }, enabled = canWrite) {
                                Text(if (status == RoutineTrustStatus.EXPIRED_REVIEW_DUE) uiString(R.string.ui_routine_panel_review_again) else uiString(R.string.ui_routine_panel_set_up_trust))
                            }
                        }
                        if (routine.trustGrant?.let { it.revokedAt == null } == true) {
                            TextButton(onClick = {
                                tap()
                                scope.launch {
                                    notice = if (tools.revokeRoutineTrust(routine.id)) uiString(R.string.ui_routine_panel_revoked_trust, routine.title)
                                    else uiString(R.string.ui_routine_panel_could_not_revoke_trust_check)
                                }
                            }) { Text(stringResource(R.string.ui_routine_panel_revoke_trust)) }
                        }
                        TextButton(onClick = {
                            tap()
                            editingId = routine.id
                        }, enabled = !box.paused) { Text(stringResource(R.string.ui_nim_bubbles_edit)) }
                        TextButton(onClick = {
                            tap()
                            preview = null
                            scope.launch {
                                if (!tools.setRoutinePaused(routine.id, !routine.paused)) notice = uiString(R.string.ui_routine_panel_could_not_change_pause_status)
                            }
                        }, enabled = !box.paused) { Text(if (routine.paused) uiString(R.string.ui_call_presentation_resume) else uiString(R.string.ui_routine_panel_pause)) }
                        TextButton(onClick = {
                            tap()
                            historyId = if (historyId == routine.id) null else routine.id
                        }) { Text(uiString(R.string.ui_routine_panel_history, routine.history.size)) }
                        TextButton(onClick = {
                            tap()
                            scope.launch {
                                if (!tools.removeRoutine(routine.id)) notice = uiString(R.string.ui_routine_panel_could_not_delete_routine)
                            }
                        }, enabled = !box.paused) { Text(stringResource(R.string.ui_nim_message_actions_delete)) }
                    }
                    if (sources != null && routine.steps.any { step -> BriefKind.entries.any { it.step == step.kind } }) {
                        TextButton({ tap(); scopeRule = routine.id }) {
                            Text(if (routine.id in sources.scopes) uiString(R.string.ui_routine_panel_sources_manual) else uiString(R.string.ui_routine_panel_sources_follow_brief))
                        }
                    }
                    if (canWrite && !active && trustId == routine.id) {
                        TrustConfirmation(routine, tools, now) { message ->
                            trustId = null
                            notice = message
                        }
                    }
                    preview?.takeIf { it.routineId == routine.id }?.let {
                        HorizontalDivider()
                        Text(it.formatText(), Modifier.padding(SunaroSpace.sm), style = MaterialTheme.typography.bodySmall)
                        val handoffCmd = routine.foregroundHandoffCommand()
                        if (onHandoffStep != null && !box.paused && handoffCmd != null) {
                            TextButton(onClick = { tap(); onHandoffStep(handoffCmd) }) {
                                Text(stringResource(R.string.ui_routine_panel_review_each_step_app))
                            }
                        }
                    }
                    if (historyId == routine.id) {
                        HorizontalDivider()
                        val handoffCmd = routine.foregroundHandoffCommand()
                        RoutineHistory(
                            routine = routine,
                            canUndo = !box.paused,
                            onHandoff = if (onHandoffStep != null && !box.paused && handoffCmd != null) {
                                { tap(); onHandoffStep(handoffCmd) }
                            } else null
                        ) { at, receiptId ->
                            tap()
                            scope.launch {
                                notice = if (tools.undoRoutineReceipt(routine.id, at, receiptId)) uiString(R.string.ui_routine_panel_note_creation_undone)
                                else uiString(R.string.ui_routine_panel_cannot_verify_undo_check_notebook)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrustBadge(routine: NimRoutine, status: RoutineTrustStatus, current: Boolean?, now: Long) {
    val colors = MaterialTheme.colorScheme
    val text = when (status) {
        RoutineTrustStatus.ACTIVE -> when (current) {
            true -> uiString(R.string.ui_routine_panel_trusted_days_left, routine.trustGrant?.let { NimRoutines.remainingDays(it, now) })
            false -> uiString(R.string.ui_routine_panel_grant_expired_review_required)
            null -> uiString(R.string.ui_routine_panel_verifying_grant)
        }
        RoutineTrustStatus.EXPIRED_REVIEW_DUE -> uiString(R.string.ui_routine_panel_expired_review_needed)
        RoutineTrustStatus.REVOKED -> uiString(R.string.ui_connector_ecosystem_sheets_revoked)
        RoutineTrustStatus.TIER_SUSPENDED -> uiString(R.string.ui_routine_panel_suspended_level_2_connected_model)
        RoutineTrustStatus.PAUSED_SUSPENDED -> uiString(R.string.ui_routine_panel_paused_trust_inactive)
        RoutineTrustStatus.INVALID_FORGED -> uiString(R.string.ui_routine_panel_invalid_grant)
        RoutineTrustStatus.NONE -> return
    }
    val active = status == RoutineTrustStatus.ACTIVE && current == true
    Surface(shape = SunaroRadius.Md, color = if (active) colors.primaryContainer else colors.surface) {
        Text(text, Modifier.padding(horizontal = SunaroSpace.sm, vertical = SunaroSpace.xs),
            style = MaterialTheme.typography.labelMedium, color = if (active) colors.onPrimaryContainer else colors.onSurface)
    }
}

@Composable
private fun TrustChoice(checked: Boolean, text: String, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
    ) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrustConfirmation(routine: NimRoutine, tools: NimTools, now: Long, finish: (String?) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val tap = rememberActionHaptic()
    var selected by remember(routine) { mutableStateOf<Set<RoutineStepKind>>(emptySet()) }
    var accepted by remember(routine) { mutableStateOf(false) }
    var confirmation by remember(routine) { mutableStateOf<RoutineConfirmation?>(null) }
    var busy by remember(routine) { mutableStateOf(false) }
    val review = confirmation
    val highRisk = review != null
    HorizontalDivider()
    Surface(Modifier.fillMaxWidth(), shape = SunaroRadius.Md,
        color = if (highRisk) colors.errorContainer else colors.surface,
        contentColor = if (highRisk) colors.onErrorContainer else colors.onSurface) {
        Column(Modifier.padding(SunaroSpace.sm), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            if (review == null) {
                Text(stringResource(R.string.ui_routine_panel_step_1_allow_automatic_actions), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.ui_routine_panel_off_by_default_review_after),
                    style = MaterialTheme.typography.bodySmall)
                routine.writeOrExternalSteps.forEach { step ->
                    val kind = step.kind
                    val suffix = if (kind.canTrust) "" else uiString(R.string.ui_routine_panel_confirm_each_time)
                    TrustChoice(kind in selected, "${kind.label}\n${kind.rollbackLabel}$suffix", kind.canTrust && !busy) {
                        selected = if (it) selected + kind else selected - kind
                    }
                }
                TrustChoice(accepted, uiString(R.string.ui_routine_panel_external_actions_may_be_irreversible), !busy) {
                    accepted = it
                }
                FlowRow {
                    Button(onClick = {
                        if (busy) return@Button
                        tap()
                        busy = true
                        scope.launch {
                            confirmation = tools.beginRoutineTrust(routine.id, selected, accepted)
                            busy = false
                            if (confirmation == null) finish(uiString(R.string.ui_routine_panel_cannot_grant_access_check_routine))
                        }
                    }, enabled = !busy && selected.isNotEmpty() && accepted) { Text(stringResource(R.string.ui_routine_panel_next_confirm_high_risk_actions)) }
                    TextButton(onClick = { tap(); finish(null) }, enabled = !busy) { Text(stringResource(R.string.ui_capture_sheet_cancel)) }
                }
            } else {
                Text(stringResource(R.string.ui_routine_panel_step_2_confirm_high_risk), style = MaterialTheme.typography.titleSmall)
                Text("${routine.title}\n${routine.scheduleDisplayLabel()}", style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.ui_routine_panel_allowed_automatic_steps), style = MaterialTheme.typography.labelMedium)
                routine.steps.filter {
                    it.kind in selected || it.effectiveAutoRun
                }.forEach { Text("• ${it.kind.label}", style = MaterialTheme.typography.bodySmall) }
                val expiry = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(review.expiresAt))
                Text(uiString(R.string.ui_routine_panel_external_actions_may_be_irreversible_2, expiry),
                    style = MaterialTheme.typography.bodySmall)
                val fresh = now <= review.firstConfirmedAt + RoutineTrustGrant.MAX_CONFIRM_WINDOW_MS
                if (!fresh) Text(stringResource(R.string.ui_routine_panel_confirmation_timed_out_go_back))
                FlowRow {
                    Button(
                        onClick = {
                            if (busy) return@Button
                            tap()
                            busy = true
                            scope.launch {
                                val ok = tools.grantRoutineTrust(routine.id, selected, review.firstConfirmedAt,
                                    accepted, review.grantEpoch)
                                finish(if (ok) uiString(R.string.ui_routine_panel_7_day_trust_enabled) else uiString(R.string.ui_routine_panel_access_inactive_check_routine_permissions))
                            }
                        },
                        enabled = !busy && fresh,
                        colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)
                    ) { Text(stringResource(R.string.ui_routine_panel_confirm_7_day_trust)) }
                    TextButton(onClick = { tap(); confirmation = null }, enabled = !busy,
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.onErrorContainer)) { Text(stringResource(R.string.ui_morning_review_back_editing)) }
                }
            }
        }
    }
}

private fun NimRoutine.foregroundHandoffCommand(): String? =
    confirmSteps.firstNotNullOfOrNull { step ->
        when (step.kind) {
            // Prefill the deterministic command accepted by the local parser.
            RoutineStepKind.CREATE_NOTE_DRAFT -> "把没完成的事存成笔记"
            RoutineStepKind.OPEN_CALENDAR_DRAFT -> "给待办找个空档"
            RoutineStepKind.SEND_MAIL_DRAFT -> "写邮件"
            RoutineStepKind.CONTROL_HOME_DEVICE -> "查看智能家居设备"
            else -> null
        }
    }

@Composable
private fun RoutineHistory(
    routine: NimRoutine,
    canUndo: Boolean,
    onHandoff: (() -> Unit)? = null,
    undo: (Long, String) -> Unit
) {
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    if (routine.history.isEmpty()) Text(stringResource(R.string.ui_routine_panel_no_runs_yet))
    routine.history.take(NimRoutines.HISTORY_LIMIT).forEach { record ->
        Text("${fmt.format(Date(record.at))} · ${record.mode.label} · ${record.summary}",
            style = MaterialTheme.typography.bodySmall)
        if (onHandoff != null && record.confirmationSteps > 0) {
            TextButton(onClick = onHandoff) { Text(stringResource(R.string.ui_routine_panel_review_each_step_app)) }
        }
        record.receipts.take(NimRoutines.RECEIPTS_LIMIT).forEach { receipt ->
            Text(receipt.normalized().summary, style = MaterialTheme.typography.labelMedium)
            when (receipt.rollbackState) {
                RoutineRollbackState.PENDING -> if (receipt.rollbackKind == RoutineRollbackKind.LOCAL_NOTE_DELETE) {
                    TextButton(onClick = { undo(record.at, receipt.id) }, enabled = canUndo) { Text(stringResource(R.string.ui_routine_panel_undo_creation)) }
                }
                RoutineRollbackState.UNDONE -> Text(stringResource(R.string.ui_connector_ecosystem_sheets_revoked), color = MaterialTheme.colorScheme.primary)
                RoutineRollbackState.SKIPPED_MODIFIED -> Text(stringResource(R.string.ui_routine_panel_changed_unavailable_kept))
                RoutineRollbackState.UNDOING, RoutineRollbackState.FAILED -> Text(stringResource(R.string.ui_routine_panel_undo_unverified_check_notebook))
                RoutineRollbackState.MANUAL_ONLY -> Text(stringResource(R.string.ui_routine_panel_manual_check_needed))
            }
        }
    }
}
