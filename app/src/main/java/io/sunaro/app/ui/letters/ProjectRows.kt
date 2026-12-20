// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.theme.*
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ActivityTabs(titles: List<String>, tab: Int, select: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().selectableGroup()
        .background(colors.surfaceVariant, MaterialTheme.shapes.large)
        .padding(SunaroSpace.xs).heightIn(min = 48.dp).height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically) {
        titles.forEachIndexed { index, title ->
            val active = index == tab
            Box(Modifier.weight(if (index == 1) 1.6f else 1f).fillMaxHeight()
                .clip(MaterialTheme.shapes.medium)
                .then(if (active) Modifier.background(colors.surface) else Modifier)
                .selectable(active, role = Role.Tab, onClick = { select(index) })
                .minimumInteractiveComponentSize().padding(vertical = SunaroSpace.sm),
                contentAlignment = Alignment.Center) {
                Text(title, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                    color = colors.onSurface.copy(alpha = if (active) 1f else .74f))
            }
        }
    }
}

@Composable
internal fun ProjectRows(tasks: List<AgentTaskState>, paused: Boolean, open: (String) -> Unit) {
    val tap = rememberActionHaptic()
    val phases = stringArrayResource(R.array.task_phases)
    val kinds = stringArrayResource(R.array.task_kinds)
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    val ordered = remember(tasks) { tasks.sortedByDescending { it.timeline.lastOrNull()?.time ?: it.scheduled } }
    val groups = listOf(
        R.string.task_review to ordered.filter { it.needsDecision },
        R.string.nim_project_ongoing to ordered.filter { !it.needsDecision && it.inProgress },
        R.string.nim_project_done to ordered.filter { !it.inProgress }
    )
    for ((title, group) in groups) {
        if (group.isEmpty()) continue
        Text(stringResource(title, group.size), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall)
        for (task in group) key(task.id) {
            val subtitle = when {
                task.needsDecision -> decisionHint(task)
                task.watch?.checking == true -> stringResource(R.string.watch_checking)
                task.watch?.waiting == true && !paused -> stringResource(R.string.watch_next, date.format(Date(task.watch.due)), task.watch.remaining)
                task.runnable && !paused -> stringResource(R.string.task_schedule, date.format(Date(task.due)))
                else -> task.timeline.lastOrNull()?.let { date.format(Date(it.time)) }.orEmpty()
            }
            val kind = if (task.offline) stringResource(R.string.nim_project_receipt) else kinds[task.kind.ordinal]
            val status = if (task.watch?.active == true) stringResource(R.string.watch_on) else task.displayPhase(phases)
            ProjectRow(stringResource(R.string.nim_project_state, kind, status),
                task.goal, subtitle, task.needsDecision, { tap(); open(task.id) }) {
                if (task.cloud && !task.offline && task.phase != TaskPhase.DONE) StepUsage(task)
            }
        }
    }
}

@Composable
internal fun decisionHint(task: AgentTaskState): String = when {
    task.watch?.needsReview == true -> stringResource(R.string.watch_letter)
    task.phase == TaskPhase.INTERRUPTED -> stringResource(R.string.task_interrupted)
    task.proposed != null -> stringResource(R.string.nim_project_lookup, task.proposed.words)
    task.candidates.isNotEmpty() -> stringResource(R.string.nim_project_sources, task.candidates.size)
    task.phase == TaskPhase.WAITING -> task.plan.question.ifBlank { stringResource(R.string.task_more) }
    task.offline -> stringResource(R.string.exchange_untrusted)
    else -> stringResource(R.string.nim_project_read)
}

private val rowWhitespace = Regex("""[\s\p{Z}]+""")
private const val ROW_PREVIEW_LIMIT = 160

internal data class RowPreview(val text: String, val shortened: Boolean)

/** Keep an entire imported document out of one accessibility focus stop. Details retain the original. */
internal fun projectRowPreview(text: String): RowPreview {
    val line = text.trim().replace(rowWhitespace, " ")
    val prefix = line.take(ROW_PREVIEW_LIMIT).dropLastWhile { it.isHighSurrogate() }.trimEnd()
    return RowPreview(prefix, prefix.length < line.length)
}

@Composable
private fun RowPreview.label() = if (shortened) stringResource(R.string.nim_row_shortened, text) else text

internal fun TextLayoutResult.previewCutoff(): Int? {
    val last = lineCount - 1
    if (last < 0 || !(hasVisualOverflow || isLineEllipsized(last))) return null
    return getLineEnd(last, visibleEnd = true)
}

@Composable
internal fun ProjectRow(
    caption: String,
    title: String,
    subtitle: String,
    pending: Boolean,
    open: () -> Unit,
    extra: @Composable () -> Unit = {}
) {
    val colors = MaterialTheme.colorScheme
    val ink = if (pending) colors.onPrimaryContainer else colors.onSurface
    val details = stringResource(R.string.nim_row_details)
    val headline = remember(title) { projectRowPreview(title) }
    val hint = remember(subtitle) { projectRowPreview(subtitle) }
    var titleOverflow by remember(title) { mutableStateOf(false) }
    var hintOverflow by remember(subtitle) { mutableStateOf(false) }
    Surface(onClick = open, shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().semantics {
            role = Role.Button
            onClick(label = details, action = null)
        },
        color = if (pending) colors.primaryContainer else LocalSunaroVisuals.current.materials.card,
        contentColor = ink) {
        Column(Modifier.padding(SunaroSpace.lg), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                SunaroIcon(if (pending) SunaroIcons.Help else SunaroIcons.History, null,
                    size = SunaroSpace.lg, tint = ink)
                Text(caption, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                SunaroIcon(SunaroIcons.ChevronRight, null, size = SunaroSpace.lg)
            }
            Text(headline.label(), maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium,
                onTextLayout = { titleOverflow = it.previewCutoff() != null })
            if (hint.text.isNotBlank()) Text(hint.label(), maxLines = if (pending) 5 else 3, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, color = ink.copy(alpha = .84f),
                onTextLayout = { hintOverflow = it.previewCutoff() != null })
            extra()
            if (titleOverflow || hintOverflow || headline.shortened || hint.shortened) {
                Text(details, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
internal fun StepUsage(task: AgentTaskState) {
    Text(stringResource(R.string.plan_used, task.reservedSteps, task.maxSteps),
        style = MaterialTheme.typography.labelMedium)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
        repeat(task.maxSteps.coerceIn(0, 3)) { position ->
            val colors = MaterialTheme.colorScheme
            val tint = if (position < task.reservedSteps) colors.primary else colors.onSurface.copy(alpha = .16f)
            Spacer(Modifier.weight(1f).height(SunaroSpace.xs).background(tint, MaterialTheme.shapes.small))
        }
    }
}

@Composable
internal fun AgentTaskState.displayPhase(phases: Array<String>): String = when {
    !awaitsUser -> phases[phase.ordinal]
    kind == TaskKind.REMINDER -> stringResource(R.string.nim_remind_received)
    else -> stringResource(R.string.nim_list_item_count, checked.size, DraftProtocol.pendingItems(goal).size)
}
