// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.brain.*
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.launch

@Composable
internal fun NativeProfileOptions(vm: SunaroViewModel) {
    val service = vm.core.nativeProfiles
    val snapshot by service.book.collectAsStateWithLifecycle()
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(service) {
        service.load()
        failed = service.book.value == null
    }
    if (failed) Text(stringResource(R.string.np_failed), color = MaterialTheme.colorScheme.error)
    val book = snapshot ?: return
    val scope = rememberCoroutineScope()
    var adding by remember(book) { mutableStateOf(false) }
    var editing by remember(book) { mutableStateOf<NativeProfile?>(null) }
    var confirm by remember(book) { mutableStateOf<Pair<String, suspend () -> Boolean>?>(null) }
    fun submit(action: suspend () -> Boolean) {
        scope.launch { failed = !action() }
    }
    Text(stringResource(R.string.np_new), style = MaterialTheme.typography.bodySmall)
    FilledTonalButton({ adding = true }) { Text(stringResource(R.string.np_add)) }
    for (p in book.items) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(SunaroSpace.md)) {
                Text(p.name, style = MaterialTheme.typography.titleMedium)
                Text(p.target?.label.orEmpty(), style = MaterialTheme.typography.bodySmall)
                FlowRow {
                    TextButton({ submit { service.update(book) { it.select(p.id) } } }, enabled = book.active != p.id) {
                        Text(stringResource(if (book.active == p.id) R.string.np_active else R.string.np_use))
                    }
                    TextButton({ editing = p }) { Text(stringResource(R.string.np_edit)) }
                }
            }
        }
    }
    if (book.active.isNotBlank()) TextButton({ submit { service.update(book) { it.select("") } } }) {
        Text(stringResource(R.string.np_original))
    }
    Text(stringResource(R.string.persona_native_info), style = MaterialTheme.typography.bodySmall)
    val p = editing
    if (adding || p != null) {
        var name by remember { mutableStateOf(p?.name.orEmpty()) }
        var note by remember { mutableStateOf(p?.memory.orEmpty()) }
        var url by remember { mutableStateOf("") }
        var model by remember { mutableStateOf("") }
        var secret by remember { mutableStateOf("") }
        fun close() { adding = false; editing = null; failed = false }
        AlertDialog(onDismissRequest = ::close, title = {
            Text(stringResource(if (adding) R.string.np_add else R.string.np_edit))
        }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                if (failed) Text(stringResource(R.string.np_failed), color = MaterialTheme.colorScheme.error)
                OutlinedTextField(name, { name = it.take(32) }, singleLine = true, label = { Text(stringResource(R.string.np_name)) })
                if (p == null) {
                    OutlinedTextField(url, { url = it }, singleLine = true, label = { Text(stringResource(R.string.np_url)) })
                    OutlinedTextField(model, { model = it }, singleLine = true, label = { Text(stringResource(R.string.np_model)) })
                    OutlinedTextField(secret, { secret = it }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        label = { Text(stringResource(R.string.np_secret)) })
                } else {
                    val peers = book.items.filter { it.group == p.group }
                    val shared = peers.size > 1
                    val group = if (shared) stringResource(R.string.np_shared, peers.joinToString { it.name })
                        else stringResource(R.string.np_local)
                    Text(group)
                    OutlinedTextField(note, { note = it.take(NativeBook.LIMIT) }, minLines = 3, maxLines = 7,
                        label = { Text(stringResource(R.string.np_note)) })
                    val saved = name == p.name && note == p.memory
                    if (shared) {
                        val detail = stringResource(R.string.np_unlink_detail)
                        TextButton({ confirm = Pair(detail, { service.update(book) { it.isolate(p.id) } }) }, enabled = saved) {
                            Text(stringResource(R.string.np_unlink))
                        }
                    }
                    for (other in book.items.filter { q -> q.group != p.group && book.items.count { it.group == q.group } == 1 }) {
                        val route = stringResource(R.string.np_transfer, p.name, other.name)
                        Text(route)
                        FlowRow {
                            for (action in MemoryAction.entries) {
                                if (shared && action == MemoryAction.MOVE) continue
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
                                TextButton({
                                    confirm = Pair("$route\n$group\n$detail\n${other.target?.label}", {
                                        service.update(book) { it.transfer(p.id, other.id, action) }
                                    })
                                }, enabled = saved) { Text(label) }
                            }
                        }
                    }
                    val clear = stringResource(R.string.np_clear)
                    val delete = stringResource(R.string.np_delete)
                    TextButton({ confirm = Pair(clear, { service.update(book) { b ->
                        b.copy(items = b.items.map { if (it == p) it.copy(history = emptyList()) else it })
                    } }) }, enabled = saved && p.history.isNotEmpty()) { Text(clear) }
                    TextButton({ confirm = Pair(delete, { service.remove(book, p) }) }) { Text(delete) }
                }
            }
        }, confirmButton = {
            TextButton({
                submit {
                    if (p == null) service.create(book, name, BrainConfig(url.trim(), model.trim()), secret)
                    else service.update(book) { it.edit(p.id, name.trim(), note.trim()) }.also { if (it) close() }
                }
            }, enabled = name.isNotBlank() && (p != null || (url.isNotBlank() && model.isNotBlank() && secret.isNotBlank()))) {
                Text(stringResource(R.string.np_save))
            }
        }, dismissButton = { TextButton(::close) { Text(stringResource(R.string.np_cancel)) } })
    }
    confirm?.let { (detail, action) ->
        AlertDialog(onDismissRequest = { confirm = null }, text = { Text(detail) },
            confirmButton = { TextButton({ confirm = null; submit(action) }) { Text(stringResource(R.string.np_confirm)) } },
            dismissButton = { TextButton({ confirm = null }) { Text(stringResource(R.string.np_cancel)) } })
    }
}
