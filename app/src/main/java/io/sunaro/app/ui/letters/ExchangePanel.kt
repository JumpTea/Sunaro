// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Date

private object CreateLocalRequest : CreateDocument("application/json") {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private object PickLocalReceipt : OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private fun ReceiptIssue.message() = when (this) {
    ReceiptIssue.EXPIRED -> R.string.receipt_expired
    ReceiptIssue.VERSION -> R.string.receipt_version
    ReceiptIssue.FORMAT -> R.string.receipt_format
    ReceiptIssue.MISMATCH -> R.string.receipt_mismatch
    ReceiptIssue.SIZE -> R.string.receipt_size
    ReceiptIssue.CONTENT -> R.string.receipt_output
}

@Composable
private fun RequestDetails(ticket: OfflineTicket) {
    val label = stringResource(if (ticket.operation == "diff") R.string.exchange_diff else R.string.exchange_outline)
    val expires = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ticket.expires))
    Text(stringResource(R.string.receipt_deadline, label, expires))
    OutlinedTextField(ticket.left, {}, Modifier.fillMaxWidth(), readOnly = true, maxLines = 6,
        label = { Text(stringResource(R.string.exchange_left)) })
    if (ticket.operation == "diff")
        OutlinedTextField(ticket.right, {}, Modifier.fillMaxWidth(), readOnly = true, maxLines = 6,
            label = { Text(stringResource(R.string.exchange_right)) })
}

@Composable
internal fun ExchangePanel(service: LetterBox, box: Mailbox) {
    val resolver = LocalContext.current.contentResolver
    val tap = rememberActionHaptic()
    val scope = rememberCoroutineScope()
    val ticket = box.ticket
    var open by remember { mutableStateOf(false) }
    var left by remember { mutableStateOf("") }
    var right by remember { mutableStateOf("") }
    var diff by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var complete by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<OfflineTicket?>(null) }
    var reading by remember { mutableStateOf<OfflineTicket?>(null) }
    var preview by remember(ticket) { mutableStateOf<Pair<String, String>?>(null) }
    var cancel by remember(ticket) { mutableStateOf(false) }
    val active = ticket ?: pending
    var current by remember(active) { mutableStateOf(active?.valid(System.currentTimeMillis()) == true) }
    LaunchedEffect(active) {
        if (active != null && current) {
            delay((active.expires - System.currentTimeMillis()).coerceAtLeast(0L))
            current = false
        }
    }
    val save = rememberLauncherForActivityResult(CreateLocalRequest) { uri ->
        val task = pending
        if (uri == null || task == null) busy = false
        else scope.launch {
            var reserved = false
            var written = false
            try {
                if (uri.scheme != "content") error = R.string.receipt_write_error
                else if (!task.valid(System.currentTimeMillis())) error = R.string.receipt_expired
                else {
                    ensureActive()
                    withContext(NonCancellable) { reserved = service.exchange(null, task) }
                    ensureActive()
                    if (!reserved) error = R.string.exchange_error
                    else {
                        runInterruptible(Dispatchers.IO) {
                            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(task.encode().toByteArray()) }
                            written = true
                        }
                        left = ""
                        right = ""
                        pending = null
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = R.string.receipt_write_error }
            finally {
                if (reserved && !written) withContext(NonCancellable) {
                    if (!service.exchange(task, null) && service.state.value.ticket == task)
                        error = R.string.receipt_rollback_error
                }
                busy = false
            }
        }
    }
    var readJob by remember { mutableStateOf<Job?>(null) }
    val read = rememberLauncherForActivityResult(PickLocalReceipt) { uri ->
        val task = reading
        reading = null
        if (uri == null || task == null) busy = false
        else readJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (uri.scheme != "content") error = R.string.receipt_read_error
                else if (task != service.state.value.ticket) error = R.string.receipt_obsolete
                else {
                    val raw = withTimeout(15_000) {
                        runInterruptible(Dispatchers.IO) { resolver.openInputStream(uri)?.limitedText() }
                    }
                    if (raw == null) error = R.string.receipt_read_error
                    else when (val result = withContext(Dispatchers.Default) { task.inspect(raw, System.currentTimeMillis()) }) {
                        is ReceiptReview.Rejected -> error = result.issue.message()
                        is ReceiptReview.Preview -> if (task == service.state.value.ticket)
                            preview = raw to result.output else error = R.string.receipt_obsolete
                    }
                }
            } catch (_: TimeoutCancellationException) { error = R.string.receipt_read_error }
            catch (e: CancellationException) { throw e }
            catch (_: java.nio.charset.CharacterCodingException) { error = R.string.receipt_format }
            catch (_: IllegalArgumentException) { error = R.string.receipt_size }
            catch (_: Exception) { error = R.string.receipt_read_error }
            finally {
                readJob = null
                busy = false
            }
        }
        readJob?.start()
    }
    TextButton({
        tap()
        open = !open
        preview = null
        error = null
        complete = false
    }, enabled = !busy) { Text(stringResource(R.string.exchange_title)) }
    if (!open) return
    if (complete) Text(stringResource(R.string.receipt_done), color = MaterialTheme.colorScheme.primary)
    Text(stringResource(R.string.exchange_warning), style = MaterialTheme.typography.bodySmall)
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    readJob?.let { job ->
        TextButton({ tap(); job.cancel() }) { Text(stringResource(R.string.setup_cancel)) }
    }
    if (active != null) {
        RequestDetails(active)
        if (!current) Text(stringResource(R.string.receipt_expired), color = MaterialTheme.colorScheme.error)
    }
    if (ticket != null) {
        val receipt = preview
        Text(stringResource(R.string.exchange_untrusted))
        val ready = !busy && !box.paused && box.tasks.size < 24 && current
        if (receipt == null) {
            Button({
                tap()
                reading = ticket
                busy = true
                error = null
                try { read.launch(arrayOf("application/json", "text/plain")) }
                catch (_: RuntimeException) {
                    busy = false
                    reading = null
                    error = R.string.receipt_read_error
                }
            }, enabled = ready) { Text(stringResource(R.string.exchange_open)) }
        } else {
            Text(stringResource(R.string.receipt_preview, receipt.second.length))
            OutlinedTextField(receipt.second, {}, Modifier.fillMaxWidth(), readOnly = true, maxLines = 10)
            Text(stringResource(R.string.receipt_validated))
            Button({
                if (busy || receipt !== preview) return@Button
                tap()
                busy = true
                error = null
                scope.launch {
                    try {
                        if (service.receive(ticket, receipt.first)) {
                            complete = true
                            preview = null
                            pending = null
                        } else error = when {
                            !ticket.valid(System.currentTimeMillis()) -> R.string.receipt_expired
                            service.state.value.ticket != ticket -> R.string.receipt_obsolete
                            service.state.value.tasks.size >= 24 -> R.string.task_full
                            else -> R.string.exchange_error
                        }
                    } finally { busy = false }
                }
            }, enabled = ready) { Text(stringResource(R.string.receipt_import)) }
            TextButton({ tap(); preview = null; error = null }, enabled = !busy) {
                Text(stringResource(R.string.receipt_discard))
            }
        }
        TextButton({ tap(); cancel = true }, enabled = !busy) { Text(stringResource(R.string.exchange_cancel)) }
        if (cancel) AlertDialog(
            onDismissRequest = { cancel = false },
            title = { Text(stringResource(R.string.exchange_cancel)) },
            text = { Text(stringResource(R.string.receipt_cancel_info)) },
            confirmButton = { TextButton({
                tap()
                cancel = false
                busy = true
                scope.launch {
                    try {
                        error = if (service.exchange(ticket, null)) null else R.string.exchange_error
                    } finally { busy = false }
                }
            }) { Text(stringResource(R.string.receipt_confirm_cancel)) } },
            dismissButton = { TextButton({ cancel = false }) { Text(stringResource(R.string.setup_cancel)) } }
        )
    } else if (active != null) {
        Button({
            tap()
            busy = true
            error = null
            try { save.launch("nim-request.json") }
            catch (_: RuntimeException) {
                busy = false
                error = R.string.receipt_write_error
            }
        }, enabled = !busy && current && !box.paused) { Text(stringResource(R.string.exchange_export)) }
        TextButton({ tap(); pending = null; error = null }, enabled = !busy) { Text(stringResource(R.string.receipt_back)) }
    } else {
        FilterChip(!diff, { diff = false }, { Text(stringResource(R.string.exchange_outline)) })
        FilterChip(diff, { diff = true }, { Text(stringResource(R.string.exchange_diff)) })
        OutlinedTextField(left, { left = it }, Modifier.fillMaxWidth(), maxLines = 5,
            label = { Text(stringResource(R.string.exchange_left)) })
        ImportMaterial(left) { left = it }
        if (diff) {
            OutlinedTextField(right, { right = it }, Modifier.fillMaxWidth(), maxLines = 5,
                label = { Text(stringResource(R.string.exchange_right)) })
            ImportMaterial(right) { right = it }
        }
        val valid = OfflineTicket.plain(left, 4000) && (!diff || OfflineTicket.plain(right, 4000))
        if (!valid && (left.isNotEmpty() || diff && right.isNotEmpty()))
            Text(stringResource(R.string.receipt_invalid), color = MaterialTheme.colorScheme.error)
        Button({
            tap()
            complete = false
            error = null
            pending = OfflineTicket(if (diff) "diff" else "outline", left, if (diff) right else "",
                System.currentTimeMillis() + OfflineTicket.WINDOW)
        }, enabled = !busy && !box.paused && valid) { Text(stringResource(R.string.receipt_review)) }
    }
    error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
}
