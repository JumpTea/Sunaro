// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.letters.TaskBoard
import io.sunaro.app.core.mail.CaptureDraft
import io.sunaro.app.core.mail.CaptureKind
import io.sunaro.app.core.notebook.NoteCommand
import io.sunaro.app.core.notebook.NoteContinuity
import io.sunaro.app.core.notebook.NoteDocument
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.notebook.NoteSearchMatch
import io.sunaro.app.ui.panels.SunaroSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * UI state holder for deterministic Notebook ↔ Nim commands (`Search`, `Append`, `ExtractTodos`).
 * Kept separate from [LettersScreen] so the conversation surface stays modular.
 */
internal sealed interface NimNoteDialog {
    data class SearchResults(val query: String, val matches: List<NoteSearchMatch>) : NimNoteDialog
    data class AppendPick(val matches: List<NoteSearchMatch>, val addition: String) : NimNoteDialog
    data class AppendConfirm(val doc: NoteDocument, val addition: String) : NimNoteDialog
    data class TodoPick(val matches: List<NoteSearchMatch>) : NimNoteDialog
    data class TodoConfirm(val doc: NoteDocument, val linesText: String) : NimNoteDialog
}

internal fun resolveNoteCommand(
    cmd: NoteCommand,
    notes: NoteRepository,
    paused: Boolean,
    onFeedback: (String) -> Unit,
    onDialog: (NimNoteDialog) -> Unit
) {
    when (cmd) {
        is NoteCommand.Search -> {
            // Read-only search remains available even when Nim is paused.
            val matches = NoteContinuity.search(notes, cmd.query)
            if (matches.isEmpty()) {
                onFeedback(uiString(R.string.ui_nim_note_bridge_no_notes_containing, cmd.query))
            } else {
                onDialog(NimNoteDialog.SearchResults(cmd.query, matches))
            }
        }
        is NoteCommand.Append -> {
            if (paused) {
                onFeedback(uiString(R.string.ui_nim_note_bridge_resume_nim_append_notes))
                return
            }
            val matches = NoteContinuity.search(notes, cmd.targetTitle)
            when {
                matches.isEmpty() -> onFeedback(uiString(R.string.ui_nim_note_bridge_no_match_check_title, cmd.targetTitle))
                matches.size == 1 -> {
                    val doc = notes.previewNote(matches.first().id)
                    if (doc == null) onFeedback(uiString(R.string.ui_nim_note_bridge_cannot_read_that_note_try))
                    else onDialog(NimNoteDialog.AppendConfirm(doc, cmd.content))
                }
                else -> onDialog(NimNoteDialog.AppendPick(matches, cmd.content))
            }
        }
        is NoteCommand.ExtractTodos -> {
            if (paused) {
                onFeedback(uiString(R.string.ui_nim_note_bridge_resume_nim_organize_tasks))
                return
            }
            if (cmd.query.isBlank()) {
                val doc = notes.activeDoc.value
                val todos = NoteContinuity.extractUncheckedTodos(doc.content)
                onDialog(NimNoteDialog.TodoConfirm(doc, todos.joinToString("\n")))
                return
            }
            val matches = NoteContinuity.search(notes, cmd.query)
            when {
                matches.isEmpty() -> onFeedback(uiString(R.string.ui_nim_note_bridge_no_notes_matched, cmd.query))
                matches.size == 1 -> {
                    val doc = notes.previewNote(matches.first().id)
                    if (doc == null) onFeedback(uiString(R.string.ui_nim_note_bridge_cannot_read_that_note_try))
                    else {
                        val todos = NoteContinuity.extractUncheckedTodos(doc.content)
                        onDialog(NimNoteDialog.TodoConfirm(doc, todos.joinToString("\n")))
                    }
                }
                else -> onDialog(NimNoteDialog.TodoPick(matches))
            }
        }
    }
}

@Composable
internal fun NimNoteDialogHost(
    dialog: NimNoteDialog,
    notes: NoteRepository,
    tasks: TaskBoard,
    paused: Boolean,
    onDismiss: () -> Unit,
    onReplace: (NimNoteDialog) -> Unit,
    onFeedback: (String) -> Unit,
    onOpenNotebook: () -> Unit,
    onFindSlotAfterSave: (() -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    when (dialog) {
        is NimNoteDialog.SearchResults -> {
            val single = dialog.matches.singleOrNull()
            SunaroSheet(uiString(R.string.ui_nim_note_bridge_note_search, dialog.query), onDismiss) {
                if (single != null) {
                    Text(single.title, style = MaterialTheme.typography.titleMedium)
                    if (single.preview.isNotBlank()) {
                        Text(single.preview, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Button(
                        onClick = {
                            onDismiss()
                            notes.selectNote(single.id)
                            onOpenNotebook()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(stringResource(R.string.ui_connector_calendar_open_note)) }
                } else {
                    Text(uiString(R.string.ui_nim_note_bridge_found_notes_choose_one_open, dialog.matches.size),
                        style = MaterialTheme.typography.bodySmall)
                    dialog.matches.forEachIndexed { index, match ->
                        Column(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    onDismiss()
                                    notes.selectNote(match.id)
                                    onOpenNotebook()
                                }
                                .padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text("${index + 1}. ${match.title}", style = MaterialTheme.typography.titleSmall)
                            if (match.preview.isNotBlank()) {
                                Text(
                                    match.preview,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (index < dialog.matches.lastIndex) HorizontalDivider()
                    }
                }
            }
        }
        is NimNoteDialog.AppendPick -> {
            SunaroSheet(uiString(R.string.ui_nim_note_bridge_choose_note_append), onDismiss) {
                Text(stringResource(R.string.ui_nim_note_bridge_multiple_matches_choose_note), style = MaterialTheme.typography.bodySmall)
                dialog.matches.forEachIndexed { index, match ->
                    Column(
                        Modifier.fillMaxWidth()
                            .clickable {
                                val doc = notes.previewNote(match.id)
                                if (doc != null) onReplace(NimNoteDialog.AppendConfirm(doc, dialog.addition))
                                else {
                                    onDismiss()
                                    onFeedback(uiString(R.string.ui_nim_note_bridge_cannot_read_selected_note))
                                }
                            }
                            .padding(vertical = 8.dp)
                    ) {
                        Text("${index + 1}. ${match.title}", style = MaterialTheme.typography.titleSmall)
                        if (match.preview.isNotBlank()) {
                            Text(match.preview, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (index < dialog.matches.lastIndex) HorizontalDivider()
                }
            }
        }
        is NimNoteDialog.AppendConfirm -> {
            val previewTail = remember(dialog.doc) {
                dialog.doc.content.lineSequence().filter { it.isNotBlank() }.toList().takeLast(3).joinToString("\n")
            }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(uiString(R.string.ui_nim_note_bridge_append, dialog.doc.title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (previewTail.isNotBlank()) {
                            Text(uiString(R.string.ui_nim_note_bridge_current_ending_n, previewTail), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(uiString(R.string.ui_nim_note_bridge_append_n, dialog.addition), style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.ui_nim_note_bridge_you_can_undo_addition_notebook), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (paused) {
                            Text(stringResource(R.string.ui_nim_note_bridge_resume_nim_write), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.ui_capture_sheet_cancel)) } },
                confirmButton = {
                    TextButton(
                        enabled = !paused,
                        onClick = {
                            onDismiss()
                            scope.launch {
                                val updated = withContext(Dispatchers.IO) {
                                    notes.appendReviewed(dialog.doc.id, dialog.doc.updatedAt, dialog.addition)
                                }
                                onFeedback(
                                    if (updated != null) uiString(R.string.ui_nim_note_bridge_added_undo_notebook, updated.title)
                                    else uiString(R.string.ui_nim_note_bridge_note_changed_write_failed_original)
                                )
                            }
                        }
                    ) { Text(stringResource(R.string.ui_nim_note_bridge_confirm_append)) }
                }
            )
        }
        is NimNoteDialog.TodoPick -> {
            SunaroSheet(uiString(R.string.ui_nim_note_bridge_choose_note_extract_tasks_from), onDismiss) {
                dialog.matches.forEachIndexed { index, match ->
                    Column(
                        Modifier.fillMaxWidth()
                            .clickable {
                                val doc = notes.previewNote(match.id)
                                if (doc != null) {
                                    val todos = NoteContinuity.extractUncheckedTodos(doc.content)
                                    onReplace(NimNoteDialog.TodoConfirm(doc, todos.joinToString("\n")))
                                } else {
                                    onDismiss()
                                    onFeedback(uiString(R.string.ui_nim_note_bridge_cannot_read_selected_note))
                                }
                            }
                            .padding(vertical = 8.dp)
                    ) {
                        Text("${index + 1}. ${match.title}", style = MaterialTheme.typography.titleSmall)
                    }
                    if (index < dialog.matches.lastIndex) HorizontalDivider()
                }
            }
        }
        is NimNoteDialog.TodoConfirm -> {
            var edited by remember(dialog.doc.id, dialog.linesText) { mutableStateOf(dialog.linesText) }
            val draft = remember(edited) { CaptureDraft(CaptureKind.CHECKLIST, "", edited) }
            val problem = draft.problem()
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(uiString(R.string.ui_nim_note_bridge_tasks_from, dialog.doc.title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (dialog.linesText.isBlank()) uiString(R.string.ui_nim_note_bridge_no_unchecked_items_found_add)
                            else uiString(R.string.ui_nim_note_bridge_enter_one_task_per_line),
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedTextField(
                            edited,
                            { edited = it },
                            Modifier.fillMaxWidth(),
                            minLines = 3,
                            maxLines = 8,
                            label = { Text(stringResource(R.string.ui_capture_sheet_tasks)) }
                        )
                        if (problem != null) {
                            Text(problem, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error)
                        }
                        if (paused) {
                            Text(stringResource(R.string.ui_nim_note_bridge_resume_nim_save), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                dismissButton = {
                    Row {
                        TextButton(onDismiss) { Text(stringResource(R.string.ui_capture_sheet_cancel)) }
                        if (onFindSlotAfterSave != null) {
                            TextButton(
                                enabled = !paused && problem == null,
                                onClick = {
                                    val lines = draft.lines
                                    onDismiss()
                                    scope.launch {
                                        val ok = withContext(Dispatchers.IO) { tasks.saveChecklistLines(lines) }
                                        if (ok) {
                                            onFeedback(uiString(R.string.ui_nim_note_bridge_saved_tasks_checking_tomorrow_openings, lines.size))
                                            onFindSlotAfterSave()
                                        } else onFeedback(uiString(R.string.ui_nim_note_bridge_could_not_save_check_task))
                                    }
                                }
                            ) { Text(stringResource(R.string.ui_nim_note_bridge_save_find_slot)) }
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = !paused && problem == null,
                        onClick = {
                            val lines = draft.lines
                            onDismiss()
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) { tasks.saveChecklistLines(lines) }
                                onFeedback(
                                    if (ok) uiString(R.string.ui_nim_note_bridge_saved_tasks_from_note_nim, lines.size)
                                    else uiString(R.string.ui_nim_note_bridge_could_not_save_check_task)
                                )
                            }
                        }
                    ) { Text(stringResource(R.string.ui_capture_sheet_save_checklist)) }
                }
            )
        }
    }
}
