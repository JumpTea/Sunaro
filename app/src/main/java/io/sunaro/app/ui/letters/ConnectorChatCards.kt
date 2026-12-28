// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import io.sunaro.app.core.hub.AndroidContextPort
import io.sunaro.app.core.mail.AccountHeader
import io.sunaro.app.core.mail.CalendarWindow
import io.sunaro.app.core.mail.MailAccounts
import io.sunaro.app.core.mail.MailBody
import io.sunaro.app.core.mail.MeetingChangeKind
import io.sunaro.app.core.mail.MeetingMatch
import io.sunaro.app.core.mail.NimPlan
import io.sunaro.app.core.mail.replyOrigin
import java.time.ZoneId

internal val LocalMailConversation = staticCompositionLocalOf<ConnectorChat?> { null }

@Composable
internal fun rememberConnectorChat(accounts: MailAccounts): ConnectorChat {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val chat = remember(accounts, context) {
        val port = AndroidContextPort(context)
        val styles = context.getSharedPreferences("nim_reply_style", android.content.Context.MODE_PRIVATE)
        ConnectorChat(accounts, scope, { port.calendarPermission }, port::busyDuring).apply {
            readSlots = port::calendarSlots
            useStyle(styles.getBoolean("brief", false)) { value -> styles.edit { putBoolean("brief", value) } }
        }
    }
    return chat
}

internal class InlineTurn(val key: String, val at: Long, val content: @Composable () -> Unit)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun connectorItems(chat: ConnectorChat, service: io.sunaro.app.core.letters.LetterBox,
    calendar: CalendarHandoff, shape: Int, agenda: () -> Unit, pickPhoto: () -> Unit,
    manage: () -> Unit, openNote: (CaptureReceipt.Note) -> Unit): List<InlineTurn> {
    var calendarRequest by remember { mutableStateOf<CalendarWindow?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (calendarRequest != null && calendarRequest === chat.pending) chat.permission(granted)
        calendarRequest = null
    }
    if (!chat.active) {
        val receipt = chat.handoffReceipt ?: return emptyList()
        val items = mutableListOf(InlineTurn("handoff", receipt.at) { HandoffReceipt(receipt, shape) })
        if (chat.manage) items += InlineTurn("manage", saturatedPlusOne(receipt.at)) {
            TextButton(manage) { Text(manageLabel(chat)) }
        }
        return items
    }
    val row = chat.selected
    val draft = chat.reply
    val origin = row?.replyOrigin(chat.body)?.takeIf { chat.captureAllowed() }
    val items = mutableListOf<InlineTurn>()
    fun item(key: String, at: Long = chat.at, content: @Composable () -> Unit) {
        items.add(InlineTurn(key, at, content))
    }
    chat.handoffReceipt?.let { receipt ->
        item("handoff", receipt.at) { HandoffReceipt(receipt, shape) }
    }
    chat.history.forEach { turn ->
        item("history-" + turn.at, turn.at) {
            NimBubble(turn.ask, true, shape)
            val brief = turn.brief
            if (brief != null) BriefHistoryCard(brief, shape)
            else if (turn.answer.isNotEmpty()) NimBubble(turn.answer, false, shape)
        }
    }
    if (chat.question != uiString(R.string.ui_connector_chat_new_mail) || chat.summary.isEmpty()) item("question") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AnimatedContent(if (chat.manage && draft == null) clipText(chat.question, 64) else chat.question, transitionSpec = {
                (slideInHorizontally(spring(.72f, 400f)) { it / 4 } + fadeIn()) togetherWith
                    (slideOutVertically(spring(stiffness = 600f)) { -it / 2 } + fadeOut())
            }, label = "question") { NimBubble(it, it != uiString(R.string.ui_connector_chat_new_mail), shape) }
            if (draft == null || chat.busy || chat.incomplete) NimStatus(chat, shape)
            chat.meeting?.let { MeetingLink(chat, it, service, calendar) }
            chat.meetingChange?.let { change ->
                MeetingChangeCard(chat, change, service, shape)
            }
            val receipt = chat.captureReceipt
            if (chat.tool == NimPlan.Agenda || receipt == CaptureReceipt.Checklist)
                OutlinedButton(agenda) { Text(stringResource(R.string.ui_connector_chat_cards_review_tasks)) }
            if (receipt is CaptureReceipt.Note)
                OutlinedButton({ openNote(receipt) }, enabled = !chat.busy) { Text(stringResource(R.string.ui_connector_chat_cards_view_note)) }
            chat.pendingSlot?.let { plan ->
                SlotPlanCard(chat, plan, shape)
            }
            if (chat.tool == NimPlan.Photo) Button(pickPhoto) { Text(stringResource(R.string.ui_connector_chat_cards_choose_from_photos)) }
            chat.photo?.let { uri ->
                var failed by remember(uri) { mutableStateOf(false) }
                val context = LocalContext.current
                val image = remember(uri) { ImageRequest.Builder(context).data(uri)
                    .diskCachePolicy(CachePolicy.DISABLED).memoryCachePolicy(CachePolicy.DISABLED).build() }
                if (failed) Text(stringResource(R.string.ui_connector_chat_cards_cannot_read_photo_choose_another))
                else AsyncImage(image, uiString(R.string.ui_connector_chat_cards_selected_photo), Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    onError = { failed = true })
            }
        }
    }
    chat.choices.forEachIndexed { index, account ->
        item("account-" + account.id) { TextButton({ chat.select(listOf(account)) }) { Text(stringResource(R.string.ui_connector_chat_cards_account) + (index + 1) + uiString(R.string.ui_connector_chat_cards) + account.address) } }
    }
    if (!chat.writing && chat.choices.size in 2..3) item("combine") {
        TextButton({ chat.select(chat.choices) }) { Text(stringResource(R.string.ui_connector_chat_cards_combined_inbox)) }
    }
    chat.pending?.let { window ->
        item("grant") {
            EnableCard(io.sunaro.app.core.connectors.DeviceCapability.CALENDAR, R.string.ui_cap_allow,
                dismiss = { if (chat.pending === window) chat.permission(false) },
                allow = {
                    if (chat.pending === window && !chat.busy && calendarRequest == null) {
                        calendarRequest = window
                        try { permission.launch(Manifest.permission.READ_CALENDAR) }
                        catch (_: RuntimeException) { calendarRequest = null; chat.permission(false) }
                    }
                }, busy = chat.busy || calendarRequest != null, detail = window.label)
        }
    }
    if (chat.time.isNotEmpty() && draft == null && chat.tool != NimPlan.Brief) item("time") { NimBubble(uiString(R.string.ui_connector_chat_cards_calendar_2) + chat.time, false, shape) }
    if (chat.manage) item("manage") {
        TextButton(manage) { Text(manageLabel(chat)) }
    }
    if (chat.captureAllowed() && chat.replacing) item("replace") {
        Text(stringResource(R.string.ui_connector_chat_cards_starting_over_discards_unsaved_draft))
        Row {
            TextButton({ chat.switchDraft(false) }) { Text(stringResource(R.string.ui_connector_chat_cards_keep_draft)) }
            Button({ chat.switchDraft(true) }) { Text(stringResource(R.string.ui_connector_chat_cards_start_over)) }
        }
    }
    if (draft != null && !chat.incomplete) item("draft") { DraftCard(chat, draft, shape) }
    if ((chat.tool == NimPlan.Meeting || chat.tool == NimPlan.Capture) && draft == null && row != null && chat.body != null) {
        item("meeting-original") {
            var expanded by remember(row) { mutableStateOf(false) }
            TextButton({ expanded = !expanded }, Modifier.padding(start = 44.dp)) {
                Text(if (expanded) uiString(R.string.ui_capture_sheet_collapse_original) else uiString(R.string.ui_capture_sheet_review_original))
            }
            if (expanded) OriginalLetter(row, chat.body, showTitle = true)
        }
    } else if (chat.summary.isNotEmpty() && draft == null) {
        if (chat.tool != NimPlan.Brief) item("summary") { NimBubble(if (chat.question == uiString(R.string.ui_connector_chat_new_mail)) uiString(R.string.ui_connector_chat_cards_new_mail) + chat.summary else chat.summary, false, shape) }
        val multiple = chat.rows.any { it.account.id != chat.rows.first().account.id }
        var expanded by remember(chat.rows) { mutableStateOf(false) }
        // Never change the numbers used by follow-up requests, even when a row is collapsed.
        val visible = when {
            row != null -> listOf(chat.rows.indexOf(row)).filter { it >= 0 }
            expanded -> chat.rows.indices.toList()
            else -> chat.rows.indices.take(3)
        }
        visible.forEachIndexed { position, index ->
            val entry = chat.rows[index]
            item("mail-$index") {
                MailListItem(entry, index, multiple, !chat.busy, position == 0, position == visible.lastIndex) {
                    if (entry === row) chat.listMail() else chat.choose(entry)
                }
                if (entry === row) {
                    OriginalLetter(entry, chat.body, showTitle = false)
                    if (!chat.busy && chat.body == null) {
                        TextButton({ chat.choose(entry) }) { Text(stringResource(R.string.ui_connector_chat_cards_reload)) }
                    }
                    if (origin != null && !chat.busy) {
                        ReplySuggestions(chat)
                    }
                    FlowRow {
                        if (origin != null && !chat.busy) {
                            TextButton({ chat.prepare("") }) { Text(stringResource(R.string.ui_connector_chat_cards_draft_reply)) }
                        }
                        if (!chat.busy && chat.body != null && chat.captureAllowed()) {
                            TextButton({ chat.accept("把这封邮件存为笔记", null) }) { Text(stringResource(R.string.ui_connector_chat_cards_save_note)) }
                            TextButton({ chat.accept("提取这封邮件的待办", null) }) { Text(stringResource(R.string.ui_connector_chat_cards_extract_tasks)) }
                        }
                        TextButton(chat::listMail, enabled = !chat.busy) { Text(stringResource(R.string.ui_capture_sheet_collapse_original)) }
                    }
                }
            }
        }
        if (chat.rows.size > 3 && row == null) item("mail-expand") {
            TextButton({ expanded = !expanded }, Modifier.padding(start = 40.dp)) {
                Text(if (expanded) uiString(R.string.ui_connector_chat_cards_collapse_list) else uiString(R.string.ui_connector_chat_cards_show_more_emails, chat.rows.size - 3))
            }
        }
    }
    return items
}

private fun manageLabel(chat: ConnectorChat): String {
    val missing = setOf(
        uiString(R.string.ui_connector_chat_no_readable_accounts_connect_one),
        uiString(R.string.ui_connector_chat_no_readable_mailbox_linked_check),
        uiString(R.string.ui_connector_chat_no_sending_account_linked_check),
        uiString(R.string.ui_connector_chat_no_readable_mailbox_yet)
    )
    return if (chat.summary in missing || chat.message in missing || chat.handoffReceipt?.status in missing)
        uiString(R.string.ui_connected_apps_connect_mail)
    else uiString(R.string.ui_connector_chat_cards_mail_drafts)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MeetingChangeCard(
    chat: ConnectorChat,
    pending: PendingMeetingChange,
    service: io.sunaro.app.core.letters.LetterBox,
    shape: Int
) {
    val context = LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    fun openCalendar() = chat.openChangedCalendar(pending) { draft ->
        if (lifecycle.currentState != androidx.lifecycle.Lifecycle.State.RESUMED || !chat.captureAllowed() || service.state.value.paused) false
        else try {
            context.startActivity(draft.intent())
            true
        } catch (_: RuntimeException) { false }
    }
    val fmt = remember(pending.zone) {
        java.time.format.DateTimeFormatter.ofPattern(uiString(R.string.ui_connector_calendar_mmm_d_yyyy_hh_mm))
    }
    fun formatTime(at: Long) = java.time.Instant.ofEpochMilli(at).atZone(pending.zone).format(fmt)
    val change = pending.change
    val isReschedule = change.kind == MeetingChangeKind.RESCHEDULE
    val text = buildString {
        append(if (isReschedule) uiString(R.string.ui_connector_chat_cards_rescheduled_meeting, change.title) else uiString(R.string.ui_connector_chat_cards_canceled_meeting, change.title))
        pending.selectedTask?.let { task ->
            val oldAt = task.scheduled.takeIf { it > 0L } ?: task.due
            if (oldAt > 0L) append(uiString(R.string.ui_connector_chat_cards_noriginal_reminder, formatTime(oldAt)))
        }
        change.oldStart?.let { append(uiString(R.string.ui_connector_chat_cards_noriginal_meeting, formatTime(it))) }
        change.newStart?.let { append(uiString(R.string.ui_connector_chat_cards_nnew_meeting, formatTime(it))) }
        if (isReschedule && pending.newDue != null) {
            append(uiString(R.string.ui_connector_chat_cards_nnew_reminder_minutes_early, formatTime(pending.newDue), pending.leadMinutes ?: 15))
        }
        when {
            pending.status.isNotEmpty() -> append("\n${pending.status}")
            pending.match is MeetingMatch.None -> append(uiString(R.string.ui_connector_chat_cards_nno_corresponding_local_reminder_found))
            pending.match is MeetingMatch.Ambiguous && pending.selectedTask == null ->
                append(uiString(R.string.ui_connector_chat_cards_nfound_reminders_same_name_select, pending.match.candidates.size, if (isReschedule) uiString(R.string.ui_connector_chat_cards_update) else uiString(R.string.ui_capture_sheet_cancel)))
        }
    }
    NimBubble(text, false, shape)
    if (!chat.captureAllowed()) return
    val match = pending.match
    if (match is MeetingMatch.Ambiguous && pending.selectedTask == null && !pending.applied) {
        Column(
            Modifier.fillMaxWidth().padding(start = 44.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            match.candidates.forEach { candidate ->
                val whenAt = candidate.scheduled.takeIf { it > 0L } ?: candidate.due
                val label = if (whenAt > 0L) "${formatTime(whenAt)} · ${candidate.goal}" else candidate.goal
                OutlinedButton(
                    onClick = { chat.chooseMeetingCandidate(candidate) },
                    enabled = !chat.busy
                ) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            TextButton({ chat.dismissMeetingChange() }, enabled = !chat.busy) { Text(stringResource(R.string.ui_connector_chat_cards_ignore_change)) }
        }
        return
    }
    FlowRow(
        Modifier.fillMaxWidth().padding(start = 44.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val selected = pending.selectedTask
        if (selected != null && !pending.applied) {
            Button(
                onClick = {
                    chat.applyMeetingChange(pending) { approved ->
                        val target = approved.selectedTask ?: return@applyMeetingChange false
                        if (isReschedule) {
                            val due = approved.newDue ?: return@applyMeetingChange false
                            service.tasks.rescheduleMeetingReminder(target, due)
                        } else {
                            service.tasks.cancelMeetingReminder(target)
                        }
                    }
                },
                enabled = !chat.busy
            ) {
                Text(if (isReschedule) uiString(R.string.ui_connector_chat_cards_confirm_reminder_update) else uiString(R.string.ui_connector_chat_cards_confirm_reminder_cancellation))
            }
            if (isReschedule && change.newStart != null) {
                OutlinedButton(
                    onClick = ::openCalendar,
                    enabled = !chat.busy
                ) { Text(stringResource(R.string.ui_connector_chat_cards_review_new_event_draft)) }
            }
            TextButton({ chat.dismissMeetingChange() }, enabled = !chat.busy) {
                Text(if (isReschedule) uiString(R.string.ui_connector_chat_cards_keep_original_reminder) else uiString(R.string.ui_connector_chat_cards_ignore_change))
            }
        } else if (match is MeetingMatch.None && !pending.applied) {
            if (isReschedule && change.newStart != null) {
                OutlinedButton(
                    onClick = ::openCalendar,
                    enabled = !chat.busy
                ) { Text(stringResource(R.string.ui_connector_chat_cards_check_new_time_calendar)) }
            }
            TextButton({ chat.dismissMeetingChange() }, enabled = !chat.busy) { Text(stringResource(R.string.ui_connector_chat_cards_close)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SlotPlanCard(chat: ConnectorChat, plan: PendingSlotPlan, shape: Int) {
    val context = LocalContext.current
    val body = buildString {
        append(uiString(R.string.ui_connector_chat_cards_follow_up_slot_item, plan.itemIndex + 1, plan.itemTitle))
        plan.query?.let { append(uiString(R.string.ui_connector_chat_cards_ntarget, it.label, it.durationLabel())) }
        val slot = plan.slot
        if (slot != null && !plan.conflict && plan.query != null) {
            val endText = io.sunaro.app.core.letters.NimFollowups.time(slot.endAt, plan.zone).substringAfterLast(' ')
            append(uiString(R.string.ui_connector_chat_cards_nsuggested, io.sunaro.app.core.letters.NimFollowups.time(slot.startAt, plan.zone), endText))
        }
        if (plan.status.isNotEmpty()) append("\n${plan.status}")
    }
    NimBubble(body, false, shape)
    FlowRow(
        Modifier.fillMaxWidth().padding(start = 44.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (plan.conflict) {
            OutlinedButton({ chat.nextSlotForPlan() }, enabled = !chat.busy) { Text(stringResource(R.string.ui_connector_chat_cards_search_again)) }
        } else if (plan.slot != null && !plan.handedOff && plan.calendarStep() != null) {
            OutlinedButton({
                chat.openSlotCalendarDraft { draft ->
                    try {
                        context.startActivity(draft.intent())
                        true
                    } catch (_: RuntimeException) {
                        false
                    }
                }
            }, enabled = !chat.busy) { Text(stringResource(R.string.ui_connector_chat_cards_review_calendar_draft)) }
            TextButton({ chat.nextSlotForPlan() }, enabled = !chat.busy) { Text(stringResource(R.string.ui_connector_chat_cards_change_time)) }
        }
        if (!plan.handedOff) {
            TextButton({ chat.cancelSlotPlan() }, enabled = !chat.busy) { Text(stringResource(R.string.ui_connector_chat_cards_cancel_follow_up)) }
        }
    }
}

@Composable
private fun BriefHistoryCard(brief: BriefSnapshot, shape: Int) {
    NimBubble(uiString(R.string.ui_connector_chat_cards_daily_brief_n) + brief.text(), false, shape)
}

@Composable
private fun HandoffReceipt(receipt: HandoffEnvelope, shape: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        NimBubble(uiString(R.string.ui_connector_chat_cards_handoff_receipt_n) + receipt.text(), false, shape)
        if (receipt.kind == HandoffKind.EXTERNAL) {
            Text(stringResource(R.string.ui_connector_chat_cards_handed_off_check_result_other), Modifier.padding(start = 44.dp, end = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MailListItem(entry: AccountHeader, index: Int, multiple: Boolean, enabled: Boolean, first: Boolean, last: Boolean, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val stamp = remember(entry) {
        entry.sentAt?.let { java.time.Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("M/d HH:mm")) }.orEmpty()
    }
    val top = if (first) 18.dp else 9.dp
    val bottom = if (last) 18.dp else 9.dp
    val indent = if (androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width >=
        with(androidx.compose.ui.platform.LocalDensity.current) { 360.dp.roundToPx() }) 44.dp else 4.dp
    Row(Modifier.fillMaxWidth().padding(start = indent).clip(RoundedCornerShape(top, top, bottom, bottom))
        .background(colors.surface.copy(alpha = .94f))
        .clickable(enabled = enabled, onClickLabel = uiString(R.string.ui_connector_chat_cards_view_original), onClick = open)
        .padding(horizontal = 12.dp, vertical = 9.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.background(colors.primaryContainer, RoundedCornerShape(10.dp)).size(28.dp),
            contentAlignment = Alignment.Center) {
            Text((index + 1).toString(), style = MaterialTheme.typography.titleSmall, color = colors.onPrimaryContainer)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(entry.header.from, Modifier.weight(1f).padding(end = 8.dp), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                Text(stamp, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Text(entry.header.subject.ifBlank { uiString(R.string.ui_connector_chat_cards_no_subject) }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall)
            if (multiple) Text(entry.account.address, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun OriginalLetter(row: AccountHeader, body: MailBody?, showTitle: Boolean = true) {
    Surface(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        SelectionContainer {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (showTitle || row.header.subject.length > 16) Text(row.header.subject.ifBlank { uiString(R.string.ui_connector_chat_cards_no_subject) }, style = MaterialTheme.typography.titleLarge)
                Text(row.header.from + "\n" + row.header.date + uiString(R.string.ui_connector_chat_cards_ninbox) + row.account.address,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (body != null) {
                    HorizontalDivider()
                    Text(body.text?.takeIf { it.isNotBlank() } ?: uiString(R.string.ui_connector_chat_cards_no_body_display), style = MaterialTheme.typography.bodyLarge)
                    if (body.firstPartOnly) Text(stringResource(R.string.ui_connector_chat_cards_only_first_mime_section_was), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
