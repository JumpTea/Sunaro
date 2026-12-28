// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import io.sunaro.app.uiString
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.brain.*
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.selectPersona
import io.sunaro.app.ui.home.ProfilePortrait
import io.sunaro.app.ui.home.ModelPortrait
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun NativeProfileOptions(vm: SunaroViewModel, importCard: @Composable () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val service = vm.core.nativeProfiles
    val snapshot by service.book.collectAsStateWithLifecycle()
    val book = snapshot
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    LaunchedEffect(service) {
        service.load()
        failed = service.book.value == null
    }
    if (failed) Text(stringResource(R.string.np_failed), color = MaterialTheme.colorScheme.error)
    if (book != null) for (profile in book.items) key(profile.id) {
        val selected = settings.persona == HomePersona.NATIVE && book.active == profile.id
        Surface(
            onClick = {
                scope.launch {
                    failed = !service.update(book) { it.select(profile.id) }
                    if (!failed) vm.selectPersona(HomePersona.NATIVE)
                }
            },
            shape = SunaroRadius.Lg,
            color = if (selected) MaterialTheme.colorScheme.primaryContainer else LocalSunaroVisuals.current.materials.chrome
        ) {
            Row(Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(SunaroSpace.md),
                horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md), verticalAlignment = Alignment.CenterVertically) {
                ProfilePortrait(profile, Modifier.size(34.dp))
                Column(Modifier.weight(1f)) {
                    Text(profile.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                    Text(profile.target?.label.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall, color = lensSecondary())
                }
                if (selected) SunaroIcon(SunaroIcons.Check, stringResource(R.string.np_active))
            }
        }
        ProfileEntitySwitch(vm.core.profileBase, io.sunaro.app.core.profile.ProfileSurface.NATIVE_EXTRA,
            profile.name, profile.id, profile.profileFingerprint())
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        FilledTonalButton({ adding = true }, enabled = book != null) {
            SunaroIcon(SunaroIcons.Plus, null, size = 18.dp)
            Text(stringResource(R.string.np_add))
        }
        importCard()
    }
    if (adding && book != null) AddAiDialog(vm, book) { adding = false }
}

@Composable
private fun AddAiDialog(vm: SunaroViewModel, book: NativeBook, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    // Credentials never go into saved instance state.
    var secret by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val config = BrainConfig(url.trim(), model.trim())
    val brand = remember(config) { ModelBrand.resolve(config) }
    val label = name.trim().ifEmpty { brand.label }
    val duplicate = book.items.any { normalizedLabel(it.name) == normalizedLabel(label) }
    AlertDialog(onDismissRequest = { if (!busy) close() }, modifier = Modifier.imePadding(),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                ModelPortrait(brand, Modifier.size(32.dp))
                Text(stringResource(R.string.np_add))
            }
        }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                Text(stringResource(R.string.np_new), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(url, { url = it.take(2048); failed = false }, singleLine = true,
                    label = { Text(stringResource(R.string.np_url)) }, placeholder = { Text("https://example.org/v1") })
                OutlinedTextField(model, { model = it.take(256); failed = false }, singleLine = true,
                    label = { Text(stringResource(R.string.np_model)) })
                OutlinedTextField(secret, { secret = it; failed = false }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), label = { Text(stringResource(R.string.np_secret)) })
                OutlinedTextField(name, { name = it.take(32); failed = false }, singleLine = true,
                    placeholder = { Text(brand.label) }, label = { Text(stringResource(R.string.ui_native_profile_options_display_name_optional)) },
                    isError = duplicate || !validLabel(label))
                if (duplicate) Text(stringResource(R.string.ui_native_profile_options_name_already_use_choose_another), color = MaterialTheme.colorScheme.error)
                if (failed) Text(stringResource(R.string.np_failed), color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = {
            TextButton({
                busy = true
                scope.launch {
                    try {
                        failed = !vm.core.nativeProfiles.create(book, label, config, secret)
                        if (!failed) {
                            vm.selectPersona(HomePersona.NATIVE)
                            close()
                        }
                    } finally { busy = false }
                }
            }, enabled = !busy && validLabel(label) && !duplicate && url.isNotBlank() && model.isNotBlank() && secret.isNotBlank()) {
                Text(stringResource(R.string.ui_native_profile_options_save_switch))
            }
        }, dismissButton = { TextButton(close, enabled = !busy) { Text(stringResource(R.string.np_cancel)) } })
}

@Composable
internal fun AiOptions(vm: SunaroViewModel, persona: HomePersona) {
    val snapshot by vm.core.nativeProfiles.book.collectAsStateWithLifecycle()
    val book = snapshot
    val profile = if (persona == HomePersona.NATIVE) book?.selected ?: return else null
    val id = profile?.id ?: NativeBook.MAIN_ID
    var rename by remember(id) { mutableStateOf(false) }
    var memory by remember(id) { mutableStateOf(false) }
    val shared = book != null && book.peers(id).size > 1
    val name = profile?.name ?: LocalSunaroVisuals.current.defaultAi.label
    Text(when {
        profile != null -> name
        name == "AI" -> uiString(R.string.ui_native_profile_options_default_ai)
        else -> uiString(R.string.ui_native_profile_options_default_ai_2, name)
    },
        style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
        OutlinedButton({ rename = true }, contentPadding = profilePillPadding) { Text(stringResource(R.string.ui_native_profile_options_rename)) }
        FilledTonalButton({ memory = true }, enabled = book != null, contentPadding = profilePillPadding) {
            Text(if (shared) uiString(R.string.ui_native_profile_options_shared_memory) else uiString(R.string.ui_native_profile_options_separate_memory))
        }
        PortraitOptions(vm, persona, profile)
    }
    if (rename) AiNameDialog(vm, profile, book) { rename = false }
    if (memory && book != null) ProfileMemoryDialog(vm, book, profile) { memory = false }
}

@Composable
private fun AiNameDialog(vm: SunaroViewModel, profile: NativeProfile?, book: NativeBook?, close: () -> Unit) {
    val ai = LocalSunaroVisuals.current.defaultAi
    val automatic = profile?.let { ModelBrand.resolve(it.config).label } ?: ai.brand.label
    val old = profile?.name ?: ai.customName
    var draft by remember { mutableStateOf(old) }
    val next = draft.trim().ifEmpty { if (profile == null) "" else automatic }
    val valid = (next.isEmpty() || validLabel(next)) && (profile == null ||
        book?.items?.none { it.id != profile.id && normalizedLabel(it.name) == normalizedLabel(next) } == true)
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { if (!saving) close() }, title = { Text(stringResource(R.string.ui_native_profile_options_ai_display_name)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(draft, { draft = it.take(32); failed = false }, singleLine = true, label = { Text(stringResource(R.string.ui_native_profile_options_display_name)) },
                placeholder = { Text(automatic) }, isError = !valid || failed,
                supportingText = { Text(when {
                    failed -> uiString(R.string.ui_native_profile_options_could_not_save_try_again)
                    !valid -> uiString(R.string.ui_native_profile_options_use_visible_characters_unique_ai)
                    else -> uiString(R.string.ui_native_profile_options_only_affects_display_new_message)
                }) })
            TextButton({ draft = ""; failed = false }) { Text(uiString(R.string.ui_native_profile_options_restore_default, automatic)) }
        }
    }, confirmButton = {
        TextButton({
            saving = true
            scope.launch {
                try {
                    failed = if (profile == null) !vm.core.aiName.save(next)
                    else book == null || !vm.core.nativeProfiles.update(book) { it.edit(profile.id, next, profile.memory) }
                    if (!failed) close()
                } finally { saving = false }
            }
        }, enabled = valid && !saving && next != old) { Text(stringResource(R.string.np_save)) }
    }, dismissButton = { TextButton(close, enabled = !saving) { Text(stringResource(R.string.np_cancel)) } })
}
