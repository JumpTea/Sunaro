// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.letters.LetterPolicy
import io.sunaro.app.core.letters.NimRoutine
import io.sunaro.app.core.letters.NimRoutines
import io.sunaro.app.core.letters.RoutineSchedule
import io.sunaro.app.core.letters.RoutineStep
import io.sunaro.app.core.letters.RoutineStepKind
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoutineEditorSheet(
    routine: NimRoutine,
    hasTrust: Boolean,
    saving: Boolean,
    onDismiss: () -> Unit,
    onSave: (title: String, schedule: RoutineSchedule, steps: List<RoutineStep>, customMinute: Int?) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var title by remember(routine.id) { mutableStateOf(routine.title) }
    var schedule by remember(routine.id) { mutableStateOf(routine.schedule) }
    var selectedKinds by remember(routine.id) { mutableStateOf(routine.steps.map { it.kind }.toSet()) }
    var useCustomTime by remember(routine.id) { mutableStateOf(routine.customMinute != null) }
    var customHour by remember(routine.id) { mutableIntStateOf((routine.customMinute ?: (8 * 60 + 30)) / 60) }
    var customMin by remember(routine.id) { mutableIntStateOf((routine.customMinute ?: (8 * 60 + 30)) % 60) }

    val cleanTitle = title.trim()
    val effectiveMinute = if (schedule != RoutineSchedule.MANUAL_ONLY && useCustomTime) {
        customHour * 60 + customMin
    } else null
    val titleValid = cleanTitle.length in 1..60 && cleanTitle.none(LetterPolicy::unsafeChar) && !LetterPolicy.sensitive(cleanTitle)
    val minuteValid = effectiveMinute == null || effectiveMinute in NimRoutines.FIRST_CUSTOM_MINUTE..NimRoutines.LAST_CUSTOM_MINUTE
    val stepsValid = selectedKinds.isNotEmpty() && selectedKinds.size <= 6
    val canSave = !saving && titleValid && minuteValid && stepsValid

    SunaroSheet(uiString(R.string.ui_routine_editor_sheet_edit_routine), onDismiss, stableHeight = true) {
        if (hasTrust) {
            Surface(shape = SunaroRadius.Md, color = colors.errorContainer) {
                Text(
                    uiString(R.string.ui_routine_editor_sheet_changing_name_steps_time_invalidates),
                    Modifier.fillMaxWidth().padding(SunaroSpace.sm),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onErrorContainer
                )
            }
        }
        OutlinedTextField(
            value = title,
            onValueChange = { if (it.length <= 60) title = it },
            label = { Text(stringResource(R.string.ui_routine_editor_sheet_routine_name)) },
            singleLine = true,
            enabled = !saving,
            isError = title.isNotBlank() && !titleValid,
            modifier = Modifier.fillMaxWidth()
        )
        Text(stringResource(R.string.ui_routine_editor_sheet_schedule), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            RoutineSchedule.entries.forEach { option ->
                FilterChip(
                    selected = schedule == option,
                    enabled = !saving,
                    onClick = { schedule = option },
                    label = { Text(option.label) }
                )
            }
        }
        if (schedule != RoutineSchedule.MANUAL_ONLY) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(value = useCustomTime, enabled = !saving, role = Role.Checkbox) { useCustomTime = it },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
            ) {
                Checkbox(useCustomTime, onCheckedChange = null, enabled = !saving)
                Text(stringResource(R.string.ui_routine_editor_sheet_local_trigger_time_08_00), style = MaterialTheme.typography.bodySmall)
            }
            if (useCustomTime) {
                Text(
                    uiString(R.string.ui_routine_editor_sheet_selected_quiet_from_22_00, "%02d:%02d".format(customHour, customMin)),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                    listOf(8, 9, 10, 12, 14, 16, 18, 20, 21).forEach { h ->
                        FilterChip(
                            selected = customHour == h,
                            enabled = !saving,
                            onClick = { customHour = h },
                            label = { Text(uiString(R.string.ui_routine_editor_sheet_h, h)) }
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                    listOf(0, 15, 30, 45).forEach { m ->
                        FilterChip(
                            selected = customMin == m,
                            enabled = !saving,
                            onClick = { customMin = m },
                            label = { Text(stringResource(R.string.ui_routine_editor_sheet_02d_min).format(m)) }
                        )
                    }
                }
            }
        }
        Text(stringResource(R.string.ui_routine_editor_sheet_steps_up_6), style = MaterialTheme.typography.labelLarge)
        RoutineStepKind.entries.forEach { kind ->
            val checked = kind in selectedKinds
            val tag = when {
                kind == RoutineStepKind.READ_SMART_HOME -> uiString(R.string.ui_routine_editor_sheet_read_only_summary)
                kind.autoRunnable -> uiString(R.string.ui_routine_editor_sheet_automatic_read)
                else -> uiString(R.string.ui_routine_editor_sheet_confirm_app)
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(
                        value = checked,
                        enabled = !saving && (checked || selectedKinds.size < 6),
                        role = Role.Checkbox
                    ) { on ->
                        selectedKinds = if (on) selectedKinds + kind else selectedKinds - kind
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
            ) {
                Checkbox(checked, onCheckedChange = null, enabled = !saving && (checked || selectedKinds.size < 6))
                Column(Modifier.weight(1f)) {
                    Text(kind.label, style = MaterialTheme.typography.bodySmall)
                    Text(tag, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
            }
        }
        if (!stepsValid) {
            Text(stringResource(R.string.ui_routine_editor_sheet_choose_1_6_steps), style = MaterialTheme.typography.bodySmall, color = colors.error)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            TextButton(onClick = onDismiss, enabled = !saving) { Text(stringResource(R.string.ui_capture_sheet_cancel)) }
            Button(
                onClick = {
                    val ordered = RoutineStepKind.entries.filter { it in selectedKinds }.map {
                        RoutineStep(it, allowAutoRun = it.autoRunnable)
                    }
                    onSave(cleanTitle, schedule, ordered, effectiveMinute)
                },
                enabled = canSave
            ) { Text(stringResource(R.string.ui_routine_editor_sheet_save_changes)) }
        }
    }
}
