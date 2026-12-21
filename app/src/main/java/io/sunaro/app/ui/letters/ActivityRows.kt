// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.*
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.sunaro.app.ui.theme.*
import io.sunaro.app.ui.panels.PillButton
import kotlinx.coroutines.launch
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ActivityRows(
    rows: List<ActivityEntry>, tasks: List<AgentTaskState>, pending: Boolean,
    project: (String) -> Unit, thought: (String) -> Unit, recent: () -> Unit,
    intro: @Composable () -> Unit
) {
    val events = stringArrayResource(R.array.task_events)
    val stages = stringArrayResource(R.array.nim_stages)
    val date = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    val time = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val phases = stringArrayResource(R.array.task_phases)
    var count by rememberSaveable { mutableIntStateOf(12) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val tap = rememberActionHaptic()
    val keys = remember(rows) { activityKeys(rows) }
    LazyColumn(
        Modifier.fillMaxSize(), state = list,
        contentPadding = PaddingValues(vertical = SunaroSpace.md),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)
    ) {
        item("intro") { intro() }
        if (rows.isEmpty()) item("empty") {
            Column(Modifier.fillMaxWidth().padding(top = SunaroSpace.sm),
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
                if (pending) {
                    Text(stringResource(R.string.feed_clear), style = MaterialTheme.typography.titleMedium)
                    PillButton(stringResource(R.string.nim_activity_open_recent), recent, Modifier.fillMaxWidth())
                } else {
                    Text(stringResource(R.string.feed_empty), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.nim_activity_begin), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.nim_activity_local, stringResource(R.string.task_new)),
                        style = MaterialTheme.typography.bodyMedium, color = LocalSunaroVisuals.current.muted)
                    PillButton(stringResource(R.string.nim_activity_projects), { project("") },
                        Modifier.fillMaxWidth(), emphasized = true)
                }
            }
        }
        items(minOf(rows.size, count), key = { keys[it] }) { position ->
            val row = rows[position]
            val instant = Date(row.time)
            val day = date.format(instant)
            if (position == 0 || day != date.format(Date(rows[position - 1].time))) {
                Text(day, Modifier.semantics { heading() }.padding(bottom = SunaroSpace.sm),
                    style = MaterialTheme.typography.titleSmall)
            }
            val task = if (pending && row.event != null) tasks.find { it.id == row.id } else null
            val caption = task?.let { it.displayPhase(phases) }
                ?: row.event?.let { events.getOrNull(it.ordinal) }
                ?: row.stage?.let { stages.getOrNull(it.ordinal) }
                ?: ""
            val hint = when {
                task != null -> decisionHint(task)
                pending && row.stage == ThoughtStage.INTERRUPTED -> stringResource(R.string.nim_interrupted)
                pending && row.stage != null -> stringResource(R.string.nim_thought_ask)
                else -> ""
            }
            ProjectRow(
                caption = stringResource(R.string.nim_project_state, time.format(instant), caption),
                title = row.title, subtitle = hint, pending = pending,
                open = { if (row.event != null) project(row.id) else thought(row.id) }
            )
        }
        if (rows.size > count) item("more") {
            PillButton(stringResource(R.string.nim_earlier_count, stringResource(R.string.feed_more),
                rows.size - count), { count += 12 }, Modifier.fillMaxWidth(), haptic = true)
        }
        if (count > 12 && rows.size > 12) item("top") {
            TextButton({ tap(); scope.launch { list.animateScrollToItem(0) } }, Modifier.fillMaxWidth()) {
                SunaroIcon(SunaroIcons.ArrowUp, null)
                Text(stringResource(R.string.nim_earlier_top))
            }
        }
    }
}

/** Event times can coincide within a task. Keep old rows anchored as newer events arrive. */
internal fun activityKeys(rows: List<ActivityEntry>): List<String> {
    val seen = mutableMapOf<String, Int>()
    return rows.asReversed().map { row ->
        val key = if (row.event == null) "thought-${row.id}" else "task-${row.id}-${row.time}-${row.event}"
        val occurrence = seen.getOrDefault(key, 0)
        seen[key] = occurrence + 1
        "$key-$occurrence"
    }.asReversed()
}

/** Shared approval surface: one calm card, a clear "what is being asked" header, and stacked actions. */
@Composable
internal fun ApprovalCard(
    modifier: Modifier = Modifier,
    emphasized: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val visuals = LocalSunaroVisuals.current
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = SunaroRadius.Lg,
        color = visuals.materials.card,
        contentColor = colors.onSurface,
        border = if (emphasized) BorderStroke(1.dp, colors.primary.copy(alpha = 0.36f))
            else BorderStroke(0.5.dp, visuals.materials.hairline)
    ) {
        Column(
            Modifier.padding(SunaroSpace.lg),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.md),
            content = content
        )
    }
}

@Composable
internal fun ApprovalHeader(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    eyebrow: String? = null,
    subtitle: String? = null
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(28.dp).background(colors.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                SunaroIcon(icon, null, tint = colors.onPrimaryContainer, size = 18.dp)
            }
            if (eyebrow.isNullOrBlank()) Text(
                title,
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium
            ) else Text(
                eyebrow,
                style = MaterialTheme.typography.labelLarge,
                color = colors.primary
            )
        }
        if (!eyebrow.isNullOrBlank()) Text(
            title,
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium
        )
        if (!subtitle.isNullOrBlank()) Text(
            subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant
        )
    }
}

@Composable
internal fun ApprovalNote(
    icon: ImageVector,
    text: String,
    modifier: Modifier = Modifier,
    tone: Color = MaterialTheme.colorScheme.onSurface
) {
    val visuals = LocalSunaroVisuals.current
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = SunaroRadius.Md,
        color = visuals.materials.chrome,
        contentColor = colors.onSurface
    ) {
        Row(
            Modifier.padding(SunaroSpace.md),
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
            verticalAlignment = Alignment.Top
        ) {
            SunaroIcon(icon, null, Modifier.padding(top = 2.dp), tint = colors.primary, size = 18.dp)
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = tone)
        }
    }
}

@Composable
internal fun ApprovalPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    icon: ImageVector? = null,
    haptic: Boolean = true
) {
    val visuals = LocalSunaroVisuals.current
    val m = visuals.materials
    val tap = rememberActionHaptic()
    val active = enabled && !busy
    Button(
        onClick = {
            if (!active) return@Button
            if (haptic) tap()
            onClick()
        },
        modifier = modifier.fillMaxWidth().heightIn(min = 52.dp),
        enabled = active,
        shape = SunaroRadius.Md,
        contentPadding = PaddingValues(SunaroSpace.md),
        colors = ButtonDefaults.buttonColors(
            containerColor = m.ink,
            contentColor = m.onInk,
            disabledContainerColor = if (busy) m.ink else m.chrome,
            disabledContentColor = if (busy) m.onInk else visuals.muted
        )
    ) {
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = m.onInk,
                strokeWidth = 2.dp
            )
            Spacer(Modifier.width(SunaroSpace.sm))
        } else if (icon != null) {
            SunaroIcon(icon, null, size = 18.dp)
            Spacer(Modifier.width(SunaroSpace.sm))
        }
        Text(
            text = text,
            modifier = Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.titleSmall,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
internal fun ApprovalSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    icon: ImageVector? = null,
    haptic: Boolean = true
) {
    val visuals = LocalSunaroVisuals.current
    val colors = MaterialTheme.colorScheme
    val tap = rememberActionHaptic()
    val content = if (destructive) colors.error else colors.onSurface
    val border = when {
        !enabled -> visuals.materials.hairline.copy(alpha = 0.5f)
        destructive -> colors.error.copy(alpha = 0.55f)
        else -> visuals.materials.hairline
    }
    OutlinedButton(
        onClick = {
            if (!enabled) return@OutlinedButton
            if (haptic) tap()
            onClick()
        },
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp),
        enabled = enabled,
        shape = SunaroRadius.Md,
        contentPadding = PaddingValues(horizontal = SunaroSpace.md, vertical = SunaroSpace.sm),
        border = BorderStroke(1.dp, border),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = content,
            disabledContentColor = visuals.muted
        )
    ) {
        if (icon != null) {
            SunaroIcon(icon, null, size = 18.dp)
            Spacer(Modifier.width(SunaroSpace.sm))
        }
        Text(
            text = text,
            modifier = Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
internal fun SearchDecision(task: AgentTaskState, enabled: Boolean, allow: (Lookup) -> Unit, decline: () -> Unit) {
    val suggested = task.proposed ?: return
    var words by remember(task.id, task.version) { mutableStateOf(suggested.words) }
    val query = suggested.copy(words = words.trim())
    val allowed = words.length <= 100 && query.allowed()
    val invalid = words.isNotBlank() && !allowed
    val site = stringResource(if (query.papers) R.string.research_arxiv else R.string.research_wiki)
    val room = Research.room(task.evidence, paired = false)
    val canAllow = enabled && room && allowed
    val colors = MaterialTheme.colorScheme
    ApprovalCard {
        ApprovalHeader(
            icon = SunaroIcons.Search,
            eyebrow = stringResource(R.string.nim_status_more),
            title = stringResource(R.string.feed_request, site)
        )
        if (task.goal.isNotBlank()) Text(
            task.goal,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant
        )
        if (task.reason.isNotBlank()) Text(task.reason, style = MaterialTheme.typography.bodyMedium)
        DraftField(
            words, stringResource(R.string.research_words), 100,
            maxLines = 100, invalid = invalid
        ) { words = it }
        if (invalid && words.length <= 100) Text(
            stringResource(R.string.research_private),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = colors.error,
            style = MaterialTheme.typography.bodySmall
        )
        ApprovalNote(
            icon = SunaroIcons.Help,
            text = stringResource(R.string.feed_consent, site)
        )
        if (!room) Text(
            stringResource(R.string.research_room),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = colors.error,
            style = MaterialTheme.typography.bodySmall
        )
        if (!enabled) Text(
            stringResource(R.string.nim_project_access),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = colors.error,
            style = MaterialTheme.typography.bodySmall
        )
        Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            ApprovalPrimaryButton(
                text = stringResource(R.string.feed_allow),
                onClick = { if (words.trim() == query.words) allow(query) },
                enabled = canAllow,
                icon = SunaroIcons.Check,
                haptic = false
            )
            ApprovalSecondaryButton(
                text = stringResource(R.string.feed_decline),
                onClick = decline,
                destructive = true,
                icon = SunaroIcons.Pause,
                haptic = false
            )
        }
    }
}
