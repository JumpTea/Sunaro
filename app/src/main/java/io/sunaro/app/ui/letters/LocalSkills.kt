// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.preferenceKey
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.settings.LocalPackLibrary
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.SunaroIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class Shortcut(val key: String, val title: String, val hint: String, val template: String = hint)

@Composable
private fun localShortcuts(vm: SunaroViewModel, includePacks: Boolean, showError: Boolean): List<Shortcut> {
    val builtIn = listOf(
        Shortcut("builtin:brief", stringResource(R.string.ui_cap_skill_brief), stringResource(R.string.ui_cap_skill_brief_desc)),
        Shortcut("builtin:mail", stringResource(R.string.ui_cap_skill_mail), stringResource(R.string.ui_cap_skill_mail_desc)),
        Shortcut("builtin:meeting", stringResource(R.string.ui_cap_skill_meeting), stringResource(R.string.ui_cap_skill_meeting_desc)),
        Shortcut("builtin:todo", stringResource(R.string.ui_cap_skill_todo), stringResource(R.string.ui_cap_skill_todo_desc)),
        Shortcut("builtin:notes", stringResource(R.string.ui_cap_skill_notes), stringResource(R.string.ui_cap_skill_notes_desc)),
        Shortcut("builtin:focus", stringResource(R.string.ui_cap_skill_focus), stringResource(R.string.ui_cap_skill_focus_desc))
    )
    if (!includePacks) return builtIn
    val library by produceState<Result<List<Shortcut>>?>(null, vm) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                LocalPackLibrary(vm.core.cards, vm.core.store).readSkills().map {
                    Shortcut(it.preferenceKey(), it.name, it.description, it.promptTemplate)
                }
            }
        }
    }
    if (showError && library?.isFailure == true)
        HubHint(stringResource(R.string.ui_local_card_pack_panel_cannot_read_local_skill_descriptions))
    return builtIn + library?.getOrNull().orEmpty()
}

@Composable
internal fun SkillLibrary(vm: SunaroViewModel, canStart: Boolean, edit: (String) -> Unit) {
    val store = vm.core.behavior
    val prefs by store.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Shortcut?>(null) }
    HubHint(stringResource(R.string.ui_cap_skill_info))
    if (failed) Text(stringResource(R.string.ui_cap_unsaved), color = MaterialTheme.colorScheme.error)
    localShortcuts(vm, true, true).forEach { shortcut ->
        val enabled = shortcut.key in prefs.skills
        CapabilityRow(SunaroIcons.Sparkle, shortcut.title, shortcut.hint,
            if (shortcut.key.startsWith("pack:")) stringResource(R.string.ui_cap_skill_imported) else null,
            stringResource(if (enabled) R.string.ui_cap_skill_on else R.string.ui_cap_skill_enable),
            enabled = !saving, open = { preview = shortcut }) {
            saving = true
            scope.launch {
                failed = !withContext(Dispatchers.IO) { store.update { it.toggle(shortcut.key) } }
                saving = false
            }
        }
    }
    preview?.let { SkillPreview(it, canStart && it.key in prefs.skills, { preview = null }, edit) }
}

@Composable
internal fun SkillShortcuts(vm: SunaroViewModel, edit: (String) -> Unit) {
    val prefs by vm.core.behavior.state.collectAsStateWithLifecycle()
    if (prefs.skills.isEmpty()) return
    val items = localShortcuts(vm, prefs.skills.any { it.startsWith("pack:") }, false)
        .filter { it.key in prefs.skills }
    var preview by remember { mutableStateOf<Shortcut?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach { item ->
            SuggestionChip({ preview = item }, label = { Text(item.title) })
        }
    }
    preview?.takeIf { it in items }?.let { SkillPreview(it, true, { preview = null }, edit) }
}

@Composable
private fun SkillPreview(item: Shortcut, allowed: Boolean, close: () -> Unit, edit: (String) -> Unit) {
    var text by remember(item) { mutableStateOf(item.template) }
    SunaroSheet(item.title, close) {
        HubHint(stringResource(R.string.ui_cap_skill_info))
        OutlinedTextField(text, { if (it.length <= 2000) text = it }, Modifier.fillMaxWidth(),
            minLines = 3, maxLines = 10)
        if (text.length > 600) HubHint(stringResource(R.string.draft_too_long, text.length - 600))
        Button({ close(); edit(text) }, enabled = allowed && text.isNotBlank() && text.length <= 600) {
            Text(stringResource(R.string.ui_cap_try))
        }
    }
}
