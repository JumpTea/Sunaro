// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.*

/** The search decision consumes one website request. Only a subsequent reply can send new material to a model. */
@Composable
internal fun SearchReply(board: TaskBoard, task: AgentTaskState, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    var opened by remember(board, task.id) { mutableStateOf<AgentTaskState?>(null) }
    var job by remember(board, task.id) { mutableStateOf<Job?>(null) }
    var failed by remember(board, task.id) { mutableStateOf(false) }
    val tap = rememberActionHaptic()
    val title = stringResource(R.string.reply_check)
    val liveTask by rememberUpdatedState(task)
    val liveEnabled by rememberUpdatedState(enabled)

    fun close() {
        job?.cancel()
        opened = null
    }
    fun submit(source: AgentTaskState, query: Lookup?) {
        if (job != null || !liveEnabled || liveTask != source) return
        tap()
        failed = false
        val request = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val ok = withContext(Dispatchers.IO) {
                    if (query == null) board.update(source, TaskEvent.SEARCH_DECLINED)
                    else board.approveSearch(source, query)
                }
                if (ok) opened = null else failed = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            } finally {
                job = null
            }
        }
        job = request
        request.start()
    }

    val notice = when (task.timeline.lastOrNull()?.event) {
        TaskEvent.SEARCH_FAILED -> R.string.reply_search_failed
        TaskEvent.SEARCH_EMPTY -> R.string.reply_search_empty
        TaskEvent.SEARCH_CANCELLED -> R.string.reply_search_cancelled
        else -> null
    }
    if (notice != null) Text(
        stringResource(notice),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium
    )

    val original = opened
    val running = job != null
    if (original == null) {
        val proposed = task.proposed
        if (running) {
            val active = task.lookupRecord ?: task.lookup ?: proposed
            val site = active?.let { stringResource(if (it.papers) R.string.research_arxiv else R.string.research_wiki) }
            ApprovalCard {
                ApprovalHeader(
                    icon = SunaroIcons.Search,
                    title = if (site != null) stringResource(R.string.feed_request, site)
                        else stringResource(R.string.reply_searching)
                )
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stringResource(R.string.reply_searching), style = MaterialTheme.typography.bodyMedium)
                ApprovalSecondaryButton(
                    text = stringResource(R.string.research_stop),
                    onClick = { tap(); close() },
                    icon = SunaroIcons.Stop,
                    haptic = false
                )
            }
        } else if (proposed != null && task.phase == TaskPhase.WAITING) {
            val snapshot = task
            SearchDecision(
                snapshot, enabled,
                { query -> submit(snapshot, query) },
                { submit(snapshot, null) }
            )
            if (failed) Text(
                stringResource(R.string.task_saved),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
            TextButton(
                onClick = { tap(); failed = false; opened = snapshot },
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
            ) {
                Text(title, Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(SunaroSpace.xs))
                SunaroIcon(SunaroIcons.ChevronRight, null, size = SunaroSpace.lg)
            }
        } else if (failed) {
            Text(
                stringResource(R.string.task_saved),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
    if (original == null) return
    SunaroSheet(title, ::close) {
        if (job != null) {
            Text(original.goal, style = MaterialTheme.typography.titleMedium)
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(stringResource(R.string.reply_searching))
            ApprovalSecondaryButton(
                text = stringResource(R.string.research_stop),
                onClick = { tap(); close() },
                icon = SunaroIcons.Stop,
                haptic = false
            )
        } else if (!enabled || task != original) {
            Text(original.goal, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.task_saved), color = MaterialTheme.colorScheme.error)
        } else {
            if (failed) Text(stringResource(R.string.task_saved), color = MaterialTheme.colorScheme.error)
            SearchDecision(original, true, { submit(original, it) }, { submit(original, null) })
        }
    }
}

@Composable
internal fun SearchCandidates(task: AgentTaskState, additions: List<Evidence>, update: (List<Evidence>) -> Unit) {
    if (task.candidates.isEmpty()) return
    val tap = rememberActionHaptic()
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        Text(
            stringResource(R.string.feed_candidates),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurface.copy(alpha = 0.78f)
        )
        for (item in task.candidates) {
            val index = additions.indexOf(item)
            val selected = index >= 0
            val available = selected || Research.valid(task.evidence + additions + item)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                EvidenceCard(item, item.title)
                if (selected) OutlinedButton(
                    onClick = { tap(); update(additions - item) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = SunaroRadius.Md,
                    border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.55f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary),
                    contentPadding = PaddingValues(horizontal = SunaroSpace.md, vertical = SunaroSpace.sm)
                ) {
                    SunaroIcon(SunaroIcons.Check, null, size = 18.dp)
                    Spacer(Modifier.width(SunaroSpace.sm))
                    Text(
                        stringResource(R.string.reply_search_saved, task.evidence.size + index + 1),
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.labelLarge,
                        textAlign = TextAlign.Center
                    )
                } else ApprovalSecondaryButton(
                    text = stringResource(R.string.research_add),
                    onClick = { update(additions + item) },
                    enabled = available,
                    icon = SunaroIcons.Plus
                )
            }
        }
    }
}
