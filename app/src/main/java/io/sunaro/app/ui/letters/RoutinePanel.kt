// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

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
                                creating -> "已保存例行任务「$title」。"
                                hadTrust -> "已保存修改，原有 7 天信任授权已作废。"
                                else -> "已更新例行任务「$title」。"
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
            title = { Text("未能保存例行任务") },
            text = { Text("请检查名称是否重复、时间是否有效，或任务数量是否已达上限。") },
            confirmButton = { TextButton({ saveFailed = false }) { Text("继续编辑") } }
        )
        return
    }
    SunaroSheet("例行任务", close, stableHeight = true) {
        Surface(shape = SunaroRadius.Md, color = colors.primaryContainer) {
            Text("当前档位：${routineTierLabel(tier)}", Modifier.padding(SunaroSpace.sm),
                style = MaterialTheme.typography.labelMedium, color = colors.onPrimaryContainer)
        }
        Text(
            "将反复确认过的流程保存为规则。2 档可单独授权创建本地笔记草稿。日历、发信和设备操作仍需前台确认。" +
                if (offline && tier > 0) "模型未连接。已授权的本机只读任务仍可运行，自动写入须重连并重新确认。" else "",
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
        )
        notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.primary) }
        Button(onClick = {
            tap()
            newRoutine = NimRoutine(title = "", schedule = RoutineSchedule.MANUAL_ONLY, steps = emptyList())
        }, modifier = Modifier.fillMaxWidth(), enabled = !box.paused && box.routines.size < NimRoutines.LIMIT) {
            SunaroIcon(SunaroIcons.Plus, null, size = 18.dp)
            Text("新建自定义例行任务", Modifier.padding(start = SunaroSpace.sm))
        }
        val presets = remember { listOf(NimRoutines.weekdayMorningPreset(clock()), NimRoutines.mailTodoSlotPreset(clock())) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            presets.forEach { preset ->
                val exists = box.routines.any { it.title.equals(preset.title, ignoreCase = true) }
                OutlinedButton(
                    onClick = {
                        tap()
                        scope.launch {
                            notice = if (tools.saveRoutine(preset.copy(createdAt = clock()))) "已保存例行任务「${preset.title}」。"
                            else "未能保存，请检查任务名称、数量和暂停状态。"
                        }
                    },
                    enabled = !box.paused && box.routines.size < NimRoutines.LIMIT && !exists
                ) { Text("添加：${preset.title}") }
            }
        }
        if (box.routines.isEmpty()) {
            Text("还没有保存的例行任务。可以自定义步骤和时间，也可以从上方预设开始。")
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
                        Text(if (paused) "已暂停" else "运行中", style = MaterialTheme.typography.labelMedium,
                            color = if (paused) colors.onSurfaceVariant else colors.primary)
                    }
                    Text(routine.scheduleDisplayLabel(), style = MaterialTheme.typography.bodySmall)
                    TrustBadge(routine, status, current, now)
                    routine.steps.forEach { step ->
                        val policy = when {
                            active && step.kind.canTrust -> "已授权创建草稿（未修改可撤销）"
                            !step.kind.autoRunnable -> step.policyLabel()
                            tier == 0 || !step.effectiveAutoRun -> "需手动确认"
                            paused -> "${step.policyLabel()}，当前停用"
                            step.kind == RoutineStepKind.READ_CALENDAR || step.kind == RoutineStepKind.READ_MAIL_SUMMARY -> {
                                val kind = BriefKind.entries.single { it.step == step.kind }
                                val count = sources?.sourceCount(routine, kind) ?: 0
                                if (count == 0) "未选来源，自动运行时跳过" else "自动只读 · $count 个${kind.label}"
                            }
                            else -> step.policyLabel()
                        }
                        Text("• ${step.kind.label} · $policy", style = MaterialTheme.typography.bodySmall)
                    }
                    if (canConfigure && !canWrite) Text("笔记暂不可用，请先检查笔记本。", color = colors.error)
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
                            if (box.paused) notice = "暂停期间仅预览，不保存试跑记录。"
                            else scope.launch {
                                if (!tools.recordRoutineRun(routine.id, record, revision)) notice = "试跑记录未能保存。"
                            }
                        }) { Text("试跑") }
                        if (active) {
                            Button(onClick = {
                                if (executing) return@Button
                                tap()
                                executing = true
                                scope.launch {
                                    try {
                                        notice = if (tools.executeRoutine(routine.id)) "已完成本地执行，请在记录中查看结果。"
                                        else "未能完成执行，请检查授权和笔记本。"
                                    } finally {
                                        executing = false
                                    }
                                }
                            }, enabled = canWrite && !executing) { Text("立即执行") }
                        } else if (canConfigure && (status != RoutineTrustStatus.ACTIVE || current == false)) {
                            TextButton(onClick = {
                                tap()
                                trustId = if (trustId == routine.id) null else routine.id
                            }, enabled = canWrite) {
                                Text(if (status == RoutineTrustStatus.EXPIRED_REVIEW_DUE) "重新复审" else "配置信任")
                            }
                        }
                        if (routine.trustGrant?.let { it.revokedAt == null } == true) {
                            TextButton(onClick = {
                                tap()
                                scope.launch {
                                    notice = if (tools.revokeRoutineTrust(routine.id)) "已撤销「${routine.title}」的信任授权。"
                                    else "未能撤销信任授权，请检查本机存储。"
                                }
                            }) { Text("撤销信任") }
                        }
                        TextButton(onClick = {
                            tap()
                            editingId = routine.id
                        }, enabled = !box.paused) { Text("编辑") }
                        TextButton(onClick = {
                            tap()
                            preview = null
                            scope.launch {
                                if (!tools.setRoutinePaused(routine.id, !routine.paused)) notice = "未能更新暂停状态。"
                            }
                        }, enabled = !box.paused) { Text(if (routine.paused) "恢复" else "暂停") }
                        TextButton(onClick = {
                            tap()
                            historyId = if (historyId == routine.id) null else routine.id
                        }) { Text("记录 (${routine.history.size})") }
                        TextButton(onClick = {
                            tap()
                            scope.launch {
                                if (!tools.removeRoutine(routine.id)) notice = "未能删除例行任务。"
                            }
                        }, enabled = !box.paused) { Text("删除") }
                    }
                    if (sources != null && routine.steps.any { step -> BriefKind.entries.any { it.step == step.kind } }) {
                        TextButton({ tap(); scopeRule = routine.id }) {
                            Text(if (routine.id in sources.scopes) "读取范围 · 手选来源" else "读取范围 · 跟随晨报")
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
                                Text("转入前台逐项核对")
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
                                notice = if (tools.undoRoutineReceipt(routine.id, at, receiptId)) "已撤销创建的笔记。"
                                else "未能确认撤销结果，请到笔记本检查。"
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
            true -> "信任授权中 · 剩余 ${routine.trustGrant?.let { NimRoutines.remainingDays(it, now) }} 天"
            false -> "授权已失效，请复审"
            null -> "正在核验授权"
        }
        RoutineTrustStatus.EXPIRED_REVIEW_DUE -> "已过期需复审"
        RoutineTrustStatus.REVOKED -> "已撤销"
        RoutineTrustStatus.TIER_SUSPENDED -> "已挂起（需 2 档及已连接模型）"
        RoutineTrustStatus.PAUSED_SUSPENDED -> "已暂停（信任暂不执行）"
        RoutineTrustStatus.INVALID_FORGED -> "授权无效"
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
                Text("第 1 步：选择允许自动执行的操作", style = MaterialTheme.typography.titleSmall)
                Text("默认全部关闭。授权 7 天后过期，须重新复审。草稿只保存此前步骤的本地统计。",
                    style = MaterialTheme.typography.bodySmall)
                routine.writeOrExternalSteps.forEach { step ->
                    val kind = step.kind
                    val suffix = if (kind.canTrust) "" else "，仍需逐次确认"
                    TrustChoice(kind in selected, "${kind.label}\n${kind.rollbackLabel}$suffix", kind.canTrust && !busy) {
                        selected = if (it) selected + kind else selected - kind
                    }
                }
                TrustChoice(accepted, "外部操作触发后可能无法自动撤回。我已了解风险，可随时撤销本地授权。", !busy) {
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
                            if (confirmation == null) finish("目前无法授权，请检查任务状态。")
                        }
                    }, enabled = !busy && selected.isNotEmpty() && accepted) { Text("下一步：高风险二次确认") }
                    TextButton(onClick = { tap(); finish(null) }, enabled = !busy) { Text("取消") }
                }
            } else {
                Text("第 2 步：高风险二次确认", style = MaterialTheme.typography.titleSmall)
                Text("${routine.title}\n${routine.scheduleDisplayLabel()}", style = MaterialTheme.typography.bodyMedium)
                Text("允许自动执行的步骤", style = MaterialTheme.typography.labelMedium)
                routine.steps.filter {
                    it.kind in selected || it.effectiveAutoRun
                }.forEach { Text("• ${it.kind.label}", style = MaterialTheme.typography.bodySmall) }
                val expiry = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(review.expiresAt))
                Text("外部操作发出后无法保证撤回，仍需逐次确认。授权于 $expiry 到期。暂停或降档时立即停止。",
                    style = MaterialTheme.typography.bodySmall)
                val fresh = now <= review.firstConfirmedAt + RoutineTrustGrant.MAX_CONFIRM_WINDOW_MS
                if (!fresh) Text("本次确认已超时，请返回重新选择。")
                FlowRow {
                    Button(
                        onClick = {
                            if (busy) return@Button
                            tap()
                            busy = true
                            scope.launch {
                                val ok = tools.grantRoutineTrust(routine.id, selected, review.firstConfirmedAt,
                                    accepted, review.grantEpoch)
                                finish(if (ok) "已开启 7 天信任授权。" else "授权未生效，请重新检查任务和权限。")
                            }
                        },
                        enabled = !busy && fresh,
                        colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)
                    ) { Text("确认开启 7 天信任授权") }
                    TextButton(onClick = { tap(); confirmation = null }, enabled = !busy,
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.onErrorContainer)) { Text("返回修改") }
                }
            }
        }
    }
}

private fun NimRoutine.foregroundHandoffCommand(): String? =
    confirmSteps.firstNotNullOfOrNull { step ->
        when (step.kind) {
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
    if (routine.history.isEmpty()) Text("暂无运行记录。")
    routine.history.take(NimRoutines.HISTORY_LIMIT).forEach { record ->
        Text("${fmt.format(Date(record.at))} · ${record.mode.label} · ${record.summary}",
            style = MaterialTheme.typography.bodySmall)
        if (onHandoff != null && record.confirmationSteps > 0) {
            TextButton(onClick = onHandoff) { Text("转入前台逐项核对") }
        }
        record.receipts.take(NimRoutines.RECEIPTS_LIMIT).forEach { receipt ->
            Text(receipt.normalized().summary, style = MaterialTheme.typography.labelMedium)
            when (receipt.rollbackState) {
                RoutineRollbackState.PENDING -> if (receipt.rollbackKind == RoutineRollbackKind.LOCAL_NOTE_DELETE) {
                    TextButton(onClick = { undo(record.at, receipt.id) }, enabled = canUndo) { Text("撤销创建") }
                }
                RoutineRollbackState.UNDONE -> Text("已撤销", color = MaterialTheme.colorScheme.primary)
                RoutineRollbackState.SKIPPED_MODIFIED -> Text("已修改或不可用，未删除")
                RoutineRollbackState.UNDOING, RoutineRollbackState.FAILED -> Text("撤销结果待核实，请检查笔记本")
                RoutineRollbackState.MANUAL_ONLY -> Text("需手动检查")
            }
        }
    }
}
