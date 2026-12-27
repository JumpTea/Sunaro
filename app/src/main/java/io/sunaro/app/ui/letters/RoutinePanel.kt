// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.core.letters.NimRoutine
import io.sunaro.app.core.letters.NimRoutines
import io.sunaro.app.core.letters.RoutineDryRunReport
import io.sunaro.app.core.letters.RoutineRollbackKind
import io.sunaro.app.core.letters.RoutineRollbackState
import io.sunaro.app.core.letters.RoutineRunMode
import io.sunaro.app.core.letters.RoutineRunRecord
import io.sunaro.app.core.letters.RoutineStepKind
import io.sunaro.app.core.letters.RoutineTrustGrant
import io.sunaro.app.core.letters.RoutineTrustStatus
import io.sunaro.app.core.letters.effectiveRoutineTier
import io.sunaro.app.core.letters.routineTierLabel
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic
import io.sunaro.app.ui.shell.SunaroViewModel
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private enum class TrustFlowStep { SELECT_AND_REVIEW, FINAL_DOUBLE_CONFIRM }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoutinePanel(vm: SunaroViewModel, close: () -> Unit) {
    val service = vm.core.letters
    val box by service.state.collectAsStateWithLifecycle()
    val settings by vm.core.settings.settings.collectAsStateWithLifecycle()
    val tier = effectiveRoutineTier(settings.letters)
    val cloudRevoked = settings.letters.destination.isBlank() || settings.letters.cloudSince <= 0L
    val scope = rememberCoroutineScope()
    val tap = rememberActionHaptic()
    var preview by remember { mutableStateOf<RoutineDryRunReport?>(null) }
    var expandedHistoryId by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    // In-sheet two-step High-Risk Double Confirmation state (never AlertDialog).
    var trustFlowRoutineId by remember { mutableStateOf<String?>(null) }
    var trustFlowStep by remember { mutableStateOf(TrustFlowStep.SELECT_AND_REVIEW) }
    var selectedTrustKinds by remember { mutableStateOf<Set<RoutineStepKind>>(emptySet()) }
    var disclaimerAccepted by remember { mutableStateOf(false) }
    var firstConfirmedAt by remember { mutableLongStateOf(0L) }

    fun resetTrustFlow() {
        trustFlowRoutineId = null
        trustFlowStep = TrustFlowStep.SELECT_AND_REVIEW
        selectedTrustKinds = emptySet()
        disclaimerAccepted = false
        firstConfirmedAt = 0L
    }

    fun addPreset(preset: NimRoutine) {
        scope.launch {
            val ok = service.tools.saveRoutine(preset)
            notice = if (ok) "已保存例行任务「${preset.title}」。"
            else "未能保存：可能已存在同名任务、已达上限或 Nim 已暂停。"
        }
    }

    SunaroSheet("例行任务", close, stableHeight = true) {
        val sheetColors = MaterialTheme.colorScheme
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
        ) {
            Surface(
                shape = SunaroRadius.Md,
                color = if (tier == 2) sheetColors.primaryContainer else sheetColors.surfaceVariant
            ) {
                Text(
                    "当前档位：${routineTierLabel(tier)}",
                    modifier = Modifier.padding(horizontal = SunaroSpace.sm, vertical = SunaroSpace.xs),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (tier == 2) sheetColors.onPrimaryContainer else sheetColors.onSurfaceVariant
                )
            }
        }
        Text(
            "将反复确认过的流程保存为规则：只读汇总步骤允许自动执行；写入笔记、日历草稿、发信或设备控制始终需逐次确认。",
            style = MaterialTheme.typography.bodySmall,
            color = sheetColors.onSurfaceVariant
        )
        notice?.let { msg ->
            Text(msg, style = MaterialTheme.typography.bodySmall, color = sheetColors.primary)
        }
        val canAdd = !box.paused && box.routines.size < NimRoutines.LIMIT
        val presets = remember {
            val now = System.currentTimeMillis()
            listOf(
                NimRoutines.weekdayMorningPreset(now),
                NimRoutines.mailTodoSlotPreset(now)
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
        ) {
            presets.forEach { preset ->
                val exists = box.routines.any { it.title.equals(preset.title, ignoreCase = true) }
                OutlinedButton(
                    onClick = { tap(); addPreset(preset.copy(id = java.util.UUID.randomUUID().toString(), createdAt = System.currentTimeMillis())) },
                    enabled = canAdd && !exists
                ) {
                    Text("添加：${preset.title}")
                }
            }
        }
        if (box.routines.isEmpty()) {
            Text(
                "还没有保存的例行任务。可点上方预设添加，或在对话中说「保存例行任务：工作日早晨汇总会议和待办」。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        box.routines.forEach { routine ->
            val colors = MaterialTheme.colorScheme
            val now = System.currentTimeMillis()
            val trustStatus = routine.trustStatus(now, tier, box.paused, cloudRevoked)
            val hasWriteSteps = routine.writeOrExternalSteps.isNotEmpty()
            val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = SunaroRadius.Lg,
                color = colors.surfaceVariant.copy(alpha = 0.55f)
            ) {
                Column(
                    modifier = Modifier.padding(SunaroSpace.md),
                    verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(routine.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Text(
                            if (routine.paused) "已暂停" else "运行中",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (routine.paused) colors.onSurfaceVariant else colors.primary
                        )
                    }
                    val trustBadgeText = when (trustStatus) {
                        RoutineTrustStatus.ACTIVE -> {
                            val days = routine.trustGrant?.let { NimRoutines.remainingDays(it, now) } ?: 0
                            "信任授权中 · 剩余 $days 天"
                        }
                        RoutineTrustStatus.EXPIRED_REVIEW_DUE -> "已过期需复审"
                        RoutineTrustStatus.REVOKED -> "已撤销"
                        RoutineTrustStatus.TIER_SUSPENDED -> "已挂起（需 2 档及已连接模型）"
                        RoutineTrustStatus.PAUSED_SUSPENDED -> "已暂停（信任暂不执行）"
                        RoutineTrustStatus.INVALID_FORGED, RoutineTrustStatus.NONE -> null
                    }
                    if (trustBadgeText != null) {
                        val badgeBg = when (trustStatus) {
                            RoutineTrustStatus.ACTIVE -> colors.primaryContainer
                            RoutineTrustStatus.EXPIRED_REVIEW_DUE,
                            RoutineTrustStatus.TIER_SUSPENDED -> colors.errorContainer
                            else -> colors.surface
                        }
                        val badgeFg = when (trustStatus) {
                            RoutineTrustStatus.ACTIVE -> colors.onPrimaryContainer
                            RoutineTrustStatus.EXPIRED_REVIEW_DUE,
                            RoutineTrustStatus.TIER_SUSPENDED -> colors.onErrorContainer
                            else -> colors.onSurfaceVariant
                        }
                        Surface(shape = SunaroRadius.Md, color = badgeBg) {
                            Text(
                                trustBadgeText,
                                modifier = Modifier.padding(horizontal = SunaroSpace.sm, vertical = SunaroSpace.xs),
                                style = MaterialTheme.typography.labelSmall,
                                color = badgeFg
                            )
                        }
                    }
                    Text(
                        routine.schedule.label,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                    routine.steps.forEach { step ->
                        Text(
                            "• ${step.kind.label} · ${step.policyLabel()}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs),
                        verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
                    ) {
                        OutlinedButton(onClick = {
                            tap()
                            val runNow = System.currentTimeMillis()
                            val report = NimRoutines.dryRun(
                                routine = routine,
                                box = box,
                                now = runNow,
                                tier = tier,
                                boxPaused = box.paused,
                                cloudRevoked = cloudRevoked
                            )
                            preview = report
                            val record = RoutineRunRecord(
                                at = runNow,
                                mode = RoutineRunMode.DRY_RUN,
                                summary = report.summaryLine,
                                autoSteps = (report.autoPreviewLines.size - report.trustedAutoCount).coerceAtLeast(0),
                                confirmationSteps = report.confirmStepLabels.size,
                                pausedBlocked = routine.paused,
                                tierAtRun = tier,
                                trustedAutoSteps = report.trustedAutoCount
                            )
                            scope.launch { service.tools.recordRoutineRun(routine.id, record) }
                        }) {
                            Text("试跑")
                        }
                        if (hasWriteSteps && tier == 2 && !cloudRevoked && !box.paused && !routine.paused) {
                            TextButton(onClick = {
                                tap()
                                if (trustFlowRoutineId == routine.id) {
                                    resetTrustFlow()
                                } else {
                                    trustFlowRoutineId = routine.id
                                    trustFlowStep = TrustFlowStep.SELECT_AND_REVIEW
                                    selectedTrustKinds = emptySet() // unchecked by default
                                    disclaimerAccepted = false
                                    firstConfirmedAt = 0L
                                }
                            }) {
                                Text(if (trustStatus == RoutineTrustStatus.EXPIRED_REVIEW_DUE) "重新复审" else "配置信任")
                            }
                        }
                        if (trustStatus == RoutineTrustStatus.ACTIVE ||
                            trustStatus == RoutineTrustStatus.PAUSED_SUSPENDED ||
                            trustStatus == RoutineTrustStatus.TIER_SUSPENDED
                        ) {
                            TextButton(onClick = {
                                tap()
                                scope.launch {
                                    val ok = service.tools.revokeRoutineTrust(routine.id)
                                    notice = if (ok) "已撤销「${routine.title}」的信任授权。"
                                    else "未能撤销信任授权。"
                                }
                            }) {
                                Text("撤销信任")
                            }
                        }
                        TextButton(
                            onClick = {
                                tap()
                                scope.launch {
                                    val ok = service.tools.setRoutinePaused(routine.id, !routine.paused)
                                    notice = if (!ok) "未能更新状态，请确认 Nim 未处于暂停状态。" else null
                                }
                            },
                            enabled = routine.paused.not() || !box.paused
                        ) {
                            Text(if (routine.paused) "恢复" else "暂停")
                        }
                        TextButton(onClick = {
                            tap()
                            expandedHistoryId = if (expandedHistoryId == routine.id) null else routine.id
                        }) {
                            Text("记录 (${routine.history.size})")
                        }
                        TextButton(onClick = {
                            tap()
                            scope.launch {
                                if (service.tools.removeRoutine(routine.id)) {
                                    if (preview?.routineId == routine.id) preview = null
                                    if (trustFlowRoutineId == routine.id) resetTrustFlow()
                                }
                            }
                        }) {
                            Text("删除")
                        }
                    }

                    // In-sheet two-step High-Risk Double Confirmation flow.
                    if (trustFlowRoutineId == routine.id) {
                        HorizontalDivider()
                        if (trustFlowStep == TrustFlowStep.SELECT_AND_REVIEW) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = SunaroRadius.Md,
                                color = colors.surface
                            ) {
                                Column(
                                    modifier = Modifier.padding(SunaroSpace.sm),
                                    verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
                                ) {
                                    Text(
                                        "第 1 步：选择允许 7 天内信任自动执行的步骤",
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        "默认全部不勾选。授权将于 7 天后自动过期，需重新复审后方可继续。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant
                                    )
                                    routine.writeOrExternalSteps.forEach { step ->
                                        val checked = step.kind in selectedTrustKinds
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Checkbox(
                                                checked = checked,
                                                onCheckedChange = { isChecked ->
                                                    selectedTrustKinds = if (isChecked) {
                                                        selectedTrustKinds + step.kind
                                                    } else {
                                                        selectedTrustKinds - step.kind
                                                    }
                                                }
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(step.kind.label, style = MaterialTheme.typography.bodySmall)
                                                Text(
                                                    step.kind.rollbackLabel,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = colors.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Checkbox(
                                            checked = disclaimerAccepted,
                                            onCheckedChange = { disclaimerAccepted = it }
                                        )
                                        Text(
                                            "外部操作触发后可能无法自动撤回，本授权将在 7 天后自动过期复审，可随时一键撤回。",
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs),
                                        verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
                                    ) {
                                        Button(
                                            onClick = {
                                                tap()
                                                firstConfirmedAt = System.currentTimeMillis()
                                                trustFlowStep = TrustFlowStep.FINAL_DOUBLE_CONFIRM
                                            },
                                            enabled = selectedTrustKinds.isNotEmpty() &&
                                                disclaimerAccepted &&
                                                tier == 2 &&
                                                !cloudRevoked &&
                                                !box.paused
                                        ) {
                                            Text("下一步：高风险二次确认")
                                        }
                                        TextButton(onClick = { tap(); resetTrustFlow() }) {
                                            Text("取消")
                                        }
                                    }
                                }
                            }
                        } else {
                            val expiryPreview = fmt.format(
                                Date(System.currentTimeMillis() + RoutineTrustGrant.DEFAULT_TTL_MS)
                            )
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = SunaroRadius.Md,
                                color = colors.errorContainer
                            ) {
                                Column(
                                    modifier = Modifier.padding(SunaroSpace.sm),
                                    verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
                                ) {
                                    Text(
                                        "第 2 步：高风险二次确认",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.onErrorContainer
                                    )
                                    Text(
                                        "规则：${routine.title}（${routine.schedule.label}）",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onErrorContainer
                                    )
                                    Text(
                                        "将自动执行的步骤：",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.onErrorContainer
                                    )
                                    selectedTrustKinds.forEach { kind ->
                                        Text(
                                            "• ${kind.label}（${kind.rollbackLabel}）",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.onErrorContainer
                                        )
                                    }
                                    Text(
                                        "警告：外部操作发出后无法保证自动撤回。此授权将在 $expiryPreview 自动过期复审，降至 0/1 档或暂停时立即停止。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onErrorContainer
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs),
                                        verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
                                    ) {
                                        Button(
                                            onClick = {
                                                tap()
                                                val chosen = selectedTrustKinds
                                                val firstAt = firstConfirmedAt
                                                scope.launch {
                                                    val ok = service.tools.grantRoutineTrust(
                                                        routineId = routine.id,
                                                        selectedStepKinds = chosen,
                                                        firstConfirmedAt = firstAt,
                                                        disclaimerAccepted = true
                                                    )
                                                    notice = if (ok) {
                                                        "已开启「${routine.title}」的 7 天信任授权。"
                                                    } else {
                                                        "授权未生效：可能已超时、已暂停或档位不再是 2 档。"
                                                    }
                                                    resetTrustFlow()
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = colors.error,
                                                contentColor = colors.onError
                                            )
                                        ) {
                                            Text("确认开启 7 天信任授权")
                                        }
                                        TextButton(
                                            onClick = {
                                                tap()
                                                firstConfirmedAt = 0L
                                                trustFlowStep = TrustFlowStep.SELECT_AND_REVIEW
                                            },
                                            colors = ButtonDefaults.textButtonColors(
                                                contentColor = colors.onErrorContainer
                                            )
                                        ) {
                                            Text("返回修改")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val activePreview = preview?.takeIf { it.routineId == routine.id }
                    if (activePreview != null) {
                        HorizontalDivider()
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = SunaroRadius.Md,
                            color = colors.surface
                        ) {
                            Text(
                                activePreview.formatText(),
                                modifier = Modifier.padding(SunaroSpace.sm),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    if (expandedHistoryId == routine.id) {
                        HorizontalDivider()
                        if (routine.history.isEmpty()) {
                            Text(
                                "暂无运行记录。",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant
                            )
                        } else {
                            routine.history.take(6).forEach { record ->
                                Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                                    Text(
                                        "${fmt.format(Date(record.at))} · ${record.mode.label} · ${record.summary}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant
                                    )
                                    record.receipts.forEach { receipt ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                "↳ ${receipt.summary}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.onSurfaceVariant,
                                                modifier = Modifier.weight(1f)
                                            )
                                            when {
                                                receipt.rollbackKind == RoutineRollbackKind.LOCAL_NOTE_DELETE &&
                                                    receipt.rollbackState == RoutineRollbackState.PENDING &&
                                                    receipt.targetId.isNotBlank() -> {
                                                    TextButton(onClick = {
                                                        tap()
                                                        scope.launch {
                                                            val claimed = service.tools.beginReceiptUndo(
                                                                routineId = routine.id,
                                                                runAt = record.at,
                                                                receiptId = receipt.id
                                                            )
                                                            if (!claimed) return@launch
                                                            val deleted = vm.core.notes.deleteIfUnmodified(
                                                                receipt.targetId,
                                                                receipt.expectedContentHash
                                                            )
                                                            val resultState = if (deleted) {
                                                                RoutineRollbackState.UNDONE
                                                            } else {
                                                                RoutineRollbackState.SKIPPED_MODIFIED
                                                            }
                                                            service.tools.markReceiptUndoResult(
                                                                routineId = routine.id,
                                                                runAt = record.at,
                                                                receiptId = receipt.id,
                                                                state = resultState
                                                            )
                                                            notice = if (deleted) {
                                                                "已撤销创建的笔记。"
                                                            } else {
                                                                "笔记已修改或不存在，未删除。"
                                                            }
                                                        }
                                                    }) {
                                                        Text("撤销创建")
                                                    }
                                                }
                                                receipt.rollbackState == RoutineRollbackState.UNDOING -> {
                                                    Text(
                                                        "撤销中…",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = colors.onSurfaceVariant
                                                    )
                                                }
                                                receipt.rollbackState == RoutineRollbackState.UNDONE -> {
                                                    Text(
                                                        "已撤销",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = colors.primary
                                                    )
                                                }
                                                receipt.rollbackState == RoutineRollbackState.SKIPPED_MODIFIED -> {
                                                    Text(
                                                        "已修改·未删",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = colors.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
