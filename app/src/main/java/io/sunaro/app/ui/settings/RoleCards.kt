// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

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
                error = "无法读取角色卡。请选 8 MB 以内的 JSON 或 PNG 角色卡，检查名称是否保留，以及是否有人物描述。"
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
                .onFailure { error = "无法打开文件选择器" }
        }, enabled = !busy) { Text(if (busy) "正在读取…" else "导入角色卡") }
    }
    LocalCardPackPanel(vm, cards, current?.id, enabled = !busy && pending == null)
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    pending?.let { draft ->
        AlertDialog(onDismissRequest = { if (!busy) pending = null },
            title = { Text(draft.name) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("仅导入人物设定、开场白和可选头像。聊天和语音会把设定及本卡偏好发给你选择的模型。卡片不能自行调用工具。",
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
                        if (added == null) error = "未导入。请检查名称是否重复或保留、卡片是否已达 32 张，以及本机存储。"
                        else {
                            error = null
                            pending = null
                            vm.selectPersona(HomePersona.CARD, added.id)
                        }
                    } finally { busy = false }
                }
            }) { Text("导入并使用") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { pending = null; error = null }) { Text("取消") } })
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
                saved = if (ok) "已保存" else "保存失败，请重试"
            } finally { saving = false }
        }
    }
    ModelDisclosure("角色设定与专属记忆", SunaroIcons.Memory, open) { open = it }
    if (!open) return
    Text(card.character, style = MaterialTheme.typography.bodyMedium)
    val settings by vm.settings.collectAsStateWithLifecycle()
    val destination = if (vm.core.brain.usesAccountForChat()) io.sunaro.app.core.letters.LetterTarget.ACCOUNT
        else io.sunaro.app.core.letters.LetterTarget.api(settings.brain)?.id.orEmpty()
    ProfileEntitySwitch(vm.core.profileBase, io.sunaro.app.core.profile.ProfileSurface.CHARACTER_CARD,
        card.name, card.id, card.profileFingerprint(destination))
    Text("偏好仅用于本卡的普通对话和语音。临时对话不读取或保存偏好。", style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(draft, { if (it.length <= WhaleMemory.LIMIT) { draft = it; saved = null } },
        Modifier.fillMaxWidth(), minLines = 2, maxLines = 5, label = { Text("只告诉${card.name}") },
        supportingText = { Text("${draft.length} / ${WhaleMemory.LIMIT}") })
    ModelButton(stringResource(R.string.whale_memory_save), SunaroIcons.Check,
        enabled = !saving && draft.trim() != card.note) { change(draft) }
    saved?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    TextButton(onClick = { confirm = true }, enabled = !saving) {
        Text("删除这张角色卡", color = MaterialTheme.colorScheme.error)
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("删除「${card.name}」？") },
        text = { Text("将一并删除这张卡的头像、专属记忆和所有对话。此操作无法撤销。") },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } },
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
                vm.showBanner(if (ok) "已删除角色卡和相关记录" else "删除未完成，请重试")
            }
        }) { Text("删除", color = MaterialTheme.colorScheme.error) } })
}
