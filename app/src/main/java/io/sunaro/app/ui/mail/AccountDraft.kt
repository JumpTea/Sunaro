// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.mail

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import io.sunaro.app.R
import io.sunaro.app.core.mail.*
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AccountDraft(accounts: MailAccounts, account: MailAccount,
    origin: ReplyOrigin? = null, subject: String = "", forward: ForwardDraft? = null,
    picking: ((Boolean) -> Unit)? = null, initial: MailDraft? = null, replyText: String? = null,
    close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var slot by remember { mutableStateOf<DraftSlot?>(null) }
    var mail by remember { mutableStateOf(MailDraft("", "", "")) }
    var busy by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<ReviewAction?>(null) }
    var hint by remember { mutableStateOf<SentEvidence?>(null) }
    var moreRecipients by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var savedHere by remember { mutableStateOf(false) }
    LaunchedEffect(account) {
        try {
            slot = accounts.draft(account)
            slot?.draft?.let { mail = it }
            if (initial != null && slot?.raw == null) mail = initial
            if (forward != null && slot?.raw == null) mail = forward.draft
            if (origin != null && slot?.raw == null) {
                val title = if (subject.startsWith("Re:", true)) subject else "Re: $subject"
                mail = MailDraft(origin.replyTo, title.take(MailDraft.SUBJECT_LIMIT), replyText.orEmpty())
            }
            failed = slot == null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally { busy = false }
    }
    fun save(value: MailDraft?) {
        val expected = slot ?: return
        if (busy) return
        busy = true
        scope.launch {
            try {
                if (accounts.editDraft(account, expected, value, expected.reply ?: origin,
                        expected.forward ?: forward?.source) != MailChange.SAVED) failed = true
                else if (value == null || (initial == null && replyText == null)) close()
                else {
                    val latest = accounts.draft(account)
                    val original = expected.reply ?: origin
                    val same = original?.sameMessage(latest?.reply) ?: (latest?.reply == null)
                    if (latest?.draft != value || latest.forward != null || !same) failed = true
                    else {
                        slot = latest
                        savedHere = true
                        failed = false
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally { busy = false }
        }
    }
    val reply = slot?.reply ?: origin
    val source = slot?.forward ?: forward?.source
    val blocked = !savedHere && (initial != null || origin != null || forward != null) && slot?.raw != null
    val stale = reply?.current(account, mail.to) == false || source?.current(account) == false
    val editable = !busy && slot?.dispatch?.reviewable != false && !stale
    Dialog(onDismissRequest = { if (!busy) close() }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(SunaroSpace.md),
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                Text(account.address, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(if (initial != null || replyText != null) R.string.nim_write_scope
                    else R.string.account_draft_scope))
                if (busy) LinearProgressIndicator()
                if (failed || slot?.damaged == true) Text(stringResource(R.string.account_draft_failed),
                    color = MaterialTheme.colorScheme.error)
                if (blocked) {
                    Text(stringResource(R.string.mail_reply_occupied))
                    TextButton(close) { Text(stringResource(R.string.mail_accounts_cancel)) }
                    return@Column
                }
                if (source != null) Text(stringResource(R.string.mail_forward_scope))
                if (reply != null) {
                    Text(stringResource(R.string.mail_reply_target, reply.replyTo, reply.references.size))
                }
                if (stale) Text(stringResource(R.string.mail_reply_stale), color = MaterialTheme.colorScheme.error)
                if (slot?.damaged == false) {
                    OutlinedTextField(mail.to, { mail = mail.copy(to = it) },
                        enabled = editable && reply == null, singleLine = true, label = { Text(stringResource(R.string.account_draft_to)) })
                    if (reply == null) {
                        if (!moreRecipients && !mail.multiple && editable) {
                            TextButton({ moreRecipients = true }) { Text(stringResource(R.string.mail_add_recipients)) }
                        } else if (moreRecipients || mail.multiple) {
                            Text(stringResource(R.string.mail_recipient_help), style = MaterialTheme.typography.bodySmall)
                            OutlinedTextField(mail.extraTo, { mail = mail.copy(extraTo = it) }, enabled = editable,
                                label = { Text(stringResource(R.string.mail_extra_to)) }, maxLines = 4)
                            OutlinedTextField(mail.cc, { mail = mail.copy(cc = it) }, enabled = editable,
                                label = { Text(stringResource(R.string.mail_cc)) }, maxLines = 4)
                            OutlinedTextField(mail.bcc, { mail = mail.copy(bcc = it) }, enabled = editable,
                                label = { Text(stringResource(R.string.mail_bcc)) }, maxLines = 4)
                        }
                    }
                    if ((mail.to.isNotEmpty() || mail.multiple) && !mail.validTo) {
                        Text(stringResource(R.string.mail_bad_recipients), color = MaterialTheme.colorScheme.error)
                    }
                    OutlinedTextField(mail.subject, { mail = mail.copy(subject = it.take(MailDraft.SUBJECT_LIMIT)) },
                        enabled = editable, singleLine = true, label = { Text(stringResource(R.string.account_draft_subject)) })
                    OutlinedTextField(mail.body, { mail = mail.copy(body = it.take(MailDraft.BODY_LIMIT)) },
                        enabled = editable, minLines = 3, maxLines = 7, label = { Text(stringResource(R.string.account_draft_body)) })
                }
                if (picking != null && reply == null && source == null && slot?.damaged == false) {
                    DraftFilePicker(mail.attachment, editable, picking, { busy = it }) {
                        mail = mail.copy(attachment = it)
                    }
                }
                val current = slot
                current?.dispatch?.let { operation ->
                    DeliveryStatus(operation, enabled = !busy) { review = it }
                    if (operation.result == Delivery.UNKNOWN && mail.multiple)
                        Text(stringResource(R.string.mail_multiple_unknown))
                    if (operation.result == Delivery.UNKNOWN && !mail.multiple && operation.version == account.version &&
                        account.incoming == MailCheck.OK) {
                        Text(stringResource(R.string.sent_lookup_scope), style = MaterialTheme.typography.bodySmall)
                        TextButton({
                            if (!busy) {
                                busy = true
                                scope.launch {
                                    try {
                                        hint = accounts.evidence(account, current) ?: SentEvidence.UNAVAILABLE
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        hint = SentEvidence.UNAVAILABLE
                                    } finally { busy = false }
                                }
                            }
                        }, enabled = !busy) { Text(stringResource(R.string.sent_lookup)) }
                        hint?.let { Text(stringResource(when (it) {
                            SentEvidence.MATCH -> R.string.sent_hint_match
                            SentEvidence.ABSENT -> R.string.sent_hint_absent
                            SentEvidence.MULTIPLE -> R.string.sent_hint_multiple
                            SentEvidence.UNAVAILABLE -> R.string.sent_hint_failed
                        })) }
                    }
                }
                current?.remote?.let {
                    Text(stringResource(when (it) {
                        RemoteDraft.SAVED -> R.string.mail_upload_saved
                        RemoteDraft.REFUSED -> R.string.mail_upload_refused
                        RemoteDraft.UNKNOWN -> R.string.mail_upload_unknown
                    }))
                }
                FlowRow {
                    if (current?.canUpload == true && current.draft == mail && account.incoming == MailCheck.OK) {
                        TextButton({ review = ReviewAction.UPLOAD }, enabled = !busy && !failed) {
                            Text(stringResource(R.string.mail_upload_review))
                        }
                    }
                    if (!stale && current?.canSubmit == true && current.draft == mail && account.outgoing == MailCheck.OK) {
                        Button({ review = ReviewAction.SEND }, enabled = !busy && !failed) {
                            Text(stringResource(R.string.mail_send_review))
                        }
                    }
                    if (current?.dispatch?.reviewable != false) Button({ save(mail) },
                        enabled = editable && current?.damaged == false && current.draft != mail && mail.validTo &&
                        mail.validSubject && mail.validBody) { Text(stringResource(R.string.account_draft_save)) }
                    if (slot?.raw != null && slot?.dispatch?.result != Delivery.UNKNOWN) TextButton({ deleting = true }, enabled = !busy) {
                        Text(stringResource(R.string.account_draft_delete))
                    }
                    TextButton(close, enabled = !busy) { Text(stringResource(R.string.mail_accounts_cancel)) }
                }
            }
        }
    }
    review?.let { action ->
        val reviewed = slot ?: return@let
        DeliveryReview(account, reviewed, action, { review = null }) {
            if (busy || review != action) return@DeliveryReview
            review = null
            busy = true
            scope.launch {
                try {
                    val saved = when (action) {
                        ReviewAction.UPLOAD -> accounts.uploadConfirmed(account, reviewed) != null
                        ReviewAction.SEND -> accounts.sendConfirmed(account, reviewed) != null
                        else -> accounts.reconcile(account, reviewed, action == ReviewAction.SENT) == MailChange.SAVED
                    }
                    slot = accounts.draft(account)
                    failed = !saved || slot == null
                    if (slot?.draft != null) mail = requireNotNull(slot?.draft)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    slot = null
                    failed = true
                } finally { busy = false }
            }
        }
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false },
        text = { Text(stringResource(R.string.account_draft_question, account.address)) },
        confirmButton = { TextButton({ deleting = false; save(null) }) { Text(stringResource(R.string.account_draft_delete)) } },
        dismissButton = { TextButton({ deleting = false }) { Text(stringResource(R.string.mail_accounts_cancel)) } })
}
