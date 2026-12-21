// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.mail

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.sunaro.app.R
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.letters.LetterBox
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

@Composable
private fun MailDialog(
    dismiss: () -> Unit,
    content: @Composable (layout: Modifier, actions: Modifier) -> Unit
) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.safeDrawingPadding().padding(SunaroSpace.sm).widthIn(max = 640.dp)) {
            val short = maxHeight < 400.dp
            val inset = if (short) SunaroSpace.xs else SunaroSpace.md
            val layout = Modifier.fillMaxWidth().fillMaxHeight(if (short) 1f else 0.92f)
                .padding(horizontal = SunaroSpace.md, vertical = inset)
            // Keep the message scrollable even if the actions wrap above the keyboard.
            val actions = Modifier.fillMaxWidth().heightIn(max = maxHeight * 0.45f)
                .verticalScroll(rememberScrollState())
            content(layout, actions)
        }
    }
}

@Composable
internal fun InboxDialog(account: MailAccount, accounts: MailAccounts, letters: LetterBox, close: () -> Unit) {
    var pages by remember(account) { mutableStateOf(emptyList<InboxPage>()) }
    var index by remember(account) { mutableIntStateOf(0) }
    var refresh by remember(account) { mutableStateOf(false) }
    var opened by remember(account) { mutableStateOf<InboxHeader?>(null) }
    var query by remember(account) { mutableStateOf("") }
    var moreError by remember(account) { mutableStateOf<MailCheck?>(null) }
    val scroll = rememberLazyListState()
    val page = if (refresh) null else pages.getOrNull(index)
    val visible = remember(pages, index, query) { pages.visibleHeaders(index, query) }
    val threads = remember(pages) { InboxThreads(pages.flatMap { it.rows }) }
    val searching = query.isNotBlank()
    LaunchedEffect(account, index, refresh) {
        scroll.scrollToItem(0)
        if (page != null) return@LaunchedEffect
        moreError = null
        val response = try {
            if (refresh) accounts.refresh(account, pages.flatMap { it.rows })
            else accounts.page(account, pages.lastOrNull()?.next)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            InboxPage(MailCheck.UNSUPPORTED)
        }
        ensureActive()
        if (response == null) close()
        else if (refresh) {
            if (!response.expired && response.check == MailCheck.NETWORK && pages.firstOrNull()?.check == MailCheck.OK) {
                moreError = response.check
            } else {
                pages = listOf(response)
                index = 0
            }
            refresh = false
        } else if (response.expired) {
            pages = listOf(response)
            index = 0
        } else if (response.check != MailCheck.OK && pages.isNotEmpty()) {
            moreError = response.check
            index = pages.lastIndex
        } else pages = pages + response
    }
    LaunchedEffect(query) { scroll.scrollToItem(if (query.isEmpty()) 0 else 1) }
    opened?.let { header ->
        BodyDialog(account, accounts, letters, header, close) { opened = null }
        return
    }
    MailDialog(close) { layout, actions ->
        Surface(shape = MaterialTheme.shapes.large) {
            Column(layout) {
                LazyColumn(Modifier.fillMaxWidth().weight(1f), state = scroll,
                    verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                    item {
                        Text(account.address, style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.mail_recent_scope), style = MaterialTheme.typography.bodySmall)
                    }
                    item {
                        OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth(), singleLine = true,
                            label = { Text(stringResource(R.string.mail_recent_filter)) })
                        moreError?.let { Text(stringResource(checkLabel(it))) }
                    }
                    when {
                        page == null -> item { LinearProgressIndicator() }
                        page.expired -> item { Text(stringResource(R.string.mail_recent_expired)) }
                        page.check != MailCheck.OK -> item { Text(stringResource(checkLabel(page.check))) }
                        page.rows.isEmpty() -> item { Text(stringResource(R.string.mail_recent_empty)) }
                        visible.isEmpty() -> item { Text(stringResource(R.string.mail_recent_no_match)) }
                        else -> items(visible, key = { it.value.uid }) { (i, row) ->
                            HorizontalDivider()
                            Text(stringResource(R.string.mail_recent_title, i + 1,
                                row.subject.ifBlank { stringResource(R.string.mail_recent_missing) }),
                                style = MaterialTheme.typography.titleSmall)
                            Text(row.from, style = MaterialTheme.typography.bodyMedium)
                            Text(row.date, style = MaterialTheme.typography.bodySmall)
                            ThreadActions(row, threads, true) { opened = it }
                        }
                    }
                }
                FlowRow(actions, horizontalArrangement = Arrangement.End) {
                    if (searching) {
                        TextButton({ query = "" }) { Text(stringResource(R.string.mail_filter_clear)) }
                        if (page != null && pages.lastOrNull()?.next != null) {
                            TextButton({ index = pages.size }) { Text(stringResource(R.string.mail_filter_more)) }
                        }
                    } else {
                        if (page != null && index > 0) TextButton({ index-- }) { Text(stringResource(R.string.mail_recent_previous)) }
                        if (page?.next != null) TextButton({ index++ }) { Text(stringResource(R.string.mail_recent_next)) }
                    }
                    TextButton({ refresh = true }, enabled = page != null) {
                        Text(stringResource(R.string.mail_recent_reload))
                    }
                    TextButton(close) { Text(stringResource(R.string.mail_recent_close)) }
                }
            }
        }
    }
}

@Composable
internal fun BodyDialog(account: MailAccount, accounts: MailAccounts, letters: LetterBox, header: InboxHeader,
    close: () -> Unit, replyText: String? = null, back: () -> Unit) {
    var replying by remember(header) { mutableStateOf(false) }
    var body by remember(header) { mutableStateOf<MailBody?>(null) }
    LaunchedEffect(header) {
        val response = try {
            accounts.body(account, header)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            MailBody(MailCheck.UNSUPPORTED)
        }
        ensureActive()
        if (response == null || response.expired) close() else body = response
    }
    var showParts by remember(header) { mutableStateOf(false) }
    if (showParts) {
        MailPartsDialog(account, accounts, header, close) { showParts = false }
        return
    }
    val forward = remember(account, header, body) { body?.let { ForwardDraft.prepare(account, header, it) } }
    var forwarding by remember(header) { mutableStateOf(false) }
    if (forwarding && forward != null) {
        AccountDraft(accounts, account, forward = forward) { forwarding = false }
        return
    }
    val origin = body?.reply
    if (replying && origin != null) {
        AccountDraft(accounts, account, origin, header.subject, replyText = replyText) { replying = false }
        return
    }
    MailDialog(back) { layout, actions ->
        Surface(shape = MaterialTheme.shapes.large) {
            Column(layout) {
                LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                    item {
                        Text(account.address, style = MaterialTheme.typography.labelLarge)
                        Text(header.subject, Modifier.padding(vertical = SunaroSpace.xs),
                            style = MaterialTheme.typography.titleMedium)
                        Text(header.from)
                        Text(header.date, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        HorizontalDivider(Modifier.padding(top = SunaroSpace.sm))
                    }
                    val response = body
                    when {
                        response == null -> item { LinearProgressIndicator() }
                        response.text != null -> {
                            mailText(response.text)
                            item {
                                if (response.firstPartOnly) Text(stringResource(R.string.mail_body_partial),
                                    style = MaterialTheme.typography.bodySmall)
                                else MeetingPreview(account, accounts, letters, header, response.text)
                            }
                        }
                        response.check == MailCheck.UNSUPPORTED -> item { Text(stringResource(R.string.mail_body_unsupported)) }
                        else -> item { Text(stringResource(checkLabel(response.check))) }
                    }
                }
                FlowRow(actions, horizontalArrangement = Arrangement.End) {
                    if (body != null) TextButton({ showParts = true }) {
                        Text(stringResource(R.string.mail_parts_open))
                    }
                    if (origin != null && account.outgoing == MailCheck.OK) {
                        TextButton({ replying = true }) { Text(stringResource(R.string.mail_reply_draft_new)) }
                    }
                    if (forward != null) {
                        TextButton({ forwarding = true }) { Text(stringResource(R.string.mail_forward)) }
                    }
                    TextButton(back) { Text(stringResource(R.string.mail_body_back)) }
                }
            }
        }
    }
}

internal fun LazyListScope.mailText(text: String) {
    if (text.isBlank()) item { Text(stringResource(R.string.mail_body_empty)) }
    else items((text.length + 1199) / 1200) { index ->
        val start = index * 1200
        val end = minOf(start + 1200, text.length)
        val from = if (start > 0 && text[start].isLowSurrogate() && text[start - 1].isHighSurrogate()) start - 1 else start
        val to = if (end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end - 1 else end
        Text(text.substring(from, to))
    }
}

@Composable
private fun MeetingPreview(account: MailAccount, accounts: MailAccounts, letters: LetterBox,
    header: InboxHeader, body: String) {
    val scope = rememberCoroutineScope()
    val preview = remember(header, body) {
        accounts.meetings.preview(header, body, System.currentTimeMillis())
    } ?: return
    var saving by remember { mutableStateOf(false) }
    var feedback by remember { mutableIntStateOf(0) }
    val time = DateFormat.getDateTimeInstance().format(Date(requireNotNull(preview.start)))
    HorizontalDivider(Modifier.padding(vertical = SunaroSpace.sm))
    Text(stringResource(R.string.mail_meeting_preview, preview.text, time),
        style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.mail_meeting_scope), Modifier.padding(vertical = SunaroSpace.sm),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (feedback != 0) Text(stringResource(feedback),
        Modifier.padding(bottom = SunaroSpace.sm).semantics { liveRegion = LiveRegionMode.Polite },
        color = if (feedback == R.string.mail_meeting_failed) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.primary)
    Button({
        if (!saving) {
            saving = true
            scope.launch {
                try {
                    val flow = letters.state.value.workflow
                    val existing = flow.steps.any { it.mailVersion == preview.mailVersion && it.start == preview.start }
                    val checked = accounts.approveMeeting(account, header, body, System.currentTimeMillis())
                    feedback = when {
                        checked != preview -> R.string.mail_meeting_failed
                        existing -> R.string.mail_meeting_renewed
                        letters.tools.update(flow, additions = listOf(checked), currentMail = {
                            accounts.meetings.current(it, System.currentTimeMillis())
                        }) != null -> R.string.mail_meeting_added
                        else -> R.string.mail_meeting_failed
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    feedback = R.string.mail_meeting_failed
                } finally {
                    saving = false
                }
            }
        }
    }, modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = SunaroSpace.md, vertical = SunaroSpace.md),
        enabled = !saving && (feedback == 0 || feedback == R.string.mail_meeting_failed)) {
        Text(stringResource(R.string.mail_meeting_confirm), textAlign = TextAlign.Center)
    }
}
