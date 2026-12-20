// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.launch
import java.util.Calendar

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ErrandSheet(
    board: TaskBoard,
    initial: NimErrand,
    notify: Boolean,
    unavailable: Boolean,
    dismiss: () -> Unit,
    done: () -> Unit
) {
    var draft by remember(initial) { mutableStateOf(initial) }
    val checklist = draft.kind == TaskKind.CHECKLIST
    val tap = rememberActionHaptic()
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val materials = LocalSunaroVisuals.current.materials
    var saving by remember { mutableStateOf(false) }
    var failed by remember(draft) { mutableStateOf(false) }
    val calendar = remember { Calendar.getInstance().apply { add(Calendar.MINUTE, 15) } }
    val context = LocalContext.current
    val due = draft.whenAt
    val now = System.currentTimeMillis()
    val expired = due != null && due <= now
    val items = remember(draft.text) { NimErrand.items(draft.text) }
    val valid = !unavailable && !saving && draft.text.isNotBlank() && draft.text.length <= 600 &&
        (checklist && items.isNotEmpty() || !checklist && due != null && !expired)
    SunaroSheet(stringResource(if (checklist) R.string.nim_quick_list else R.string.nim_quick_reminder),
        { if (!saving) dismiss() }) {
        TextField(draft.text, { draft = draft.copy(text = it) }, Modifier.fillMaxWidth(),
            enabled = !saving, shape = SunaroRadius.Md,
            placeholder = { Text(stringResource(if (checklist) R.string.nim_checklist_hint else R.string.nim_reminder_hint)) },
            minLines = if (checklist) 2 else 1, maxLines = 5, isError = draft.text.length > 600,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = materials.chrome, unfocusedContainerColor = materials.chrome,
                focusedIndicatorColor = colors.surface.copy(alpha = 0f), unfocusedIndicatorColor = colors.surface.copy(alpha = 0f)
            ))
        if (draft.text.length > 600) Text(stringResource(R.string.draft_too_long, draft.text.length - 600),
            color = colors.error, style = MaterialTheme.typography.bodySmall)
        if (checklist) {
            if (items.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs),
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                items.take(8).forEach { item ->
                    Surface(shape = SunaroRadius.Md, color = colors.secondary.copy(alpha = .12f)) {
                        Text(item, Modifier.padding(horizontal = SunaroSpace.md, vertical = SunaroSpace.sm),
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (items.size > 8) Text(stringResource(R.string.nim_list_items_left, items.size - 8))
            }
        } else {
            Text(if (due == null) stringResource(R.string.nim_due_title) else errandTime(due),
                style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                listOf(10, 30, 60).forEach { minutes ->
                    FilledTonalButton({
                        tap()
                        draft = draft.copy(whenAt = System.currentTimeMillis() + minutes * LetterPolicy.MINUTE)
                    }, enabled = !saving) {
                        Text(if (minutes == 60) stringResource(R.string.nim_due_hour, 1)
                            else stringResource(R.string.nim_due_minute, minutes))
                    }
                }
                FilledTonalButton({
                    tap()
                    draft = draft.copy(whenAt = NimErrand.tomorrowMorning(System.currentTimeMillis()))
                }, enabled = !saving) { Text(stringResource(R.string.nim_due_morning)) }
                OutlinedButton({
                    tap()
                    if (due != null) calendar.timeInMillis = due
                    val picker = DatePickerDialog(context, { _, year, month, day ->
                        TimePickerDialog(context, { _, hour, minute ->
                            calendar.set(year, month, day, hour, minute, 0)
                            calendar.set(Calendar.MILLISECOND, 0)
                            draft = draft.copy(whenAt = calendar.timeInMillis)
                        }, calendar.get(Calendar.HOUR_OF_DAY), calendar.get(Calendar.MINUTE), true).show()
                    }, calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH), calendar.get(Calendar.DAY_OF_MONTH))
                    picker.datePicker.minDate = System.currentTimeMillis()
                    picker.show()
                }, enabled = !saving) { Text(stringResource(R.string.nim_due_choose)) }
            }
            if (expired) Text(stringResource(R.string.nim_due_past), color = colors.error)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                val labels = stringArrayResource(R.array.task_repeat)
                listOf(0, 1, 7).forEachIndexed { index, days ->
                    FilterChip(selected = days == draft.repeat, enabled = !saving,
                        onClick = { tap(); draft = draft.copy(repeat = days) },
                        label = { Text(labels[index]) })
                }
            }
            Text(stringResource(if (nimNotificationsActive(notify)) R.string.nim_remind_notify else R.string.nim_remind_local),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            Text(stringResource(R.string.nim_remind_delay), style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant)
        }
        if (failed || unavailable) Text(stringResource(R.string.nim_remind_failed),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = colors.error)
        Button({
            if (!saving) {
                tap()
                val request = draft
                saving = true
                scope.launch {
                    try {
                        if (board.createErrand(request)) done() else failed = true
                    } finally {
                        saving = false
                    }
                }
            }
        }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = valid,
            colors = ButtonDefaults.buttonColors(containerColor = materials.ink, contentColor = materials.onInk)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SunaroIcon(if (checklist) SunaroIcons.Note else SunaroIcons.Bell, null, size = SunaroSpace.xl)
                Spacer(Modifier.width(SunaroSpace.sm))
                Text(stringResource(if (checklist) R.string.nim_list_start else R.string.nim_remind_confirm))
            }
        }
    }
}
