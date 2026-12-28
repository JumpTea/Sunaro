// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.letters.TaskBoard
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.*

@Composable
internal fun CaptureSheet(chat: ConnectorChat, review: CaptureReview, notes: NoteRepository,
    board: TaskBoard, full: Boolean) {
    // A draft must disappear with the foreground session, including after process recreation.
    var draft by remember(review) { mutableStateOf(review.initial) }
    var expanded by remember(review) { mutableStateOf(false) }
    var includeFollowUp by remember(review) { mutableStateOf(review.followUpSlot != null) }
    val keyboard = LocalSoftwareKeyboardController.current
    val tap = rememberActionHaptic()
    val list = draft.checklist
    val busy = chat.busy
    val followUp = review.followUpSlot
    val followUpIndex = if (followUp != null) {
        followUp.itemIndex ?: if (draft.lines.size == 1) 0 else -1
    } else -1
    val followUpTarget = if (followUp != null && includeFollowUp) draft.lines.getOrNull(followUpIndex) else null
    val problem = remember(draft, full, followUp, includeFollowUp, followUpTarget) {
        when {
            list && full -> uiString(R.string.ui_capture_sheet_task_list_full_clear_completed)
            draft.problem() != null -> draft.problem()
            followUp != null && includeFollowUp && followUpTarget == null ->
                uiString(R.string.ui_capture_sheet_item_missing_edit_list_save, followUp.itemIndex?.plus(1) ?: 1)
            else -> null
        }
    }
    val colors = MaterialTheme.colorScheme
    val materials = LocalSunaroVisuals.current.materials
    val background = materials.chrome
    val fieldColors = TextFieldDefaults.colors(focusedContainerColor = background,
        unfocusedContainerColor = background, focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent)
    fun close() { keyboard?.hide(); chat.cancelCapture(review) }

    SunaroSheet(if (list) uiString(R.string.ui_capture_sheet_organize_tasks) else uiString(R.string.ui_capture_sheet_new_note), ::close, dismissible = !review.writing, footer = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End) {
            val textColors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)
            val compact = LocalDensity.current.fontScale > 1.15f
            if (review.row != null) TextButton({
                keyboard?.hide()
                expanded = !expanded
            }, enabled = !busy, colors = textColors) {
                Text(if (compact) { if (expanded) uiString(R.string.ui_capture_sheet_collapse) else uiString(R.string.ui_capture_sheet_original_email) }
                    else if (expanded) uiString(R.string.ui_capture_sheet_collapse_original) else uiString(R.string.ui_capture_sheet_review_original))
            }
            Spacer(Modifier.weight(1f))
            TextButton(::close, enabled = !review.writing, colors = textColors) { Text(stringResource(R.string.ui_capture_sheet_cancel)) }
            Spacer(Modifier.width(6.dp))
            Button({
                tap()
                keyboard?.hide()
                chat.saveCapture(review, draft, followUp = followUp.takeIf { includeFollowUp }) { approved ->
                    when {
                        approved.checklist ->
                            if (board.saveChecklistLines(approved.lines)) CaptureCommit.Saved(CaptureReceipt.Checklist)
                            else CaptureCommit.Failed
                        review.agenda != null ->
                            when (val saved = board.saveAgendaNote(review.agenda.stamps) {
                                notes.importReviewed(approved.title, approved.text)
                            }) {
                                is TaskBoard.AgendaNoteSave.Saved -> CaptureCommit.Saved(CaptureReceipt.Note(saved.id))
                                TaskBoard.AgendaNoteSave.Stale -> CaptureCommit.StaleAgenda
                                TaskBoard.AgendaNoteSave.Paused -> CaptureCommit.Paused
                                TaskBoard.AgendaNoteSave.Failed -> CaptureCommit.Failed
                            }
                        else ->
                            board.saveLocalNote { notes.importReviewed(approved.title, approved.text) }
                                ?.let { CaptureCommit.Saved(CaptureReceipt.Note(it)) }
                                ?: CaptureCommit.Failed
                    }
                }
            }, enabled = !busy && problem == null, colors = ButtonDefaults.buttonColors(
                containerColor = materials.ink, contentColor = materials.onInk)) {
                Text(when {
                    review.writing -> uiString(R.string.ui_capture_sheet_saving)
                    busy -> uiString(R.string.ui_capture_sheet_checking)
                    list -> uiString(R.string.ui_capture_sheet_save_checklist)
                    else -> uiString(R.string.ui_capture_sheet_save_note)
                })
            }
        }
    }) {
        review.agenda?.let { snap ->
            Text(
                uiString(R.string.ui_capture_sheet_from_unfinished_tasks_completion_status, snap.itemCount),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface
            )
        }
        review.row?.let { source ->
            val index = chat.rows.indexOf(source) + 1
            val sender = source.header.from.ifBlank { uiString(R.string.ui_capture_sheet_unknown_sender) }
            Text(uiString(R.string.ui_capture_sheet_email, index) + sender, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
            if (expanded) OriginalLetter(source, review.original)
            if (list) Text(if (review.initial.text.isBlank()) uiString(R.string.ui_capture_sheet_no_clearly_marked_tasks_review)
                else uiString(R.string.ui_capture_sheet_extracted_items_edit_one_per, review.initial.lines.size),
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
        }
        if (!list) TextField(draft.title, {
            draft = draft.copy(title = it)
            review.error = ""
        }, Modifier.fillMaxWidth(), singleLine = true, enabled = !busy, label = { Text(stringResource(R.string.ui_capture_sheet_title)) },
            shape = SunaroRadius.Md, colors = fieldColors)
        if (followUp != null) {
            Surface(
                Modifier.fillMaxWidth(),
                shape = SunaroRadius.Md,
                color = background
            ) {
                Column(
                    Modifier.padding(SunaroSpace.md),
                    verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
                ) {
                    if (includeFollowUp) {
                        Text(
                            if (followUpTarget != null) {
                                uiString(R.string.ui_capture_sheet_first_save_checklist_then_find, followUpIndex + 1, followUpTarget.take(32), followUp.spec.summary())
                            } else {
                                uiString(R.string.ui_capture_sheet_item_missing_edit_list_save_2, followUp.itemIndex?.plus(1) ?: 1)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurface
                        )
                        TextButton(
                            onClick = { includeFollowUp = false },
                            enabled = !busy,
                            colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)
                        ) { Text(stringResource(R.string.ui_capture_sheet_save_checklist_only)) }
                    } else {
                        Text(
                            uiString(R.string.ui_capture_sheet_only_checklist_will_be_saved),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurface
                        )
                        TextButton(
                            onClick = { includeFollowUp = true },
                            enabled = !busy,
                            colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)
                        ) { Text(stringResource(R.string.ui_capture_sheet_resume_slot_search)) }
                    }
                }
            }
        }
        val label = if (list) uiString(R.string.ui_capture_sheet_tasks) else uiString(R.string.ui_capture_sheet_note_content)
        TextField(draft.text, {
            draft = draft.copy(text = it)
            review.error = ""
        }, Modifier.fillMaxWidth().semantics { contentDescription = label }, enabled = !busy,
            minLines = 3, maxLines = 8, placeholder = { Text(if (list) uiString(R.string.ui_capture_sheet_one_task_per_line) else uiString(R.string.ui_capture_sheet_write_something)) },
            shape = SunaroRadius.Md, colors = fieldColors)
        val error = review.error.ifBlank { problem.orEmpty() }
        if (error.isNotEmpty() && (draft.text.isNotEmpty() || full && list || review.error.isNotEmpty())) {
            Text(error, color = colors.error, style = MaterialTheme.typography.bodySmall)
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
