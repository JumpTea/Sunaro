// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.mail

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.letters.LetterPolicy
import io.sunaro.app.core.letters.NimErrand
import io.sunaro.app.core.letters.TaskKind
import io.sunaro.app.core.mail.*
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun MailInput(
    input: String, blocked: MailBlock?, emptyClipboard: Boolean,
    edit: (String) -> Unit, paste: () -> Unit, analyze: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val ink = LocalSunaroVisuals.current.materials
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(SunaroSpace.gutter),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
        Text(stringResource(R.string.mail_assistant_manual_disclosure), color = colors.onSurfaceVariant)
        OutlinedTextField(input, edit, Modifier.fillMaxWidth(), shape = SunaroRadius.Md,
            minLines = 5, maxLines = 10, isError = blocked != null || input.length > MailIntake.LIMIT,
            placeholder = { Text(stringResource(R.string.mail_assistant_manual_hint)) })
        val reason = when {
            emptyClipboard -> R.string.mail_assistant_paste_empty
            blocked == MailBlock.EMPTY -> R.string.mail_assistant_empty
            blocked == MailBlock.TOO_LONG || input.length > MailIntake.LIMIT -> R.string.mail_assistant_long
            blocked == MailBlock.SENSITIVE -> R.string.mail_assistant_sensitive
            blocked == MailBlock.INVALID -> R.string.mail_assistant_invalid
            else -> null
        }
        if (reason != null) Text(stringResource(reason), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = colors.error, style = MaterialTheme.typography.bodySmall)
        Button(analyze, Modifier.fillMaxWidth().heightIn(min = 50.dp), enabled = input.isNotBlank(),
            colors = ButtonDefaults.buttonColors(containerColor = ink.ink, contentColor = ink.onInk)) {
            Text(stringResource(R.string.mail_assistant_analyze))
        }
        OutlinedButton(paste, Modifier.fillMaxWidth()) { Text(stringResource(R.string.mail_assistant_paste)) }
        Text(stringResource(R.string.mail_assistant_paste_disclosure), style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MailLabels(mail: MailPreview, handled: Boolean) {
    val labels = buildList {
        if (handled) add(R.string.mail_assistant_handled)
        if (mail.needsReply && !handled) add(R.string.mail_assistant_reply_needed)
        if (mail.important) add(R.string.mail_assistant_important)
    }
    if (labels.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
        labels.forEach { label ->
            Surface(color = if (label == R.string.mail_assistant_important) colors.primary.copy(.14f)
                else colors.secondary.copy(.12f), contentColor = colors.onSurface, shape = SunaroRadius.Pill) {
                Text(stringResource(label), Modifier.padding(horizontal = SunaroSpace.md, vertical = SunaroSpace.xs),
                    style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
internal fun MailSummary(mail: MailPreview, item: InfoItem?) {
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val materials = LocalSunaroVisuals.current.materials
    Surface(Modifier.fillMaxWidth(), shape = SunaroRadius.Lg, color = materials.card, contentColor = colors.onSurface) {
        Column(Modifier.padding(SunaroSpace.lg), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            MailLabels(mail, item?.handled == true)
            Text(mail.subject.ifBlank { stringResource(R.string.mail_assistant_missing_subject) },
                style = MaterialTheme.typography.titleLarge)
            Text(if (mail.sender.isBlank()) stringResource(R.string.mail_assistant_no_from)
                else stringResource(R.string.mail_assistant_from, mail.sender),
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            if (mail.timeCue.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                    SunaroIcon(SunaroIcons.History, null, size = SunaroSpace.lg)
                    Text(stringResource(R.string.mail_assistant_time, mail.timeCue), style = MaterialTheme.typography.labelLarge)
                }
            }
            if (mail.highlight.isNotBlank() && mail.highlight != mail.subject) {
                Text(stringResource(R.string.mail_assistant_quick_view), style = MaterialTheme.typography.labelMedium)
                Text(mail.highlight, style = MaterialTheme.typography.bodyLarge)
            }
            if (mail.body.isNotBlank() && mail.body != mail.highlight && mail.body != mail.subject) {
                TextButton({ expanded = !expanded }, colors = ButtonDefaults.textButtonColors(
                    containerColor = materials.chrome, contentColor = colors.onSurface)) {
                    Text(stringResource(if (expanded) R.string.mail_assistant_less else R.string.mail_assistant_more))
                    SunaroIcon(if (expanded) SunaroIcons.ChevronDown else SunaroIcons.ChevronRight, null)
                }
                if (expanded) SelectionContainer { Text(mail.body) }
            }
        }
    }
}

/** Only a fixed generic note is written to Nim following a separate explicit choice. */
@Composable
internal fun MailReminder(vm: SunaroViewModel, available: () -> Boolean) {
    var review by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<Boolean?>(null) }
    val scope = rememberCoroutineScope()
    val tap = rememberActionHaptic()
    val goal = stringResource(R.string.mail_assistant_reminder)
    if (saved == true) {
        Text(stringResource(R.string.mail_assistant_remind_saved), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    } else {
        FilledTonalButton({ tap(); review = true }, enabled = !saving) {
            SunaroIcon(SunaroIcons.Bell, null)
            Spacer(Modifier.width(SunaroSpace.sm))
            Text(stringResource(R.string.mail_assistant_remind))
        }
    }
    if (saved == false) Text(stringResource(R.string.mail_assistant_remind_failed),
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    if (review) AlertDialog(onDismissRequest = { review = false },
        title = { Text(stringResource(R.string.mail_assistant_remind)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
                Text(stringResource(R.string.mail_assistant_remind_info))
                Text(stringResource(R.string.mail_assistant_remind_quiet))
            }
        },
        confirmButton = { TextButton({
            if (!saving && review && available()) {
                tap()
                saving = true
                scope.launch {
                    try {
                        val at = System.currentTimeMillis() + 30 * LetterPolicy.MINUTE
                        saved = vm.core.letters.tasks.createErrand(NimErrand(TaskKind.REMINDER, goal, at))
                    } finally {
                        saving = false
                    }
                }
            }
            review = false
        }) { Text(stringResource(R.string.mail_assistant_remind_ok)) } },
        dismissButton = { TextButton({ review = false }) { Text(stringResource(R.string.action_cancel)) } })
}
