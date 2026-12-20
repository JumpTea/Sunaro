// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.theme.rememberActionHaptic

@Composable
internal fun ReportSource(
    letters: LetterBox,
    currentProject: String?,
    hasDraft: Boolean,
    fill: (Evidence) -> Unit
) {
    var open by remember(currentProject) { mutableStateOf(false) }
    val tap = rememberActionHaptic()
    val colors = MaterialTheme.colorScheme
    val status = stringResource(if (open) R.string.nim_ref_expanded else R.string.nim_ref_closed)
    TextButton(
        { tap(); open = !open },
        Modifier.semantics { stateDescription = status },
        colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)
    ) {
        Text(stringResource(R.string.report_source_choose))
    }
    if (!open) return
    val mailbox by letters.state.collectAsStateWithLifecycle()
    val candidates = remember(mailbox.tasks, currentProject) {
        mailbox.tasks.filter { it.hasReviewedReport(currentProject) || it.hasReviewedReceipt(currentProject) }
    }
    val oldReference = stringResource(R.string.report_source_previous)
    var selected by remember(currentProject) { mutableStateOf<ReviewedReport?>(null) }
    var error by remember { mutableStateOf(false) }
    val source = selected
    if (source == null) {
        if (candidates.isEmpty()) Text(stringResource(R.string.report_source_empty))
        if (error) Text(stringResource(R.string.report_source_changed), color = MaterialTheme.colorScheme.error)
        candidates.forEach { task ->
            OutlinedButton({
                tap()
                selected = if (task.offline) ReviewedReport.receipt(task, currentProject, oldReference)
                    else ReviewedReport.preview(task, currentProject, oldReference)
                error = selected == null
            }, Modifier.fillMaxWidth()) {
                Text(if (task.offline) stringResource(R.string.receipt_source_row, task.goal) else task.goal,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        return
    }
    if (!source.current(mailbox.tasks, currentProject)) {
        Text(stringResource(R.string.report_source_changed), color = MaterialTheme.colorScheme.error)
    } else {
        candidates.singleOrNull { source.current(listOf(it), currentProject) }?.let {
            Text(stringResource(R.string.ni_origin, it.goal))
        }
        ReportSelection(source, hasDraft) { item ->
            if (source.current(letters.state.value.tasks, currentProject)) {
                fill(item)
                open = false
            } else error = true
            selected = null
        }
    }
    TextButton(
        { tap(); selected = null },
        colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)
    ) { Text(stringResource(R.string.report_source_back)) }
}

@Composable
private fun ReportSelection(source: ReviewedReport, hasDraft: Boolean, fill: (Evidence) -> Unit) {
    val tap = rememberActionHaptic()
    val label = stringResource(if (source.receipt) R.string.receipt_source_title else R.string.report_source_title)
    var value by remember(source) { mutableStateOf(TextFieldValue(source.text)) }
    val range = value.selection
    val item = remember(source, range, label) { source.excerpt(range.min, range.max, label) }
    var confirm by remember(source, item) { mutableStateOf(false) }
    if (source.receipt) Text(stringResource(R.string.exchange_untrusted), style = MaterialTheme.typography.bodySmall)
    Text(stringResource(R.string.report_source_notice), style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(value, { value = it }, Modifier.fillMaxWidth(), readOnly = true, maxLines = 8)
    if (item == null) {
        if (!range.collapsed) Text(stringResource(R.string.report_source_limit), color = MaterialTheme.colorScheme.error)
        return
    }
    Text(stringResource(R.string.report_source_preview), style = MaterialTheme.typography.titleSmall)
    Text(item.excerpt, style = MaterialTheme.typography.bodyMedium)
    Text(stringResource(R.string.report_source_check), style = MaterialTheme.typography.bodySmall)
    Button({
        tap()
        if (hasDraft) confirm = true else fill(item)
    }) { Text(stringResource(R.string.report_source_fill, item.excerpt.length)) }
    if (confirm) ConfirmMaterialReplacement({ confirm = false }) {
        confirm = false
        fill(item)
    }
}

@Composable
internal fun ConfirmMaterialReplacement(cancel: () -> Unit, replace: () -> Unit) {
    val tap = rememberActionHaptic()
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(stringResource(R.string.report_source_replace)) },
        text = { Text(stringResource(R.string.report_source_warning)) },
        confirmButton = { TextButton(
            { tap(); replace() },
            colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)
        ) {
            Text(stringResource(R.string.report_source_confirm))
        } },
        dismissButton = { TextButton(
            cancel,
            colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)
        ) { Text(stringResource(R.string.report_source_keep)) } }
    )
}
