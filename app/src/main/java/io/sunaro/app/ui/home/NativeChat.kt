// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import io.sunaro.app.core.brain.*
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun ColumnScope.NativeChat(service: NativeProfiles, book: NativeBook, manage: () -> Unit,
    drawer: () -> Unit, letters: () -> Unit, world: () -> Unit, notes: () -> Unit,
    gallery: () -> Unit, info: () -> Unit) {
    val p = book.selected ?: return
    var input by remember { mutableStateOf("") }
    var running by remember { mutableStateOf<Job?>(null) }
    var failed by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    LaunchedEffect(p.history) { if (p.history.isNotEmpty()) list.scrollToItem(p.history.lastIndex) }
    Row(Modifier.fillMaxWidth().padding(horizontal = SunaroSpace.md), verticalAlignment = Alignment.CenterVertically) {
        TextButton(manage, Modifier.weight(1f), enabled = running == null) {
            Text(p.name, style = MaterialTheme.typography.titleLarge)
        }
        Box {
            TextButton({ menu = true }) { Text(stringResource(R.string.np_tools)) }
            DropdownMenu(menu, { menu = false }) {
                val labels = stringResource(R.string.np_shortcuts).split('|')
                listOf(drawer, letters, world, notes, gallery, info).forEachIndexed { index, open ->
                    DropdownMenuItem({ Text(labels[index]) }, { menu = false; open() })
                }
            }
        }
    }
    Text(p.target?.label.orEmpty(), Modifier.align(Alignment.CenterHorizontally), style = MaterialTheme.typography.labelSmall)
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(SunaroSpace.md),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
        if (p.history.isEmpty()) item { Text(stringResource(R.string.np_new)) }
        items(p.history) { turn ->
            val mine = turn.role == ChatRole.USER
            Surface(shape = MaterialTheme.shapes.large, color = if (mine) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(SunaroSpace.md)) {
                    Text(if (mine) stringResource(R.string.np_me) else p.name, style = MaterialTheme.typography.labelMedium)
                    SelectionContainer { Text(turn.content) }
                }
            }
        }
    }
    if (failed) Text(stringResource(R.string.np_error), color = MaterialTheme.colorScheme.error)
    Row(Modifier.fillMaxWidth().padding(SunaroSpace.md), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(input, { input = it.take(8000) }, Modifier.weight(1f), enabled = running == null,
            maxLines = 5, label = { Text(p.name) })
        if (running != null) TextButton({ running?.cancel() }) { Text(stringResource(R.string.np_stop)) }
        else Button({
            val text = input.trim()
            failed = false
            running = scope.launch {
                try {
                    failed = !service.reply(book, text)
                    if (!failed) input = ""
                } finally { running = null }
            }
        }, enabled = input.isNotBlank()) { Text(stringResource(R.string.np_send)) }
    }
}
