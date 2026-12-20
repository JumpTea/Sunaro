// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.shell.SunaroViewModel
import kotlinx.coroutines.*
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.hub.Hint
import io.sunaro.app.core.mail.MailDraft
import io.sunaro.app.core.mail.MailReply
import io.sunaro.app.ui.mail.ConfirmInlineReply

@Composable
internal fun ChannelReplies(vm: SunaroViewModel, close: () -> Unit) {
    val context = LocalContext.current
    val service = vm.core.letters
    val box by service.state.collectAsStateWithLifecycle()
    val currentSettings by vm.settings.collectAsStateWithLifecycle()
    val access = InboxAccess.read(context, currentSettings)
    val slack = activePermit(box, NimTool.SLACK)
    val sms = activePermit(box, NimTool.SMS)
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    SunaroSheet(stringResource(R.string.nt_direct), close) {
        Text(stringResource(R.string.ns_reply_info), style = MaterialTheme.typography.bodySmall)
        if (!box.paused && access.notifications) {
            if (!slack || !sms) Row {
                for (tool in listOf(NimTool.SLACK, NimTool.SMS)) {
                    if (!box.permits(tool)) TextButton({
                        scope.launch { failed = !service.tools.grant(tool, true) }
                    }) {
                        Text(stringResource(if (tool == NimTool.SLACK) R.string.ns_slack else R.string.ns_sms))
                    }
                }
            }
            if (failed) Text(stringResource(R.string.nt_save_failed))
            if (!slack && !sms) return@SunaroSheet
            val items by vm.core.infoBuffer.itemsFlow.collectAsStateWithLifecycle()
            var undo by remember(slack, sms) { mutableStateOf<InfoItem?>(null) }
            DraftField(query, stringResource(R.string.ns_search), 60) { query = it }
            undo?.let { saved ->
                val channel = MailReply.channel(saved)
                if (channel != null && box.permits(channel) && access.allows(saved) && saved.copy(handled = true) in items) {
                    TextButton({
                        scope.launch {
                            failed = !withContext(Dispatchers.IO) {
                                service.state.value.permits(channel) && !service.state.value.paused &&
                                    saved.copy(handled = true) in vm.core.infoBuffer.all() &&
                                    InboxAccess.read(context, vm.settings.value).allows(saved) &&
                                    vm.core.infoBuffer.markHandled(saved.id, false)
                            }
                            if (!failed) undo = null
                        }
                    }) { Text(stringResource(R.string.ns_undo)) }
                }
            }
            val visible = remember(items, box, access, query, slack, sms) {
                SourceHints.conversations(box, items, access, query, System.currentTimeMillis())
            }
            if (visible.isEmpty()) Text(stringResource(R.string.nt_empty))
            visible.forEach { thread ->
                val item = thread.first()
                val tool = MailReply.channel(item) ?: return@forEach
                key(item) {
                    var earlier by remember(thread) { mutableStateOf<InfoItem?>(null) }
                    var body by remember(earlier) { mutableStateOf("") }
                    HorizontalDivider()
                    Text(item.sourceLabel, style = MaterialTheme.typography.labelLarge)
                    Text(item.title)
                    if (thread.size > 1) {
                        var open by remember { mutableStateOf(query.isNotBlank()) }
                        TextButton({ open = !open }) {
                            Text(stringResource(if (open) R.string.ns_fold else R.string.ns_thread, thread.size))
                        }
                        if (open) thread.drop(1).asReversed().forEach { prior ->
                            Text(prior.body, style = MaterialTheme.typography.bodySmall)
                            if (body.isBlank() && ReplyOutline.build(item, prior) != null) {
                                FilterChip(earlier == prior, { earlier = prior.takeUnless { it == earlier } },
                                    { Text(stringResource(R.string.ns_context)) })
                            }
                        }
                    }
                    Text(item.body)
                    val outline = remember(item, earlier) { ReplyOutline.build(item, earlier) }
                    if (body.isBlank() && outline != null) {
                        val suggestion = outline.localText()
                        TextButton({ body = suggestion }) { Text(stringResource(R.string.ns_draft, suggestion)) }
                    }
                    DraftField(body, stringResource(R.string.nt_body), 2000, maxLines = 5) { body = it }
                    if (body.isNotBlank()) ConfirmInlineReply(vm, item, MailDraft("", "", body)) {
                        val current = service.state.value
                        val background = earlier
                        !current.paused && current.permits(tool) &&
                            SourceHints.conversations(current, vm.core.infoBuffer.itemsFlow.value,
                                InboxAccess.read(context, vm.settings.value), query, System.currentTimeMillis())
                                .any { it.first() == item && (background == null || background in it) }
                    }
                    TextButton({
                        scope.launch {
                            failed = !withContext(Dispatchers.IO) {
                                service.state.value.permits(tool) && !service.state.value.paused &&
                                    item in vm.core.infoBuffer.all() && InboxAccess.read(context, vm.settings.value).allows(item) &&
                                    vm.core.infoBuffer.markHandled(item.id)
                            }
                            if (!failed) undo = item
                        }
                    }) { Text(stringResource(R.string.ns_mark)) }
                }
            }
        }
        TextButton(close) { Text(stringResource(R.string.settings_back)) }
    }
}

@Composable
private fun ReplyOutline.localText(): String {
    val intentText = when (intent) {
        Hint.CANCELLED -> R.string.ns_cancelled
        Hint.CHANGE -> R.string.ns_changed
        Hint.APPOINTMENT -> R.string.ns_meeting
        Hint.TASK -> if (urgent) R.string.ns_urgent else R.string.ns_task
        else -> R.string.ns_received
    }
    return when {
        intent == Hint.CANCELLED -> stringResource(intentText)
        newTime != null && oldTime != null -> stringResource(R.string.ns_recheck, oldTime, newTime)
        newTime != null -> stringResource(R.string.ns_when, newTime)
        oldTime != null -> stringResource(R.string.ns_previous, oldTime)
        else -> stringResource(intentText)
    }
}
