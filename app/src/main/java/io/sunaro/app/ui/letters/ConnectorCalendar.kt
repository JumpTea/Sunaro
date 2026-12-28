// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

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
        stage = "查看日历"
        if (!permitted()) {
            pending = window
            return
        }
        if (window.gapMinutes > 0) {
            val slots = withContext(Dispatchers.IO) { readSlots(window.start, window.end) }
            time = window.label + " · " + window.openings(slots.takeIf { permitted() }, clock())
            return
        }
        if (window.end <= clock()) {
            time = window.label + " · 这个时段已经过去了。"
            return
        }
        val busyAt = withContext(Dispatchers.IO) { calendar(window.start, window.end) }
        time = window.label + " · " + when (busyAt) {
            true -> "日历有冲突，请核对后再回复。"
            false -> "可见日历中没有忙碌安排。"
            null -> "未能读取日历，无法判断。"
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
                    status = "未授予日历权限，已保存清单，未查找空档。"
                )
            }
            return
        }
        if (granted) {
            run { if (tool == NimPlan.Brief) readDay(window) else checkTime(window) }
        } else {
            time = if (tool == NimPlan.Brief) "未读取日历" else "未读取日历，仍可自行填写回复。"
        }
    }

    protected fun beginCapture(command: CaptureCommand) {
        if (editing || writing || choices.isNotEmpty()) {
            ordinaryTurn()
            message = "请先处理当前的邮件草稿或账号选择。"
            return
        }
        // Keep typed note contents out of the conversation, its history and the model context.
        turn(command.label)
        pending = null
        time = ""
        tool = NimPlan.Capture
        when {
            !captureAllowed() -> message = "Nim 已暂停，恢复后再试。"
            command.unclear -> message = if (command.fromAgenda) {
                "请一次选择一种操作，比如“把没完成的事存成笔记”。"
            } else {
                "请一次选择一种操作，比如“把这封邮件存为笔记”或“提取这封邮件里的待办”。"
            }
            command.fromAgenda -> when (val result = io.sunaro.app.core.letters.AgendaSnapshot.build(
                pendingTasks(), clock(), localZone()
            )) {
                io.sunaro.app.core.letters.AgendaBuildResult.Empty ->
                    message = "当前没有未完成的待办或提醒，未创建笔记。"
                io.sunaro.app.core.letters.AgendaBuildResult.Blocked ->
                    message = "待办包含敏感信息或内容过长，无法直接存入笔记。"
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
                capture = CaptureReview(CaptureDraft(CaptureKind.NOTE, "随手记", command.content))
            }
            else -> {
                val row = command.index(rows.indexOf(selected), rows.size)?.let(rows::getOrNull)
                if (row == null) {
                    message = if (rows.isEmpty()) "请先查信，再告诉我要整理哪一封。"
                        else "要整理哪封邮件？可以说“把第一封存为笔记”或“提取第二封的待办”。"
                    return
                }
                fun preview() {
                    val original = body ?: return
                    val draft = CaptureDraft.fromMail(command.kind, row, original)
                    when {
                        !captureAllowed() -> message = "Nim 已暂停，未创建草稿。"
                        draft == null -> message = "这封邮件的正文不完整、过长或包含敏感信息，无法直接整理。"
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
        message = if (captureAllowed()) "已取消，没有保存。" else "Nim 已暂停，未保存。"
    }

    private fun refreshAgendaReview() {
        when (val result = io.sunaro.app.core.letters.AgendaSnapshot.build(pendingTasks(), clock(), localZone())) {
            is io.sunaro.app.core.letters.AgendaBuildResult.Ready -> {
                val fresh = result.snapshot
                capture = CaptureReview(
                    CaptureDraft(CaptureKind.NOTE, fresh.title, fresh.text),
                    agenda = fresh,
                    initialError = "待办已更新，请核对最新内容后再保存。"
                )
            }
            io.sunaro.app.core.letters.AgendaBuildResult.Empty -> {
                capture = null
                message = "待办已全部完成或已清空，未保存过期笔记。"
            }
            io.sunaro.app.core.letters.AgendaBuildResult.Blocked -> {
                capture = null
                message = "待办已更新，但包含敏感信息或内容过长，未保存。"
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
                review.row != null -> "核对原信"
                review.agenda != null -> "核对待办"
                else -> "保存笔记"
            }
            if (!captureAllowed()) {
                capture = null
                if (review.row != null) body = null
                message = "Nim 已暂停，未保存。"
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
                message = if (!captureAllowed()) "Nim 已暂停，未保存。"
                    else "无法核对原信或邮箱状态，未保存。请重新查信。"
                return@run
            }
            if (source == CaptureSource.RETRY) {
                review.error = "暂时无法读取原信，修改已保留。请稍后再试。"
                return@run
            }
            stage = if (draft.checklist) "保存清单" else "保存笔记"
            review.writing = true
            val result = try { write(draft) } finally { review.writing = false }
            ensureActiveJob()
            if (capture !== review) return@run
            when (result) {
                CaptureCommit.Paused -> {
                    capture = null
                    message = "Nim 已暂停，未保存。"
                }
                CaptureCommit.StaleAgenda -> refreshAgendaReview()
                CaptureCommit.Failed -> {
                    review.error = if (draft.checklist) "清单未保存，请检查是否重复或待办已满。"
                        else "笔记未保存，请检查笔记本后重试。"
                }
                is CaptureCommit.Saved -> {
                    capture = null
                    captureReceipt = result.receipt
                    message = if (draft.checklist) "已将 ${draft.lines.size} 件事存入待办清单。" else "已存入本机笔记本。"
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
        stage = "查找日历空档"
        val now = clock()
        val zone = localZone()
        val query = spec.resolve(now, zone)
        if (query == null) {
            pendingSlot = PendingSlotPlan(
                itemTitle, itemIndex, spec, null, excludedStarts = excluded,
                status = "这个目标时段已过期或不够明确，可换一个时间，或取消后续。",
                zone = zone
            )
            return
        }
        if (!permitted()) {
            pendingSlot = PendingSlotPlan(
                itemTitle, itemIndex, spec, query, excludedStarts = excluded,
                needsPermission = true,
                status = "需要读取日历忙闲权限，才能查找 ${query.label} 的空档。",
                zone = zone
            )
            pending = CalendarWindow(query.label, query.start, query.end, query.durationMinutes, zone)
            return
        }
        val busySlots = followupCalendar(query.start, query.end)
        ensureActiveJob()
        if (!captureAllowed()) {
            pendingSlot = null
            message = "Nim 已暂停，已取消后续空档查找。"
            return
        }
        if (busySlots == null) {
            pendingSlot = PendingSlotPlan(
                itemTitle, itemIndex, spec, query, excludedStarts = excluded,
                status = "暂时无法读取日历忙闲，可重试或取消后续。",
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
            status = if (chosen == null) "${query.label}内没有连续 ${query.durationLabel()} 的空档，可以换时间或取消后续。" else "",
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
        message = "已取消后续空档安排，待办清单已保留。"
    }

    fun openSlotCalendarDraft(launch: (PhoneAction.Draft) -> Boolean) {
        val plan = pendingSlot ?: return
        val slot = plan.slot ?: return
        val step = plan.calendarStep() ?: return
        if (busy || !captureAllowed()) return
        run {
            stage = "核对日历冲突"
            val busyNow = followupCalendar(slot.startAt, slot.endAt)
            ensureActiveJob()
            if (pendingSlot !== plan) return@run
            if (!captureAllowed()) {
                pendingSlot = null
                message = "Nim 已暂停，未打开日历。"
                return@run
            }
            if (localZone() != plan.zone ||
                !io.sunaro.app.core.letters.NimFollowups.slotStillFree(clock(), slot, busyNow)
            ) {
                val reason = if (busyNow != null && io.sunaro.app.core.hub.CalendarRead.busy(busyNow, slot.startAt, slot.endAt)) {
                    "这段时间已有安排，未打开日历。"
                } else {
                    "现在无法核实这个空档，未打开日历。"
                }
                pendingSlot = plan.copy(conflict = true, status = reason)
                return@run
            }
            val draft = PhoneAction.Draft(step, "日历", step.text)
            armExternal(draft, clock())
            if (launch(draft)) {
                pendingSlot = plan.copy(handedOff = true, status = draft.result)
            } else {
                disarmHandoff()
                pendingSlot = plan.copy(status = "未能打开日历，请确认已安装日历应用。")
            }
        }
    }

    fun openCapturedNote(receipt: CaptureReceipt.Note, select: suspend (String) -> Boolean, open: () -> Unit) {
        if (busy || captureReceipt !== receipt) return
        run {
            stage = "打开笔记"
            val found = select(receipt.id)
            ensureActiveJob()
            if (captureReceipt !== receipt) return@run
            if (found) open() else message = "笔记已保存，但暂时打不开。请在笔记本里查看。"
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
                message = "新会议的提前提醒时间已过，请缩短提前量或手动核对。"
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
            message = "这封邮件里没有明确的会议改期或取消信息，请核对原信。"
            return
        }
        val step = if (row == selected && original != null && !row.account.paused && row.header.key.belongsTo(row.account))
            MailMeetings().preview(row.header, original, now, zone) else null
        val start = step?.start
        if (step == null || start == null || !step.valid()) {
            message = "没能从原信确定唯一的会议时间。可以直接告诉我，比如“添加日程 明天下午三点项目会”。"
            return
        }
        val lead = command.lead
        val due = start - (lead ?: 0) * 60_000L
        if (due <= now) {
            message = "提前提醒的时间已过。可以缩短提前量，或只说“加入日历”。"
            return
        }
        fun date(at: Long) = java.time.Instant.ofEpochMilli(at).atZone(zone)
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm"))
        val detail = date(start) + " · " + step.text
        tool = NimPlan.Meeting
        meetingGuard = MeetingGuard(row.account.id, row.account.version, row.header.key,
            step.mailVersion, row.account.paused, now, zone, lead)
        meeting = PhoneAction.Draft(step, "日历", detail)
        message = detail + "，预计一小时。" + if (lead == null) "" else
            "\n提前 ${lead} 分钟，${date(due)} 提醒。请在日历里保存，回来后确认提醒。"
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
        message = "已忽略本次会议变更，原提醒未修改。"
    }

    private fun withVerifiedChange(expected: PendingMeetingChange, action: suspend () -> Unit) {
        if (busy || meetingChange !== expected || expected.applied) return
        val allowed = captureAllowed
        run {
            stage = "核对原信"
            val now = clock()
            if (!allowed() || expected.expired(now) || localZone() != expected.zone) {
                meetingChange = null
                body = null
                message = if (!allowed()) "Nim 已暂停，未执行操作。" else "会议变更核对已过期，未执行操作。"
                return@run
            }
            val directory = accounts.directory(retry = true)
            ensureActiveJob()
            if (meetingChange !== expected) return@run
            if (!allowed() || directory.accounts.none { it == expected.row.account }) {
                meetingChange = null
                body = null
                message = if (!allowed()) "Nim 已暂停，未执行操作。" else "原信或邮箱状态已变化，未执行操作。"
                return@run
            }
            val fresh = accounts.body(expected.row.account, expected.row.header)
            ensureActiveJob()
            if (meetingChange !== expected) return@run
            if (fresh == null || fresh.check == MailCheck.NETWORK || fresh.check == MailCheck.TLS) {
                meetingChange = expected.copy(status = "暂时无法核对原信，请稍后重试。")
                return@run
            }
            val current = accounts.directory().accounts.any { it == expected.row.account }
            ensureActiveJob()
            if (meetingChange !== expected) return@run
            if (!current || fresh.expired || fresh.check != MailCheck.OK || fresh.firstPartOnly ||
                fresh.text != expected.original.text || !allowed() || expected.expired(clock()) || localZone() != expected.zone) {
                meetingChange = null
                body = null
                message = if (!allowed()) "Nim 已暂停，未执行操作。" else "原信或邮箱状态已变化，未执行操作。"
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
                meetingChange = expected.copy(status = "新时间已失效，请重新核对原信。")
                return@withVerifiedChange
            }
            val draft = PhoneAction.Draft(step, "日历", step.text)
            armExternal(draft, clock())
            if (!launch(draft)) {
                disarmHandoff()
                meetingChange = expected.copy(status = "未能打开日历，请检查日历应用。")
            }
        }
    }

    fun applyMeetingChange(expected: PendingMeetingChange, commit: suspend (PendingMeetingChange) -> Boolean) {
        if (expected.selectedTask == null) return
        withVerifiedChange(expected) {
            stage = "更新提醒"
            val ok = commit(expected)
            ensureActiveJob()
            if (meetingChange !== expected) return@withVerifiedChange
            meetingChange = if (ok) {
                expected.copy(
                    applied = true,
                    status = if (expected.change.kind == MeetingChangeKind.CANCEL) {
                        "已取消原提醒，请同时在系统日历中删除原日程。"
                    } else {
                        "已按新时间更新原提醒（未重复创建）。"
                    }
                )
            } else {
                expected.copy(status = "原提醒状态已变化，未更新。请重新查看待办。")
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
            message = "会议时间已过，请重新安排。"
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
                message = "暂时无法核对原信，请稍后重试。"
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
            message = "原信或邮箱状态已变化，请重新读取原信后再加入日历。"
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
