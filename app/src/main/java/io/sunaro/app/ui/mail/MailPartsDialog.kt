// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.mail

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import io.sunaro.app.R
import io.sunaro.app.core.mail.*
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

@Composable
internal fun MailPartsDialog(account: MailAccount, accounts: MailAccounts, header: InboxHeader,
    expired: () -> Unit, back: () -> Unit) {
    var index by remember(header) { mutableStateOf<MailParts?>(null) }
    var selected by remember(header) { mutableStateOf<MailPart?>(null) }
    var preview by remember(header) { mutableStateOf<MailBody?>(null) }
    val scroll = rememberLazyListState()
    LaunchedEffect(header) {
        val result = try { accounts.parts(account, header) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { MailParts(MailCheck.NETWORK) }
        ensureActive()
        if (result == null || result.expired) expired() else index = result
    }
    LaunchedEffect(selected) {
        val part = selected ?: return@LaunchedEffect
        val result = try { accounts.part(account, header, part) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { MailBody(MailCheck.NETWORK) }
        ensureActive()
        if (result == null || result.expired) expired() else preview = result
    }
    fun leave() {
        if (selected == null) back() else {
            selected = null
            preview = null
        }
    }
    Dialog(onDismissRequest = ::leave) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).padding(SunaroSpace.md)) {
                val current = selected
                val result = index
                val content = preview
                LazyColumn(Modifier.weight(1f), state = if (current == null) scroll else rememberLazyListState(),
                    verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                    item {
                        Text(account.address, style = MaterialTheme.typography.labelLarge)
                        Text(header.subject, style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.mail_parts_scope), style = MaterialTheme.typography.bodySmall)
                    }
                    when {
                        result == null -> item { LinearProgressIndicator() }
                        result.check != MailCheck.OK -> item { Text(stringResource(R.string.mail_parts_failed)) }
                        current == null -> items(result.items, key = { it.section }) { part ->
                            HorizontalDivider()
                            Text(stringResource(if (part.attachment) R.string.mail_attachment_label else R.string.mail_section_label,
                                part.section, part.type, part.size))
                            part.displayName?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
                            if (part.readable) TextButton({ selected = part }) {
                                Text(stringResource(if (part.attachment) R.string.mail_attachment_read else R.string.mail_section_read))
                            }
                        }
                        content == null -> item { LinearProgressIndicator() }
                        content.text == null -> item { Text(stringResource(R.string.mail_parts_failed)) }
                        else -> {
                            item { Text(stringResource(if (current.attachment) R.string.mail_attachment_label else R.string.mail_section_label,
                                current.section, current.type, current.size))
                                current.displayName?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
                            }
                            mailText(content.text)
                        }
                    }
                }
                TextButton(::leave) { Text(stringResource(if (current == null) R.string.mail_parts_back else R.string.mail_parts_list)) }
            }
        }
    }
}
