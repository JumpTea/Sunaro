// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.notebook.NoteDocument
import io.sunaro.app.core.notebook.NoteRepository
import kotlinx.coroutines.*

@Composable
private fun NotePicker(notes: NoteRepository, pick: (NoteDocument) -> Unit) {
    val index by notes.index.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var filter by remember { mutableStateOf("") }
    var limit by remember { mutableIntStateOf(6) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    OutlinedTextField(filter, { filter = it.take(100); limit = 6 }, Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.nim_note_search)) }, singleLine = true)
    val matches = remember(index, filter) { index.notes.filter { it.title.contains(filter, true) } }
    if (matches.isEmpty()) Text(stringResource(R.string.nim_note_empty))
    matches.take(limit).forEach { meta ->
        OutlinedButton({
            busy = true
            scope.launch {
                val doc = withContext(Dispatchers.IO) { notes.previewNote(meta.id) }
                busy = false
                failed = doc == null
                if (doc != null) pick(doc)
            }
        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text(meta.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    if (matches.size > limit) TextButton({ limit += 6 }) { Text(stringResource(R.string.feed_more)) }
    if (failed) Text(stringResource(R.string.nim_note_changed), color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun NoteSource(notes: NoteRepository, hasDraft: Boolean, fill: (String, String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf<NoteDocument?>(null) }
    TextButton({ open = !open; source = null }) { Text(stringResource(R.string.nim_note_choose)) }
    if (!open) return
    val note = source
    if (note == null) {
        NotePicker(notes) { source = it }
        return
    }
    Text(note.title, style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.nim_note_scope), style = MaterialTheme.typography.bodySmall)
    var value by remember(note) { mutableStateOf(TextFieldValue(note.content)) }
    OutlinedTextField(value, { value = it }, Modifier.fillMaxWidth(), readOnly = true, maxLines = 8)
    val range = value.selection
    val length = if (range.collapsed) note.content.length else range.length
    val use = if (range.collapsed) R.string.nim_note_whole else R.string.nim_note_selection
    var confirm by remember(note, range) { mutableStateOf(false) }
    fun applySelection() {
        val text = if (range.collapsed) note.content else note.content.substring(range.min, range.max)
        fill(note.title, text)
        source = null
        open = false
    }
    Button({ if (hasDraft) confirm = true else applySelection() },
        enabled = length in 1..4000) { Text(stringResource(use, length)) }
    if (confirm) ConfirmMaterialReplacement({ confirm = false }) {
        confirm = false
        applySelection()
    }
    TextButton({ source = null }) { Text(stringResource(R.string.nim_note_back)) }
}

@Composable
internal fun ReplaceNote(notes: NoteRepository, task: AgentTaskState, board: TaskBoard, busy: Boolean,
    submit: (suspend () -> Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<NoteDocument?>(null) }
    var confirm by remember { mutableStateOf(false) }
    if (task.timeline.lastOrNull()?.event == TaskEvent.NOTE_REPLACED) {
        Text(stringResource(R.string.nim_note_undo))
        return
    }
    TextButton({ open = !open; preview = null }) { Text(stringResource(R.string.nim_note_replace)) }
    if (!open) return
    val before = preview
    if (before == null) {
        NotePicker(notes) { preview = it }
        return
    }
    val after = remember(task) { task.reportNote() }
    val diff = remember(before, after) { NoteDifference.compare(before.content, after) }
    Text(before.title, style = MaterialTheme.typography.titleMedium)
    if (before.content == after) Text(stringResource(R.string.nim_note_equal))
    else {
        Text(stringResource(R.string.nim_note_delta, diff.prefix, diff.suffix))
        Text(stringResource(R.string.nim_note_removed), color = MaterialTheme.colorScheme.error)
        Text(diff.removed.ifEmpty { stringResource(R.string.nim_note_none) })
        Text(stringResource(R.string.nim_note_added), color = MaterialTheme.colorScheme.primary)
        Text(diff.added.ifEmpty { stringResource(R.string.nim_note_none) })
        Button({ confirm = true }, enabled = !busy) { Text(stringResource(R.string.nim_note_review)) }
    }
    TextButton({ preview = null }) { Text(stringResource(R.string.nim_note_back)) }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.nim_note_review)) },
        text = { Text(stringResource(R.string.nim_note_warning, before.title)) },
        confirmButton = { TextButton({
            confirm = false
            submit { board.recordNote(task, true) { notes.replaceReviewed(before, after) } }
        }) { Text(stringResource(R.string.setup_confirm)) } },
        dismissButton = { TextButton({ confirm = false }) { Text(stringResource(R.string.setup_cancel)) } })
}
