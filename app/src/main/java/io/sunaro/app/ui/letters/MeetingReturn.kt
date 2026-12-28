// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.core.connectors.workflow.WorkflowSnapshot
import io.sunaro.app.core.letters.CalendarMatch
import io.sunaro.app.core.letters.MeetingWorkflow
import io.sunaro.app.core.letters.PendingMeeting
import io.sunaro.app.core.letters.TaskBoard
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.launch

@Composable
internal fun ReviewOnReturn(ticket: PendingMeeting, workflow: MeetingWorkflow) {
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    LaunchedEffect(ticket, state) {
        if (state == Lifecycle.State.RESUMED) workflow.review(ticket)
    }
}

@Composable
internal fun MeetingReturn(ticket: PendingMeeting, workflow: MeetingWorkflow, shown: WorkflowSnapshot?,
    board: TaskBoard, shape: Int, notify: Boolean) {
    val scope = rememberCoroutineScope()
    val notifyUser = nimNotificationsActive(notify)
    val waiting = shown?.pendingApproval != null
    var message by remember(ticket, shown?.revision) { mutableStateOf("") }
    val status = when {
        shown?.isTerminal == true -> uiString(R.string.ui_meeting_return_review_ended_no_reminder_added)
        !waiting -> if (shown?.activeStepIds?.contains("remind") == true) uiString(R.string.ui_meeting_return_adding_local_reminder) else uiString(R.string.ui_meeting_return_checking_calendar)
        else -> when (shown?.step("check")?.output) {
            CalendarMatch.ONE.name -> uiString(R.string.ui_meeting_return_calendar_has_an_event_same)
            CalendarMatch.MANY.name -> uiString(R.string.ui_meeting_return_multiple_matches_check_them_before)
            CalendarMatch.NONE.name -> uiString(R.string.ui_meeting_return_no_exact_match_check_whether)
            else -> uiString(R.string.ui_meeting_return_cannot_verify_result_check_calendar)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
        NimBubble(buildString {
            appendLine(ticket.title)
            appendLine(uiString(R.string.ui_meeting_return_starts_minutes_early, ticket.time(ticket.start), ticket.lead))
            append(status)
            if (waiting) {
                append(uiString(R.string.ui_meeting_return_nafter_confirmation_reminder_will_appear, ticket.time(ticket.due)))
                if (!notifyUser) append(uiString(R.string.ui_meeting_return_nnotifications_off_reminders_appear_only))
            }
            if (message.isNotEmpty()) append("\n$message")
        }, false, shape)
        Row(Modifier.fillMaxWidth().padding(start = 44.dp),
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            if (waiting) {
                Button(onClick = {
                    if (!workflow.confirm(ticket, shown)) message = uiString(R.string.ui_meeting_return_confirmation_expired_check_existing_reminders)
                }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.ui_meeting_return_saved_at_original_time_add))
                }
            }
            if (waiting || shown?.isTerminal == true) TextButton(onClick = {
                scope.launch {
                    if (!board.dropMeeting(ticket)) message = uiString(R.string.ui_meeting_return_status_changed_review_again)
                }
            }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (waiting) uiString(R.string.ui_meeting_return_skip_reminder) else uiString(R.string.ui_connector_chat_cards_close))
            }
        }
    }
}
