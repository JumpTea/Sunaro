// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import android.content.ContentUris
import android.content.Intent
import android.provider.CalendarContract
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.letters.AgentTaskState
import io.sunaro.app.core.letters.AppStep
import io.sunaro.app.core.letters.BriefAction
import io.sunaro.app.core.letters.BriefKind
import io.sunaro.app.core.letters.BriefSlots
import io.sunaro.app.core.letters.BriefState
import io.sunaro.app.core.letters.LetterBox
import io.sunaro.app.core.letters.LocalBriefings
import io.sunaro.app.core.letters.MorningItem
import io.sunaro.app.core.letters.NimTool
import io.sunaro.app.core.letters.VerifiedMorning
import io.sunaro.app.core.letters.slots
import io.sunaro.app.core.mail.CaptureDraft
import io.sunaro.app.core.mail.CaptureKind
import io.sunaro.app.core.mail.Delivery
import io.sunaro.app.core.mail.MailAccounts
import io.sunaro.app.core.mail.MailDraft
import io.sunaro.app.core.mail.MeetingChange
import io.sunaro.app.core.mail.MeetingChangeKind
import io.sunaro.app.core.mail.MeetingChangeParser
import io.sunaro.app.core.mail.MeetingMatch
import io.sunaro.app.core.mail.replyOrigin
import io.sunaro.app.core.mail.submitReply
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val morningClockFmt = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)

internal fun morningClock(time: Long?): String = time?.takeIf { it > 0 }?.let {
    Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(morningClockFmt)
} ?: ""

@Composable
internal fun MorningDetails(
    item: MorningItem,
    slots: BriefSlots?,
    now: Long = System.currentTimeMillis(),
    hasCalendarGrant: Boolean = false
) {
    val heading = when (item.kind) {
        BriefAction.TODO -> uiString(R.string.ui_morning_review_tasks, item.label)
        BriefAction.MOVE -> uiString(R.string.ui_connector_chat_cards_rescheduled_meeting, item.label)
        BriefAction.CANCEL -> uiString(R.string.ui_connector_chat_cards_canceled_meeting, item.label)
        BriefAction.EVENT -> uiString(R.string.ui_morning_review_schedule, item.label)
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(heading, style = MaterialTheme.typography.titleSmall)
        item.old?.let {
            Text(
                uiString(R.string.ui_morning_review_original_time, morningTime(it)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        item.start?.let { start ->
            val endText = item.end?.takeIf { it > start }?.let { "–${morningClock(it)}" }.orEmpty()
            Text(
                "${if (item.kind == BriefAction.MOVE) uiString(R.string.ui_morning_review_new_time) else uiString(R.string.ui_morning_review_time)}：${morningTime(start)}$endText",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        if (item.received > 0L) {
            Text(
                uiString(R.string.ui_morning_review_received, morningTime(item.received)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (item.start != null && item.kind != BriefAction.CANCEL) {
            when {
                slots != null && slots.conflicts.isEmpty() -> Text(
                    uiString(R.string.ui_morning_review_no_known_conflicts_authorized_calendars),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
                slots != null -> {
                    val titles = slots.conflicts.joinToString("、") { it.label }
                    Text(
                        uiString(R.string.ui_morning_review_conflicts, slots.conflicts.size, titles),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    if (slots.alternatives.isNotEmpty()) {
                        val choices = slots.alternatives.joinToString(" / ") { morningTime(it) }
                        Text(
                            uiString(R.string.ui_morning_review_other_openings_that_day, choices),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            uiString(R.string.ui_morning_review_no_confirmed_alternatives_during_working),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                item.start <= now -> Text(
                    uiString(R.string.ui_morning_review_meeting_has_passed_check_source),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                !hasCalendarGrant -> Text(
                    uiString(R.string.ui_morning_review_no_calendar_access_check_conflicts),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                else -> Text(
                    uiString(R.string.ui_morning_review_calendar_check_incomplete_expired_availability),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MorningReview(
    briefs: LocalBriefings,
    service: LetterBox,
    accounts: MailAccounts,
    verified: VerifiedMorning,
    state: BriefState,
    tasks: List<AgentTaskState>,
    now: Long,
    close: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val original = verified.original
    val item = original.item
    val row = original.row
    val body = original.body
    val guard = verified.valid
    val zone = remember { ZoneId.systemDefault() }
    val hasCalendar = state.grants.values.any { it.source.kind == BriefKind.CALENDAR }
    val currentSlots = state.slots(item, now, zone)
    val isCalendarSource = state.grants[item.source]?.source?.kind == BriefKind.CALENDAR

    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var committed by remember { mutableStateOf(false) }

    LaunchedEffect(state, now) {
        if (!committed && !guard()) close(uiString(R.string.ui_morning_review_review_expired_access_changed_no))
    }

    fun runAction(block: suspend () -> Unit) {
        if (busy || committed) return
        if (!guard()) {
            close(uiString(R.string.ui_morning_review_review_expired_access_changed_no))
            return
        }
        busy = true
        status = ""
        scope.launch {
            try {
                block()
            } finally {
                busy = false
            }
        }
    }

    SunaroSheet(
        title = uiString(R.string.ui_morning_review_review_original_proposal),
        onDismiss = { if (!busy) close("") },
        stableHeight = true,
        dismissible = !busy,
        footer = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        runAction {
                            val ok = briefs.done(item)
                            if (ok) {
                                committed = true
                                close(uiString(R.string.ui_morning_panel_marked_as_handled))
                            } else {
                                status = uiString(R.string.ui_morning_review_item_changed_access_expired_refresh)
                            }
                        }
                    },
                    enabled = !busy && !committed
                ) { Text(stringResource(R.string.ui_morning_panel_handled)) }
                TextButton(onClick = { close("") }, enabled = !busy) { Text(stringResource(R.string.ui_morning_review_back_morning_brief)) }
            }
        }
    ) {
        MorningDetails(item, currentSlots, now = now, hasCalendarGrant = hasCalendar)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (status.isNotBlank()) {
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }

        if (row != null && body != null) {
            OriginalLetter(row, body, showTitle = true)
        } else if (isCalendarSource) {
            OutlinedButton(
                onClick = {
                    if (!guard()) {
                        close(uiString(R.string.ui_morning_review_review_expired_access_changed_calendar))
                        return@OutlinedButton
                    }
                    val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, item.ref)
                    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                        item.start?.let { putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, it) }
                        item.end?.let { putExtra(CalendarContract.EXTRA_EVENT_END_TIME, it) }
                    }
                    try {
                        context.startActivity(intent)
                        status = uiString(R.string.ui_morning_review_original_event_opened_calendar_mark)
                    } catch (_: RuntimeException) {
                        status = uiString(R.string.ui_morning_review_could_not_open_system_calendar)
                    }
                },
                enabled = !busy
            ) { Text(stringResource(R.string.ui_morning_review_view_calendar)) }
        }

        // Action 1: Mail TODO extraction & two-step confirmation
        if (item.kind == BriefAction.TODO && row != null && body != null) {
            HorizontalDivider()
            var todoText by remember(item.key) { mutableStateOf(item.label) }
            var confirmTodo by remember(item.key) { mutableStateOf(false) }
            val draft = remember(todoText) { CaptureDraft(CaptureKind.CHECKLIST, "", todoText) }
            val problem = when {
                tasks.size >= 24 -> uiString(R.string.ui_capture_sheet_task_list_full_clear_completed)
                else -> draft.problem()
            }
            Text(stringResource(R.string.ui_morning_review_make_checklist), style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(
                value = todoText,
                onValueChange = { todoText = it; confirmTodo = false; status = "" },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy && !committed,
                minLines = 2,
                maxLines = 5,
                label = { Text(stringResource(R.string.ui_morning_review_tasks_one_per_line)) }
            )
            if (problem != null) {
                Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (!confirmTodo) {
                Button(
                    onClick = { confirmTodo = true },
                    enabled = !busy && !committed && problem == null
                ) { Text(stringResource(R.string.ui_morning_review_save_as_checklist)) }
            } else {
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = SunaroRadius.Md,
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Column(Modifier.padding(SunaroSpace.sm), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(uiString(R.string.ui_morning_review_save_items_local_checklist, draft.lines.size), style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    runAction {
                                        val fresh = briefs.verify(item)
                                        if (fresh == null) {
                                            if (!guard()) close(uiString(R.string.ui_morning_review_review_expired_access_changed_checklist))
                                            else status = uiString(R.string.ui_morning_review_cannot_recheck_original_edits_kept)
                                            return@runAction
                                        }
                                        val saved = service.tasks.saveChecklistLines(draft.lines, guard)
                                        if (saved) {
                                            committed = true
                                            briefs.done(item)
                                            close(uiString(R.string.ui_morning_review_saved_checklist))
                                        } else {
                                            if (!guard()) close(uiString(R.string.ui_morning_review_access_changed_checklist_unsaved))
                                            else status = uiString(R.string.ui_morning_review_could_not_save_check_task)
                                        }
                                    }
                                },
                                enabled = !busy && !committed && problem == null
                            ) { Text(stringResource(R.string.ui_incoming_nim_share_confirm_checklist)) }
                            TextButton(onClick = { confirmTodo = false }, enabled = !busy) { Text(stringResource(R.string.ui_morning_review_keep_editing)) }
                        }
                    }
                }
            }
        }

        // Action 2: Meeting change reminder sync
        if (item.kind == BriefAction.MOVE || item.kind == BriefAction.CANCEL) {
            HorizontalDivider()
            val parsedChange = remember(item, row, body, zone) {
                if (row != null && body != null) {
                    val mailText = CaptureDraft.mailText(row, body) ?: return@remember null
                    MeetingChangeParser.parse(
                        row.header,
                        mailText,
                        item.received.takeIf { it > 0L } ?: item.at,
                        zone
                    )
                } else if (item.label != "日历事项") {
                    MeetingChange(
                        kind = if (item.kind == BriefAction.CANCEL) MeetingChangeKind.CANCEL else MeetingChangeKind.RESCHEDULE,
                        title = item.label,
                        oldStart = item.old,
                        newStart = item.start,
                        mailVersion = item.stamp
                    )
                } else null
            }
            val match = remember(parsedChange, tasks) {
                parsedChange?.let { MeetingChangeParser.match(it, tasks) } ?: MeetingMatch.None
            }
            var selectedTask by remember(item.key, match) {
                mutableStateOf((match as? MeetingMatch.Unique)?.task)
            }
            Text(stringResource(R.string.ui_morning_review_sync_local_meeting_reminder), style = MaterialTheme.typography.titleSmall)
            when {
                parsedChange == null -> Text(
                    uiString(R.string.ui_morning_review_cannot_identify_single_meeting_change),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                match is MeetingMatch.None -> Text(
                    uiString(R.string.ui_morning_review_no_matching_local_reminder),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                match is MeetingMatch.Ambiguous && selectedTask == null -> {
                    Text(
                        uiString(R.string.ui_morning_review_reminders_have_same_name_select, match.candidates.size, if (item.kind == BriefAction.CANCEL) uiString(R.string.ui_capture_sheet_cancel) else uiString(R.string.ui_connector_chat_cards_update)),
                        style = MaterialTheme.typography.bodySmall
                    )
                    match.candidates.forEach { candidate ->
                        val at = candidate.scheduled.takeIf { it > 0L } ?: candidate.due
                        OutlinedButton(
                            onClick = { selectedTask = candidate },
                            enabled = !busy && !committed
                        ) { Text("${morningTime(at)} · ${candidate.goal}") }
                    }
                }
            }
            val picked = selectedTask
            if (picked != null && parsedChange != null) {
                val oldAt = picked.scheduled.takeIf { it > 0L } ?: picked.due
                Text(uiString(R.string.ui_morning_review_original_reminder, morningTime(oldAt)), style = MaterialTheme.typography.bodySmall)
                if (item.kind == BriefAction.MOVE) {
                    val newStart = parsedChange.newStart ?: item.start
                    val leadMinutes = parsedChange.oldStart?.let { old ->
                        ((old - picked.scheduled) / 60_000L).toInt().takeIf { it in 1..1440 }
                    } ?: (match as? MeetingMatch.Unique)?.inferredLeadMinutes ?: 15
                    val newDue = newStart?.let { it - leadMinutes * 60_000L }
                    if (newDue == null || newDue <= now) {
                        Text(
                            uiString(R.string.ui_morning_review_reminder_time_has_passed_adjust),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else {
                        Text(
                            uiString(R.string.ui_morning_review_new_reminder_minutes_early, morningTime(newDue), leadMinutes),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Button(
                            onClick = {
                                runAction {
                                    val fresh = briefs.verify(item)
                                    if (fresh == null) {
                                        if (!guard()) close(uiString(R.string.ui_morning_review_review_expired_access_changed_reminder))
                                        else status = uiString(R.string.ui_morning_review_cannot_recheck_original_try_later)
                                        return@runAction
                                    }
                                    val ok = service.tasks.rescheduleMeetingReminder(picked, newDue, guard)
                                    if (ok) {
                                        committed = true
                                        briefs.done(item)
                                        close(uiString(R.string.ui_connector_calendar_updated_existing_reminder_without_creating))
                                    } else {
                                        if (!guard()) close(uiString(R.string.ui_morning_review_access_changed_reminder_unchanged))
                                        else status = uiString(R.string.ui_connector_calendar_reminder_changed_review_tasks_again)
                                    }
                                }
                            },
                            enabled = !busy && !committed
                        ) { Text(stringResource(R.string.ui_connector_chat_cards_confirm_reminder_update)) }
                    }
                } else {
                    Button(
                        onClick = {
                            runAction {
                                val fresh = briefs.verify(item)
                                if (fresh == null) {
                                    if (!guard()) close(uiString(R.string.ui_morning_review_review_expired_access_changed_reminder_2))
                                    else status = uiString(R.string.ui_morning_review_cannot_recheck_original_try_later)
                                    return@runAction
                                }
                                val ok = service.tasks.cancelMeetingReminder(picked, guard)
                                if (ok) {
                                    committed = true
                                    briefs.done(item)
                                    close(uiString(R.string.ui_morning_review_original_reminder_canceled_check_original))
                                } else {
                                    if (!guard()) close(uiString(R.string.ui_morning_review_access_changed_reminder_kept))
                                    else status = uiString(R.string.ui_morning_review_reminder_changed_review_tasks_before)
                                }
                            }
                        },
                        enabled = !busy && !committed
                    ) { Text(stringResource(R.string.ui_connector_chat_cards_confirm_reminder_cancellation)) }
                }
            }
        }

        // Action 3: Calendar draft handoff for MOVE with fresh availability recheck
        if (item.kind == BriefAction.MOVE && item.start != null) {
            HorizontalDivider()
            val duration = item.end?.minus(item.start)?.let { (it / 60_000L).toInt() }?.takeIf { it in 15..240 } ?: 60
            val candidates = remember(item, currentSlots, hasCalendar, now) {
                buildList {
                    if ((!hasCalendar || currentSlots?.conflicts?.isEmpty() == true) && item.start > now) {
                        add(item.start)
                    }
                    currentSlots?.alternatives?.filter { it > now }?.forEach { if (it !in this) add(it) }
                }
            }
            var chosen by remember(item.key, candidates) {
                mutableLongStateOf(candidates.firstOrNull() ?: item.start)
            }
            Text(stringResource(R.string.ui_morning_review_event_draft), style = MaterialTheme.typography.titleSmall)
            if (candidates.isEmpty()) {
                Text(
                    uiString(R.string.ui_morning_review_no_new_time_alternative_slot),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    candidates.forEach { slot ->
                        val label = morningTime(slot) + if (slot == item.start) uiString(R.string.ui_morning_review_new_time_2) else uiString(R.string.ui_morning_review_alternative)
                        if (slot == chosen) {
                            Button(onClick = { chosen = slot }, enabled = !busy) { Text(label) }
                        } else {
                            OutlinedButton(onClick = { chosen = slot }, enabled = !busy) { Text(label) }
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        runAction {
                            val fresh = briefs.verify(item)
                            if (fresh == null) {
                                if (!guard()) close(uiString(R.string.ui_morning_review_review_expired_access_changed_calendar))
                                else status = uiString(R.string.ui_morning_review_cannot_recheck_original_try_later)
                                return@runAction
                            }
                            val slotOk = briefs.checkSlot(item, chosen, verified.grants, guard)
                            if (!slotOk) {
                                status = uiString(R.string.ui_morning_review_calendar_availability_changed_refresh_choose)
                                return@runAction
                            }
                            val step = AppStep(NimTool.CALENDAR, "", item.label, chosen, durationMinutes = duration)
                            if (!step.valid() || !guard()) {
                                status = uiString(R.string.ui_morning_review_draft_expired_calendar_stayed_closed)
                                return@runAction
                            }
                            try {
                                context.startActivity(step.intent())
                                status = uiString(R.string.ui_morning_review_draft_opened_calendar_save_manually)
                            } catch (_: RuntimeException) {
                                status = uiString(R.string.ui_morning_review_could_not_open_system_calendar)
                            }
                        }
                    },
                    enabled = !busy && !committed && chosen > now
                ) { Text(stringResource(R.string.ui_morning_review_review_open_calendar)) }
            }
        }

        // Action 4: Reply draft (only when valid outgoing replyOrigin exists)
        val origin = remember(row, body) { row?.replyOrigin(body) }
        if (row != null && body != null && origin != null) {
            HorizontalDivider()
            val subject = remember(row.header.subject) {
                val base = row.header.subject
                val prefixed = if (base.startsWith("Re:", ignoreCase = true)) base else "Re: $base"
                prefixed.take(MailDraft.SUBJECT_LIMIT).dropLastWhile(Char::isHighSurrogate)
            }
            var replyBody by remember(item.key) { mutableStateOf("") }
            var confirmSend by remember(item.key) { mutableStateOf(false) }
            val mailDraft = remember(origin.replyTo, subject, replyBody) {
                MailDraft(origin.replyTo, subject, replyBody.trim())
            }
            val validDraft = replyBody.isNotBlank() && mailDraft.validTo && mailDraft.validSubject && mailDraft.validBody
            Text(stringResource(R.string.ui_morning_review_reply_email), style = MaterialTheme.typography.titleSmall)
            Text(
                uiString(R.string.ui_morning_review_from_nto_nsubject, row.account.address, origin.replyTo, subject),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = { replyBody = uiString(R.string.ui_morning_review_received_thank_you); confirmSend = false },
                    enabled = !busy && !committed
                ) { Text(stringResource(R.string.ui_morning_review_received_thank_you)) }
                if (item.kind == BriefAction.MOVE) {
                    TextButton(
                        onClick = { replyBody = uiString(R.string.ui_morning_review_i_ll_be_there_at); confirmSend = false },
                        enabled = !busy && !committed
                    ) { Text(stringResource(R.string.ui_morning_review_attend_at_new_time)) }
                }
                currentSlots?.alternatives?.firstOrNull()?.let { alt ->
                    TextButton(
                        onClick = {
                            replyBody = uiString(R.string.ui_morning_review_i_have_conflict_then_could, morningTime(alt))
                            confirmSend = false
                        },
                        enabled = !busy && !committed
                    ) { Text(uiString(R.string.ui_morning_review_suggest, morningClock(alt))) }
                }
            }
            OutlinedTextField(
                value = replyBody,
                onValueChange = { replyBody = it; confirmSend = false; status = "" },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy && !committed,
                minLines = 2,
                maxLines = 6,
                label = { Text(stringResource(R.string.ui_morning_review_reply_body)) }
            )
            if (!confirmSend) {
                OutlinedButton(
                    onClick = { confirmSend = true },
                    enabled = !busy && !committed && validDraft
                ) { Text(stringResource(R.string.ui_morning_review_review_email)) }
            } else {
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = SunaroRadius.Md,
                    color = MaterialTheme.colorScheme.errorContainer
                ) {
                    Column(Modifier.padding(SunaroSpace.sm), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            uiString(R.string.ui_morning_review_ready_send_nfrom_nto_nsubject, row.account.address, origin.replyTo, subject, mailDraft.body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            uiString(R.string.ui_morning_review_sending_final_check_recipient_message),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    runAction {
                                        val fresh = briefs.verify(item)
                                        val freshOrigin = fresh?.row?.replyOrigin(fresh.body)
                                        if (fresh == null || !origin.sameMessage(freshOrigin)) {
                                            if (!guard()) close(uiString(R.string.ui_morning_review_access_changed_reply_unsent))
                                            else status = uiString(R.string.ui_morning_review_email_account_network_changed_text)
                                            return@runAction
                                        }
                                        val result = accounts.submitReply(row, origin, mailDraft, guard)
                                        when (result) {
                                            Delivery.ACCEPTED, Delivery.CHECKED_SENT -> {
                                                committed = true
                                                briefs.done(item)
                                                close(uiString(R.string.ui_morning_review_mail_service_accepted_reply_delivery))
                                            }
                                            Delivery.UNKNOWN -> {
                                                committed = true
                                                close(uiString(R.string.ui_morning_review_send_status_unknown_check_sent))
                                            }
                                            null -> {
                                                if (!guard()) close(uiString(R.string.ui_morning_review_access_changed_reply_unsent))
                                                else status = uiString(R.string.ui_morning_review_email_account_draft_changed_text)
                                            }
                                            else -> status = uiString(R.string.ui_morning_review_sending_failed_text_kept_check)
                                        }
                                    }
                                },
                                enabled = !busy && !committed && validDraft
                            ) { Text(stringResource(R.string.ui_morning_review_confirm_send_reply)) }
                            TextButton(
                                onClick = { confirmSend = false },
                                enabled = !busy
                            ) { Text(stringResource(R.string.ui_morning_review_back_editing)) }
                        }
                    }
                }
            }
        }
    }
}
