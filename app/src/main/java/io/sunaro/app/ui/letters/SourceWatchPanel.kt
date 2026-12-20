// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic
import java.text.DateFormat
import java.util.Date

private fun date(time: Long) =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time))

@Composable
internal fun SourceWatchPanel(
    task: AgentTaskState, board: TaskBoard, enabled: Boolean, busy: Boolean,
    submit: (suspend () -> Boolean) -> Unit, compareAllowed: Boolean = true, compare: (List<Evidence>) -> Unit
) {
    val options = remember(task) { task.watchableSources() }
    if (options.isEmpty()) return
    val tap = rememberActionHaptic()
    val watch = task.watch
    val last = task.timeline.lastOrNull {
        it.event != TaskEvent.NOTE_CREATED && it.event != TaskEvent.NOTE_REPLACED
    }?.event
    val type = MaterialTheme.typography
    val materials = task.reportMaterials()
    val source = options[watch?.citation]
    if (watch != null && source != null && (watch.active || watch.changed != null || watch.lastChecked > 0)) {
        val original = materials[watch.citation - 1]
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurface) {
            Column(Modifier.padding(SunaroSpace.md), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                Text(stringResource(R.string.watch_choice, watch.citation, original.title),
                    Modifier.semantics { heading() }, style = type.titleSmall)
                if (watch.active) {
                    Text(when {
                        !enabled -> stringResource(R.string.watch_paused)
                        watch.checking -> stringResource(R.string.watch_checking)
                        else -> stringResource(R.string.watch_next, date(watch.due), watch.remaining)
                    }, style = type.bodyMedium)
                    OutlinedButton({ submit { board.checks.stop(task) } }, enabled = !busy) {
                        Text(stringResource(R.string.watch_stop))
                    }
                } else if (watch.changed != null) {
                    SourceUpdate(original, watch.changed, !busy && enabled, compareAllowed, compare)
                    if (watch.needsReview && watch.baseline(source).version > source.version)
                        Text(stringResource(R.string.watch_replace), style = type.bodySmall)
                    if (watch.needsReview) Button({ submit { board.checks.markSeen(task) } }, enabled = !busy) {
                        Text(stringResource(R.string.watch_read))
                    }
                } else Text(stringResource(R.string.watch_same, date(watch.lastChecked)), style = type.bodyMedium)
            }
        }
    } else if (last == TaskEvent.WATCH_FAILED || last == TaskEvent.WATCH_EXPIRED) {
        Text(stringResource(R.string.watch_unavailable), style = type.bodyMedium)
    } else if (last == TaskEvent.WATCH_STOPPED) {
        Text(stringResource(R.string.watch_stopped), style = type.bodyMedium)
    }
    for ((citation, item) in watch?.previous.orEmpty()) {
        if (options[citation]?.accepts(item) != true) continue
        val version = RevisionSource.from(item)?.version ?: continue
        key(task.id, citation, version) {
            var expanded by remember { mutableStateOf(false) }
            val state = stringResource(if (expanded) R.string.nim_ref_expanded else R.string.nim_ref_closed)
            TextButton({ tap(); expanded = !expanded }, Modifier.semantics { stateDescription = state }) {
                Text(if (expanded) stringResource(R.string.watch_hide_previous, citation)
                    else stringResource(R.string.watch_previous, citation, version))
            }
            if (expanded) SourceUpdate(materials[citation - 1], item, !busy && enabled, compareAllowed, compare)
        }
    }
    if (!enabled || watch?.active == true || watch?.needsReview == true) return
    var open by remember(task.id, task.version) { mutableStateOf(false) }
    OutlinedButton({ tap(); open = !open }, enabled = !busy) {
        Text(stringResource(if (open) R.string.setup_cancel else R.string.watch_title))
    }
    if (open) WatchForm(options, materials, watch, busy) { ref, days, count ->
        submit { board.checks.start(task, ref, days, count) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatchForm(options: Map<Int, RevisionSource>, materials: List<Evidence>, watch: SourceWatch?, busy: Boolean,
    start: (Int, Int, Int) -> Unit) {
    var citation by remember { mutableIntStateOf(watch?.citation?.takeIf { it in options } ?: options.keys.first()) }
    var days by remember { mutableIntStateOf(1) }
    var count by remember { mutableIntStateOf(1) }
    val type = MaterialTheme.typography
    Text(stringResource(R.string.watch_intro), style = type.titleSmall)
    for (n in options.keys) FilterChip(citation == n, { citation = n }, {
        Text(stringResource(R.string.watch_choice, n, materials[n - 1].title))
    })
    FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        FilterChip(days == 1, { days = 1 }, { Text(stringResource(R.string.watch_every_day)) })
        FilterChip(days == 7, { days = 7 }, { Text(stringResource(R.string.watch_every_week)) })
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        for (n in 1..3) FilterChip(count == n, { count = n }, { Text(stringResource(R.string.watch_times, n)) })
    }
    val selected = options.getValue(citation)
    val previous = watch?.baseline(selected)?.version
    if (previous != null && previous > selected.version)
        Text(stringResource(R.string.watch_from, previous), style = type.bodyMedium)
    Text(stringResource(R.string.watch_scope, selected.requestHost, selected.id), style = type.bodyMedium)
    val first = remember(days) { SourceWatch.next(System.currentTimeMillis(), days) }
    Text(stringResource(R.string.watch_first, date(first)), style = type.bodySmall)
    Button({ start(citation, days, count) }, enabled = !busy) {
        Text(stringResource(R.string.watch_start))
    }
}

@Composable
private fun SourceUpdate(old: Evidence, new: Evidence, enabled: Boolean, compareAllowed: Boolean,
    compare: (List<Evidence>) -> Unit) {
    val left = RevisionSource.from(old) ?: return
    val right = RevisionSource.from(new) ?: return
    if (!left.accepts(new)) return
    val type = MaterialTheme.typography
    val tap = rememberActionHaptic()
    Text(stringResource(R.string.watch_changed, left.version, right.version), style = type.titleMedium)
    if (old.excerpt == new.excerpt) Text(stringResource(R.string.watch_excerpt_same))
    else {
        val diff = remember(old, new) { ReportDifference.compare(old.excerpt, new.excerpt) }
        for ((res, changes) in listOf(R.string.watch_removed to diff.removed, R.string.watch_added to diff.added)) {
            if (changes.isEmpty()) continue
            Text(stringResource(res), style = type.labelLarge)
            SelectionContainer { Text(changes.joinToString("\n"), style = type.bodyMedium) }
        }
    }
    EvidenceCard(old, stringResource(R.string.watch_original, old.title))
    EvidenceCard(new, stringResource(R.string.watch_revision, new.title))
    if (old.excerpt != new.excerpt && enabled) {
        Text(stringResource(if (compareAllowed) R.string.watch_notice else R.string.task_full), style = type.bodySmall)
        OutlinedButton({ tap(); compare(listOf(old, new)) }, enabled = compareAllowed) {
            Text(stringResource(R.string.watch_compare))
        }
    }
}
