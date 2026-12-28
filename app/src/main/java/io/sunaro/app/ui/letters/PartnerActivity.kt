// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.panels.HairlineDivider
import io.sunaro.app.ui.theme.*
import java.text.DateFormat
import java.util.Date

internal enum class TaskPulseState { RUNNING, CONFIRM }

internal data class TaskPulse(val id: String, val label: String, val state: TaskPulseState)

private val AgentTaskState.pulseState: TaskPulseState?
    get() = when {
        // Only a real persisted RUNNING phase or a live source check counts as running.
        phase == TaskPhase.RUNNING || watch?.checking == true -> TaskPulseState.RUNNING
        needsDecision -> TaskPulseState.CONFIRM
        else -> null
    }

@Composable
internal fun taskPulses(tasks: List<AgentTaskState>): List<TaskPulse> {
    val kinds = stringArrayResource(R.array.task_kinds)
    return tasks.mapNotNull { task ->
        val state = task.pulseState ?: return@mapNotNull null
        TaskPulse(task.id, kinds.getOrElse(task.kind.ordinal) { uiString(R.string.ui_partner_activity_tasks) }, state)
    }.sortedBy { it.state.ordinal }
}

internal fun taskPulseSummary(pulses: List<TaskPulse>): String? {
    val running = pulses.count { it.state == TaskPulseState.RUNNING }
    val confirm = pulses.count { it.state == TaskPulseState.CONFIRM }
    return when {
        running > 0 && confirm > 0 -> uiString(R.string.ui_partner_activity_running_awaiting_review, running, confirm)
        running > 0 -> uiString(R.string.ui_partner_activity_running, running)
        confirm > 0 -> uiString(R.string.ui_partner_activity_awaiting_review, confirm)
        else -> null
    }
}

private fun Color.readable(colors: ColorScheme, dark: Boolean): Color =
    if (dark) this else lerp(this, colors.onSurface, .42f)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskPulseBar(
    pulses: List<TaskPulse>,
    modifier: Modifier = Modifier,
    limit: Int = 3,
    showCounts: Boolean = true,
    onOpenTask: ((String) -> Unit)? = null,
    onMore: (() -> Unit)? = null
) {
    if (pulses.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val visuals = LocalSunaroVisuals.current
    val summary = taskPulseSummary(pulses)
    val shown = pulses.take(limit.coerceAtLeast(1))
    val rest = pulses.size - shown.size
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(SunaroRadius.md),
        color = visuals.materials.card,
        border = BorderStroke(.5.dp, visuals.materials.hairline)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = SunaroSpace.sm)
                .padding(top = if (showCounts) 8.dp else 2.dp, bottom = if (onOpenTask == null) 8.dp else 2.dp),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.xxs)
        ) {
            if (showCounts && summary != null) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = SunaroSpace.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
                ) {
                    val dot = if (pulses.any { it.state == TaskPulseState.RUNNING }) colors.primary else colors.tertiary
                    Box(Modifier.size(6.dp).background(dot, SunaroRadius.Pill))
                    Text(
                        summary,
                        Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.labelMedium,
                        color = visuals.muted.readable(colors, visuals.isDark)
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(if (onOpenTask == null) 6.dp else 0.dp)
            ) {
                shown.forEach { pulse ->
                    val running = pulse.state == TaskPulseState.RUNNING
                    val accent = (if (running) colors.primary else colors.tertiary).readable(colors, visuals.isDark)
                    val status = if (running) uiString(R.string.ui_connector_inline_cards_running) else uiString(R.string.ui_nim_followup_turn_awaiting_review)
                    PulsePill(
                        label = pulse.label,
                        icon = if (running) SunaroIcons.Play else SunaroIcons.Help,
                        fill = accent.copy(alpha = if (visuals.isDark) .12f else .07f),
                        ink = colors.onSurface,
                        tint = accent,
                        border = BorderStroke(.5.dp, accent.copy(alpha = if (visuals.isDark) .34f else .26f)),
                        state = status,
                        onClickLabel = uiString(R.string.ui_partner_activity_view_tasks, pulse.label),
                        onClick = onOpenTask?.let { open -> { open(pulse.id) } }
                    )
                }
                if (rest > 0) {
                    val muted = colors.onSurfaceVariant.readable(colors, visuals.isDark)
                    PulsePill(
                        label = uiString(R.string.ui_partner_activity_items, rest),
                        icon = SunaroIcons.More,
                        fill = visuals.materials.chrome,
                        ink = muted,
                        tint = muted,
                        border = BorderStroke(.5.dp, visuals.materials.hairline),
                        onClickLabel = uiString(R.string.ui_partner_activity_all_tasks),
                        onClick = onMore
                    )
                }
            }
        }
    }
}

@Composable
private fun PulsePill(
    label: String,
    icon: ImageVector,
    fill: Color,
    ink: Color,
    border: BorderStroke,
    tint: Color = ink,
    state: String? = null,
    onClickLabel: String,
    onClick: (() -> Unit)?
) {
    val semantics = Modifier.semantics(mergeDescendants = true) {
        if (state != null) stateDescription = state
    }
    val content: @Composable () -> Unit = {
        Surface(shape = SunaroRadius.Pill, color = fill, border = border) {
            Row(Modifier.heightIn(min = 32.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                SunaroIcon(icon, null, size = 14.dp, tint = tint)
                Text(buildAnnotatedString {
                    append(label)
                    if (state != null) {
                        append(" · ")
                        withStyle(SpanStyle(color = tint, fontWeight = FontWeight.SemiBold)) { append(state) }
                    }
                }, style = MaterialTheme.typography.labelMedium, color = ink)
            }
        }
    }
    if (onClick != null) {
        Box(Modifier.clip(SunaroRadius.Pill)
            .clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick).then(semantics)
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
            contentAlignment = Alignment.Center) { content() }
    } else Box(semantics, contentAlignment = Alignment.Center) { content() }
}

@Composable
internal fun RowScope.PartnerHeader(config: LetterAccess, box: Mailbox, busy: Boolean, open: () -> Unit) {
    val pending = box.thoughts.count { it.pending }
    val pulses = taskPulses(box.tasks)
    val active = taskPulseSummary(pulses)
    val decisions = remember(box.tasks, box.thoughts) { box.activities(true).size }
    val tap = rememberActionHaptic()
    val thinking = box.tasks.any { it.phase == TaskPhase.RUNNING || it.watch?.checking == true } ||
        box.thoughts.any { it.stage == ThoughtStage.CONSIDERING }
    val status = when {
        box.paused -> stringResource(R.string.nim_status_paused)
        active != null -> active
        decisions > 0 -> stringResource(R.string.nim_awaiting_count, stringResource(R.string.nim_status_more), decisions)
        thinking || busy -> stringResource(R.string.nim_status_thinking)
        pending > 0 -> stringResource(R.string.nim_status_active, pending)
        else -> stringResource(R.string.nim_status_idle)
    }
    Row(Modifier.weight(1f).clip(SunaroRadius.Lg).clickable(role = Role.Button,
        onClickLabel = stringResource(R.string.nim_active)) { tap(); open() }.padding(vertical = SunaroSpace.xs), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        Jelly(config.shape, Modifier.size(48.dp), busy || thinking, interactive = true)
        Column(Modifier.weight(1f, fill = false)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.nim_name), style = MaterialTheme.typography.titleMedium)
                SunaroIcon(SunaroIcons.ChevronDown, null, size = 15.dp)
            }
            val scheme = MaterialTheme.colorScheme
            Text(status, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = scheme.primary.readable(scheme, LocalSunaroVisuals.current.isDark))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActivityPanel(
    service: LetterBox, box: Mailbox, initial: String, settings: () -> Unit, close: () -> Unit,
    openProject: ((String) -> Unit)? = null
) {
    val current by service.state.collectAsStateWithLifecycle(initialValue = box)
    val pulses = taskPulses(current.tasks)
    val decisions = remember(current.tasks, current.thoughts) { current.activities(true) }
    var tab by remember(initial) { mutableIntStateOf(when {
        initial.isNotEmpty() || openProject == null -> 2
        decisions.isNotEmpty() -> 1
        else -> 0
    }) }
    val tap = rememberActionHaptic()
    val pages = rememberSaveableStateHolder()
    var expanded by remember(initial) { mutableStateOf(initial) }
    var locate by remember(initial) { mutableStateOf(initial) }
    val failed by service.problem.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    fun select(index: Int) {
        if (tab != index) {
            tap()
            tab = index
        }
    }
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = SunaroRadius.xl, topEnd = SunaroRadius.xl),
        containerColor = colors.surface, contentColor = colors.onSurface
    ) {
        Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding().padding(horizontal = SunaroSpace.lg)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.nim_activity), Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                IconButton({ tap(); settings() }) {
                    SunaroIcon(SunaroIcons.Settings, stringResource(R.string.mail_settings))
                }
                IconButton(close) { SunaroIcon(SunaroIcons.Close, stringResource(R.string.action_close)) }
            }
            if (pulses.isNotEmpty()) {
                TaskPulseBar(
                    pulses = pulses,
                    modifier = Modifier.fillMaxWidth().padding(bottom = SunaroSpace.sm),
                    showCounts = true,
                    onOpenTask = openProject?.let { open -> { id -> tap(); open(id) } }
                )
            }
            if (openProject != null) {
                ActivityTabs(listOf(stringResource(R.string.feed_recent),
                    stringResource(R.string.feed_pending, decisions.size), stringResource(R.string.feed_thoughts)), tab, ::select)
            }
            if (failed) Text(stringResource(R.string.mail_failed),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.error, style = MaterialTheme.typography.bodySmall)
            pages.SaveableStateProvider(tab) {
                val intro: @Composable () -> Unit = {
                    ActivityControls(service, current)
                }
                if (tab != 2 && openProject != null) {
                    val rows = if (tab == 1) decisions else remember(current.tasks, current.thoughts) { current.activities(false) }
                    ActivityRows(rows, current.tasks, tab == 1, { tap(); openProject(it) },
                        { id -> expanded = id; locate = id; select(2) }, { select(0) }, intro)
                } else {
                    ThoughtList(service, current, intro, expanded, { expanded = it }, locate, { locate = "" }, settings)
                }
            }
        }
    }
}

@Composable
private fun ActivityControls(service: LetterBox, box: Mailbox) {
    val tap = rememberActionHaptic()
    val resume = stringResource(R.string.nim_activity_resume, stringResource(R.string.nim_resume))
    val title = if (box.paused) resume else stringResource(R.string.nim_pause)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
        if (box.paused) {
            Text(stringResource(R.string.task_pause_hint), style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton({ tap(); service.pause(!box.paused) }, Modifier.fillMaxWidth()) {
            Text(title)
        }
    }
}

@Composable
private fun ThoughtList(
    service: LetterBox, box: Mailbox, intro: @Composable () -> Unit, expanded: String, expand: (String) -> Unit,
    locate: String, located: () -> Unit, settings: () -> Unit
) {
    val tap = rememberActionHaptic()
    val topics = stringArrayResource(R.array.nim_topics)
    val ordered = remember(box.thoughts) { box.thoughts.sortedByDescending { it.updated } }
    val list = rememberLazyListState()
    LaunchedEffect(locate) {
        if (locate.isNotBlank()) {
            val position = ordered.indexOfFirst { it.id == locate }
            if (position >= 0) list.scrollToItem(position + 1)
            located()
        }
    }
    LazyColumn(
        Modifier.fillMaxSize(), state = list,
        contentPadding = PaddingValues(vertical = SunaroSpace.md),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)
    ) {
        item("intro") {
            Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                intro()
                Text(stringResource(if (ordered.isEmpty()) R.string.nim_empty else R.string.nim_guide),
                    style = MaterialTheme.typography.bodyMedium)
                if (ordered.isEmpty()) {
                    Text(stringResource(R.string.nim_thought_help), style = MaterialTheme.typography.bodySmall,
                        color = LocalSunaroVisuals.current.muted)
                    TextButton({ tap(); settings() }) { Text(stringResource(R.string.mail_settings)) }
                }
                if (box.reduced.isNotEmpty()) {
                    Text(stringResource(R.string.nim_preference, box.reduced.mapNotNull { topics.getOrNull(it) }.joinToString()))
                    TextButton({ tap(); service.feedback("", Feedback.RESET) }) { Text(stringResource(R.string.nim_restore)) }
                }
            }
        }
        items(ordered, key = { it.id }) { item ->
            ThoughtCard(item, box, expanded == item.id, {
                tap()
                expand(if (expanded == item.id) "" else item.id)
            }) { action -> tap(); service.feedback(item.id, action) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThoughtCard(
    item: Thought, box: Mailbox, show: Boolean, toggle: () -> Unit, feedback: (Feedback) -> Unit
) {
    val topics = stringArrayResource(R.array.nim_topics)
    val stages = stringArrayResource(R.array.nim_stages)
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    val colors = MaterialTheme.colorScheme
    var forget by remember(item.id) { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = LocalSunaroVisuals.current.materials.card) {
        Column(Modifier.padding(SunaroSpace.lg), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            Column(Modifier.fillMaxWidth().clickable(
                role = Role.Button, onClickLabel = stringResource(
                    if (show) R.string.nim_thought_collapse else R.string.nim_thought_expand), onClick = toggle
            ), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stages[item.stage.ordinal], Modifier.weight(1f), color = colors.primary,
                        style = MaterialTheme.typography.labelLarge)
                    SunaroIcon(if (show) SunaroIcons.ChevronDown else SunaroIcons.ChevronRight, null)
                }
                Text(item.text, maxLines = if (show) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.nim_project_state, topics[item.topic.coerceIn(0, 3)], date.format(Date(item.created))),
                    style = MaterialTheme.typography.bodySmall, color = LocalSunaroVisuals.current.muted)
            }
            if (show) {
                HairlineDivider()
                val links = box.thoughts.filter { it.id in item.linked }
                if (links.isNotEmpty()) {
                    Text(stringResource(R.string.nim_related), style = MaterialTheme.typography.labelLarge)
                    links.forEach { Text(it.text, style = MaterialTheme.typography.bodyMedium) }
                }
                if (item.answer.isNotBlank()) {
                    Text(stringResource(R.string.nim_thought_response), style = MaterialTheme.typography.labelLarge)
                    Text(item.answer)
                }
                if (item.stage == ThoughtStage.INTERRUPTED) Text(stringResource(R.string.nim_interrupted))
                if (item.pending && !box.paused) Text(stringResource(R.string.nim_when, date.format(Date(item.due))))
                if (item.stage != ThoughtStage.RESOLVED && !box.paused) {
                    Text(stringResource(R.string.nim_price), style = MaterialTheme.typography.bodySmall,
                        color = LocalSunaroVisuals.current.muted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                        FilledTonalButton({ feedback(Feedback.CONTINUE) },
                            enabled = item.stage != ThoughtStage.CONSIDERING && !item.userAsked) {
                            Text(stringResource(R.string.nim_again))
                        }
                        TextButton({ feedback(Feedback.SOLVED) }) { Text(stringResource(R.string.nim_done)) }
                        TextButton({ feedback(Feedback.LESS) }) { Text(stringResource(R.string.nim_less)) }
                    }
                }
                TextButton({ forget = true }) { Text(stringResource(R.string.nim_forget), color = colors.error) }
            }
        }
    }
    if (forget) AlertDialog(
        onDismissRequest = { forget = false },
        title = { Text(stringResource(R.string.nim_activity_forget_title)) },
        text = { Text(stringResource(R.string.nim_activity_forget_detail)) },
        confirmButton = {
            TextButton({ forget = false; feedback(Feedback.FORGET) }) {
                Text(stringResource(R.string.nim_forget), color = colors.error)
            }
        },
        dismissButton = { TextButton({ forget = false }) { Text(stringResource(R.string.action_cancel)) } }
    )
}
