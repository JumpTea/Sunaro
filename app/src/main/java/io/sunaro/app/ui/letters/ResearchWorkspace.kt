// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.panels.SunaroSheet
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ResearchWorkspace(task: AgentTaskState, letters: LetterBox) {
    var open by remember(task.id) { mutableStateOf(false) }
    val label = stringResource(R.string.ni_space, task.evidence.size, task.versions.size)
    TextButton({ open = true }) { Text(label) }
    if (!open) return
    SunaroSheet(label, { open = false }) {
        Text(task.goal, style = MaterialTheme.typography.titleMedium)
        task.plan.produced.forEach { Text(stringResource(R.string.ni_completed, it)) }
        task.plan.remaining.forEach { Text(stringResource(R.string.ni_planned, it)) }
        var selected by remember(task.id, task.version) { mutableIntStateOf(task.versions.lastIndex) }
        if (selected >= 0) {
            task.versions.indices.reversed().forEach { index ->
                FilterChip(selected == index, { selected = index }, { Text(stringResource(R.string.ni_version, index + 1)) })
            }
            val report = task.versions[selected]
            val count = task.versionSourceCounts.getOrNull(selected)?.takeIf { it in 1..task.evidence.size } ?: 0
            val materials = task.evidence.take(count)
            key(selected, report, materials) {
                val rows by produceState<List<ResearchAudit.Row>?>(null, report, materials) {
                    value = withContext(Dispatchers.Default) { ResearchAudit.compare(report, materials) }
                }
                var show by remember { mutableStateOf(false) }
                TextButton({ show = !show }) { Text(stringResource(R.string.ni_text)) }
                if (show) SelectionContainer { Text(report) }
                Text(stringResource(R.string.ni_rules), style = MaterialTheme.typography.bodySmall)
                if (rows == null) LinearProgressIndicator()
                if (rows?.isEmpty() == true) Text(stringResource(R.string.ni_insufficient))
                rows.orEmpty().forEach { row ->
                    HorizontalDivider()
                    Text(row.claim, style = MaterialTheme.typography.titleSmall)
                    if (row.webCitations > 0) Text(stringResource(R.string.ni_site_count, row.webCitations, row.sites),
                        style = MaterialTheme.typography.bodySmall)
                    if (row.duplicateText) Text(stringResource(R.string.ni_same_excerpt), color = MaterialTheme.colorScheme.error)
                    if (row.overlappingSources.isNotEmpty()) {
                        val pairs = row.overlappingSources.map { (a, b) ->
                            stringResource(R.string.ni_source_pair, a, b)
                        }.joinToString("\n")
                        Text(stringResource(R.string.ni_shared_passage, pairs), color = MaterialTheme.colorScheme.error)
                    }
                    row.matches.forEach { match ->
                        val result = stringResource(when (match.review) {
                            CitationReview.EXACT -> R.string.nt_exact
                            CitationReview.MIXED -> R.string.nt_mixed
                            CitationReview.NUMBER -> R.string.nt_number
                            CitationReview.POLARITY -> R.string.nt_polarity
                            CitationReview.REVIEW -> R.string.nt_review
                        })
                        Text(stringResource(if (match.cited) R.string.ni_cited else R.string.ni_other, match.id, result))
                        match.pastDeadline?.let {
                            Text(stringResource(R.string.ni_deadline, it.toString()), color = MaterialTheme.colorScheme.error)
                        }
                        if (match.units) Text(stringResource(R.string.ni_units), color = MaterialTheme.colorScheme.error)
                        if (match.dates) Text(stringResource(R.string.ni_dates), color = MaterialTheme.colorScheme.error)
                        if (match.scope) Text(stringResource(R.string.ni_scope), color = MaterialTheme.colorScheme.error)
                        match.text?.takeUnless { it == row.claim }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
        HorizontalDivider()
        Text(stringResource(R.string.ni_library), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.ni_copy), style = MaterialTheme.typography.bodySmall)
        task.evidence.forEachIndexed { i, item ->
            var show by remember(item) { mutableStateOf(false) }
            TextButton({ show = !show }) { Text(stringResource(R.string.nim_ref_named_source,
                stringResource(R.string.offer_source, i + 1), item.title)) }
            if (show && item.origin != null) {
                CopyReview(task, letters, i, item.origin)
            } else if (show && item.url.isEmpty()) {
                var checking by remember(item) { mutableStateOf(false) }
                TextButton({ checking = !checking }) { Text(stringResource(R.string.ni_check_copy)) }
                if (checking) {
                    val mailbox by letters.state.collectAsStateWithLifecycle()
                    val previous = stringResource(R.string.report_source_previous)
                    key(mailbox.tasks, item) {
                        val matches by produceState<List<String>?>(null) {
                            value = withContext(Dispatchers.Default) {
                                ReviewedReport.matchingProjects(mailbox.tasks, task.id, item, previous)
                            }
                        }
                        matches?.let { goals ->
                            Text(stringResource(if (goals.isEmpty()) R.string.ni_no_copy else R.string.ni_match_copy))
                            goals.forEach { Text(it) }
                        }
                    }
                }
            }
            if (show) SelectionContainer { Text(listOf(item.permalink, item.excerpt).filter { it.isNotBlank() }.joinToString("\n")) }
        }
        val labels = stringArrayResource(R.array.task_events)
        val date = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
        task.timeline.asReversed().forEach { entry ->
            Text(stringResource(R.string.ni_log, date.format(Date(entry.time)), labels[entry.event.ordinal]),
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun CopyReview(task: AgentTaskState, letters: LetterBox, index: Int, origin: ReportOrigin) {
    val mailbox by letters.state.collectAsStateWithLifecycle()
    val source = mailbox.tasks.singleOrNull { it.id == origin.project }
    val scope = rememberCoroutineScope()
    var confirm by remember(task, index) { mutableStateOf(false) }
    var failed by remember(task, index) { mutableStateOf(false) }
    var busy by remember(task, index) { mutableStateOf(false) }
    Text(stringResource(R.string.ni_copy_origin, source?.goal ?: stringResource(R.string.ni_missing_origin),
        origin.version, task.goal))
    TextButton({ confirm = true }, enabled = !busy) { Text(stringResource(R.string.ni_revoke)) }
    if (failed) Text(stringResource(R.string.ni_revoke_error), color = MaterialTheme.colorScheme.error)
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.ni_revoke)) },
        text = { Text(stringResource(R.string.ni_revoke_scope, task.goal), Modifier.verticalScroll(rememberScrollState())) },
        dismissButton = { TextButton({ confirm = false }) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = {
            TextButton({
                confirm = false
                busy = true
                scope.launch {
                    try {
                        failed = !withContext(Dispatchers.IO) { letters.tasks.revokeCopy(task, index) }
                    } finally {
                        busy = false
                    }
                }
            }) { Text(stringResource(R.string.ni_revoke)) }
        })
}
