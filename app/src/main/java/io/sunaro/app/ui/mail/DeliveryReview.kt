// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.mail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import io.sunaro.app.core.mail.*
import java.text.DateFormat
import java.util.Date

internal enum class ReviewAction(val label: Int, val warning: Int) {
    UPLOAD(R.string.mail_upload_confirm, R.string.mail_upload_scope),
    SEND(R.string.mail_send_confirm, R.string.mail_send_scope),
    SENT(R.string.mail_send_yes, R.string.mail_send_check_warning),
    UNSENT(R.string.mail_send_no, R.string.mail_send_unlock_warning)
}

@Composable
internal fun DeliveryStatus(record: DispatchRecord, enabled: Boolean, review: (ReviewAction) -> Unit) {
    Text(stringResource(when (record.result) {
        Delivery.UNKNOWN -> R.string.mail_send_unknown
        Delivery.ACCEPTED -> R.string.mail_send_accepted
        Delivery.NOT_SENT -> R.string.mail_send_none
        Delivery.REJECTED -> R.string.mail_send_rejected
        Delivery.CHECKED_SENT -> R.string.mail_send_checked
        Delivery.CHECKED_NOT_SENT -> R.string.mail_send_absent
    }))
    Text(stringResource(R.string.mail_send_record, record.operation,
        DateFormat.getDateTimeInstance().format(Date(record.created))), style = MaterialTheme.typography.bodySmall)
    if (record.result == Delivery.UNKNOWN) FlowRow {
        TextButton({ review(ReviewAction.SENT) }, enabled = enabled) { Text(stringResource(R.string.mail_send_yes)) }
        TextButton({ review(ReviewAction.UNSENT) }, enabled = enabled) { Text(stringResource(R.string.mail_send_no)) }
    }
}

@Composable
internal fun DeliveryReview(account: MailAccount, slot: DraftSlot, action: ReviewAction,
    cancel: () -> Unit, confirm: () -> Unit) {
    val mail = slot.draft ?: return
    AlertDialog(onDismissRequest = cancel, textContentColor = MaterialTheme.colorScheme.onSurface, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(stringResource(action.warning), style = MaterialTheme.typography.titleSmall)
            if (slot.forward != null) Text(stringResource(R.string.mail_forward_scope))
            slot.reply?.let { Text(stringResource(R.string.mail_reply_target, it.replyTo, it.references.size)) }
            if (mail.multiple) {
                Text(stringResource(R.string.mail_review_recipients, mail.recipients.size))
                Text(stringResource(R.string.mail_review_sender, account.address))
                for ((label, group) in listOf(R.string.account_draft_to to mail.visibleTo,
                    R.string.mail_cc to mail.copies, R.string.mail_bcc to mail.blindCopies)) {
                    if (group.isNotEmpty()) {
                        Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
                        group.forEach { Text(it) }
                    }
                }
                Text(stringResource(R.string.mail_review_content, mail.subject, mail.body))
            } else Text(stringResource(R.string.mail_send_detail, account.address, mail.to, mail.subject, mail.body))
            mail.attachment?.let { AttachmentSummary(it) }
        }
    }, confirmButton = {
        TextButton(confirm) { Text(stringResource(action.label)) }
    }, dismissButton = {
        TextButton(cancel) { Text(stringResource(R.string.mail_accounts_cancel)) }
    })
}
