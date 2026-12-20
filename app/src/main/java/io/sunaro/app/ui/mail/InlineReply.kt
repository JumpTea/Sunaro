// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.mail

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.sunaro.app.R
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.mail.*
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun inlineReply(vm: SunaroViewModel, item: InfoItem): Boolean {
    val supported by produceState(false, item) {
        value = withContext(Dispatchers.IO) { vm.core.prepareMailReply(item) != null }
    }
    if (!supported) return false
    var inline by remember(item) { mutableStateOf(true) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        FilterChip(inline, { inline = true }, { Text(stringResource(R.string.mail_inline_channel)) })
        FilterChip(!inline, { inline = false }, { Text(stringResource(R.string.mail_other_channel)) })
    }
    if (inline) Text(stringResource(R.string.mail_inline_hint, item.sourceLabel),
        style = MaterialTheme.typography.bodySmall)
    return inline
}

@Composable
internal fun ConfirmInlineReply(
    vm: SunaroViewModel, item: InfoItem, draft: MailDraft, available: () -> Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var review by remember(item, draft) { mutableStateOf<MailReply?>(null) }
    var pending by remember(item) { mutableStateOf(false) }
    var outcome by remember(item) { mutableStateOf<MailReplyResult?>(null) }
    val submitted = outcome != null
    Button({
        if (!pending && !submitted && available()) {
            focus.clearFocus()
            pending = true
            scope.launch {
                try {
                    review = withContext(Dispatchers.IO) { vm.core.prepareMailReply(item) }
                    if (review == null) outcome = MailReplyResult.EXPIRED
                } finally {
                    pending = false
                }
            }
        }
    }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !submitted && !pending && draft.validBody) {
        Text(stringResource(R.string.mail_inline_review))
    }
    outcome?.let { result ->
        Text(stringResource(when (result) {
            MailReplyResult.EXPIRED -> R.string.mail_inline_stale
            MailReplyResult.HANDED_OFF -> R.string.mail_inline_handed
            MailReplyResult.UNKNOWN -> R.string.mail_inline_unknown
        }))
    }
    review?.let { action ->
        val body = draft.body
        SunaroSheet(stringResource(R.string.mail_inline_review), { review = null }) {
            Text(item.sourceLabel, style = MaterialTheme.typography.labelLarge)
            Text(item.title, style = MaterialTheme.typography.titleMedium)
            Text(item.body, style = MaterialTheme.typography.bodyMedium)
            HorizontalDivider()
            Text(stringResource(R.string.mail_inline_response), style = MaterialTheme.typography.titleMedium)
            SelectionContainer { Text(body) }
            Text(stringResource(R.string.mail_inline_warning), style = MaterialTheme.typography.bodySmall)
            Button({
                if (!pending && review === action && !submitted && available() &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    review = null
                    pending = true
                    scope.launch {
                        try {
                            outcome = withContext(Dispatchers.IO) {
                                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) MailReplyResult.EXPIRED
                                else action.confirm(item, body, draft.body,
                                    InboxAccess.read(context, vm.settings.value))
                            }
                        } finally {
                            pending = false
                        }
                    }
                }
            }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text(stringResource(R.string.mail_inline_confirm))
            }
            OutlinedButton({ review = null }, Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.mail_assistant_continue_edit))
            }
        }
    }
}
