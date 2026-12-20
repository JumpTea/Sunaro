// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.mail

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import io.sunaro.app.R
import io.sunaro.app.core.letters.LetterBox
import io.sunaro.app.core.mail.*
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.CancellationException

@Composable
internal fun CombinedInboxDialog(choices: List<MailAccount>, accounts: MailAccounts,
    letters: LetterBox, initialQuery: String = "", period: MailPeriod? = null,
    replyText: String? = null, close: () -> Unit) {
    val zone = remember { java.time.ZoneId.systemDefault() }
    val day = remember { java.time.LocalDate.now(zone) }
    var finishWindow by remember { mutableStateOf(false) }
    val scroll = rememberLazyListState()
    var selected by remember { mutableStateOf(emptyList<MailAccount>()) }
    var request by remember { mutableStateOf(emptyList<MailAccount>()) }
    var result by remember { mutableStateOf<CombinedInbox?>(null) }
    var query by remember { mutableStateOf(initialQuery) }
    var remote by remember { mutableStateOf(false) }
    var includeBody by remember { mutableStateOf(false) }
    var term by remember { mutableStateOf(initialQuery) }
    var confirmed by remember { mutableStateOf<InboxSearch?>(null) }
    val candidate = remember(term, includeBody) { InboxSearch.create(term, includeBody) }
    var opened by remember { mutableStateOf<AccountHeader?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    val threads = remember(result) { InboxThreads(result?.rows.orEmpty().map { it.header }) }
    LaunchedEffect(request, result == null) { scroll.scrollToItem(0) }
    LaunchedEffect(request, loading) {
        if (loading && request.isNotEmpty()) {
            result = try {
                if (finishWindow) accounts.finishWindow(request, requireNotNull(result))
                else accounts.combined(request, result, confirmed, refreshing)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                CombinedInbox(emptyList(), request)
            }
            if (refreshing) scroll.scrollToItem(0)
            finishWindow = false
            refreshing = false
            loading = false
        }
    }
    opened?.let {
        BodyDialog(it.account, accounts, letters, it.header, close, replyText) { opened = null }
        return
    }
    Dialog(onDismissRequest = close) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).padding(SunaroSpace.md)) {
                LazyColumn(Modifier.weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                    if (request.isEmpty()) item {
                        if (replyText != null) Text(stringResource(R.string.nim_pick_reply))
                        Row(Modifier.fillMaxWidth().toggleable(remote, role = androidx.compose.ui.semantics.Role.Checkbox) {
                            remote = it
                            includeBody = false
                        }.heightIn(min = 48.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Checkbox(remote, null)
                            Text(stringResource(R.string.mail_search_all))
                        }
                        if (remote) {
                            Text(stringResource(R.string.mail_search_scope), style = MaterialTheme.typography.bodySmall)
                            Row(Modifier.fillMaxWidth().toggleable(includeBody, role = androidx.compose.ui.semantics.Role.Checkbox) {
                                includeBody = it
                            }.heightIn(min = 48.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Checkbox(includeBody, null)
                                Text(stringResource(R.string.mail_search_body))
                            }
                            OutlinedTextField(term, { term = it }, singleLine = true,
                                isError = term.isNotEmpty() && candidate == null,
                                label = { Text(stringResource(if (includeBody) R.string.mail_search_term_body else R.string.mail_search_term)) })
                            if (term.isNotEmpty() && candidate == null) Text(stringResource(R.string.mail_search_invalid))
                        } else Text(stringResource(R.string.mail_combined_scope))
                    }
                    if (request.isEmpty() && !remote && query.isNotBlank()) item {
                        Text(stringResource(R.string.home_mail_filter, query))
                    }
                    val snapshot = result
                    when {
                        request.isEmpty() -> items(choices) { account ->
                            Row(Modifier.fillMaxWidth().toggleable(
                                value = account in selected, enabled = account in selected || selected.size < 3,
                                role = androidx.compose.ui.semantics.Role.Checkbox,
                                onValueChange = { on -> selected = if (on) selected + account else selected - account }
                            ).heightIn(min = 48.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Checkbox(account in selected, null, enabled = account in selected || selected.size < 3)
                                Text(account.address)
                            }
                        }
                        snapshot == null -> item { LinearProgressIndicator() }
                        else -> {
                            confirmed?.let { search ->
                                item {
                                    Text(stringResource(if (search.includeBody) R.string.mail_search_in_body
                                        else R.string.mail_search_result, search.term))
                                }
                            }
                            items(request) { account ->
                                Text(stringResource(when (account) {
                                    in snapshot.unavailable -> if (confirmed != null) R.string.mail_search_failed
                                        else R.string.mail_combined_failed
                                    in snapshot.interrupted -> R.string.mail_combined_interrupted
                                    else -> R.string.mail_combined_ok
                                }, account.address, snapshot.rows.count { it.account == account }))
                                if (account in snapshot.limited) Text(stringResource(R.string.mail_search_limited))
                            }
                            item {
                                OutlinedTextField(query, { query = it.take(100) }, singleLine = true,
                                    label = { Text(stringResource(R.string.mail_recent_filter)) })
                            }
                            if (loading) item { LinearProgressIndicator() }
                            else if (snapshot.next.isNotEmpty()) item {
                                if (period != null) FilledTonalButton({ finishWindow = true; loading = true }) {
                                    Text(stringResource(R.string.nim_mail_finish))
                                } else FilledTonalButton({ loading = true }) {
                                    Text(stringResource(R.string.mail_combined_more, snapshot.next.size))
                                }
                            } else if (snapshot.rows.isNotEmpty()) item { Text(stringResource(R.string.mail_combined_end)) }
                            val visible = period?.let { snapshot.within(it, day, zone, query) } ?: snapshot.matches(query)
                            if (period != null) {
                                val start = day.minusDays(period.startAgo)
                                val end = day.minusDays(period.endAgo)
                                item {
                                    val dates = if (start == end) start.toString()
                                        else stringResource(R.string.nim_mail_range, start, end)
                                    Text(stringResource(R.string.nim_mail_day, dates, visible.size),
                                        style = MaterialTheme.typography.titleMedium)
                                }
                                items(visible.groupBy { it.header.from }.entries.toList()) { (sender, rows) ->
                                    Text(stringResource(R.string.nim_mail_sender,
                                        sender.ifBlank { stringResource(R.string.mail_recent_missing) },
                                        rows.joinToString("、") { it.header.subject.take(80).ifBlank { "—" } }))
                                }
                            }
                            if (visible.isEmpty() && snapshot.unavailable.size < request.size)
                                item { Text(stringResource(R.string.mail_recent_no_match)) }
                            items(visible, key = { it.number }) { item ->
                                HorizontalDivider()
                                Text(item.account.address, style = MaterialTheme.typography.labelLarge)
                                Text(stringResource(R.string.mail_recent_title, item.number,
                                    item.header.subject.ifBlank { stringResource(R.string.mail_recent_missing) }))
                                Text(item.header.from, style = MaterialTheme.typography.bodyMedium)
                                Text(item.header.date, style = MaterialTheme.typography.bodySmall)
                                ThreadActions(item.header, threads, !loading) { header ->
                                    opened = snapshot.rows.firstOrNull { it.header === header }
                                }
                            }
                        }
                    }
                }
                FlowRow {
                    if (request.isEmpty()) Button({
                        confirmed = if (remote) candidate ?: return@Button else null
                        if (remote) query = ""
                        request = selected
                        loading = true
                    }, enabled = selected.size in 1..3 && (!remote || candidate != null)) {
                        Text(stringResource(if (remote) R.string.mail_search_confirm else R.string.mail_combined_query))
                    } else if (result != null && !loading) TextButton({
                        result = null
                        request = emptyList()
                        query = ""
                        term = ""
                        confirmed = null
                        includeBody = false
                        remote = false
                        selected = emptyList()
                    }) {
                        Text(stringResource(R.string.mail_combined_choose))
                    }
                    if (result != null && confirmed == null && !loading) TextButton({
                        refreshing = true
                        loading = true
                    }) { Text(stringResource(R.string.mail_recent_reload)) }
                    TextButton(close) { Text(stringResource(R.string.mail_recent_close)) }
                }
            }
        }
    }
}

@Composable
internal fun HomeMailDialog(accounts: MailAccounts, letters: LetterBox, initialQuery: String,
    manage: () -> Unit, period: MailPeriod? = null, compose: MailDraft? = null,
    replyText: String? = null, close: () -> Unit) {
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { close() }
    var choices by remember { mutableStateOf<List<MailAccount>?>(null) }
    var unavailable by remember { mutableStateOf(false) }
    LaunchedEffect(accounts) {
        try {
            val directory = accounts.directory()
            unavailable = directory.unavailable > 0
            choices = directory.accounts.filter { !it.paused &&
                (compose != null || it.incoming == MailCheck.OK) &&
                (compose == null && replyText == null || it.outgoing == MailCheck.OK) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            unavailable = true
            choices = emptyList()
        }
    }
    val loaded = choices
    if (loaded != null && loaded.isNotEmpty()) {
        if (compose == null) CombinedInboxDialog(loaded, accounts, letters, initialQuery, period, replyText, close)
        else {
            var chosen by remember { mutableStateOf(loaded.singleOrNull()) }
            val sender = chosen
            if (sender != null) AccountDraft(accounts, sender, initial = compose, close = close)
            else AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.nim_sender)) },
                text = { LazyColumn { items(loaded) { account ->
                    TextButton({ chosen = account }) { Text(account.address) }
                } } }, confirmButton = { TextButton(close) { Text(stringResource(R.string.mail_accounts_cancel)) } })
        }
    } else {
        AlertDialog(onDismissRequest = close, text = {
            if (loaded == null) LinearProgressIndicator()
            else Text(stringResource(when {
                unavailable -> R.string.home_mail_error
                compose != null || replyText != null -> R.string.nim_sender_empty
                else -> R.string.home_mail_empty
            }))
        }, confirmButton = {
            if (loaded != null) TextButton({ close(); manage() }) { Text(stringResource(R.string.mail_assistant_title)) }
        }, dismissButton = {
            TextButton(close) { Text(stringResource(R.string.mail_accounts_cancel)) }
        })
    }
}
