// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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
    var draft by remember { mutableStateOf(original) }
    var working by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var confirm by remember(book, mainTarget) { mutableStateOf<Pair<String, suspend () -> Boolean>?>(null) }
    val saved = draft.trim() == original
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
    AlertDialog(onDismissRequest = { if (!working) close() }, title = { Text(caption(id)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            Text(group, style = MaterialTheme.typography.titleSmall)
            Text(target(id), style = MaterialTheme.typography.bodySmall)
            Text("只共享这里手填的偏好。聊天记录、自动记忆、角色卡和密钥始终分开。发送时，相关 AI 会将这份偏好带给各自的模型。",
                style = MaterialTheme.typography.bodySmall)
            if (peers.any { it.id == NativeBook.MAIN_ID } && !settings.access.shares("MAIN")) {
                Text("主页记忆已关闭，默认 AI 当前不会使用此偏好。", style = MaterialTheme.typography.bodySmall)
            }
            OutlinedTextField(draft, { if (it.length <= NativeBook.LIMIT) draft = it; failed = false },
                enabled = !working, minLines = 2, maxLines = 6, label = { Text(stringResource(R.string.np_note)) })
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
                    confirm = "$clear？将永久删除「${profile.name}」的本机聊天记录。" to {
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
        TextButton({ submit { service.update(book) { it.editMemory(id, draft.trim()) } } }, enabled = !saved && !working) {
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
