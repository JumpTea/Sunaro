// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.letters.NimPreference
import io.sunaro.app.ui.panels.HairlineDivider
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.core.brain.ReplyPreferences
import io.sunaro.app.ui.panels.SettingsGroupCard
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun BehaviorAndMemorySection(vm: SunaroViewModel, startWithNim: Boolean, editProfile: () -> Unit) {
    val service = vm.core.letters
    val box by service.state.collectAsStateWithLifecycle()
    val profile by vm.core.profileBase.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val account by vm.core.deepSeekChat.signedIn.collectAsStateWithLifecycle()
    val mode by vm.brainMode.collectAsStateWithLifecycle()
    val target = remember(settings.brain, account, mode) { service.target() }
    val grant = settings.letters
    val prefs by vm.core.behavior.state.collectAsStateWithLifecycle()
    var nim by remember { mutableStateOf(startWithNim) }
    val active = !box.paused && grant.destination == target?.id && box.memory.active(grant)
    val linked = grant.crossLookup && (!box.memory.active(grant) || box.memory.shareHome && box.memory.shareWithHome)
    val summary = MemorySummaryBuilder.build(profile, if (active) box.memory else PartnerMemory(),
        grant, prefs.home, nim, linked && settings.access.shares("MAIN"))
    val scope = rememberCoroutineScope()
    var failed by remember(nim, box.memory) { mutableStateOf(false) }
    SettingsGroupCard {
        ToggleRow(stringResource(R.string.ui_cap_cross_lookup), linked, { enabled ->
            scope.launch { failed = !service.setCrossLookup(enabled) }
        }, subtitle = stringResource(R.string.ui_cap_cross_info))
        if (!settings.access.shares("MAIN")) Text(stringResource(R.string.nim_memory_off))
        fun updateReplies(edit: (ReplyPreferences) -> ReplyPreferences) {
            scope.launch {
                failed = !withContext(Dispatchers.IO) {
                    vm.core.behavior.update { it.copy(replies = edit(it.replies)) }
                }
            }
        }
        ToggleRow(stringResource(R.string.np_auto), prefs.replies.enabled, { enabled ->
            updateReplies { ReplyPreferences(enabled = enabled) }
        }, subtitle = stringResource(R.string.ui_cap_home_learning))
        val labels = androidx.compose.ui.res.stringArrayResource(R.array.home_expression_labels)
        prefs.replies.learned.forEach { item ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(labels[item.ordinal], Modifier.weight(1f))
                TextButton({ updateReplies { it.copy(learned = it.learned - item) } }) {
                    Text(stringResource(R.string.ui_cap_forget))
                }
            }
        }
    }
    SettingsGroupCard {
        Text(stringResource(R.string.ui_cap_behavior), style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth().selectableGroup()
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .06f), SunaroRadius.Md).padding(3.dp)) {
            SegmentTabButton(stringResource(R.string.ui_cap_home_ai), !nim, { nim = false }, Modifier.weight(1f))
            SegmentTabButton(stringResource(R.string.ui_cap_nim), nim, { nim = true }, Modifier.weight(1f))
        }
        if (nim) {
            Text(stringResource(R.string.ui_cap_guide_example), style = MaterialTheme.typography.bodySmall)
            if (box.paused) Text(stringResource(R.string.task_pause_hint))
            else NimPreference(service, box, grant, target)
        } else HomeStyleEditor(vm.core.behavior, prefs.home)
    }
    SettingsGroupCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SunaroIcon(SunaroIcons.Memory, null, size = 18.dp)
            Text(stringResource(R.string.ui_cap_summary), style = MaterialTheme.typography.titleMedium)
        }
        Text(stringResource(R.string.ui_cap_summary_info), style = MaterialTheme.typography.bodySmall,
            color = LocalSunaroVisuals.current.muted)
        if (summary.empty) Text(stringResource(R.string.ui_cap_empty))
        SummaryGroup(R.string.ui_cap_profile, summary.profile)
        SummaryGroup(R.string.ui_cap_style, summary.expression)
        SummaryGroup(R.string.ui_cap_collab, summary.collaboration) { text ->
            val expected = box.memory
            val item = expected.saved.singleOrNull { it.text == text && !it.suggested }
            if (item != null) TextButton({
                scope.launch {
                    failed = !service.updateMemory(expected, grant) { it.copy(saved = it.saved - item) }
                }
            }) { Text(stringResource(R.string.ui_cap_forget)) }
        }
        if (failed) Text(stringResource(R.string.nim_memory_failed), color = MaterialTheme.colorScheme.error)
        SummaryGroup(R.string.ui_cap_boundary, summary.boundaries)
        FilledTonalButton(editProfile, shape = SunaroRadius.Pill) { Text(stringResource(R.string.ui_cap_summary_edit)) }
    }
}

@Composable
private fun SummaryGroup(title: Int, values: List<String>, action: (@Composable (String) -> Unit)? = null) {
    if (values.isEmpty()) return
    HairlineDivider()
    Text(stringResource(title), style = MaterialTheme.typography.labelLarge)
    values.forEach { value ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            action?.invoke(value)
        }
    }
}

@Composable
private fun HomeStyleEditor(store: BehaviorStore, saved: HomeExpression) {
    val scope = rememberCoroutineScope()
    var draft by remember(saved) { mutableStateOf(saved) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun save(value: HomeExpression) {
        saving = true
        scope.launch {
            failed = !withContext(Dispatchers.IO) { store.update { it.copy(home = value) } }
            if (!failed) draft = store.state.value.home
            saving = false
        }
    }
    Text(stringResource(R.string.ui_cap_home_info), style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(draft.instruction, { if (it.length <= 600) draft = draft.copy(instruction = it) },
        Modifier.fillMaxWidth(), enabled = !saving, minLines = 2, maxLines = 5, shape = SunaroRadius.Md,
        label = { Text(stringResource(R.string.ui_cap_instruction)) })
    LevelSlider(R.string.ui_cap_warmth, draft.warmth, R.string.ui_cap_cool, R.string.ui_cap_warm, !saving) {
        draft = draft.copy(warmth = it)
    }
    LevelSlider(R.string.ui_cap_detail, draft.detail, R.string.ui_cap_short, R.string.ui_cap_long, !saving) {
        draft = draft.copy(detail = it)
    }
    LevelSlider(R.string.ui_cap_structure, draft.structure, R.string.ui_cap_prose, R.string.ui_cap_lists, !saving) {
        draft = draft.copy(structure = it)
    }
    if (failed) Text(stringResource(R.string.ui_cap_unsaved), color = MaterialTheme.colorScheme.error)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton({ save(draft) }, enabled = !saving && draft != saved) {
            Text(stringResource(R.string.ui_cap_save))
        }
        TextButton({ save(HomeExpression()) }, enabled = !saving && (saved != HomeExpression() || draft != saved)) {
            Text(stringResource(R.string.ui_cap_reset))
        }
    }
}

@Composable
private fun LevelSlider(title: Int, value: Int, low: Int, high: Int, enabled: Boolean, change: (Int) -> Unit) {
    val label = stringResource(title)
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            val hint = stringResource(when { value < 3 -> low; value > 3 -> high; else -> R.string.ui_cap_balanced })
            Text(stringResource(R.string.ui_cap_value, hint, value), style = MaterialTheme.typography.labelMedium)
        }
        val ink = MaterialTheme.colorScheme.onSurface
        Slider(value.toFloat(), { change(it.roundToInt()) }, Modifier.semantics { contentDescription = label },
            enabled = enabled, valueRange = 1f..5f, steps = 3,
            colors = SliderDefaults.colors(thumbColor = ink, activeTrackColor = ink,
                inactiveTrackColor = ink.copy(alpha = .12f)))
    }
}
