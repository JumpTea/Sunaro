// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.sunaro.app.ui.theme.*
import io.sunaro.app.R
import io.sunaro.app.core.letters.*

@Composable
internal fun ProjectProgress(task: AgentTaskState, enabled: Boolean, save: (List<String>) -> Unit) {
    if (!task.cloud) return
    val remaining = task.maxSteps - task.reservedSteps
    val plan = task.plan
    var editing by remember(task.id, task.version) { mutableStateOf(false) }
    var text by remember(task.id, task.version) { mutableStateOf(plan.remaining.joinToString("\n")) }
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StepUsage(task)
            val meaningfulDelta = remember(task) { ProjectContinuity.meaningfulChangeFor(task) }
            val sources = remember(task) { ProjectContinuity.sourceLabels(task) }
            Text(
                meaningfulDelta ?: uiString(R.string.ui_project_progress_no_significant_changes_progress_sources),
                style = MaterialTheme.typography.bodySmall,
                color = if (meaningfulDelta != null) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (sources.isNotEmpty()) {
                Text(
                    uiString(R.string.ui_project_progress_sources, sources.size, sources.joinToString("、")),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (plan.produced.isNotEmpty()) {
                Text(stringResource(R.string.plan_history), style = MaterialTheme.typography.labelMedium)
                plan.produced.forEach { label ->
                    Row(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                        SunaroIcon(SunaroIcons.Check, null, tint = MaterialTheme.colorScheme.primary)
                        Text(label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (plan.question.isNotBlank() && task.proposed == null && task.phase == TaskPhase.WAITING)
                Text(plan.question, style = MaterialTheme.typography.titleMedium)
            if (plan.remaining.isNotEmpty() && task.phase != TaskPhase.DONE) {
                Text(stringResource(if (plan.edited) R.string.plan_user else R.string.plan_next),
                    style = MaterialTheme.typography.labelMedium)
                plan.remaining.forEachIndexed { i, label -> Text(stringResource(R.string.plan_line, i + 1, label)) }
            }
            if (task.runnable && remaining > 0 && enabled) {
                if (!editing) TextButton({ editing = true }) { Text(stringResource(R.string.plan_edit)) }
                else {
                    val labels = text.lines().map { it.trim() }.filter { it.isNotBlank() }
                    Text(stringResource(R.string.plan_info, remaining), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(text, { text = it.take(remaining * 101) }, Modifier.fillMaxWidth(),
                        minLines = 2, maxLines = 6, label = { Text(stringResource(R.string.plan_input)) })
                    TextButton({ save(labels) }, enabled = ProjectPlan.valid(labels, remaining)) {
                        Text(stringResource(R.string.plan_save))
                    }
                    TextButton({ editing = false }) { Text(stringResource(R.string.setup_cancel)) }
                }
            }
            if (remaining <= 0 && task.phase in setOf(TaskPhase.PAUSED, TaskPhase.INTERRUPTED))
                Text(stringResource(R.string.plan_spent))
        }
    }
}
