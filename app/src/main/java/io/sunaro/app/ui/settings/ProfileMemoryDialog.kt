// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.sunaro.app.R
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.LetterTarget
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.selectPersona
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.launch

@Composable
internal fun ProfileMemoryDialog(vm: SunaroViewModel, book: NativeBook, profile: NativeProfile?, close: () -> Unit) {
    val id = profile?.id ?: NativeBook.MAIN_ID
    val service = vm.core.nativeProfiles
    val settings by vm.settings.collectAsStateWithLifecycle()
    val account by vm.core.deepSeekChat.signedIn.collectAsStateWithLifecycle()
    val primary = LocalSunaroVisuals.current.defaultAi
    val mainTarget = if (account) "DeepSeek 账号" else LetterTarget.api(settings.brain)?.label ?: "未配置模型"
    val mainLabel = if (primary.label == "AI") "默认 AI" else "默认 AI · ${primary.label}"
    fun caption(key: String): String = if (key == NativeBook.MAIN_ID) mainLabel
        else book.items.single { it.id == key }.name
    fun target(key: String) = if (key == NativeBook.MAIN_ID) mainTarget
        else book.items.single { it.id == key }.target?.label.orEmpty()
    val peers = book.peers(id)
    val group = if (peers.size == 1) stringResource(R.string.np_local)
        else stringResource(R.string.np_shared, peers.joinToString { caption(it.id) })
    val original = book.slot(id).note
    var draft by remember(id, original, peers) { mutableStateOf(original) }
    val initial = profile?.preferences ?: ReplyPreferences()
    var rememberStyle by remember(id, initial) { mutableStateOf(initial.enabled) }
    var tags by remember(id, initial) { mutableStateOf(initial.learned) }
    val preferences = if (rememberStyle) ReplyPreferences(true, tags) else ReplyPreferences()
    var working by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var confirm by remember(book, mainTarget) { mutableStateOf<Pair<String, suspend () -> Boolean>?>(null) }
    val saved = draft.trim() == original && preferences == initial
    fun submit(action: suspend () -> Boolean) {
        if (working) return
        working = true
        // Deleting the selected AI closes this dialog immediately. Finish the draft cleanup
        // and persona switch even when the composable has already left the screen.
        vm.viewModelScope.launch {
            try {
                failed = !action()
                if (!failed) close()
            } finally { working = false }
        }
    }
    AlertDialog(onDismissRequest = { if (!working) close() }, modifier = Modifier.imePadding(), title = { Text(caption(id)) },
        textContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .82f), text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            Text(group, style = MaterialTheme.typography.titleSmall)
            Text(target(id), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(if (peers.size > 1) R.string.np_shared_detail else R.string.np_local_detail),
                style = MaterialTheme.typography.bodySmall)
            if (peers.any { it.id == NativeBook.MAIN_ID } && !settings.access.shares("MAIN")) {
                Text("主页记忆已关闭，默认 AI 当前不会使用此偏好。", style = MaterialTheme.typography.bodySmall)
            }
            OutlinedTextField(draft, { if (it.length <= NativeBook.LIMIT) draft = it; failed = false },
                enabled = !working, minLines = 2, maxLines = 6, label = { Text(stringResource(R.string.np_note)) })
            if (profile != null) {
                Row(Modifier.fillMaxWidth().toggleable(preferences.enabled, enabled = !working, role = Role.Switch) {
                    rememberStyle = it
                }, verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                    val title = stringResource(R.string.np_auto)
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Switch(checked = preferences.enabled, onCheckedChange = null, enabled = !working)
                }
                Text(stringResource(if (initial.enabled && !preferences.enabled) R.string.np_off_detail
                    else R.string.np_auto_detail), style = MaterialTheme.typography.bodySmall)
                preferences.learned.forEach { item ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(item.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        val forget = stringResource(R.string.np_forget, item.label)
                        TextButton({ tags = tags - item },
                            enabled = !working, modifier = Modifier.semantics { contentDescription = forget }) {
                            Text("忘记")
                        }
                    }
                }
                if (rememberStyle && (tags.isNotEmpty() || initial.learned.isNotEmpty())) {
                    Text(stringResource(R.string.np_auto_history), style = MaterialTheme.typography.bodySmall)
                }
                if (rememberStyle && tags.isNotEmpty()) {
                    TextButton({ tags = emptyList() }, enabled = !working) {
                        Text(stringResource(R.string.np_auto_clear))
                    }
                }
            }
            if (failed) Text("操作未完成，请检查合并后的长度和存储空间，重新打开再试。", color = MaterialTheme.colorScheme.error)
            if (!saved) Text("请先保存更改，再调整共享范围。", style = MaterialTheme.typography.bodySmall)
            if (peers.size > 1) {
                val detail = stringResource(R.string.np_unlink_detail)
                TextButton({ confirm = detail to { service.update(book) { it.isolate(id) } } }, enabled = saved && !working) {
                    Text(stringResource(R.string.np_unlink))
                }
            }
            for (other in book.slots.filter { it.group != book.slot(id).group && book.peers(it.id).size == 1 }) {
                val route = stringResource(R.string.np_transfer, caption(id), caption(other.id))
                Text(route, style = MaterialTheme.typography.titleSmall)
                FlowRow {
                    for (action in MemoryAction.entries) {
                        if (peers.size > 1 && action == MemoryAction.MOVE) continue
                        val label = stringResource(when (action) {
                            MemoryAction.SHARE -> R.string.np_share
                            MemoryAction.COPY -> R.string.np_copy
                            MemoryAction.MOVE -> R.string.np_move
                        })
                        val detail = stringResource(when (action) {
                            MemoryAction.SHARE -> R.string.np_share_detail
                            MemoryAction.COPY -> R.string.np_copy_detail
                            MemoryAction.MOVE -> R.string.np_move_detail
                        })
                        val affected = (peers + other).joinToString("\n") { "${caption(it.id)} · ${target(it.id)}" }
                        val message = "$route\n$detail\n\n$affected\n\n只转移手填偏好。已经发出的内容无法从服务商处撤回。"
                        TextButton({
                            confirm = message to { service.update(book) { it.transfer(id, other.id, action) } }
                        }, enabled = saved && !working && (action == MemoryAction.SHARE || original.isNotBlank())) { Text(label) }
                    }
                }
            }
            if (profile != null) {
                val clear = stringResource(R.string.np_clear)
                val delete = stringResource(R.string.np_delete)
                TextButton({
                    confirm = "$clear？将永久删除「${profile.name}」的本机聊天记录。手填偏好和自动记住的表达偏好会保留。" to {
                        service.update(book) { b ->
                            b.copy(items = b.items.map { if (it == profile) it.copy(history = emptyList(), authors = emptyList()) else it })
                        }
                    }
                }, enabled = saved && !working && profile.history.isNotEmpty()) { Text(clear) }
                TextButton({
                    confirm = "删除「${profile.name}」？这将移除该 AI 在本机的头像、密钥、记忆和对话。其他 AI 保留自己的记录。" to {
                        service.remove(book, profile).also { removed ->
                            if (removed) {
                                vm.profileDrafts.discard(profile.id)
                                vm.selectPersona(HomePersona.DEFAULT)
                            }
                        }
                    }
                }, enabled = !working) { Text(delete, color = MaterialTheme.colorScheme.error) }
            }
        }
    }, confirmButton = {
        TextButton({
            val note = draft.trim()
            val edited = preferences
            val update: suspend () -> Boolean = {
                service.update(book) {
                    val changed = it.editMemory(id, note)
                    if (profile == null) changed else changed.editPreferences(id, edited)
                }
            }
            if (peers.size > 1 && note != original) {
                val targets = peers.joinToString("\n") { "${caption(it.id)} · ${target(it.id)}" }
                confirm = "以下档案会共同使用修改后的手填偏好。自动记忆仍各自独立。\n\n$targets" to update
            } else submit(update)
        }, enabled = !saved && !working) {
            Text(stringResource(R.string.np_save))
        }
    }, dismissButton = { TextButton(close, enabled = !working) { Text("关闭") } })
    confirm?.let { (message, action) ->
        AlertDialog(onDismissRequest = { confirm = null },
            text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton({ confirm = null; submit(action) }) { Text(stringResource(R.string.np_confirm)) } },
            dismissButton = { TextButton({ confirm = null }) { Text(stringResource(R.string.np_cancel)) } })
    }
}
