// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.mail

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import io.sunaro.app.core.mail.InboxHeader
import io.sunaro.app.core.mail.InboxThreads

@Composable
internal fun ThreadActions(row: InboxHeader, threads: InboxThreads, enabled: Boolean, open: (InboxHeader) -> Unit) {
    var expanded by remember(row) { mutableStateOf(false) }
    val related = remember(row, threads) { threads.related(row) }
    Text(stringResource(if (row.answeredFlag) R.string.mail_answered_flag else R.string.mail_answer_unknown),
        style = MaterialTheme.typography.bodySmall)
    FlowRow {
        TextButton({ open(row) }, enabled = enabled) { Text(stringResource(R.string.mail_body_open)) }
        if (related.isNotEmpty()) TextButton({ expanded = !expanded }, enabled = enabled) {
            Text(if (expanded) stringResource(R.string.mail_thread_hide)
                else stringResource(R.string.mail_thread_show, related.size))
        }
    }
    if (expanded && related.isNotEmpty()) {
        Text(stringResource(R.string.mail_thread_scope), style = MaterialTheme.typography.bodySmall)
        for (other in related) {
            TextButton({ open(other) }, enabled = enabled) {
                Text(listOf(other.subject.ifBlank { stringResource(R.string.mail_recent_missing) },
                    other.from, other.date).joinToString("\n"), maxLines = 5,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
}
