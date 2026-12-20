// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.notebook

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.notebook.NoteDocument
import io.sunaro.app.core.notebook.NoteEditProposal
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun NoteProposalCard(
    doc: NoteDocument,
    proposal: NoteEditProposal,
    onReplace: () -> Unit,
    onAppend: () -> Unit,
    onDismiss: () -> Unit,
    saveOriginal: () -> Boolean,
    current: () -> Boolean
) {
    val focus = LocalFocusManager.current
    val tap = rememberActionHaptic()
    val badge = stringResource(R.string.notebook_proposal_badge, proposal.actionLabel)
    var open by remember(proposal.id) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = SunaroSpace.gutter, vertical = SunaroSpace.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
    ) {
        Text(badge, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        PillButton(stringResource(R.string.note_review), { focus.clearFocus(); open = true },
            emphasized = true, haptic = true)
    }
    if (!open) return
    val reviewed = remember(proposal.id) { doc }
    var confirm by remember(proposal.id) { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<NoteReviewResult?>(null) }
    val scope = rememberCoroutineScope()
    val sections by key(proposal.id) {
        produceState<Pair<List<String>, List<String>>?>(null) {
            value = withContext(Dispatchers.Default) {
                noteTextParts(reviewed.content) to noteTextParts(proposal.suggestedText)
            }
        }
    }
    val unchanged = reviewed == doc && current() && result != NoteReviewResult.CHANGED
    val enabled = unchanged && !writing && sections != null
    fun applyIfCurrent(action: () -> Unit) {
        if (writing || !unchanged) return
        confirm = false
        writing = true
        result = null
        scope.launch {
            try {
                result = commitNoteReview(
                    current = { open && reviewed == doc && current() },
                    saveOriginal = { withContext(Dispatchers.IO) { saveOriginal() } },
                    apply = { open = false; action() }
                )
            } finally { writing = false }
        }
    }
    val longNote = !proposal.local && reviewed.content.length > 4000
    val appendFirst = longNote || proposal.local
    SunaroSheet(title = badge, onDismiss = { open = false }) {
        Text(stringResource(if (proposal.local) R.string.note_local_review_help else R.string.note_review_help),
            style = MaterialTheme.typography.bodyMedium, color = LocalSunaroVisuals.current.muted)
        val parts = sections
        if (parts == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            ReviewText(stringResource(R.string.note_review_original), parts.first)
            ReviewText(stringResource(R.string.note_review_candidate), parts.second)
        }
        if (longNote) {
            Text(stringResource(R.string.note_review_long),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
        val error = when {
            !unchanged -> R.string.note_review_changed
            result == NoteReviewResult.SAVE_FAILED -> R.string.note_review_save_failed
            else -> null
        }
        if (error != null) Text(stringResource(error),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
        if (writing) LinearProgressIndicator(Modifier.fillMaxWidth())
        PillButton(stringResource(R.string.notebook_apply_replace), { confirm = true },
            Modifier.fillMaxWidth(), emphasized = !appendFirst, enabled = enabled)
        PillButton(stringResource(R.string.notebook_apply_append), { applyIfCurrent(onAppend) },
            Modifier.fillMaxWidth(), emphasized = appendFirst, enabled = enabled, haptic = true)
        TextButton({ if (!writing && current()) { open = false; onDismiss() } },
            Modifier.fillMaxWidth(), enabled = enabled) {
            Text(stringResource(if (proposal.local) R.string.note_local_dismiss else R.string.notebook_keep_in_chat))
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        text = {
            Text(if (unchanged) stringResource(
                if (longNote) R.string.note_review_replace_long else R.string.note_review_replace,
                reviewed.title.ifBlank { stringResource(R.string.notebook_untitled) })
            else stringResource(R.string.note_review_changed))
        },
        confirmButton = {
            TextButton({ tap(); applyIfCurrent(onReplace) }, enabled = unchanged) {
                Text(stringResource(R.string.notebook_apply_replace))
            }
        },
        dismissButton = {
            TextButton({ confirm = false }) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

@Composable
private fun ReviewText(title: String, chunks: List<String>) {
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        if (chunks.isNotEmpty() && (scroll.canScrollForward || scroll.canScrollBackward)) {
            val next = scroll.canScrollForward
            TextButton({
                scope.launch {
                    scroll.scrollToItem(if (next) chunks.lastIndex else 0)
                    if (next) scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.let { scroll.scrollBy(it.size.toFloat()) }
                }
            }) {
                Text(stringResource(if (next) R.string.note_review_end else R.string.note_review_top))
            }
        }
    }
    if (chunks.isEmpty()) {
        Text(stringResource(R.string.note_review_empty))
        return
    }
    LazyColumn(state = scroll, modifier = Modifier.fillMaxWidth().heightIn(max = 224.dp)) {
        items(chunks) { part ->
            SelectionContainer { Text(part, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}
