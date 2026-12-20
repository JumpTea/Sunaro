// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import io.sunaro.app.R
import io.sunaro.app.core.letters.AgentTaskState
import io.sunaro.app.core.letters.ReportDifference
import io.sunaro.app.ui.theme.*

/** Version numbers are relative because projects retain only their five most recent drafts. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PreviousReports(task: AgentTaskState) {
    val current = task.versions.lastIndex
    if (current < 1) return
    var selected by remember(task.id, task.versions) { mutableIntStateOf(current - 1) }
    val tap = rememberActionHaptic()
    val materials = LocalSunaroVisuals.current.materials
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        Text(stringResource(R.string.nim_history_title), Modifier.semantics { heading() },
            style = type.titleMedium)
        if (current > 1) {
            FlowRow(Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                for (index in current - 1 downTo 0) {
                    val active = index == selected
                    Box(Modifier.clip(SunaroRadius.Pill)
                        .selectable(active, role = Role.RadioButton) {
                            if (!active) {
                                tap()
                                selected = index
                            }
                        }.minimumInteractiveComponentSize(), contentAlignment = Alignment.Center) {
                        Text(versionLabel(current - index),
                            Modifier.background(if (active) materials.ink else materials.chrome, SunaroRadius.Pill)
                                .padding(horizontal = SunaroSpace.md, vertical = SunaroSpace.sm),
                            style = type.labelLarge, color = if (active) materials.onInk else colors.onSurface)
                    }
                }
            }
        }
        var full by remember(task.id, selected, task.versions) { mutableStateOf(false) }
        val previous = task.versions[selected]
        val label = versionLabel(current - selected)
        val diff = remember(previous, task.output) { ReportDifference.compare(previous, task.output) }
        val summary = when {
            previous == task.output -> stringResource(R.string.nim_history_same)
            diff.grouped -> if (full) null else stringResource(R.string.nim_history_grouped)
            else -> stringResource(R.string.nim_history_summary, label, diff.removed.size, diff.added.size)
        }
        if (summary != null) Text(summary, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = type.bodyMedium)
        key(task.id, selected, task.versions) {
            val status = stringResource(if (full) R.string.nim_ref_expanded else R.string.nim_ref_closed)
            TextButton({ tap(); full = !full }, Modifier.semantics { stateDescription = status },
                colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)) {
                Text(stringResource(if (full) R.string.nim_history_collapse else R.string.nim_history_expand),
                    Modifier.weight(1f, fill = false))
                SunaroIcon(SunaroIcons.ChevronDown, null, Modifier.rotate(if (full) 180f else 0f), size = SunaroSpace.lg)
            }
            ReportSide(task, selected, previous, diff.removed, label, full, false)
            ReportSide(task, current, task.output, diff.added, stringResource(R.string.nim_history_current), full, true)
        }
        HorizontalDivider(color = materials.hairline)
    }
}

@Composable
private fun versionLabel(distance: Int) = if (distance == 1) stringResource(R.string.nim_history_previous)
    else stringResource(R.string.nim_history_earlier, distance)

@Composable
private fun ReportSide(task: AgentTaskState, index: Int, text: String, changes: List<String>,
    label: String, full: Boolean, current: Boolean) {
    val ids = remember(task, index, text) {
        if (task.versions.getOrNull(index) == text) task.referencesAt(index) else emptyList()
    }
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val action = if (current) R.string.nim_history_added else R.string.nim_history_removed
    Surface(Modifier.fillMaxWidth().semantics { isTraversalGroup = true }, shape = SunaroRadius.Md,
        color = LocalSunaroVisuals.current.materials.chrome, contentColor = colors.onSurface) {
        Column(Modifier.padding(SunaroSpace.md), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            Text(if (full || changes.isEmpty()) label else stringResource(action, label),
                Modifier.semantics { heading() }, style = type.titleSmall)
            when {
                full -> SelectionContainer { Text(text, style = type.bodyLarge) }
                changes.isEmpty() -> Text(stringResource(if (current) R.string.nim_history_no_added
                    else R.string.nim_history_no_removed), style = type.bodyMedium)
                else -> {
                    val marker = stringResource(if (current) R.string.nim_history_plus else R.string.nim_history_minus)
                    for (change in changes) {
                        Row(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                            Text(marker, Modifier.clearAndSetSemantics {}, style = type.titleSmall,
                                color = if (current) colors.primary else colors.error)
                            SelectionContainer(Modifier.weight(1f)) {
                                Text(change.ifBlank { stringResource(R.string.nim_history_spacing) },
                                    style = type.bodyMedium)
                            }
                        }
                    }
                }
            }
            // An empty version record must stay empty, even if later materials match a marker.
            if (ids.isNotEmpty()) SourceList(task, text, ids, inline = true, version = label)
        }
    }
}
