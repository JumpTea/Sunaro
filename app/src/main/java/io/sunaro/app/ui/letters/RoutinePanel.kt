// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import io.sunaro.app.core.letters.RoutineRunMode
import io.sunaro.app.core.letters.RoutineRunRecord
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic
import io.sunaro.app.ui.shell.SunaroViewModel
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoutinePanel(vm: SunaroViewModel, close: () -> Unit) {
    val service = vm.core.letters
    val box by service.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val tap = rememberActionHaptic()
    var preview by remember { mutableStateOf<RoutineDryRunReport?>(null) }
    var expandedHistoryId by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    fun addPreset(preset: NimRoutine) {
        scope.launch {
            val ok = service.tools.saveRoutine(preset)
            notice = if (ok) "已保存例行任务「${preset.title}」。"
            else "未能保存：可能已存在同名任务、已达上限或 Nim 已暂停。"
        }
    }

    SunaroSheet("例行任务", close, stableHeight = true) {
        Text(
            "将反复确认过的流程保存为规则：只读汇总步骤允许自动执行；写入笔记、日历草稿、发信或设备控制始终需逐次确认。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        notice?.let { msg ->
            Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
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
                            val now = System.currentTimeMillis()
                            val report = NimRoutines.dryRun(routine, box, now)
                            preview = report
                            val record = RoutineRunRecord(
                                at = now,
                                mode = RoutineRunMode.DRY_RUN,
                                summary = report.summaryLine,
                                autoSteps = routine.autoSteps.size,
                                confirmationSteps = routine.confirmSteps.size,
                                pausedBlocked = routine.paused
                            )
                            scope.launch { service.tools.recordRoutineRun(routine.id, record) }
                        }) {
                            Text("试跑")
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
                                if (service.tools.removeRoutine(routine.id) && preview?.routineId == routine.id) {
                                    preview = null
                                }
                            }
                        }) {
                            Text("删除")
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
                            val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
                            routine.history.take(6).forEach { record ->
                                Text(
                                    "${fmt.format(Date(record.at))} · ${record.mode.label} · ${record.summary}",
                                    style = MaterialTheme.typography.bodySmall,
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
