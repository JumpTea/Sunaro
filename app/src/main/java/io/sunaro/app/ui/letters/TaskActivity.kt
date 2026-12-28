// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import androidx.compose.ui.res.stringResource
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.*
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

private fun stamp(time: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time))

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskActivity(vm: SunaroViewModel, initial: String, seed: String, origin: ResearchOffer?, close: () -> Unit) {
    val service = vm.core.letters
    val board = service.tasks
    val box by service.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val account = vm.core.deepSeekChat.signedIn.collectAsStateWithLifecycle().value
    val access = settings.letters
    val mode = vm.brainMode.collectAsStateWithLifecycle().value
    val target = remember(settings.brain, account, mode) { service.target() }?.takeIf { it.id == access.destination }
    val phases = stringArrayResource(R.array.task_phases)
    var selected by remember { mutableStateOf(initial) }
    var comparison by remember { mutableStateOf(emptyList<Evidence>()) }
    var offer by remember { mutableStateOf(origin) }
    val item = box.tasks.find { it.id == selected }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val tap = io.sunaro.app.ui.theme.rememberActionHaptic()
    fun submit(action: suspend () -> Boolean) {
        if (busy) return
        tap()
        busy = true
        scope.launch {
            try {
                failed = !withContext(Dispatchers.IO) { action() }
            } finally { busy = false }
        }
    }
    SunaroSheet(stringResource(R.string.task_title), close) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (failed) Text(
            stringResource(R.string.task_saved),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error
        )
        if (selected.isNotEmpty()) TextButton({ selected = ""; offer = null; comparison = emptyList() }) { Text(stringResource(R.string.task_all)) }
        if (selected == "new" && !box.paused) {
            val draft = offer
            if (draft != null && box.messages.none { it.offer == draft && box.offerAvailable(it) }) {
                Text(stringResource(R.string.offer_closed))
                return@SunaroSheet
            }
            val goal = when {
                comparison.isNotEmpty() -> stringResource(R.string.watch_goal)
                origin != null && draft == null -> ""
                else -> seed
            }
            NewTask(vm, goal, access, target, busy, draft, initialEvidence = comparison) { task ->
                submit {
                    val ok = board.create(task, draft)
                    if (ok) withContext(Dispatchers.Main) { selected = task.id; comparison = emptyList() }
                    ok
                }
            }
        } else if (item != null) {
            TaskDetail(vm, item, item.displayPhase(phases), target, access, box.paused, busy, ::submit, box.tasks.size < 24) {
                comparison = it
                offer = null
                selected = "new"
            }
        } else {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
            ) {
                PillButton(
                    text = stringResource(R.string.task_new),
                    onClick = { selected = "new" },
                    enabled = !box.paused && box.tasks.size < 24,
                    emphasized = true,
                    haptic = true
                )
                PillButton(
                    text = stringResource(if (box.paused) R.string.task_resume_all else R.string.task_pause_all),
                    onClick = { submit { service.pause(!box.paused).join(); !service.problem.value } },
                    enabled = !busy
                )
            }
            if (box.paused) Text(stringResource(R.string.task_pause_hint), style = MaterialTheme.typography.bodySmall)
            if (!nimNotificationsActive(access.notify)) {
                Text(stringResource(R.string.task_notify_off), style = MaterialTheme.typography.bodySmall)
            }
            ExchangePanel(service, box)
            if (box.tasks.size >= 24) Text(stringResource(R.string.task_full))
            if (box.tasks.isEmpty()) Text(stringResource(R.string.task_empty))
            ProjectRows(box.tasks, box.paused) { selected = it }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NewTask(vm: SunaroViewModel, seed: String, access: LetterAccess, target: LetterTarget?, busy: Boolean, offer: ResearchOffer?,
    initialEvidence: List<Evidence> = emptyList(),
    create: (AgentTaskState) -> Unit) {
    var goal by remember { mutableStateOf(seed) }
    var kind by remember { mutableStateOf(if (seed.isBlank() && target == null && initialEvidence.isEmpty())
        TaskKind.REMINDER else TaskKind.DRAFT) }
    // Removing a source affects only this draft. Recomposition must not repopulate it.
    var sources by remember { mutableStateOf(initialEvidence.toList()) }
    var additions by remember { mutableStateOf(emptyList<Evidence>()) }
    val evidence = sources + additions
    var lookup by remember { mutableStateOf<Lookup?>(null) }
    var second by remember { mutableStateOf<Lookup?>(null) }
    var steps by remember { mutableIntStateOf(if (offer == null) 1 else 2) }
    var repeat by remember { mutableIntStateOf(0) }
    var at by remember { mutableLongStateOf(0L) }
    val context = LocalContext.current
    val cloud = kind == TaskKind.DRAFT
    var preparedFor by remember { mutableStateOf(ProjectRecipient.from(access, target)) }
    val recipient = ProjectRecipient.from(access, target)
    val changedRecipient = cloud && recipient != null && recipient != preparedFor
    var reviewChange by remember(recipient, cloud) { mutableStateOf(false) }
    val kinds = stringArrayResource(R.array.task_kinds)
    if (offer != null) Text(stringResource(R.string.offer_review), style = MaterialTheme.typography.bodySmall)
    else if (initialEvidence.isEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        TaskKind.entries.forEach { value ->
            FilterChip(kind == value, { kind = value }, { Text(kinds[value.ordinal]) })
        }
    }
    DraftField(goal, stringResource(if (kind == TaskKind.CHECKLIST) R.string.task_checklist else R.string.task_goal),
        ProjectDocument.LIMIT, minLines = 3, maxLines = 7, enabled = !busy) { goal = it }
    ImportMaterial(goal) { goal = it }
    if (cloud) {
        EvidenceList(sources) { if (!busy) sources = sources - it }
        val sites = if (steps == 1 || lookup == null) 0 else if (second == null) 1 else 2
        ResearchPanel(vm, goal, additions, sources, lookupSites = sites) { additions = it }
        Text(stringResource(R.string.task_steps))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (i in 1..3) FilterChip(steps == i, { steps = i }, { Text(i.toString()) })
        }
    }
    if (offer != null && steps > 1 && lookup == null) SuggestedQuery(offer) { lookup = offer.query }
    val automatic = lookup.takeIf { cloud && steps > 1 }
    val extra = second.takeIf { automatic != null }
    if (cloud && steps > 1) LookupPermission(lookup, second, { second = it }) {
        if (it?.papers != lookup?.papers) second = null
        lookup = it
    }
    val room = Research.room(evidence, extra != null)
    if (automatic != null) {
        val queries = listOfNotNull(automatic, extra).filter { it.words.isNotBlank() }.map {
            stringResource(
                R.string.offer_query,
                stringResource(if (it.papers) R.string.research_arxiv else R.string.research_wiki),
                it.words
            )
        }
        if (queries.isNotEmpty()) ApprovalNote(icon = SunaroIcons.Search, text = queries.joinToString("\n"))
    }
    if (automatic != null && !room) Text(
        stringResource(if (extra == null) R.string.research_room else R.string.research_pair_room),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall
    )
    if (listOfNotNull(automatic, extra).any { it.words.length <= 100 && it.words.isNotBlank() && !it.allowed() })
        Text(
            stringResource(R.string.research_private),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall
        )
    val calendar = remember { Calendar.getInstance().apply { add(Calendar.MINUTE, 15) } }
    OutlinedButton({
        val picker = DatePickerDialog(context, { _, year, month, day ->
            TimePickerDialog(context, { _, hour, minute ->
                calendar.set(year, month, day, hour, minute, 0)
                at = calendar.timeInMillis
            }, calendar.get(Calendar.HOUR_OF_DAY), calendar.get(Calendar.MINUTE), true).show()
        }, calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH), calendar.get(Calendar.DAY_OF_MONTH))
        picker.datePicker.minDate = System.currentTimeMillis()
        picker.show()
    }) { Text(if (at > 0) stamp(at) else stringResource(R.string.task_timing)) }
    if (at > 0) TextButton({ at = 0L }) { Text(stringResource(R.string.task_time_now)) }
    if (!cloud || steps > 1) {
        val labels = stringArrayResource(if (cloud) R.array.task_intervals else R.array.task_repeat)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            labels.forEachIndexed { index, label -> FilterChip(repeat == index, { repeat = index }, { Text(label) }) }
        }
    }
    val colors = MaterialTheme.colorScheme
    val scope = when {
        !cloud -> stringResource(R.string.task_local)
        target == null -> stringResource(R.string.task_need_cloud)
        else -> stringResource(R.string.task_cloud, target.label, steps)
    }
    if (cloud && target != null) ApprovalNote(icon = SunaroIcons.Sparkle, text = scope)
    else Text(
        scope,
        style = MaterialTheme.typography.bodySmall,
        color = if (cloud) colors.error else colors.onSurface.copy(alpha = 0.78f)
    )
    if (changedRecipient) {
        ApprovalNote(
            icon = SunaroIcons.Settings,
            text = stringResource(R.string.task_recipient_changed, recipient.target.label),
            tone = colors.error
        )
        Text(
            stringResource(R.string.task_recipient_detail, recipient.target.label, evidence.size, steps),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurface.copy(alpha = 0.78f)
        )
        if (reviewChange) AlertDialog(
            onDismissRequest = { reviewChange = false },
            title = { Text(stringResource(R.string.task_recipient_review)) },
            text = { Text(stringResource(R.string.task_recipient_detail, recipient.target.label, evidence.size, steps)) },
            confirmButton = { TextButton({
                preparedFor = recipient
                lookup = null
                second = null
                reviewChange = false
            }) { Text(stringResource(R.string.task_recipient_keep)) } },
            dismissButton = { TextButton({ reviewChange = false }) { Text(stringResource(R.string.setup_cancel)) } }
        )
    }
    ApprovalPrimaryButton(
        text = stringResource(when {
            changedRecipient -> R.string.task_recipient_review
            at == 0L -> R.string.task_start
            else -> R.string.task_create
        }),
        onClick = {
            if (changedRecipient) {
                reviewChange = true
                return@ApprovalPrimaryButton
            }
            val task = AgentTaskState(goal.trim(), kind, at.takeIf { it > 0 } ?: System.currentTimeMillis(),
                lookup = automatic, secondLookup = extra, evidence = if (cloud) evidence else emptyList(), maxSteps = steps, repeatDays = if (cloud && steps == 1) 0 else listOf(0, 1, 7)[repeat],
                destination = if (cloud) preparedFor?.target?.id.orEmpty() else "",
                approvedAt = if (cloud) preparedFor?.approvedAt ?: 0 else 0)
            create(task)
        },
        enabled = !busy && (changedRecipient || ((automatic == null || (automatic.allowed() && extra?.allowed() != false && room)) &&
            goal.isNotBlank() && goal.length <= ProjectDocument.LIMIT && (!cloud || (recipient != null && Research.valid(evidence))) &&
            (at == 0L || at > System.currentTimeMillis()))),
        busy = busy
    )
}

@Composable
private fun TaskDetail(vm: SunaroViewModel, task: AgentTaskState, phase: String, target: LetterTarget?,
    access: LetterAccess, paused: Boolean, busy: Boolean, submit: (suspend () -> Boolean) -> Unit,
    compareAllowed: Boolean, compare: (List<Evidence>) -> Unit) {
    val board = vm.core.letters.tasks
    var additions by remember(task.id) { mutableStateOf(emptyList<Evidence>()) }
    var instruction by remember(task.id) { mutableStateOf("") }
    var confirmGrant by remember(task.version, task.id, access, target) { mutableStateOf(false) }
    val changed = task.cloud && (task.destination != access.destination || task.approvedAt != access.cloudSince)
    var delete by remember { mutableStateOf(false) }
    var note by remember(task.version, task.id) { mutableStateOf(false) }
    var saved by remember(task.output) { mutableStateOf(false) }
    val localReceipt = !task.cloud && !task.offline && task.repeatDays == 0 &&
        task.phase == TaskPhase.DONE && task.latestReportAt > 0
    if (localReceipt) {
        ErrandCard(board, task, paused || busy)
    } else {
        Text(phase, color = MaterialTheme.colorScheme.primary)
        Text(task.goal, style = MaterialTheme.typography.titleMedium)
    }
    if (task.cloud) ResearchWorkspace(task, vm.core.letters)
    SourceWatchPanel(task, board, !changed && target != null && !paused, busy, submit, compareAllowed, compare)
    ProjectProgress(task, !paused && !busy && target != null && target.id == task.destination) { labels ->
        submit { board.revisePlan(task, labels) }
    }
    val stageSnap = remember(task) { ProjectStageDiff.snapshot(task) }
    val srcDiff = remember(task) { ProjectStageDiff.sourceRevisionDiff(task) }
    val verDiff = remember(task) { ProjectStageDiff.stageDeliverableDiff(task) }
    if (stageSnap.totalStages > 0 || srcDiff != null || verDiff != null) {
        var showDiff by remember(task.id, task.version) { mutableStateOf(false) }
        Surface(
            Modifier.fillMaxWidth().padding(vertical = SunaroSpace.xs),
            shape = io.sunaro.app.ui.theme.SunaroRadius.Md,
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(Modifier.padding(SunaroSpace.sm), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                if (stageSnap.totalStages > 0) {
                    Text(stageSnap.formatSummary(), style = MaterialTheme.typography.labelMedium)
                }
                val diffPair = srcDiff ?: verDiff?.let { uiString(R.string.ui_task_activity_compare_versions) to it }
                if (diffPair != null) {
                    TextButton({ showDiff = !showDiff }) {
                        Text(if (showDiff) uiString(R.string.ui_task_activity_hide_differences) else uiString(R.string.ui_task_activity_show_differences, diffPair.second.formatCompact()))
                    }
                    if (showDiff) {
                        Text(uiString(R.string.ui_task_activity_comparing, diffPair.first), style = MaterialTheme.typography.labelSmall)
                        diffPair.second.removedLines.forEach {
                            Text("- $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        diffPair.second.addedLines.forEach {
                            Text("+ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
    if (paused) ApprovalNote(icon = SunaroIcons.Pause, text = stringResource(R.string.task_pause_hint))
    val decision = task.phase == TaskPhase.WAITING && task.proposed != null
    if (decision && !paused && !busy) {
        SearchDecision(task, target != null && target.id == task.destination && task.approvedAt == access.cloudSince,
            { query -> submit { board.approveSearch(task, query) } },
            { submit { board.update(task, TaskEvent.SEARCH_DECLINED) } })
    }
    if (task.timeline.lastOrNull()?.event in setOf(TaskEvent.SEARCH_EMPTY, TaskEvent.SEARCH_FAILED,
            TaskEvent.SEARCH_RESULTS, TaskEvent.SEARCH_CANCELLED))
        Text(stringArrayResource(R.array.task_events)[task.timeline.last().event.ordinal])
    if (task.checks.isNotEmpty()) {
        SourceResults(task.checks)
        if (!decision && task.reason.isNotBlank()) Text(task.reason)
    } else (task.lookupRecord ?: task.lookup)?.let {
        val site = stringResource(if (it.papers) R.string.research_arxiv else R.string.research_wiki)
        Text(stringResource(if (task.lookupRecord == null) R.string.research_pending else R.string.research_used,
            site, it.words))
        if (!decision && task.reason.isNotBlank()) Text(task.reason)
    }
    task.secondLookup?.let {
        val site = stringResource(if (it.papers) R.string.research_arxiv else R.string.research_wiki)
        Text(stringResource(R.string.research_pending, site, it.words))
    }
    val reportSources = remember(task) { task.reportMaterials() }
    if (task.evidence.isNotEmpty()) {
        EvidenceList(task.evidence)
        if (reportSources.isNotEmpty() && reportSources.size == task.evidence.size && !task.citationsComplete(task.output))
            Text(stringResource(R.string.research_missing), color = MaterialTheme.colorScheme.error)
    }
    if (task.cloud && task.maxSteps > 1) Text(stringArrayResource(R.array.task_intervals)[listOf(0, 1, 7).indexOf(task.repeatDays).coerceAtLeast(0)])
    if (task.instructions.isNotEmpty()) Text(task.instructions)
    if (task.versions.size > 1) {
        var history by remember(task.id) { mutableStateOf(false) }
        TextButton({ history = !history }) { Text(stringResource(R.string.task_versions)) }
        if (history) PreviousReports(task)
    }
    if (task.runnable && !paused) Text(stringResource(R.string.task_schedule, stamp(task.due)))
    if (task.phase == TaskPhase.INTERRUPTED) Text(stringResource(R.string.task_interrupted))
    if (task.output.isNotBlank()) {
        if (!localReceipt) {
            Text(stringResource(R.string.task_result), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium)
            SelectionContainer {
                Text(task.output, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge)
            }
        }
        val references = remember(task) { Research.references(task.output, reportSources) }
        if (references.isNotEmpty()) CitationPreview(task, task.output, references, inline = true)
        if (!task.runnable && task.phase != TaskPhase.RUNNING) OutlinedButton({ note = true }, enabled = !saved && !busy && task.watch?.checking != true) {
            Text(stringResource(if (saved) R.string.task_note_saved else R.string.task_note))
        }
        key(task.id) { ExportReviewedReport(task, vm.core.letters, busy) }
    }
    if (task.cloud && task.output.isNotBlank() && task.phase in setOf(TaskPhase.REVIEW, TaskPhase.DONE))
        key(task.id, task.version) {
            ReplaceNote(vm.core.notes, task, board, busy, submit)
        }
    if (!paused && !decision && task.phase != TaskPhase.DONE) {
        val colors = MaterialTheme.colorScheme
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            if (task.offline) {
                ApprovalNote(icon = SunaroIcons.Device, text = stringResource(R.string.exchange_untrusted))
            } else if (task.runnable || task.phase == TaskPhase.RUNNING) {
                ApprovalSecondaryButton(
                    text = stringResource(R.string.task_pause),
                    onClick = { if (!busy) submit { board.update(task, TaskEvent.PAUSED) } },
                    enabled = !busy,
                    icon = SunaroIcons.Pause,
                    haptic = false
                )
            } else {
                val revise = (task.cloud && task.reservedSteps >= task.maxSteps) ||
                    task.phase in setOf(TaskPhase.WAITING, TaskPhase.REVIEW) || instruction.isNotBlank() || additions.isNotEmpty()
                fun proceed() {
                    val text = instruction
                    val materials = additions
                    submit {
                        val savedReply = board.update(task, if (revise) TaskEvent.EDITED else TaskEvent.RESUMED, text, access, materials)
                        if (savedReply && revise) withContext(Dispatchers.Main) {
                            if (instruction == text) instruction = ""
                            if (additions == materials) additions = emptyList()
                        }
                        savedReply
                    }
                }
                if (confirmGrant && target != null) AlertDialog(
                    onDismissRequest = { confirmGrant = false },
                    title = { Text(stringResource(R.string.offer_reauthorize)) },
                    text = { Text(stringResource(R.string.offer_reauthorize_info, target.label,
                        task.evidence.size + additions.size, if (revise) task.maxSteps else task.maxSteps - task.reservedSteps)) },
                    confirmButton = { TextButton({ confirmGrant = false; proceed() }) { Text(stringResource(R.string.setup_confirm)) } },
                    dismissButton = { TextButton({ confirmGrant = false }) { Text(stringResource(R.string.setup_cancel)) } }
                )
                val icon = when {
                    changed -> SunaroIcons.Settings
                    revise -> SunaroIcons.Chat
                    else -> SunaroIcons.Play
                }
                val heading = stringResource(when {
                    changed -> R.string.offer_reauthorize
                    revise -> R.string.task_continue
                    else -> R.string.task_resume
                })
                val subtitle = if (task.cloud && target != null) stringResource(
                    R.string.offer_query,
                    target.label,
                    stringResource(R.string.plan_used, task.reservedSteps, task.maxSteps)
                ) else null
                ApprovalCard(emphasized = false) {
                    ApprovalHeader(
                        icon = icon,
                        eyebrow = stringResource(R.string.nim_status_more),
                        title = heading,
                        subtitle = subtitle
                    )
                    if (changed && target != null) {
                        Text(
                            stringResource(R.string.task_recipient_changed, target.label),
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            color = colors.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                        ApprovalNote(
                            icon = SunaroIcons.Help,
                            text = stringResource(R.string.offer_reauthorize_info, target.label,
                                task.evidence.size + additions.size,
                                if (revise) task.maxSteps else task.maxSteps - task.reservedSteps)
                        )
                    }
                    if (task.phase == TaskPhase.WAITING && task.plan.question.isNotBlank()) Text(
                        task.plan.question,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (task.cloud) {
                        if (target != null) ApprovalNote(
                            icon = SunaroIcons.Sparkle,
                            text = stringResource(R.string.task_cloud, target.label, task.maxSteps)
                        ) else Text(
                            stringResource(R.string.task_need_cloud),
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            color = colors.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                        SearchCandidates(task, additions) { additions = it }
                        ResearchPanel(vm, task.goal, additions, task.evidence, task.id, task.version) { additions = it }
                        if (!Research.valid(task.evidence + additions)) Text(
                            stringResource(R.string.research_over),
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            color = colors.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                        DraftField(instruction, stringResource(R.string.task_more), 800, maxLines = 5,
                            enabled = !busy) { instruction = it }
                    }
                    ApprovalPrimaryButton(
                        text = stringResource(if (revise) R.string.task_continue else R.string.task_resume),
                        onClick = { if (changed) confirmGrant = true else proceed() },
                        enabled = !busy && Research.valid(task.evidence + additions) && (!task.cloud || target != null) &&
                            instruction.length <= 800 && (!revise || instruction.isNotBlank()),
                        icon = if (changed) SunaroIcons.Settings else if (revise) SunaroIcons.Check else SunaroIcons.Play,
                        haptic = false
                    )
                }
            }
            ApprovalSecondaryButton(
                text = stringResource(if (task.offline) R.string.receipt_complete else R.string.task_accept),
                onClick = { if (!busy) submit { board.update(task, TaskEvent.COMPLETED) } },
                enabled = !busy,
                icon = SunaroIcons.Check,
                haptic = false
            )
        }
    }
    Text(stringResource(R.string.task_history), style = MaterialTheme.typography.titleMedium)
    val events = stringArrayResource(R.array.task_events)
    for (entry in task.timeline.asReversed()) {
        Text(stamp(entry.time) + " · " + events[entry.event.ordinal], style = MaterialTheme.typography.bodySmall)
    }
    TextButton({ delete = true }) { Text(stringResource(R.string.task_delete), color = MaterialTheme.colorScheme.error) }
    if (delete || note) AlertDialog(onDismissRequest = { delete = false; note = false },
        title = { Text(stringResource(if (note) R.string.task_note else R.string.task_delete)) },
        text = { Text(stringResource(if (note) R.string.task_note_confirm else R.string.task_delete_note)) },
        confirmButton = { TextButton({
            if (note) submit {
                val ok = board.recordNote(task, false) {
                    vm.core.notes.importDraft(task.goal.take(64), task.reportNote())
                }
                withContext(Dispatchers.Main) { saved = ok }
                ok
            } else submit { board.remove(task) }
            note = false
            delete = false
        }) { Text(stringResource(R.string.setup_confirm)) } },
        dismissButton = { TextButton({ note = false; delete = false }) { Text(stringResource(R.string.setup_cancel)) } })
}
