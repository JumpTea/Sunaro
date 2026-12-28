// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.core.connectors.proactive.ProactiveFollowupEngine
import io.sunaro.app.core.hub.CalendarRead
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.PhoneAction
import io.sunaro.app.ui.theme.SunaroSpace
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** No notification or extra worker. Surface one still-open errand when the conversation is idle. */
@Composable
internal fun automaticFollowup(service: LetterBox, box: Mailbox, config: LetterAccess, idle: Boolean,
    open: () -> Unit): InlineTurn? {
    var hidden by remember { mutableStateOf(false) }
    if (!idle || hidden || config.initiativeLevel != 2 || box.paused || box.meeting != null ||
        box.tasks.none { it.awaitsUser && !it.followupDismissed }) return null
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (lifecycle != Lifecycle.State.RESUMED) return null
    val now by produceState(System.currentTimeMillis(), box.tasks) {
        while (true) {
            value = System.currentTimeMillis()
            delay(LetterPolicy.MINUTE)
        }
    }
    val hint = NimFollowups.automatic(box, config.initiativeLevel, now) ?: return null
    val scope = rememberCoroutineScope()
    val notify = nimNotificationsActive(config.notify)
    val at = remember(hint.task) { now }
    return InlineTurn("followup-" + hint.task.id, at) {
        val title = LetterPolicy.excerpt(hint.title)
        val detail = if (hint.task.kind == TaskKind.CHECKLIST) uiString(R.string.ui_nim_followup_turn_still_list, title) else uiString(R.string.ui_nim_followup_turn_still_open, title)
        NimBubble(if (notify) detail else uiString(R.string.ui_nim_followup_turn_nnotifications_off_reminders_appear_only, detail), false, config.shape)
        FlowRow(Modifier.padding(start = 44.dp), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            if (hint.task.kind == TaskKind.REMINDER && !hint.task.handled) {
                TextButton(onClick = {
                    scope.launch {
                        if (service.tasks.act(hint.task, ErrandAction.Done)) hidden = true
                    }
                }) { Text(stringResource(R.string.ui_connector_inline_cards_completed)) }
            }
            TextButton(onClick = {
                scope.launch {
                    if (service.tasks.act(hint.task, if (hint.task.kind == TaskKind.CHECKLIST)
                            ErrandAction.CheckLater else ErrandAction.Later)) hidden = true
                }
            }) { Text(stringResource(R.string.ui_nim_followup_turn_remind_10_minutes)) }
            TextButton(onClick = open) { Text(stringResource(R.string.ui_connected_apps_view_tasks)) }
            TextButton(onClick = {
                scope.launch {
                    if (service.tasks.dismissFollowup(hint.task)) hidden = true
                }
            }) { Text(stringResource(R.string.ui_nim_followup_turn_dismiss)) }
        }
    }
}

@Composable
internal fun FollowupAnswer(turn: ConnectorChat.Turn, chat: ConnectorChat, engine: ProactiveFollowupEngine,
    service: LetterBox, box: Mailbox, config: LetterAccess, open: () -> Unit) {
    if (box.paused) {
        NimBubble(uiString(R.string.ui_nim_followup_turn_resume_nim_follow_up), false, config.shape)
        return
    }
    // The follow-up command payload is independent of the displayed chip label.
    val calendar = "空档" in turn.ask.filterNot { it.isWhitespace() } || SlotParser.english(turn.ask) != null
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateAsState()
    val zone = ZoneId.systemDefault()
    var refresh by remember(turn) { mutableIntStateOf(0) }
    var items by remember(turn, box.tasks, zone, refresh) { mutableStateOf<List<FollowupItem>?>(null) }
    var note by remember(turn, box.tasks) { mutableStateOf("") }
    LaunchedEffect(turn, box.tasks, state, zone, refresh) {
        if (state != Lifecycle.State.RESUMED) return@LaunchedEffect
        val now = System.currentTimeMillis()
        val spec = if (calendar) SlotParser.parseOrDefault(turn.ask) else null
        val query = spec?.resolve(now, zone)
        if (calendar && (spec == null || query == null)) {
            if (service.state.value.paused || service.state.value.tasks != box.tasks) return@LaunchedEffect
            note = uiString(R.string.ui_nim_followup_turn_specify_date_duration_such_as)
            items = NimFollowups.requested(engine, box, now, zone, null, false)
            return@LaunchedEffect
        }
        val useCustom = spec?.explicitDateOrDuration == true && query != null
        val read = calendar && NimFollowups.canSuggestSlot(box, now, zone, if (useCustom) query else null)
        val slots = if (read) chat.followupCalendar(
            if (useCustom) query.start else now,
            if (useCustom) query.end else NimFollowups.dayEnd(now, zone)
        ) else null
        if (service.state.value.paused || service.state.value.tasks != box.tasks) return@LaunchedEffect
        val plan = NimFollowups.requested(engine, box, now, zone, slots, read, if (useCustom) query else null)
        note = when {
            !calendar -> ""
            !read -> if (useCustom) uiString(R.string.ui_nim_followup_turn_no_suitable_task_calendar_left, query.label, query.durationLabel())
                else uiString(R.string.ui_nim_followup_turn_no_suitable_hour_long_task)
            slots == null -> uiString(R.string.ui_nim_followup_turn_no_calendar_data_check_availability)
            plan.none { it.slot != null } -> if (useCustom) uiString(R.string.ui_nim_followup_turn_no_suitable_suggestion, query.label, query.durationLabel())
                else uiString(R.string.ui_nim_followup_turn_no_suitable_hour_long_suggestion)
            else -> ""
        }
        items = plan
    }
    val suggestions = items
    if (suggestions == null) {
        NimWaiting(config.shape)
        return
    }
    val first = suggestions.firstOrNull()
    val notify = nimNotificationsActive(config.notify)
    var status by remember(turn, first, refresh) { mutableStateOf("") }
    var retry by remember(turn, first, refresh) { mutableStateOf(false) }
    NimBubble(buildString {
        if (first == null) append(uiString(R.string.ui_nim_followup_turn_no_pending_reminders_checklists_reminders))
        for (item in suggestions) {
            if (isNotEmpty()) append("\n")
            val task = item.task
            val label = when {
                task.kind == TaskKind.CHECKLIST -> uiString(R.string.ui_nim_followup_turn_still_list_2)
                task.awaitsUser -> uiString(R.string.ui_nim_followup_turn_awaiting_review)
                else -> NimFollowups.time(task.due, zone)
            }
            append(label + " · " + LetterPolicy.sanitize(item.title, 90))
            item.slot?.takeUnless { retry }?.let {
                val end = NimFollowups.time(it.endAt, zone).substringAfterLast(' ')
                append(uiString(R.string.ui_nim_followup_turn_nyou_could_set_aside, NimFollowups.time(it.startAt, zone), end))
            }
            if (task.checklistCheckAt > 0) append(uiString(R.string.ui_nim_followup_turn_nreminder_set_remaining_items_at, NimFollowups.time(task.checklistCheckAt, zone)))
        }
        if (note.isNotEmpty()) append("\n$note")
        if (status.isNotEmpty()) append("\n$status")
        if (first?.task?.awaitsUser == true && !notify) append(uiString(R.string.ui_meeting_return_nnotifications_off_reminders_appear_only))
    }, false, config.shape)
    if (first == null) return
    val scope = rememberCoroutineScope()
    var working by remember(turn, first) { mutableStateOf(false) }
    val context = LocalContext.current
    val task = first.task
    val step = first.calendar()
    val action = when {
        !task.awaitsUser -> null
        task.kind == TaskKind.REMINDER -> ErrandAction.Later
        task.checklistCheckAt == 0L -> ErrandAction.CheckLater
        else -> null
    }
    FlowRow(Modifier.fillMaxWidth().padding(start = 44.dp),
        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        if (retry) {
            OutlinedButton(onClick = { refresh++ }, enabled = !working) { Text(stringResource(R.string.ui_connector_chat_cards_search_again)) }
        } else if (step != null && status.isEmpty()) {
            OutlinedButton(onClick = {
                if (working) return@OutlinedButton
                working = true
                scope.launch {
                    try {
                        val slot = requireNotNull(first.slot)
                        val busy = chat.followupCalendar(slot.startAt, slot.endAt)
                        status = when {
                            !first.stillFree(service.state.value, System.currentTimeMillis(), busy) ||
                                lifecycle.currentState != Lifecycle.State.RESUMED || ZoneId.systemDefault() != zone -> {
                                retry = true
                                if (busy != null && CalendarRead.busy(busy, slot.startAt, slot.endAt))
                                    uiString(R.string.ui_connector_calendar_you_have_plans_then_calendar)
                                else uiString(R.string.ui_connector_calendar_cannot_verify_opening_calendar_stayed)
                            }
                            else -> {
                                val draft = PhoneAction.Draft(step, uiString(R.string.ui_connected_apps_calendar), step.text)
                                chat.armExternalHandoff(draft)
                                try {
                                    context.startActivity(draft.intent())
                                    draft.result
                                } catch (_: RuntimeException) {
                                    chat.disarmHandoff()
                                    uiString(R.string.ui_nim_followup_turn_cannot_open_calendar)
                                }
                            }
                        }
                    } finally {
                        working = false
                    }
                }
            }, enabled = !working) { Text(stringResource(R.string.ui_connector_chat_cards_review_calendar_draft)) }
        } else if (action != null) {
            if (task.awaitsUser && task.kind == TaskKind.REMINDER && !task.handled) {
                OutlinedButton(onClick = {
                    if (working) return@OutlinedButton
                    working = true
                    scope.launch {
                        try {
                            if (!service.tasks.act(task, ErrandAction.Done)) status = uiString(R.string.ui_nim_followup_turn_task_changed_review_again)
                        } finally {
                            working = false
                        }
                    }
                }, enabled = !working) { Text(stringResource(R.string.ui_connector_inline_cards_completed)) }
            }
            OutlinedButton(onClick = {
                if (working) return@OutlinedButton
                working = true
                scope.launch {
                    try {
                        if (!service.tasks.act(task, action)) status = uiString(R.string.ui_nim_followup_turn_task_changed_review_again)
                    } finally {
                        working = false
                    }
                }
            }, enabled = !working) { Text(if (suggestions.size > 1) uiString(R.string.ui_nim_followup_turn_remind_about_first_item_10) else uiString(R.string.ui_nim_followup_turn_remind_10_minutes)) }
        }
        if (task.awaitsUser && !task.followupDismissed) {
            TextButton(onClick = {
                if (working) return@TextButton
                working = true
                scope.launch {
                    try {
                        if (!service.tasks.dismissFollowup(task)) status = uiString(R.string.ui_nim_followup_turn_task_changed_review_again)
                    } finally {
                        working = false
                    }
                }
            }, enabled = !working) { Text(stringResource(R.string.ui_nim_followup_turn_dismiss)) }
        }
        TextButton(onClick = open) { Text(stringResource(R.string.ui_connected_apps_view_tasks)) }
    }
}
