// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import io.sunaro.app.core.mail.*
import kotlinx.coroutines.*

/** Calendar access, capture reviews, and meeting changes share the active mail turn. */
internal sealed class ConnectorCalendar(
    accounts: MailAccounts, scope: CoroutineScope,
    permitted: () -> Boolean, calendar: (Long, Long) -> Boolean?
) : ConnectorChatState(accounts, scope, permitted, calendar) {
    var readSlots: (Long, Long) -> List<io.sunaro.app.core.hub.BusySlot>? = { _, _ -> null }

    suspend fun followupCalendar(start: Long, end: Long): List<io.sunaro.app.core.hub.BusySlot>? {
        if (!permitted() || end <= start) return null
        return try {
            withContext(Dispatchers.IO) { readSlots(start, end) }?.takeIf { permitted() }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
    }

    protected suspend fun readDay(day: CalendarWindow) {
        val slots = withContext(Dispatchers.IO) { readSlots(day.start, day.end) }
        time = DayBrief.calendar(day.start, day.zone, slots.takeIf { permitted() })
    }

    protected suspend fun checkTime(window: CalendarWindow) {
        stage = uiString(R.string.ui_connector_calendar_view_calendar)
        if (!permitted()) {
            pending = window
            return
        }
        if (window.schedule || window.gapMinutes > 0) {
            val slots = withContext(Dispatchers.IO) { readSlots(window.start, window.end) }.takeIf { permitted() }
            val result = if (window.schedule) DayBrief.schedule(window, slots) else window.openings(slots, clock())
            time = window.label + " · " + result
            return
        }
        if (window.end <= clock()) {
            time = window.label + uiString(R.string.ui_connector_calendar_time_has_passed)
            return
        }
        val busyAt = withContext(Dispatchers.IO) { calendar(window.start, window.end) }
        time = window.label + " · " + when (busyAt) {
            true -> uiString(R.string.ui_connector_calendar_calendar_conflict_check_before_replying)
            false -> uiString(R.string.ui_connector_calendar_no_busy_events_visible_calendars)
            null -> uiString(R.string.ui_connector_calendar_could_not_check_calendar)
        }
    }

    fun permission(granted: Boolean) {
        val window = pending ?: return
        pending = null
        val slotPlan = pendingSlot?.takeIf { it.needsPermission }
        if (slotPlan != null) {
            if (granted) {
                run { resolveSlotPlan(slotPlan.itemTitle, slotPlan.itemIndex, slotPlan.spec, slotPlan.excludedStarts) }
            } else {
                pendingSlot = slotPlan.copy(
                    needsPermission = false,
                    status = uiString(R.string.ui_connector_calendar_checklist_saved_no_slot_search)
                )
            }
            return
        }
        if (granted) {
            run { if (tool == NimPlan.Brief) readDay(window) else checkTime(window) }
        } else {
            time = if (tool == NimPlan.Brief) uiString(R.string.ui_connector_calendar_calendar_unread) else uiString(R.string.ui_connector_calendar_calendar_unread_you_can_still)
        }
    }

    protected fun beginCapture(command: CaptureCommand) {
        if (editing || writing || choices.isNotEmpty()) {
            ordinaryTurn()
            message = uiString(R.string.ui_connector_calendar_finish_current_draft_account_selection)
            return
        }
        // Keep typed note contents out of the conversation, its history and the model context.
        turn(command.label)
        pending = null
        time = ""
        tool = NimPlan.Capture
        when {
            !captureAllowed() -> message = uiString(R.string.ui_connector_calendar_resume_nim_try_again)
            command.unclear -> message = if (command.fromAgenda) {
                uiString(R.string.ui_connector_calendar_choose_one_action_such_as)
            } else {
                uiString(R.string.ui_connector_calendar_choose_one_action_such_as_2)
            }
            command.fromAgenda -> when (val result = io.sunaro.app.core.letters.AgendaSnapshot.build(
                pendingTasks(), clock(), localZone()
            )) {
                io.sunaro.app.core.letters.AgendaBuildResult.Empty ->
                    message = uiString(R.string.ui_connector_calendar_no_unfinished_tasks_reminders_no)
                io.sunaro.app.core.letters.AgendaBuildResult.Blocked ->
                    message = uiString(R.string.ui_connector_calendar_tasks_contain_sensitive_data_too)
                is io.sunaro.app.core.letters.AgendaBuildResult.Ready -> {
                    val snap = result.snapshot
                    capture = CaptureReview(CaptureDraft(CaptureKind.NOTE, snap.title, snap.text), agenda = snap)
                }
            }
            !command.fromMail -> {
                command.inputProblem?.let {
                    message = it
                    return
                }
                capture = CaptureReview(CaptureDraft(CaptureKind.NOTE, uiString(R.string.ui_connector_calendar_quick_note), command.content))
            }
            else -> {
                val row = command.index(rows.indexOf(selected), rows.size)?.let(rows::getOrNull)
                if (row == null) {
                    message = if (rows.isEmpty()) uiString(R.string.ui_connector_calendar_check_mail_first_then_choose)
                        else uiString(R.string.ui_connector_calendar_which_email_try_save_first)
                    return
                }
                fun preview() {
                    val original = body ?: return
                    val draft = CaptureDraft.fromMail(command.kind, row, original)
                    when {
                        !captureAllowed() -> message = uiString(R.string.ui_connector_calendar_nim_paused_no_draft_created)
                        draft == null -> message = uiString(R.string.ui_connector_calendar_email_incomplete_too_long_sensitive)
                        else -> capture = CaptureReview(draft, row, original, clock(), followUpSlot = command.followUpSlot)
                    }
                }
                if (selected === row && body != null) preview() else run {
                    open(row, null)
                    preview()
                }
            }
        }
    }

    fun cancelCapture(review: CaptureReview) {
        if (capture !== review || review.writing) return
        if (busy) {
            job?.cancel()
            job = null
            stage = ""
            busy = false
        }
        capture = null
        message = if (captureAllowed()) uiString(R.string.ui_connector_calendar_canceled_nothing_saved) else uiString(R.string.ui_connector_calendar_nim_paused_nothing_saved)
    }

    private fun refreshAgendaReview() {
        when (val result = io.sunaro.app.core.letters.AgendaSnapshot.build(pendingTasks(), clock(), localZone())) {
            is io.sunaro.app.core.letters.AgendaBuildResult.Ready -> {
                val fresh = result.snapshot
                capture = CaptureReview(
                    CaptureDraft(CaptureKind.NOTE, fresh.title, fresh.text),
                    agenda = fresh,
                    initialError = uiString(R.string.ui_connector_calendar_tasks_changed_review_latest_list)
                )
            }
            io.sunaro.app.core.letters.AgendaBuildResult.Empty -> {
                capture = null
                message = uiString(R.string.ui_connector_calendar_all_tasks_finished_cleared_outdated)
            }
            io.sunaro.app.core.letters.AgendaBuildResult.Blocked -> {
                capture = null
                message = uiString(R.string.ui_connector_calendar_updated_tasks_contain_sensitive_data)
            }
        }
    }

    protected fun commitCapture(
        review: CaptureReview,
        draft: CaptureDraft,
        followUp: FollowUpSlotPlan?,
        write: suspend (CaptureDraft) -> CaptureCommit
    ) {
        if (busy || capture !== review || draft.kind != review.initial.kind || draft.problem() != null) return
        review.error = ""
        run {
            stage = when {
                review.row != null -> uiString(R.string.ui_capture_sheet_review_original)
                review.agenda != null -> uiString(R.string.ui_connector_calendar_review_tasks)
                else -> uiString(R.string.ui_capture_sheet_save_note)
            }
            if (!captureAllowed()) {
                capture = null
                if (review.row != null) body = null
                message = uiString(R.string.ui_connector_calendar_nim_paused_nothing_saved)
                return@run
            }
            if (review.agenda != null && !review.agenda.matches(pendingTasks())) {
                refreshAgendaReview()
                return@run
            }
            val source = if (!review.expired(clock())) review.checkSource(accounts) else CaptureSource.INVALID
            ensureActiveJob()
            if (capture !== review) return@run
            if (source == CaptureSource.INVALID || !captureAllowed() || review.expired(clock()) ||
                review.row != null && (selected !== review.row || body !== review.original)) {
                capture = null
                if (review.row != null) body = null
                message = if (!captureAllowed()) uiString(R.string.ui_connector_calendar_nim_paused_nothing_saved)
                    else uiString(R.string.ui_connector_calendar_could_not_verify_original_email)
                return@run
            }
            if (source == CaptureSource.RETRY) {
                review.error = uiString(R.string.ui_connector_calendar_cannot_read_original_email_right)
                return@run
            }
            stage = if (draft.checklist) uiString(R.string.ui_capture_sheet_save_checklist) else uiString(R.string.ui_capture_sheet_save_note)
            review.writing = true
            val result = try { write(draft) } finally { review.writing = false }
            ensureActiveJob()
            if (capture !== review) return@run
            when (result) {
                CaptureCommit.Paused -> {
                    capture = null
                    message = uiString(R.string.ui_connector_calendar_nim_paused_nothing_saved)
                }
                CaptureCommit.StaleAgenda -> refreshAgendaReview()
                CaptureCommit.Failed -> {
                    review.error = if (draft.checklist) uiString(R.string.ui_connector_calendar_checklist_unsaved_check_duplicates_full)
                        else uiString(R.string.ui_connector_calendar_note_unsaved_check_notebook_retry)
                }
                is CaptureCommit.Saved -> {
                    capture = null
                    captureReceipt = result.receipt
                    message = if (draft.checklist) uiString(R.string.ui_connector_calendar_saved_checklist_items, draft.lines.size) else uiString(R.string.ui_connector_calendar_saved_local_notebook)
                    if (result.receipt == CaptureReceipt.Checklist && followUp != null) {
                        val idx = followUp.itemIndex ?: if (draft.lines.size == 1) 0 else -1
                        val title = draft.lines.getOrNull(idx)
                        if (title != null) {
                            resolveSlotPlan(title, idx, followUp.spec, emptySet())
                        }
                    }
                }
            }
        }
    }

    private suspend fun resolveSlotPlan(
        itemTitle: String,
        itemIndex: Int,
        spec: io.sunaro.app.core.letters.SlotSpec,
        excluded: Set<Long>
    ) {
        if (!captureAllowed()) return
        stage = uiString(R.string.ui_connector_calendar_find_free_slot)
        val now = clock()
        val zone = localZone()
        val query = spec.resolve(now, zone)
        if (query == null) {
            pendingSlot = PendingSlotPlan(
                itemTitle, itemIndex, spec, null, excludedStarts = excluded,
                status = uiString(R.string.ui_connector_calendar_that_time_past_unclear_choose),
                zone = zone
            )
            return
        }
        if (!permitted()) {
            pendingSlot = PendingSlotPlan(
                itemTitle, itemIndex, spec, query, excludedStarts = excluded,
                needsPermission = true,
                status = uiString(R.string.ui_connector_calendar_allow_calendar_availability_access_find, query.label),
                zone = zone
            )
            pending = CalendarWindow(query.label, query.start, query.end, query.durationMinutes, zone)
            return
        }
        val busySlots = followupCalendar(query.start, query.end)
        ensureActiveJob()
        if (!captureAllowed()) {
            pendingSlot = null
            message = uiString(R.string.ui_connector_calendar_nim_paused_slot_search_canceled)
            return
        }
        if (busySlots == null) {
            pendingSlot = PendingSlotPlan(
                itemTitle, itemIndex, spec, query, excludedStarts = excluded,
                status = uiString(R.string.ui_connector_calendar_cannot_check_availability_retry_cancel),
                zone = zone
            )
            return
        }
        val chosen = io.sunaro.app.core.letters.NimFollowups.firstSlot(
            now, query, busySlots, excludeStarts = excluded
        )
        pendingSlot = PendingSlotPlan(
            itemTitle, itemIndex, spec, query,
            slot = chosen,
            excludedStarts = excluded,
            status = if (chosen == null) uiString(R.string.ui_connector_calendar_no_continuous_opening_change_time, query.label, query.durationLabel()) else "",
            zone = zone
        )
    }

    fun nextSlotForPlan() {
        val plan = pendingSlot ?: return
        if (busy) return
        val nextExcluded = plan.slot?.startAt?.let { plan.excludedStarts + it } ?: plan.excludedStarts
        run { resolveSlotPlan(plan.itemTitle, plan.itemIndex, plan.spec, nextExcluded) }
    }

    fun changeSlotWindow(spec: io.sunaro.app.core.letters.SlotSpec) {
        val plan = pendingSlot ?: return
        if (busy) return
        run { resolveSlotPlan(plan.itemTitle, plan.itemIndex, spec, emptySet()) }
    }

    fun cancelSlotPlan() {
        if (busy || pendingSlot == null) return
        pendingSlot = null
        message = uiString(R.string.ui_connector_calendar_slot_search_canceled_checklist_kept)
    }

    fun openSlotCalendarDraft(launch: (PhoneAction.Draft) -> Boolean) {
        val plan = pendingSlot ?: return
        val slot = plan.slot ?: return
        val step = plan.calendarStep() ?: return
        if (busy || !captureAllowed()) return
        run {
            stage = uiString(R.string.ui_connector_calendar_check_conflicts)
            val busyNow = followupCalendar(slot.startAt, slot.endAt)
            ensureActiveJob()
            if (pendingSlot !== plan) return@run
            if (!captureAllowed()) {
                pendingSlot = null
                message = uiString(R.string.ui_connector_calendar_nim_paused_calendar_stayed_closed)
                return@run
            }
            if (localZone() != plan.zone ||
                !io.sunaro.app.core.letters.NimFollowups.slotStillFree(clock(), slot, busyNow)
            ) {
                val reason = if (busyNow != null && io.sunaro.app.core.hub.CalendarRead.busy(busyNow, slot.startAt, slot.endAt)) {
                    uiString(R.string.ui_connector_calendar_you_have_plans_then_calendar)
                } else {
                    uiString(R.string.ui_connector_calendar_cannot_verify_opening_calendar_stayed)
                }
                pendingSlot = plan.copy(conflict = true, status = reason)
                return@run
            }
            val draft = PhoneAction.Draft(step, uiString(R.string.ui_connected_apps_calendar), step.text)
            armExternal(draft, clock())
            if (launch(draft)) {
                pendingSlot = plan.copy(handedOff = true, status = draft.result)
            } else {
                disarmHandoff()
                pendingSlot = plan.copy(status = uiString(R.string.ui_connector_calendar_could_not_open_calendar_check))
            }
        }
    }

    fun openCapturedNote(receipt: CaptureReceipt.Note, select: suspend (String) -> Boolean, open: () -> Unit) {
        if (busy || captureReceipt !== receipt) return
        run {
            stage = uiString(R.string.ui_connector_calendar_open_note)
            val found = select(receipt.id)
            ensureActiveJob()
            if (captureReceipt !== receipt) return@run
            if (found) open() else message = uiString(R.string.ui_connector_calendar_note_saved_open_from_notebook)
        }
    }

    protected fun prepareMeeting(row: AccountHeader, command: MeetingCommand) {
        if (!captureAllowed()) return
        val originalBody = body?.takeIf { !it.expired && it.check == MailCheck.OK && !it.firstPartOnly }
        val original = originalBody?.text
        val now = clock()
        val zone = localZone()
        val change = if (row == selected && original != null && !row.account.paused && row.header.key.belongsTo(row.account)) {
            MeetingChangeParser.parse(row.header, original, now, zone)
        } else null
        if (change != null && originalBody != null) {
            val match = MeetingChangeParser.match(change, pendingTasks())
            val lead = if (change.kind == MeetingChangeKind.RESCHEDULE) {
                command.lead ?: (match as? MeetingMatch.Unique)?.inferredLeadMinutes ?: 15
            } else null
            val newDue = if (change.kind == MeetingChangeKind.RESCHEDULE && change.newStart != null && lead != null) {
                change.newStart - lead * 60_000L
            } else null
            if (newDue != null && newDue <= now) {
                message = uiString(R.string.ui_connector_calendar_new_reminder_time_has_passed)
                return
            }
            tool = NimPlan.Meeting
            meeting = null
            meetingGuard = null
            meetingChange = PendingMeetingChange(
                row = row,
                original = originalBody,
                openedAt = now,
                zone = zone,
                change = change,
                match = match,
                selectedTask = (match as? MeetingMatch.Unique)?.task,
                leadMinutes = lead,
                newDue = newDue
            )
            message = ""
            return
        }
        if (command.mode != MeetingCommandMode.ADD) {
            message = uiString(R.string.ui_connector_calendar_no_clear_cancellation_time_change)
            return
        }
        val step = if (row == selected && original != null && !row.account.paused && row.header.key.belongsTo(row.account))
            MailMeetings().preview(row.header, original, now, zone) else null
        val start = step?.start
        if (step == null || start == null || !step.valid()) {
            message = uiString(R.string.ui_connector_calendar_could_not_identify_single_meeting)
            return
        }
        val lead = command.lead
        val due = start - (lead ?: 0) * 60_000L
        if (due <= now) {
            message = uiString(R.string.ui_connector_calendar_reminder_time_has_passed_shorten)
            return
        }
        fun date(at: Long) = java.time.Instant.ofEpochMilli(at).atZone(zone)
            .format(java.time.format.DateTimeFormatter.ofPattern(uiString(R.string.ui_connector_calendar_mmm_d_yyyy_hh_mm)))
        val detail = date(start) + " · " + step.text
        tool = NimPlan.Meeting
        meetingGuard = MeetingGuard(row.account.id, row.account.version, row.header.key,
            step.mailVersion, row.account.paused, now, zone, lead)
        meeting = PhoneAction.Draft(step, uiString(R.string.ui_connected_apps_calendar), detail)
        message = detail + uiString(R.string.ui_connector_calendar_about_one_hour) + if (lead == null) "" else
            uiString(R.string.ui_connector_calendar_nremind_me_minutes_early_at, lead, date(due))
    }

    fun chooseMeetingCandidate(task: io.sunaro.app.core.letters.AgentTaskState) {
        val current = meetingChange ?: return
        if (!captureAllowed() || busy || current.applied) return
        val match = current.match as? MeetingMatch.Ambiguous ?: return
        if (task !in match.candidates) return
        val lead = if (current.change.kind == MeetingChangeKind.RESCHEDULE) {
            current.change.oldStart?.let { old ->
                ((old - task.scheduled) / 60_000L).toInt().takeIf { it in 1..1440 }
            } ?: current.leadMinutes ?: 15
        } else null
        val newDue = if (current.change.kind == MeetingChangeKind.RESCHEDULE && current.change.newStart != null && lead != null) {
            current.change.newStart - lead * 60_000L
        } else null
        meetingChange = current.copy(
            selectedTask = task,
            leadMinutes = lead,
            newDue = newDue,
            status = ""
        )
    }

    fun dismissMeetingChange() {
        if (busy || meetingChange == null) return
        meetingChange = null
        message = uiString(R.string.ui_connector_calendar_change_ignored_original_reminder_kept)
    }

    private fun withVerifiedChange(expected: PendingMeetingChange, action: suspend () -> Unit) {
        if (busy || meetingChange !== expected || expected.applied) return
        val allowed = captureAllowed
        run {
            stage = uiString(R.string.ui_capture_sheet_review_original)
            val now = clock()
            if (!allowed() || expected.expired(now) || localZone() != expected.zone) {
                meetingChange = null
                body = null
                message = if (!allowed()) uiString(R.string.ui_connector_calendar_nim_paused_no_action_taken) else uiString(R.string.ui_connector_calendar_meeting_review_expired_no_action)
                return@run
            }
            val directory = accounts.directory(retry = true)
            ensureActiveJob()
            if (meetingChange !== expected) return@run
            if (!allowed() || directory.accounts.none { it == expected.row.account }) {
                meetingChange = null
                body = null
                message = if (!allowed()) uiString(R.string.ui_connector_calendar_nim_paused_no_action_taken) else uiString(R.string.ui_connector_calendar_email_account_changed_no_action)
                return@run
            }
            val fresh = accounts.body(expected.row.account, expected.row.header)
            ensureActiveJob()
            if (meetingChange !== expected) return@run
            if (fresh == null || fresh.check == MailCheck.NETWORK || fresh.check == MailCheck.TLS) {
                meetingChange = expected.copy(status = uiString(R.string.ui_connector_calendar_cannot_verify_original_email_try))
                return@run
            }
            val current = accounts.directory().accounts.any { it == expected.row.account }
            ensureActiveJob()
            if (meetingChange !== expected) return@run
            if (!current || fresh.expired || fresh.check != MailCheck.OK || fresh.firstPartOnly ||
                fresh.text != expected.original.text || !allowed() || expected.expired(clock()) || localZone() != expected.zone) {
                meetingChange = null
                body = null
                message = if (!allowed()) uiString(R.string.ui_connector_calendar_nim_paused_no_action_taken) else uiString(R.string.ui_connector_calendar_email_account_changed_no_action)
                return@run
            }
            action()
        }
    }

    fun openChangedCalendar(expected: PendingMeetingChange, launch: (PhoneAction.Draft) -> Boolean) {
        val change = expected.change
        val start = change.newStart ?: return
        if (change.kind != MeetingChangeKind.RESCHEDULE) return
        withVerifiedChange(expected) {
            val step = io.sunaro.app.core.letters.AppStep(io.sunaro.app.core.letters.NimTool.CALENDAR, "", change.title, start)
            if (start <= clock() || !step.valid()) {
                meetingChange = expected.copy(status = uiString(R.string.ui_connector_calendar_new_time_expired_check_email))
                return@withVerifiedChange
            }
            val draft = PhoneAction.Draft(step, uiString(R.string.ui_connected_apps_calendar), step.text)
            armExternal(draft, clock())
            if (!launch(draft)) {
                disarmHandoff()
                meetingChange = expected.copy(status = uiString(R.string.ui_connector_calendar_could_not_open_calendar_check_2))
            }
        }
    }

    fun applyMeetingChange(expected: PendingMeetingChange, commit: suspend (PendingMeetingChange) -> Boolean) {
        if (expected.selectedTask == null) return
        withVerifiedChange(expected) {
            stage = uiString(R.string.ui_connector_calendar_update_reminder)
            val ok = commit(expected)
            ensureActiveJob()
            if (meetingChange !== expected) return@withVerifiedChange
            meetingChange = if (ok) {
                expected.copy(
                    applied = true,
                    status = if (expected.change.kind == MeetingChangeKind.CANCEL) {
                        uiString(R.string.ui_connector_calendar_original_reminder_canceled_also_delete)
                    } else {
                        uiString(R.string.ui_connector_calendar_updated_existing_reminder_without_creating)
                    }
                )
            } else {
                expected.copy(status = uiString(R.string.ui_connector_calendar_reminder_changed_review_tasks_again))
            }
        }
    }

    /** Recheck the calendar handoff against the current account, pause state and source version. */
    suspend fun verifyMeeting(action: PhoneAction.Draft): Boolean {
        if (!captureAllowed() || busy || meeting !== action) return false
        val now = clock()
        val start = action.step.start
        if (start == null || start <= now) {
            meeting = null
            meetingGuard = null
            message = uiString(R.string.ui_connector_calendar_meeting_time_has_passed_reschedule)
            return false
        }
        val guard = meetingGuard
        val row = selected
        val original = body
        val directory = try {
            accounts.directory(retry = true)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            if (meeting === action) {
                meeting = null
                meetingGuard = null
                message = uiString(R.string.ui_connector_calendar_cannot_verify_original_email_try)
            }
            return false
        }
        // The user may have moved to another request while the vault was being re-read.
        if (!captureAllowed() || meeting !== action || meetingGuard !== guard || selected !== row || body !== original) return false
        val account = guard?.let { g -> directory.accounts.firstOrNull { it.id == g.accountId } }
        val checked = clock()
        val valid = guard != null && checked - guard.previewedAt in 0 until 900_000L &&
            localZone() == guard.zone && start - (guard.leadMinutes ?: 0) * 60_000L > checked &&
            account != null && row != null && row.header.key == guard.headerKey &&
            original != null && !original.expired && original.check == MailCheck.OK && !original.firstPartOnly &&
            !guard.paused && !account.paused && account.incoming == MailCheck.OK &&
            account.version == guard.version && guard.headerKey.belongsTo(account) &&
            action.step.mailVersion != null && action.step.mailVersion == guard.mailVersion && action.step.valid() &&
            original.text?.let { MailMeetings().preview(row.header, it, checked, guard.zone) } == action.step
        if (!valid) {
            meeting = null
            meetingGuard = null
            body = null
            message = uiString(R.string.ui_connector_calendar_email_account_changed_read_email)
            return false
        }
        return true
    }

    fun consumeMeeting(action: PhoneAction.Draft) {
        if (meeting === action) {
            meeting = null
            meetingGuard = null
        }
    }
}
