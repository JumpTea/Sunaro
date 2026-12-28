// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val shortDate get() = DateTimeFormatter.ofPattern(uiString(R.string.ui_errand_card_mmm_d_hh_mm), Locale.getDefault())
private val fullDate get() = DateTimeFormatter.ofPattern(uiString(R.string.ui_errand_card_mmm_d_uuuu_hh_mm), Locale.getDefault())

internal fun errandTime(at: Long): String {
    val zone = ZoneId.systemDefault()
    val instant = Instant.ofEpochMilli(at).atZone(zone)
    return instant.format(if (instant.year == java.time.Year.now(zone).value) shortDate else fullDate)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ErrandCard(board: TaskBoard, task: AgentTaskState, paused: Boolean, details: (() -> Unit)? = null) {
    val ink = LocalSunaroVisuals.current.materials
    val colors = MaterialTheme.colorScheme
    val list = task.kind == TaskKind.CHECKLIST
    val oneOff = task.repeatDays == 0
    val tap = rememberActionHaptic()
    val scope = rememberCoroutineScope()
    var saving by remember(task.id) { mutableStateOf(false) }
    var failed by remember(task.version) { mutableStateOf(false) }
    val enabled = !paused && !saving
    fun perform(action: suspend () -> Boolean) {
        if (!enabled) return
        tap()
        saving = true
        scope.launch {
            try {
                failed = !withContext(Dispatchers.IO) { action() }
            } finally {
                saving = false
            }
        }
    }

    val finished = task.phase == TaskPhase.DONE && task.latestReportAt > 0L
    val heading = when {
        task.phase == TaskPhase.PAUSED -> stringResource(R.string.nim_remind_paused)
        task.runnable -> stringResource(R.string.nim_remind_scheduled, errandTime(task.due))
        task.handled -> stringResource(R.string.nim_remind_handled)
        finished && list -> stringResource(R.string.nim_list_saved)
        finished -> stringResource(R.string.nim_remind_received)
        else -> stringResource(R.string.task_details)
    }
    Surface(Modifier.fillMaxWidth().padding(horizontal = SunaroSpace.sm), color = ink.card,
        shape = SunaroRadius.Lg, border = BorderStroke(.5.dp, ink.hairline)) {
        Column(Modifier.padding(SunaroSpace.lg), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            Row(Modifier.fillMaxWidth().clip(SunaroRadius.Md)
                .then(if (details != null) Modifier.clickable(onClick = details, role = Role.Button) else Modifier)
                .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                Box(Modifier.size(34.dp).background(colors.secondary.copy(alpha = .12f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    SunaroIcon(if (list) SunaroIcons.Note else SunaroIcons.Bell, null, size = SunaroSpace.xl)
                }
                Text(heading, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
                if (details != null) SunaroIcon(SunaroIcons.ChevronRight, stringResource(R.string.task_details), size = SunaroSpace.lg)
            }
            if (list && finished && oneOff) {
                CheckItems(task, enabled) { perform { board.act(task, ErrandAction.Toggle(it)) } }
            } else {
                Text(if (list && task.output.isNotBlank()) task.output else task.goal,
                    style = MaterialTheme.typography.titleMedium, color = colors.onSurface,
                    textDecoration = if (task.handled) TextDecoration.LineThrough else TextDecoration.None)
            }
            if (!paused) FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                when {
                    task.runnable -> FilledTonalButton({
                        perform { board.update(task, TaskEvent.PAUSED) }
                    }, enabled = enabled) { Text(stringResource(R.string.nim_remind_cancel)) }
                    task.phase == TaskPhase.PAUSED -> FilledTonalButton({
                        perform { board.update(task, TaskEvent.RESUMED) }
                    }, enabled = enabled) { Text(stringResource(R.string.nim_remind_resume)) }
                    finished && list && oneOff && !task.handled -> {
                        val scheduled = task.checklistCheckAt > 0L
                        FilledTonalButton({
                            perform { board.act(task, if (scheduled) ErrandAction.StopCheck else ErrandAction.CheckLater) }
                        }, enabled = enabled) {
                            SunaroIcon(SunaroIcons.Bell, null, size = SunaroSpace.lg)
                            Spacer(Modifier.width(SunaroSpace.sm))
                            Text(stringResource(if (scheduled) R.string.nim_stop_check else R.string.nim_check_later))
                        }
                    }
                    finished && !list && oneOff -> {
                        Button({
                            perform { board.act(task, if (task.handled) ErrandAction.Undo else ErrandAction.Done) }
                        }, enabled = enabled, colors = ButtonDefaults.buttonColors(
                            containerColor = ink.ink, contentColor = ink.onInk)) {
                            SunaroIcon(if (task.handled) SunaroIcons.Undo else SunaroIcons.Check, null, size = SunaroSpace.lg)
                            Spacer(Modifier.width(SunaroSpace.xs))
                            Text(stringResource(if (task.handled) R.string.nim_remind_undo else R.string.nim_remind_handled))
                        }
                        if (!task.handled) FilledTonalButton({
                            perform { board.act(task, ErrandAction.Later) }
                        }, enabled = enabled) { Text(stringResource(R.string.nim_remind_later)) }
                    }
                }
            }
            if (failed) Text(stringResource(R.string.nim_remind_failed),
                style = MaterialTheme.typography.bodySmall, color = colors.error)
        }
    }
}

@Composable
private fun CheckItems(task: AgentTaskState, enabled: Boolean, toggle: (Int) -> Unit) {
    val items = remember(task.goal) { DraftProtocol.pendingItems(task.goal) }
    var more by remember(task.id) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    if (items.isEmpty()) {
        Text(stringResource(R.string.task_nothing))
        return
    }
    val validChecked = task.checked.filter { it in items.indices }.toSet()
    Text(stringResource(R.string.nim_list_item_count, validChecked.size, items.size),
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    LinearProgressIndicator(progress = { (validChecked.size.toFloat() / items.size).coerceIn(0f, 1f) },
        Modifier.fillMaxWidth())
    items.take(if (more) items.size else 6).forEachIndexed { index, text ->
        val checked = index in validChecked
        Row(Modifier.fillMaxWidth().clip(SunaroRadius.Md)
            .toggleable(checked, enabled, Role.Checkbox) { toggle(index) }
            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
            Checkbox(checked, onCheckedChange = null, enabled = enabled)
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                color = if (checked) colors.onSurfaceVariant else colors.onSurface,
                textDecoration = if (checked) TextDecoration.LineThrough else TextDecoration.None)
        }
    }
    if (items.size > 6) TextButton({ more = !more }) {
        Text(if (more) stringResource(R.string.nim_list_less)
            else stringResource(R.string.nim_list_more, items.size))
    }
}
