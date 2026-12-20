// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_REPLY_LENGTH = 800

private data class ReplyContextSnapshot(
    val task: AgentTaskState,
    val grant: LetterAccess,
    val model: LetterTarget
)

/** Keep a reply bound to the version shown at opening, even across live mailbox updates. */
@Composable
internal fun ProjectReply(
    vm: SunaroViewModel,
    service: LetterBox,
    task: AgentTaskState,
    grant: LetterAccess,
    target: LetterTarget?,
    paused: Boolean
) {
    if (!task.cloud || task.offline) return
    val sameService = grant.enabled && grant.cloudSince > 0 && grant.cloudSince == task.approvedAt &&
        grant.destination.isNotBlank() && task.destination == grant.destination && target?.id == task.destination
    // Keep the approval scope mounted through WAITING → RUNNING → WAITING.
    SearchReply(service.tasks, task, sameService && !paused)
    if (task.proposed != null || (task.phase != TaskPhase.WAITING && task.phase != TaskPhase.REVIEW)) return
    var opened by remember(service, task.id) { mutableStateOf<ReplyContextSnapshot?>(null) }
    val title = stringResource(when {
        task.phase == TaskPhase.REVIEW -> R.string.reply_revise
        task.candidates.isNotEmpty() -> R.string.reply_choose
        else -> R.string.reply_answer
    })
    val blocked = paused || !sameService
    val active = opened
    if (active == null) {
        ProjectReplyCard(task, title, target, paused, sameService, blocked) {
            if (!blocked) target?.let { opened = ReplyContextSnapshot(task, grant, it) }
        }
        return
    }
    val (original, authorization, model) = active
    val current = sameService && original == task && authorization == grant && model == target
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var additions by remember(original) { mutableStateOf(emptyList<Evidence>()) }
    val valid = draft.isNotBlank() && draft.length <= MAX_REPLY_LENGTH && Research.valid(original.evidence + additions)
    val ready = current && !paused && valid && !sending

    SunaroSheet(title, { opened = null }) {
        ReplyContext(original)
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it; failed = false },
            modifier = Modifier.fillMaxWidth(),
            enabled = !sending,
            label = { Text(stringResource(R.string.task_more)) },
            supportingText = { Text(stringResource(R.string.reply_length, draft.length, MAX_REPLY_LENGTH)) },
            minLines = 2,
            maxLines = 5,
            isError = draft.length > MAX_REPLY_LENGTH
        )
        if (current && !paused && !sending && original.evidence.size < MaterialLimit.FULL.count) {
            SearchCandidates(original, additions) { additions = it }
            ResearchPanel(vm, original.goal, additions, original.evidence, original.id, original.version) { additions = it }
        }
        if (additions.isNotEmpty()) {
            Text(stringResource(R.string.reply_added, additions.size, original.evidence.size + additions.size),
                style = MaterialTheme.typography.titleSmall)
        }
        Surface(
            Modifier.fillMaxWidth(),
            shape = SunaroRadius.Md,
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
        ) {
            Column(Modifier.padding(SunaroSpace.md), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                Text(
                    stringResource(R.string.reply_scope, model.label, original.maxSteps),
                    style = MaterialTheme.typography.bodyMedium
                )
                if (original.maxSteps > 1) {
                    val index = listOf(0, 1, 7).indexOf(original.repeatDays).coerceAtLeast(0)
                    Text(
                        stringResource(R.string.reply_interval, stringArrayResource(R.array.task_intervals)[index]),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
        val warning = when {
            !current -> R.string.reply_changed
            paused -> R.string.task_pause_hint
            failed -> R.string.reply_failed
            else -> null
        }
        if (warning != null) Text(
            stringResource(warning),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error
        )
        ApprovalPrimaryButton(
            text = stringResource(if (sending) R.string.reply_queuing else R.string.task_continue),
            onClick = {
                if (sending || !ready) return@ApprovalPrimaryButton
                val instruction = draft.trim()
                val materials = additions
                sending = true
                failed = false
                scope.launch {
                    try {
                        // TaskBoard rechecks the exact task, grant, pause and destination under its lock.
                        val saved = withContext(Dispatchers.IO) {
                            service.target() == model &&
                                service.tasks.update(original, TaskEvent.EDITED, instruction, authorization, materials)
                        }
                        if (saved) opened = null else failed = true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        sending = false
                    }
                }
            },
            enabled = ready,
            busy = sending
        )
        ApprovalSecondaryButton(
            text = stringResource(R.string.setup_cancel),
            onClick = { opened = null },
            enabled = !sending
        )
    }
}

@Composable
private fun ProjectReplyCard(
    task: AgentTaskState,
    title: String,
    target: LetterTarget?,
    paused: Boolean,
    sameService: Boolean,
    blocked: Boolean,
    onOpen: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val question = task.plan.question.takeIf { task.phase == TaskPhase.WAITING }.orEmpty()
    val warning = when {
        !sameService || target == null -> R.string.reply_changed
        paused -> R.string.task_pause_hint
        else -> null
    }
    val subtitle = if (target != null) stringResource(
        R.string.offer_query,
        target.label,
        stringResource(R.string.plan_used, task.reservedSteps, task.maxSteps)
    ) else stringResource(R.string.task_need_cloud)
    val icon = when {
        task.phase == TaskPhase.REVIEW -> SunaroIcons.Note
        task.candidates.isNotEmpty() -> SunaroIcons.Search
        else -> SunaroIcons.Chat
    }
    ApprovalCard {
        ApprovalHeader(
            icon = icon,
            eyebrow = stringResource(R.string.nim_status_more),
            title = title,
            subtitle = subtitle
        )
        when {
            question.isNotBlank() -> {
                Text(
                    question,
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    task.goal,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
            }
            task.phase == TaskPhase.REVIEW && task.output.isNotBlank() -> {
                Text(
                    task.goal,
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    task.output,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
            }
            else -> Text(
                task.goal,
                style = MaterialTheme.typography.bodyMedium
            )
        }
        if (task.candidates.isNotEmpty()) Text(
            stringResource(R.string.nim_project_sources, task.candidates.size),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurface.copy(alpha = 0.78f)
        )
        if (warning != null) Text(
            stringResource(warning),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            color = colors.error
        )
        ApprovalPrimaryButton(
            text = title,
            onClick = onOpen,
            enabled = !blocked,
            icon = icon
        )
    }
}

@Composable
private fun ReplyContext(task: AgentTaskState) {
    var details by remember { mutableStateOf(false) }
    val question = task.plan.question.takeIf { task.phase == TaskPhase.WAITING }.orEmpty()
    val visuals = LocalSunaroVisuals.current
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth(),
        shape = SunaroRadius.Lg,
        color = visuals.materials.card,
        contentColor = colors.onSurface,
        border = BorderStroke(0.5.dp, visuals.materials.hairline)
    ) {
        Column(Modifier.padding(SunaroSpace.lg), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            Text(
                task.goal,
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface
            )
            if (question.isNotBlank()) Text(question, style = MaterialTheme.typography.bodyMedium)
            TextButton(
                onClick = { details = !details },
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)
            ) {
                Text(
                    if (details) stringResource(R.string.reply_collapse)
                    else stringResource(R.string.reply_sources, task.evidence.size),
                    Modifier.weight(1f, fill = false)
                )
                SunaroIcon(if (details) SunaroIcons.ChevronDown else SunaroIcons.ChevronRight, null)
            }
            AnimatedVisibility(visible = details) {
                Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                    if (task.output.isNotBlank()) SelectionContainer { Text(task.output) }
                    EvidenceList(task.evidence)
                    if (task.checks.isNotEmpty()) SourceResults(task.checks)
                }
            }
        }
    }
}
