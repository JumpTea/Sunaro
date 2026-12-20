// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.mail

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.mail.*
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.infoItems
import io.sunaro.app.ui.shell.markInfoHandled
import io.sunaro.app.ui.theme.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MailCompose(vm: SunaroViewModel, mail: MailPreview?, item: InfoItem?, sample: Boolean) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val tap = rememberActionHaptic()
    val ink = LocalSunaroVisuals.current.materials
    val colors = MaterialTheme.colorScheme
    var tone by remember { mutableStateOf<ReplyTone?>(if (mail == null) null else ReplyTone.RECEIVED) }
    var draft by remember {
        mutableStateOf(if (mail == null) MailDraft("", "", "") else
            MailDraft.from(mail, ReplyTone.RECEIVED.draft(mail, context::getString)))
    }
    var review by remember { mutableStateOf<MailDraft?>(null) }
    var message by remember(draft) { mutableIntStateOf(0) }
    var confirmCopy by remember { mutableStateOf(false) }
    fun available(): Boolean {
        if (item == null) return true
        val access = InboxAccess(notifications = InboxAccess.notificationsAllowed(context),
            filter = vm.settings.value.notifFilter)
        return item in vm.infoItems.value && MailIntake.allows(item, access)
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(SunaroSpace.gutter),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
        if (sample) Text(stringResource(R.string.mail_assistant_sample_label), style = MaterialTheme.typography.labelLarge)
        if (mail != null) {
            MailSummary(mail, item)
            if (item != null) {
                Text(stringResource(R.string.mail_assistant_excerpt), style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
                OutlinedButton({
                    tap()
                    if (available()) vm.markInfoHandled(item.id, !item.handled)
                }, Modifier.fillMaxWidth()) {
                    SunaroIcon(if (item.handled) SunaroIcons.Undo else SunaroIcons.Check, null)
                    Spacer(Modifier.width(SunaroSpace.sm))
                    Text(stringResource(if (item.handled) R.string.mail_assistant_unmark else R.string.mail_assistant_mark))
                }
            }
            if (mail.noReply) {
                Text(stringResource(R.string.mail_assistant_automatic))
                return@Column
            }
            if (!sample) MailReminder(vm, ::available)
            Text(stringResource(R.string.mail_assistant_draft), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.mail_assistant_draft_caption), style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                ReplyTone.entries.forEach { choice ->
                    if (choice != ReplyTone.ACCEPT || mail.canConfirmTime) {
                        FilterChip(selected = tone == choice, onClick = {
                            tap()
                            tone = choice
                            draft = draft.copy(body = choice.draft(mail, context::getString))
                        }, shape = SunaroRadius.Pill, label = { Text(stringResource(choice.title)) })
                    }
                }
            }
        } else {
            Text(stringResource(R.string.mail_assistant_new), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.mail_assistant_manual_disclosure), style = MaterialTheme.typography.bodySmall)
        }
        val original = mail?.let { MailDraft.from(it, draft.body) }
        val inReply = if (item != null && !sample && draft == original) {
            inlineReply(vm, item)
        } else false
        val invalidRecipient = draft.to.isNotEmpty() && !draft.validTo
        val invalidBody = (draft.body.isNotBlank() && !draft.validBody) ||
            (draft.subject.isNotBlank() && !draft.validSubject)
        if (!inReply) {
            OutlinedTextField(draft.to, { draft = draft.copy(to = it) }, Modifier.fillMaxWidth(),
                singleLine = true, shape = SunaroRadius.Md, isError = invalidRecipient,
                label = { Text(stringResource(R.string.mail_assistant_to)) },
                placeholder = { Text(stringResource(R.string.mail_assistant_recipient_hint)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
            if (invalidRecipient) Text(stringResource(R.string.mail_assistant_warning_to),
                color = colors.error, style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(draft.subject, { draft = draft.copy(subject = it) }, Modifier.fillMaxWidth(),
                shape = SunaroRadius.Md, singleLine = true, label = { Text(stringResource(R.string.mail_assistant_subject)) })
        }
        OutlinedTextField(draft.body, { tone = null; draft = draft.copy(body = it) }, Modifier.fillMaxWidth(),
            shape = SunaroRadius.Md, minLines = 3, maxLines = 7, label = { Text(stringResource(R.string.mail_assistant_body)) })
        if (invalidBody) Text(stringResource(R.string.mail_assistant_warning_body),
            color = colors.error, style = MaterialTheme.typography.bodySmall)
        if (inReply && item != null) {
            ConfirmInlineReply(vm, item, draft, ::available)
        } else Button({
            tap()
            focus.clearFocus()
            if (available()) review = draft
        }, Modifier.fillMaxWidth().heightIn(min = 50.dp), enabled = draft.validTo && draft.validSubject && draft.validBody,
            colors = ButtonDefaults.buttonColors(containerColor = ink.ink, contentColor = ink.onInk)) {
            Text(stringResource(R.string.mail_assistant_review))
        }
        if (message != 0) Text(stringResource(message), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = colors.onSurfaceVariant)
        if (!sample) OutlinedButton({
            tap()
            focus.clearFocus()
            confirmCopy = true
        }, Modifier.fillMaxWidth(), enabled = draft.validBody) {
            SunaroIcon(SunaroIcons.Copy, null)
            Spacer(Modifier.width(SunaroSpace.sm))
            Text(stringResource(R.string.mail_assistant_copy))
        }
    }
    if (confirmCopy) AlertDialog(onDismissRequest = { confirmCopy = false },
        title = { Text(stringResource(R.string.mail_assistant_copy)) },
        text = { Text(stringResource(R.string.mail_assistant_copy_private)) },
        confirmButton = { TextButton({
            confirmCopy = false
            if (available() && draft.validBody) message = copyBody(context, draft.body)
        }) { Text(stringResource(R.string.mail_assistant_copy)) } },
        dismissButton = { TextButton({ confirmCopy = false }) { Text(stringResource(R.string.action_cancel)) } })

    review?.let { pending ->
        SunaroSheet(stringResource(R.string.mail_assistant_review), { review = null }) {
            Text(stringResource(if (sample) R.string.mail_assistant_sample_label else R.string.mail_assistant_review_detail),
                style = MaterialTheme.typography.bodyMedium)
            Text(pending.to, style = MaterialTheme.typography.labelLarge)
            Text(pending.subject, style = MaterialTheme.typography.titleMedium)
            SelectionContainer { Text(pending.body) }
            if (!sample) Button({
                tap()
                if (available() && draft == pending && review == pending) {
                    message = openMail(context, pending)
                }
                review = null
            }, Modifier.fillMaxWidth().heightIn(min = 50.dp),
                colors = ButtonDefaults.buttonColors(containerColor = ink.ink, contentColor = ink.onInk)) {
                SunaroIcon(SunaroIcons.Share, null)
                Spacer(Modifier.width(SunaroSpace.sm))
                Text(stringResource(R.string.mail_assistant_open))
            }
            OutlinedButton({ review = null }, Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.mail_assistant_continue_edit))
            }
        }
    }
}

private fun openMail(context: Context, draft: MailDraft): Int {
    val uri = draft.mailto() ?: return R.string.mail_assistant_invalid
    return try {
        // Do not pre-query installed packages. Android 11+ may hide even valid handlers.
        context.startActivity(Intent(Intent.ACTION_SENDTO, uri.toUri()))
        R.string.mail_assistant_opened
    } catch (_: RuntimeException) {
        R.string.mail_assistant_no_client
    }
}

private fun copyBody(context: Context, text: String): Int = try {
    val clip = ClipData.newPlainText(context.getString(R.string.mail_assistant_body), text)
    if (Build.VERSION.SDK_INT >= 33) {
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    R.string.mail_assistant_copied
} catch (_: RuntimeException) {
    R.string.mail_assistant_copy_failed
}
