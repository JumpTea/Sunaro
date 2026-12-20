// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.mail

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import io.sunaro.app.core.mail.*

@Composable
internal fun WatchControls(account: MailAccount, accounts: MailAccounts, enabled: Boolean,
    apply: (Boolean, String, Boolean, Boolean) -> Unit) {
    var show by remember { mutableStateOf(false) }
    TextButton({ show = true }, enabled = enabled) {
        Text(stringResource(if (account.autoTo.isEmpty()) R.string.nim_watch else R.string.nim_watch_enabled))
    }
    if (!show) return
    var alerts by remember { mutableStateOf(account.alerts) }
    var auto by remember { mutableStateOf(account.autoTo.isNotEmpty()) }
    var contextual by remember { mutableStateOf(account.contextualReply) }
    var target by remember { mutableStateOf(account.autoTo) }
    var uncertain by remember { mutableStateOf<Boolean?>(null) }
    var reviewed by remember(auto, target) { mutableStateOf(false) }
    LaunchedEffect(account) { uncertain = accounts.watchUncertain(account) }
    val recipient = if (auto) target.trim() else ""
    AlertDialog(onDismissRequest = { show = false }, title = { Text(account.address) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(stringResource(R.string.nim_watch_notice))
            Row {
                Checkbox(alerts, { alerts = it })
                Text(stringResource(R.string.nim_watch_alert))
            }
            Row {
                Checkbox(auto, { auto = it }, enabled = account.outgoing == MailCheck.OK)
                Text(stringResource(R.string.nim_watch_auto))
            }
            if (uncertain == true) Text(stringResource(R.string.nim_watch_unknown))
            if (auto) {
                OutlinedTextField(target, { target = it.take(254) }, singleLine = true,
                    label = { Text(stringResource(R.string.nim_watch_target)) })
                Row {
                    Checkbox(contextual, { contextual = it })
                    Text(stringResource(R.string.nim_watch_read))
                }
                Text(stringResource(R.string.nim_watch_scope))
                if (contextual) Text(stringResource(R.string.nim_watch_variants))
                if (uncertain == true) Row {
                    Checkbox(reviewed, { reviewed = it })
                    Text(stringResource(R.string.nim_watch_reviewed))
                }
            }
        }
    }, confirmButton = {
        TextButton({
            show = false
            apply(alerts, recipient, auto && reviewed, auto && contextual)
        }, enabled = enabled && (!auto || (uncertain == false || reviewed) && MailDraft.validAddress(recipient) &&
            !recipient.equals(account.address, true))) {
            Text(stringResource(if (auto) R.string.nim_watch_enable else R.string.nim_watch_save))
        }
    }, dismissButton = {
        TextButton({ show = false }) { Text(stringResource(R.string.mail_accounts_cancel)) }
    })
}
