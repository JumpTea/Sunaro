// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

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
            work("无法导入。请选择 1 MB 以内、版本和校验和正确的本地 JSON 卡包。") {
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
            if (payload == null) notice = "导出已中断，请重新选择内容。"
            else work("未能写入卡包，请检查保存位置。") {
                withContext(Dispatchers.IO) {
                    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                    requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(payload.toByteArray()) }
                }
                notice = "已导出本地卡包。"
            }
        }
    }

    ModelDisclosure("角色卡包导入/导出", SunaroIcons.Chat, open, enabled = enabled && !busy) { open = it }
    if (!open) return
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            try {
                picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            } catch (_: RuntimeException) {
                notice = "无法打开文件选择器。"
            }
        }, enabled = enabled && !busy, contentPadding = profilePillPadding) { Text("导入本地卡包") }
        FilledTonalButton(onClick = {
            work("无法读取本机技能描述。") {
                skills = withContext(Dispatchers.IO) { library.readSkills() }
                if (cards.isEmpty() && skills.isEmpty()) notice = "还没有可导出的自定义角色或技能描述。"
                else exporting = true
            }
        }, enabled = enabled && !busy, contentPadding = profilePillPadding) { Text("导出本地卡包") }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

    val pending = incoming
    if (pending == null && !exporting) return
    val pack = pending ?: LocalCardPack(packName = "Sunaro 本地卡包", cards = cards, skills = skills)
    PackReview(pack, importing = pending != null, cards, skills, currentId,
        dismiss = { incoming = null; exporting = false },
        confirm = { selected ->
            if (busy || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@PackReview
            if (pending != null) {
                incoming = null
                val failed = "未能全部导入。请检查同名条目、32 项上限和存储，重试时会跳过已保存的内容。"
                work(failed) {
                    val ok = withContext(Dispatchers.IO) { library.addReviewed(selected) }
                    notice = if (ok) "已导入 " + selected.cards.size + " 张角色卡和 " +
                        selected.skills.size + " 条技能描述，当前 AI 保持不变。" else failed
                }
            } else {
                exporting = false
                work("无法导出。请检查所选内容大小和文件选择器。") {
                    val raw = withContext(Dispatchers.Default) {
                        LocalCardPackArchive.export(selected.packName, selected.cards, selected.skills)
                    }
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        outgoing = raw
                        creator.launch("Sunaro-cards.json")
                    } else notice = "导出已中断，请重试。"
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
        title = { Text(if (importing) "导入本地卡包" else "导出本地卡包") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (importing) "仅导入本地角色与技能描述，不授予任何工具或自动执行权限"
                    else "导出所选角色设定、开场白和技能描述。文件为明文 JSON，不包含头像、记忆或模型配置。",
                    style = MaterialTheme.typography.bodyMedium)
                if (overLimit) Text("角色卡和技能描述各限 32 项，请减少选择。", color = MaterialTheme.colorScheme.error)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Text(pack.packName, style = MaterialTheme.typography.titleSmall)
                    if (importing) Text("同名条目将跳过。以后主动使用角色时，设定会发给所选模型。",
                        style = MaterialTheme.typography.bodySmall)
                    for (card in pack.cards) {
                        PackChoice("角色 · " + card.name, card in availableCards, card in chosenCards,
                            listOf(card.character, card.greeting).filter(String::isNotBlank).joinToString("\n")) {
                            chosenCards = if (it) chosenCards + card else chosenCards - card
                        }
                    }
                    for (skill in pack.skills) {
                        PackChoice("技能描述 · " + skill.name, skill in availableSkills, skill in chosenSkills,
                            listOf(skill.description, skill.promptTemplate).filter(String::isNotBlank).joinToString("\n")) {
                            chosenSkills = if (it) chosenSkills + skill else chosenSkills - skill
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
        confirmButton = {
            FilledTonalButton(
                enabled = !overLimit && (chosenCards.isNotEmpty() || chosenSkills.isNotEmpty()),
                onClick = { confirm(pack.copy(cards = pack.cards.filter { it in chosenCards },
                    skills = pack.skills.filter { it in chosenSkills })) }
            ) { Text(if (importing) "确认导入" else "选择保存位置") }
        }
    )
}

@Composable
private fun PackChoice(label: String, enabled: Boolean, checked: Boolean, body: String, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled, Role.Checkbox, change),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.padding(10.dp))
        Text(if (enabled) label else "$label（同名）", style = MaterialTheme.typography.titleSmall)
    }
    if (checked) Text(body, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 10.dp))
}
