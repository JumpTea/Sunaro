// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.notebook

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.notebook.NoteDocument
import io.sunaro.app.core.notebook.NoteMeta
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun NoteListSheet(
    notes: List<NoteMeta>,
    activeNoteId: String,
    onSelect: (NoteMeta) -> Unit,
    onCreate: () -> Unit,
    onTogglePin: (NoteMeta) -> Unit,
    onDelete: (NoteMeta) -> Unit,
    onDismiss: () -> Unit,
    saving: Boolean = false,
    error: String? = null
) {
    val visuals = LocalSunaroVisuals.current
    var query by remember { mutableStateOf("") }
    val tap = rememberActionHaptic()
    var pendingDelete by remember { mutableStateOf<NoteMeta?>(null) }
    val filtered = remember(notes, query) {
        val unique = notes.distinctBy { it.id }
        val q = query.trim()
        if (q.isEmpty()) unique
        else unique.filter { it.title.contains(q, ignoreCase = true) || it.preview.contains(q, ignoreCase = true) }
    }
    val scroll = rememberLazyListState()
    LaunchedEffect(query) { scroll.scrollToItem(0) }
    SunaroSheet(
        title = stringResource(R.string.notebook_list_title, notes.size),
        onDismiss = onDismiss
    ) {
        val focus = LocalFocusManager.current
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            placeholder = {
                Text(stringResource(R.string.notebook_search_hint), maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton({ query = "" }) {
                        SunaroIcon(SunaroIcons.Close, stringResource(R.string.note_search_clear))
                    }
                }
            } else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            shape = SunaroRadius.Lg,
            modifier = Modifier.fillMaxWidth()
        )
        PillButton(
            text = stringResource(R.string.notebook_new_btn),
            emphasized = true, enabled = !saving, haptic = true,
            onClick = { focus.clearFocus(); onCreate() },
            modifier = Modifier.fillMaxWidth()
        )
        if (filtered.isEmpty()) {
            Text(
                stringResource(if (query.isNotBlank()) R.string.note_no_match else R.string.note_untitled),
                Modifier.padding(vertical = SunaroSpace.xl),
                style = MaterialTheme.typography.bodyMedium, color = visuals.muted
            )
        } else {
            LazyColumn(
                state = scroll,
                modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
            ) {
                items(filtered, key = { it.id }) { meta ->
                    NoteListItem(
                        meta, meta.id == activeNoteId, !saving,
                        onSelect = { focus.clearFocus(); tap(); onSelect(meta) },
                        onTogglePin = { tap(); onTogglePin(meta) },
                        onDelete = { focus.clearFocus(); pendingDelete = meta }
                    )
                }
            }
        }
    }
    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.note_delete_title)) },
            text = { Text(stringResource(R.string.note_delete_body, target.title)) },
            confirmButton = {
                TextButton({ tap(); onDelete(target); pendingDelete = null }, enabled = !saving) {
                    Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun NoteListItem(
    meta: NoteMeta, active: Boolean, enabled: Boolean, onSelect: () -> Unit,
    onTogglePin: () -> Unit, onDelete: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val visuals = LocalSunaroVisuals.current
    var menu by remember(meta.id) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(SunaroRadius.Md)
            .background(if (active) colors.primary.copy(alpha = 0.13f) else visuals.materials.chrome),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            Modifier.weight(1f).semantics { selected = active }.clickable(enabled = enabled, onClick = onSelect)
                .heightIn(min = 56.dp).padding(SunaroSpace.md),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs, Alignment.CenterVertically)
        ) {
            if (meta.pinned) {
                Text(stringResource(R.string.notebook_pin_short), style = MaterialTheme.typography.labelSmall,
                    color = colors.primary)
            }
            Text(meta.title, style = MaterialTheme.typography.titleSmall, color = colors.onSurface,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (meta.preview.isNotBlank()) {
                Text(meta.preview, style = MaterialTheme.typography.bodySmall, color = visuals.muted,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Box {
            IconButton({ menu = true }, enabled = enabled) {
                SunaroIcon(SunaroIcons.More, stringResource(R.string.note_menu, meta.title))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(if (meta.pinned) R.string.notebook_unpin_short else R.string.notebook_pin_short)) },
                    onClick = { menu = false; onTogglePin() }
                )
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_delete), color = colors.error) },
                    onClick = { menu = false; onDelete() }
                )
            }
        }
    }
}

@Composable
fun NoteExportSheet(
    doc: NoteDocument,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val copied = stringResource(R.string.notebook_copied_msg)
    val primary = Modifier.fillMaxWidth()
    val scope = rememberCoroutineScope()
    var preparing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    SunaroSheet(title = stringResource(R.string.notebook_export_title), onDismiss = onDismiss) {
        Text(stringResource(R.string.note_export_scope), style = MaterialTheme.typography.bodyMedium)
        if (failed) Text(stringResource(R.string.note_export_fail), color = MaterialTheme.colorScheme.error)
        PillButton(
            text = stringResource(R.string.share_option_markdown),
            emphasized = true, enabled = !preparing,
            onClick = {
                preparing = true
                scope.launch {
                    try {
                        NoteExporter.shareMarkdownFile(context, doc)
                            .onSuccess { onDismiss() }.onFailure { failed = true }
                    } finally { preparing = false }
                }
            },
            modifier = primary
        )
        PillButton(
            text = stringResource(R.string.share_option_text), enabled = !preparing,
            onClick = {
                NoteExporter.copyPlainText(context, doc)
                    .onSuccess { onMessage(copied); onDismiss() }.onFailure { failed = true }
            },
            modifier = primary
        )
    }
}
