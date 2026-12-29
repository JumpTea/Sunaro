// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import io.sunaro.app.uiString
import android.content.ContentResolver
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.sunaro.app.R
import io.sunaro.app.core.brain.*
import io.sunaro.app.ui.onboarding.ModelButton
import io.sunaro.app.ui.onboarding.ModelDisclosure
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.selectPersona
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AvatarPicker(vm: SunaroViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val cards by vm.core.cards.entries.collectAsStateWithLifecycle()
    val current = cards.find { it.id == settings.cardId }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<CardDraft?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            error = null
            try {
                pending = withContext(Dispatchers.IO) {
                    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                    val resolver = context.contentResolver
                    val bytes = requireNotNull(resolver.openInputStream(uri)).use(CardImport::read)
                    val draft = CardImport.parse(bytes)
                    if (CardImport.isPng(bytes)) draft.copy(thumbnail = Portraits.cardImage(bytes)) else draft
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = uiString(R.string.ui_role_cards_choose_json_png_card_up)
            } finally { busy = false }
        }
    }
    AppearanceSaveNotice(vm)
    PersonaCards(vm, settings.persona)
    for (card in cards) key(card.id) {
        val selected = card == current
        val image by produceState<android.graphics.Bitmap?>(null, card.thumbnail) {
            value = withContext(Dispatchers.IO) { Portraits.cardBitmap(card.thumbnail) }
        }
        Row(Modifier.fillMaxWidth().clip(SunaroRadius.Lg)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else LocalSunaroVisuals.current.materials.chrome)
            .selectable(selected, enabled = !busy, role = Role.RadioButton) { vm.selectPersona(HomePersona.CARD, card.id) }
            .heightIn(min = 56.dp).padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val photo = image
            if (photo == null) SunaroIcon(SunaroIcons.Chat, null, size = 28.dp)
            else Image(photo.asImageBitmap(), null, Modifier.size(34.dp).clip(CircleShape))
            Text(card.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall)
            if (selected) SunaroIcon(SunaroIcons.Check, null)
        }
    }
    NativeProfileOptions(vm) {
        OutlinedButton(onClick = {
            runCatching { picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "image/png")) }
                .onFailure { error = uiString(R.string.ui_role_cards_cannot_open_file_picker) }
        }, enabled = !busy) { Text(if (busy) uiString(R.string.ui_role_cards_reading) else uiString(R.string.ui_role_cards_import_character_card)) }
    }
    LocalCardPackPanel(vm, cards, current?.id, enabled = !busy && pending == null)
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    pending?.let { draft ->
        AlertDialog(onDismissRequest = { if (!busy) pending = null },
            title = { Text(draft.name) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.ui_role_cards_imports_character_settings_greeting_optional),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(draft.character)
                    if (draft.greeting.isNotBlank()) Text(draft.greeting, style = MaterialTheme.typography.bodyMedium)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        val added = withContext(Dispatchers.IO) { vm.core.cards.add(draft) }
                        if (added == null) error = uiString(R.string.ui_role_cards_import_failed_check_duplicate_reserved)
                        else {
                            error = null
                            pending = null
                            vm.selectPersona(HomePersona.CARD, added.id)
                        }
                    } finally { busy = false }
                }
            }) { Text(stringResource(R.string.ui_role_cards_import_use)) } },
            dismissButton = { TextButton(enabled = !busy, onClick = { pending = null; error = null }) { Text(stringResource(R.string.ui_local_card_pack_panel_cancel)) } })
    }
    HorizontalDivider()
    when (settings.persona) {
        HomePersona.DEFAULT, HomePersona.NATIVE -> AiOptions(vm, settings.persona)
        HomePersona.WHALE -> WhaleOptions(vm)
        HomePersona.CARD -> current?.let { key(it.id) { CardPreferences(vm, it) } }
    }
    if (settings.persona.isolated) FlowRow { PortraitOptions(vm, settings.persona) }
    Text(stringResource(R.string.portrait_local), style = MaterialTheme.typography.bodySmall, color = lensSecondary())
}

@Composable
private fun CardPreferences(vm: SunaroViewModel, card: CharacterCard) {
    var open by remember { mutableStateOf(false) }
    var draft by remember(card.note) { mutableStateOf(card.note) }
    var saved by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun change(note: String) {
        saving = true
        scope.launch {
            try {
                val ok = withContext(Dispatchers.IO) { vm.core.cards.change(card, note) }
                saved = if (ok) uiString(R.string.ui_role_cards_saved) else uiString(R.string.ui_role_cards_save_failed_retry)
            } finally { saving = false }
        }
    }
    ModelDisclosure(uiString(R.string.ui_role_cards_character_settings_memory), SunaroIcons.Memory, open) { open = it }
    if (!open) return
    Text(card.character, style = MaterialTheme.typography.bodyMedium)
    val settings by vm.settings.collectAsStateWithLifecycle()
    val destination = if (vm.core.brain.usesAccountForHome()) io.sunaro.app.core.letters.LetterTarget.ACCOUNT
        else io.sunaro.app.core.letters.LetterTarget.api(settings.brain)?.id.orEmpty()
    ProfileEntitySwitch(vm.core.profileBase, io.sunaro.app.core.profile.ProfileSurface.CHARACTER_CARD,
        card.name, card.id, card.profileFingerprint(destination))
    Text(stringResource(R.string.ui_role_cards_preferences_apply_only_regular_chats), style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(draft, { if (it.length <= WhaleMemory.LIMIT) { draft = it; saved = null } },
        Modifier.fillMaxWidth(), minLines = 2, maxLines = 5, label = { Text(uiString(R.string.ui_role_cards_tell_only, card.name)) },
        supportingText = { Text("${draft.length} / ${WhaleMemory.LIMIT}") })
    ModelButton(stringResource(R.string.whale_memory_save), SunaroIcons.Check,
        enabled = !saving && draft.trim() != card.note) { change(draft) }
    saved?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    TextButton(onClick = { confirm = true }, enabled = !saving) {
        Text(stringResource(R.string.ui_role_cards_delete_character_card), color = MaterialTheme.colorScheme.error)
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(uiString(R.string.ui_role_cards_delete, card.name)) },
        text = { Text(stringResource(R.string.ui_role_cards_permanently_deletes_avatar_private_memory)) },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.ui_local_card_pack_panel_cancel)) } },
        confirmButton = { TextButton(onClick = {
            confirm = false
            vm.core.voiceLive.stopSession()
            vm.viewModelScope.launch {
                val ids = vm.core.sessions.sessionsFor(io.sunaro.app.core.session.SessionScope.CARD, card.id).map { it.id }
                val ok = withContext(Dispatchers.IO) {
                    vm.core.conversation.selectPersona(HomePersona.DEFAULT) {
                        vm.core.settings.update { it.copy(persona = HomePersona.DEFAULT, cardId = "") }
                    } && vm.core.conversation.removeCard(card)
                }
                if (ok) ids.forEach(vm.homeDrafts::discard)
                vm.showBanner(if (ok) uiString(R.string.ui_role_cards_character_records_deleted) else uiString(R.string.ui_role_cards_deletion_incomplete_retry))
            }
        }) { Text(stringResource(R.string.ui_role_cards_delete_2), color = MaterialTheme.colorScheme.error) } })
}
