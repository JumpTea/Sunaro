// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.mail

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import io.sunaro.app.R
import io.sunaro.app.core.mail.*
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
internal fun MailAccountScreen(
    accounts: MailAccounts,
    letters: io.sunaro.app.core.letters.LetterBox,
    showTitle: Boolean = true
) {
    val scope = rememberCoroutineScope()
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val focus = LocalFocusManager.current
    val tap = rememberActionHaptic()
    val scroll = rememberScrollState()
    var rows by remember { mutableStateOf<List<MailAccount>?>(null) }
    var unavailable by remember { mutableIntStateOf(0) }
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var replacing by remember { mutableStateOf<MailAccount?>(null) }
    var removing by remember { mutableStateOf<MailAccount?>(null) }
    var result by remember { mutableStateOf<MailResult?>(null) }
    var pickingFile by remember { mutableStateOf(false) }
    var drafting by remember { mutableStateOf<MailAccount?>(null) }
    var combining by remember { mutableStateOf(false) }
    var browsing by remember { mutableStateOf<MailAccount?>(null) }
    var reading by remember { mutableStateOf<MailAccount?>(null) }
    var counts by remember { mutableStateOf<Pair<MailAccount, InboxResult>?>(null) }
    val feedback = remember { BringIntoViewRequester() }
    var job by remember { mutableStateOf<Job?>(null) }
    val busy = job != null
    val normalized = address.trim().lowercase()
    val service = MailService.resolve(normalized)

    fun reset() {
        replacing = null
        address = ""
        code = ""
        focus.clearFocus()
    }
    fun runAction(retry: Boolean = false, action: suspend () -> MailResult?) {
        if (job != null) return
        result = null
        val task = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                result = action()
                val directory = accounts.directory(retry)
                rows = directory.accounts
                if (directory.unavailable == 0 || directory.accounts.any { it.watchId.isNotEmpty() })
                    io.sunaro.app.core.mail.NimMailWorker.schedule(app, directory.accounts.any { it.watchId.isNotEmpty() })
                unavailable = directory.unavailable
                counts = counts?.takeIf { it.first in rows.orEmpty() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                result = MailResult(MailChange.STORAGE)
            } finally {
                reading = null
                job = null
            }
        }
        job = task
        task.start()
    }
    LaunchedEffect(result) {
        if (result != null) {
            withFrameNanos { }
            feedback.bringIntoView()
        }
    }
    LaunchedEffect(accounts) { runAction(retry = true) { null } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        code = ""
        browsing = null
        if (!pickingFile) drafting = null
        combining = false
    }

    val config = LocalConfiguration.current
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val gutter = if (window.width < with(density) { (360 * fontScale).dp.roundToPx() }) SunaroSpace.md else SunaroSpace.gutter
    Column(Modifier.fillMaxSize().verticalScroll(scroll)
        .padding(start = gutter, end = gutter, top = SunaroSpace.xs, bottom = SunaroSpace.xxl),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        if (showTitle) Text(stringResource(R.string.mail_accounts), style = MaterialTheme.typography.titleLarge)
        if (unavailable > 0 || (rows == null && !busy && result != null)) {
            if (unavailable > 0) Text(stringResource(R.string.mail_accounts_unavailable, unavailable),
                color = MaterialTheme.colorScheme.error)
            TextButton({ runAction(retry = true) { null } }, enabled = !busy) {
                Text(stringResource(R.string.mail_accounts_retry))
            }
        }
        Text(stringResource(R.string.mail_accounts_detail), style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(address, { address = it.take(100); result = null; code = "" },
            Modifier.fillMaxWidth(), enabled = !busy && replacing == null, singleLine = true,
            label = { Text(stringResource(R.string.mail_accounts_address)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
        Text(if (service == null) stringResource(R.string.mail_accounts_domain)
            else stringResource(R.string.mail_accounts_target, service.domain),
            style = MaterialTheme.typography.bodySmall)
        val invalidCode = code.isNotEmpty() && !validMailCode(code) &&
            (code.length >= 8 || code.any(Char::isWhitespace))
        OutlinedTextField(code, { code = it.trim().take(129); result = null }, Modifier.fillMaxWidth(),
            enabled = !busy && service != null, singleLine = true,
            label = { Text(stringResource(R.string.mail_accounts_code)) },
            isError = invalidCode,
            supportingText = {
                Text(stringResource(if (invalidCode) R.string.mail_code_invalid else R.string.mail_code_help))
            },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        MailCodeGuide(service, enabled = !busy)
        Text(stringResource(R.string.mail_accounts_scope), style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            Button({
                tap()
                val secret = code
                code = ""
                focus.clearFocus()
                runAction {
                    accounts.connect(normalized, secret, replacing).also {
                        if (it.change == MailChange.SAVED) reset()
                    }
                }
            }, enabled = rows != null && (unavailable == 0 || replacing != null) && !busy && service != null && validMailCode(code)) {
                Text(stringResource(if (reading != null) R.string.mail_accounts_counting else if (busy) R.string.mail_accounts_wait else R.string.mail_accounts_connect))
            }
            if (busy || replacing != null) TextButton({ job?.cancel(); reset() }) {
                Text(stringResource(R.string.mail_accounts_cancel))
            }
        }
        result?.let {
            Column(Modifier.bringIntoViewRequester(feedback)) {
                Text(stringResource(when (it.change) {
                    MailChange.SAVED -> R.string.mail_accounts_saved
                    MailChange.FAILED -> R.string.mail_accounts_failed
                    MailChange.DUPLICATE -> R.string.mail_accounts_duplicate
                    MailChange.STALE -> R.string.mail_accounts_stale
                    MailChange.STORAGE -> R.string.mail_accounts_storage
                }))
                if (it.change == MailChange.FAILED && it.incoming != null && it.outgoing != null)
                    CheckLabels(it.incoming, it.outgoing)
            }
        }
        val choices = rows.orEmpty().filter { !it.paused && it.incoming == MailCheck.OK }
        if (choices.isNotEmpty()) {
            FilledTonalButton({ combining = true }, enabled = !busy && replacing == null) {
                Text(stringResource(R.string.mail_search_entry))
            }
            if (combining) CombinedInboxDialog(choices, accounts, letters) { combining = false }
        }
        rows.orEmpty().forEach { account ->
            HorizontalDivider(Modifier.padding(vertical = SunaroSpace.sm))
            Text(account.address, style = MaterialTheme.typography.titleMedium)
            if (account.paused) Text(stringResource(R.string.mail_accounts_paused))
            CheckLabels(account.incoming, account.outgoing)
            val checkedAt = remember(account.checkedAt, config) {
                DateFormat.getDateTimeInstance().format(Date(account.checkedAt))
            }
            Text(stringResource(R.string.mail_accounts_checked, checkedAt),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!account.paused) {
                TextButton({ drafting = account }, enabled = !busy && replacing == null) {
                    Text(stringResource(R.string.account_draft))
                }
            }
            if (!account.paused && account.incoming == MailCheck.OK) {
                androidx.compose.runtime.key(account.id, account.watchId) {
                    WatchControls(account, accounts, !busy && replacing == null) { alerts, target, reviewed, contextual ->
                        runAction { MailResult(accounts.configureWatch(account, alerts, target, reviewed, contextual)) }
                    }
                }
                counts?.takeIf { it.first == account }?.second?.let { response ->
                    val value = response.count
                    Text(if (value == null) stringResource(R.string.mail_accounts_count_error,
                        stringResource(checkLabel(response.check)))
                    else stringResource(R.string.mail_accounts_count_result, value.total, value.unread))
                }
                FilledTonalButton({ browsing = account }, enabled = !busy && replacing == null) {
                    Text(stringResource(R.string.mail_recent_open))
                }
                if (reading == account) {
                    TextButton({ job?.cancel() }) { Text(stringResource(R.string.mail_accounts_cancel)) }
                } else {
                    FilledTonalButton({
                        tap()
                        counts = null
                        reading = account
                        runAction {
                            val response = accounts.inbox(account) ?: return@runAction MailResult(MailChange.STALE)
                            counts = account to response
                            null
                        }
                    }, enabled = !busy && replacing == null) { Text(stringResource(R.string.mail_accounts_count)) }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                TextButton({
                    tap()
                    runAction { accounts.change(account, false).failure() }
                }, enabled = !busy && replacing == null) {
                    Text(stringResource(if (account.paused) R.string.mail_accounts_resume else R.string.mail_accounts_pause))
                }
                TextButton({
                    reset()
                    result = null
                    replacing = account
                    address = account.address
                    scope.launch { scroll.scrollTo(0) }
                }, enabled = !busy) { Text(stringResource(R.string.mail_accounts_recheck)) }
                TextButton({ removing = account }, enabled = !busy && replacing == null) {
                    Text(stringResource(R.string.mail_accounts_remove))
                }
            }
        }
    }
    drafting?.let { account -> AccountDraft(accounts, account, picking = { pickingFile = it }) { drafting = null } }
    browsing?.let { account ->
        InboxDialog(account, accounts, letters) { browsing = null }
    }
    removing?.let { account ->
        AlertDialog(onDismissRequest = { removing = null },
            text = {
                Text(stringResource(R.string.mail_accounts_question, account.address),
                    Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = {
                TextButton({
                    removing = null
                    tap()
                    runAction { accounts.change(account, true).failure() }
                }) { Text(stringResource(R.string.mail_accounts_remove)) }
            }, dismissButton = {
                TextButton({ removing = null }) { Text(stringResource(R.string.mail_accounts_cancel)) }
            })
    }
}

private fun MailChange.failure() = if (this == MailChange.SAVED) null else MailResult(this)

@Composable
private fun CheckLabels(incoming: MailCheck, outgoing: MailCheck) {
    Text(stringResource(R.string.mail_accounts_checks, stringResource(checkLabel(incoming)), stringResource(checkLabel(outgoing))))
}

internal fun checkLabel(check: MailCheck) = when (check) {
    MailCheck.OK -> R.string.mail_accounts_ok
    MailCheck.REJECTED -> R.string.mail_accounts_rejected
    MailCheck.NETWORK -> R.string.mail_accounts_network
    MailCheck.TLS -> R.string.mail_accounts_tls
    MailCheck.UNSUPPORTED -> R.string.mail_accounts_unsupported
}
