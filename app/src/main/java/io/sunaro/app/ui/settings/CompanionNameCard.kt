// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.appearance.AppearanceSaveState
import io.sunaro.app.core.brain.CompanionName
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.ui.panels.SettingsGroupCard
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.launch

@Composable
internal fun CompanionNameCard(vm: SunaroViewModel) {
    val name by vm.companionName.collectAsStateWithLifecycle()
    val config by vm.appearance.collectAsStateWithLifecycle()
    val tap = rememberActionHaptic()
    var editing by rememberSaveable { mutableStateOf(false) }
    SettingsGroupCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(HomePersona.SOLANO.signature(name), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.companion_current_form, (config.ring ?: config.spirit).displayName),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            TextButton(onClick = { tap(); editing = true }) {
                Text(stringResource(if (name.isBlank()) R.string.companion_choose else R.string.companion_rename))
            }
        }
        Text(stringResource(R.string.spirit_memory), style = MaterialTheme.typography.bodySmall,
            color = LocalSunaroVisuals.current.muted)
    }
    if (!editing) return
    val scope = rememberCoroutineScope()
    var draft by rememberSaveable { mutableStateOf(name) }
    var saving by remember { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    val trimmed = draft.trim()
    val valid = CompanionName.valid(trimmed)
    val changed = trimmed != name
    fun save() {
        if (!valid || !changed || saving) return
        tap()
        saving = true
        scope.launch {
            try {
                failed = !vm.renameCompanion(trimmed)
                if (!failed) editing = false
            } finally {
                saving = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!saving) editing = false },
        title = { Text(stringResource(R.string.companion_name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it; failed = false },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !saving,
                    isError = !valid || failed,
                    label = { Text(stringResource(R.string.companion_input)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                    supportingText = {
                        Text(stringResource(when {
                            CompanionName.reserved(trimmed) -> R.string.companion_reserved
                            !valid -> R.string.companion_invalid
                            failed -> R.string.companion_failed
                            else -> R.string.companion_hint
                        }), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                )
                if (valid) Text(
                    stringResource(R.string.companion_signature, HomePersona.SOLANO.signature(trimmed)),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                if (draft.isNotEmpty()) {
                    TextButton(enabled = !saving, onClick = { tap(); draft = ""; failed = false }) {
                        Text(stringResource(R.string.companion_restore))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid && !saving && changed, onClick = ::save) {
                Text(stringResource(if (failed) R.string.appearance_retry else R.string.companion_save))
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = { tap(); editing = false }) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
internal fun AppearanceSaveNotice(vm: SunaroViewModel, modifier: Modifier = Modifier) {
    val state by vm.appearanceSaveState.collectAsStateWithLifecycle()
    if (state != AppearanceSaveState.FAILED && state != AppearanceSaveState.UNREADABLE) return
    val scope = rememberCoroutineScope()
    val tap = rememberActionHaptic()
    var saving by remember { mutableStateOf(false) }
    val readable = state == AppearanceSaveState.FAILED
    SettingsGroupCard(modifier) {
        Text(stringResource(if (readable) R.string.appearance_write_failed else R.string.appearance_read_failed),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        if (readable) {
            TextButton(enabled = !saving, onClick = {
                if (!saving) {
                    tap()
                    saving = true
                    scope.launch {
                        try {
                            vm.flushAppearance()
                        } finally {
                            saving = false
                        }
                    }
                }
            }) { Text(stringResource(R.string.appearance_retry)) }
        }
    }
}
