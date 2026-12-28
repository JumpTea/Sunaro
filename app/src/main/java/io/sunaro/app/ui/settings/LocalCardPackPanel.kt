// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.sunaro.app.core.brain.*
import io.sunaro.app.ui.onboarding.ModelDisclosure
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.SunaroIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private object OpenPack : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private object CreatePack : ActivityResultContracts.CreateDocument("application/json") {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private fun ContentResolver.readPack(uri: Uri): LocalCardPack {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val bytes = ByteArray(LocalCardPackArchive.MAX_BYTES + 1)
    var size = 0
    requireNotNull(openInputStream(uri)).use { stream ->
        while (size < bytes.size) {
            val count = stream.read(bytes, size, bytes.size - size)
            if (count == -1) break
            require(count > 0)
            size += count
        }
    }
    require(size in 1..LocalCardPackArchive.MAX_BYTES)
    return LocalCardPackArchive.import(bytes.decodeToString(0, size, throwOnInvalidSequence = true)).getOrThrow()
}

@Composable
internal fun LocalCardPackPanel(
    vm: SunaroViewModel, cards: List<CharacterCard>, currentId: String?, enabled: Boolean
) {
    val library = remember(vm) { LocalPackLibrary(vm.core.cards, vm.core.store) }
    val resolver = LocalContext.current.contentResolver
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var skills by remember { mutableStateOf(emptyList<SkillPackEntry>()) }
    var incoming by remember { mutableStateOf<LocalCardPack?>(null) }
    var exporting by remember { mutableStateOf(false) }
    // Neither the reviewed pack nor the outgoing JSON belongs in saved instance state.
    var outgoing by remember { mutableStateOf<String?>(null) }

    fun work(failure: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = null
        scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                outgoing = null
                notice = failure
            } finally {
                busy = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(OpenPack) { uri ->
        if (uri != null) {
            open = true
            work(uiString(R.string.ui_local_card_pack_panel_choose_local_json_card_pack)) {
                val pack = withContext(Dispatchers.IO) { resolver.readPack(uri) }
                if (pack.skills.isNotEmpty()) skills = withContext(Dispatchers.IO) { library.readSkills() }
                incoming = pack
            }
        }
    }
    val creator = rememberLauncherForActivityResult(CreatePack) { uri ->
        val payload = outgoing
        outgoing = null
        if (uri != null) {
            open = true
            if (payload == null) notice = uiString(R.string.ui_local_card_pack_panel_export_interrupted_choose_content_again)
            else work(uiString(R.string.ui_local_card_pack_panel_cannot_write_card_pack_check)) {
                withContext(Dispatchers.IO) {
                    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                    requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(payload.toByteArray()) }
                }
                notice = uiString(R.string.ui_local_card_pack_panel_local_card_pack_exported)
            }
        }
    }

    ModelDisclosure(uiString(R.string.ui_local_card_pack_panel_import_export_character_packs), SunaroIcons.Chat, open, enabled = enabled && !busy) { open = it }
    if (!open) return
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            try {
                picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            } catch (_: RuntimeException) {
                notice = uiString(R.string.ui_local_card_pack_panel_cannot_open_file_picker)
            }
        }, enabled = enabled && !busy, contentPadding = profilePillPadding) { Text(stringResource(R.string.ui_local_card_pack_panel_import_local_pack)) }
        FilledTonalButton(onClick = {
            work(uiString(R.string.ui_local_card_pack_panel_cannot_read_local_skill_descriptions)) {
                skills = withContext(Dispatchers.IO) { library.readSkills() }
                if (cards.isEmpty() && skills.isEmpty()) notice = uiString(R.string.ui_local_card_pack_panel_no_custom_characters_skills_export)
                else exporting = true
            }
        }, enabled = enabled && !busy, contentPadding = profilePillPadding) { Text(stringResource(R.string.ui_local_card_pack_panel_export_local_pack)) }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

    val pending = incoming
    if (pending == null && !exporting) return
    val pack = pending ?: LocalCardPack(packName = uiString(R.string.ui_local_card_pack_panel_sunaro_local_pack), cards = cards, skills = skills)
    PackReview(pack, importing = pending != null, cards, skills, currentId,
        dismiss = { incoming = null; exporting = false },
        confirm = { selected ->
            if (busy || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@PackReview
            if (pending != null) {
                incoming = null
                val failed = uiString(R.string.ui_local_card_pack_panel_partial_import_check_duplicates_32)
                work(failed) {
                    val ok = withContext(Dispatchers.IO) { library.addReviewed(selected) }
                    notice = if (ok) uiString(R.string.ui_local_card_pack_panel_imported) + selected.cards.size + uiString(R.string.ui_local_card_pack_panel_character_cards) +
                        selected.skills.size + uiString(R.string.ui_local_card_pack_panel_skill_descriptions_current_ai_unchanged) else failed
                }
            } else {
                exporting = false
                work(uiString(R.string.ui_local_card_pack_panel_export_failed_check_selection_size)) {
                    val raw = withContext(Dispatchers.Default) {
                        LocalCardPackArchive.export(selected.packName, selected.cards, selected.skills)
                    }
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        outgoing = raw
                        creator.launch("Sunaro-cards.json")
                    } else notice = uiString(R.string.ui_local_card_pack_panel_export_interrupted_retry)
                }
            }
        })
}

@Composable
private fun PackReview(
    pack: LocalCardPack, importing: Boolean, existingCards: List<CharacterCard>, existingSkills: List<SkillPackEntry>,
    currentId: String?, dismiss: () -> Unit, confirm: (LocalCardPack) -> Unit
) {
    val availableCards = remember(pack, existingCards) {
        val used = existingCards.map { normalizedLabel(it.name) }.toSet()
        pack.cards.filter { !importing || normalizedLabel(it.name) !in used }
    }
    val availableSkills = remember(pack, existingSkills) {
        val used = existingSkills.map { normalizedLabel(it.name) }.toSet()
        pack.skills.filter { !importing || normalizedLabel(it.name) !in used }
    }
    var chosenCards by remember(availableCards) {
        mutableStateOf(availableCards.filter { importing || it.id == currentId }.toSet())
    }
    var chosenSkills by remember(availableSkills) {
        mutableStateOf(if (importing) availableSkills.toSet() else emptySet())
    }
    val overLimit = importing && (existingCards.size + chosenCards.size > 32 ||
        existingSkills.size + chosenSkills.size > 32)
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (importing) uiString(R.string.ui_local_card_pack_panel_import_local_pack) else uiString(R.string.ui_local_card_pack_panel_export_local_pack)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (importing) uiString(R.string.ui_local_card_pack_panel_import_local_characters_skill_descriptions)
                    else uiString(R.string.ui_local_card_pack_panel_export_selected_characters_greetings_skills),
                    style = MaterialTheme.typography.bodyMedium)
                if (overLimit) Text(stringResource(R.string.ui_local_card_pack_panel_select_up_32_character_cards), color = MaterialTheme.colorScheme.error)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Text(pack.packName, style = MaterialTheme.typography.titleSmall)
                    if (importing) Text(stringResource(R.string.ui_local_card_pack_panel_duplicate_names_skipped_character_settings),
                        style = MaterialTheme.typography.bodySmall)
                    for (card in pack.cards) {
                        PackChoice(uiString(R.string.ui_local_card_pack_panel_character) + card.name, card in availableCards, card in chosenCards,
                            listOf(card.character, card.greeting).filter(String::isNotBlank).joinToString("\n")) {
                            chosenCards = if (it) chosenCards + card else chosenCards - card
                        }
                    }
                    for (skill in pack.skills) {
                        PackChoice(uiString(R.string.ui_local_card_pack_panel_skill) + skill.name, skill in availableSkills, skill in chosenSkills,
                            listOf(skill.description, skill.promptTemplate).filter(String::isNotBlank).joinToString("\n")) {
                            chosenSkills = if (it) chosenSkills + skill else chosenSkills - skill
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.ui_local_card_pack_panel_cancel)) } },
        confirmButton = {
            FilledTonalButton(
                enabled = !overLimit && (chosenCards.isNotEmpty() || chosenSkills.isNotEmpty()),
                onClick = { confirm(pack.copy(cards = pack.cards.filter { it in chosenCards },
                    skills = pack.skills.filter { it in chosenSkills })) }
            ) { Text(if (importing) uiString(R.string.ui_local_card_pack_panel_confirm_import) else uiString(R.string.ui_local_card_pack_panel_choose_destination)) }
        }
    )
}

@Composable
private fun PackChoice(label: String, enabled: Boolean, checked: Boolean, body: String, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled, Role.Checkbox, change),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.padding(10.dp))
        Text(if (enabled) label else uiString(R.string.ui_local_card_pack_panel_duplicate, label), style = MaterialTheme.typography.titleSmall)
    }
    if (checked) Text(body, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 10.dp))
}
