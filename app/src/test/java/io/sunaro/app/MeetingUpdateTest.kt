// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.hub.DraftParser
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.*
import io.sunaro.app.ui.letters.ConnectorChat
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.*
import org.junit.Test

class MeetingUpdateTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(y: Int, m: Int, d: Int, hh: Int, mm: Int) =
        LocalDateTime.of(y, m, d, hh, mm).atZone(zone).toInstant().toEpochMilli()
    private val now = at(2026, 12, 27, 10, 0)

    private val account = MailAccount("id", "sample@qq.com", MailCheck.OK, MailCheck.OK, 0)
    private val key = InboxKey(account.id, account.version, 11)
    private val headers = listOf(
        InboxHeader(key, 102L, "Re: 【改期】项目评审会", "team@example.org", ""),
        InboxHeader(key, 101L, "【取消】项目评审会", "team@example.org", "")
    )
    private var bodies = mutableMapOf(
        102L to MailBody(MailCheck.OK, "项目评审会原定 2026年12月28日 14:30 改为 2026年12月29日 16:00。"),
        101L to MailBody(MailCheck.OK, "通知：项目评审会已取消，不再召开。\n> 原会议 2026年12月28日 14:30")
    )
    private var actualAccount = account

    private fun CoroutineScope.chat(tasksProvider: () -> List<AgentTaskState>): ConnectorChat {
        val accounts = MailAccounts(object : MailVault {
            override fun load() = VaultSnapshot(listOf(MailCredential(actualAccount, "fixture")))
            override fun write(id: String, value: MailCredential?) = false
        }, object : MailProvider {
            override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
            override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?) =
                InboxPage(MailCheck.OK, headers)
            override suspend fun body(account: MailAccount, code: String, header: InboxHeader) =
                bodies[header.uid] ?: MailBody(MailCheck.NETWORK)
            override suspend fun send(message: MailSubmission, code: String): Delivery = error("no send")
        })
        return ConnectorChat(accounts, this, { false }) { _, _ -> null }.apply {
            clock = { now }
            localZone = { zone }
            captureAllowed = { true }
            pendingTasks = tasksProvider
        }
    }

    private suspend fun ConnectorChat.idle() = withTimeout(5000) { while (busy) delay(5) }
    private suspend fun ConnectorChat.say(input: String) {
        assertTrue(input, accept(input, HomeMailRequest.nim(input)))
        idle()
    }

    @Test fun parserDetectsRescheduleAndCancelAndNeverWeakensDraftParser() {
        val rescheduleBody = "项目评审会原定 2026年12月28日 14:30 改为 2026年12月29日 16:00。"
        val reschedule = requireNotNull(MeetingChangeParser.parse(headers[0], rescheduleBody, now, zone))
        assertEquals(MeetingChangeKind.RESCHEDULE, reschedule.kind)
        assertEquals("项目评审会", reschedule.title)
        assertEquals(at(2026, 12, 28, 14, 30), reschedule.oldStart)
        assertEquals(at(2026, 12, 29, 16, 0), reschedule.newStart)
        assertEquals(44, reschedule.mailVersion.length)
        // DraftParser MUST continue rejecting reschedule emails so no duplicate meeting is created.
        assertNull(DraftParser.fromMailbox(headers[0].subject, rescheduleBody, now, zone))

        val singleDateReschedule = MeetingChangeParser.parse(
            InboxHeader(key, 103L, "周会改期", "team", ""),
            "会议时间调整至 2026年12月30日 10:00。",
            now, zone
        )
        assertEquals(MeetingChangeKind.RESCHEDULE, singleDateReschedule?.kind)
        assertNull(singleDateReschedule?.oldStart)
        assertEquals(at(2026, 12, 30, 10, 0), singleDateReschedule?.newStart)

        val cancelBody = "通知：项目评审会已取消，不再召开。\n> 原会议 2026年12月28日 14:30\n> 另一场 2026年12月29日 15:00"
        val cancel = requireNotNull(MeetingChangeParser.parse(headers[1], cancelBody, now, zone))
        assertEquals(MeetingChangeKind.CANCEL, cancel.kind)
        assertEquals("项目评审会", cancel.title)
        assertNull(cancel.oldStart)
        assertNull(DraftParser.fromMailbox(headers[1].subject, cancelBody, now, zone))

        // Reject ambiguous, timezone, sensitive, non-meeting, and contradictory inputs.
        val badCases = listOf(
            "会议" to "项目评审会可能改到 2026年12月29日 16:00，待定",
            "会议" to "北京时间 2026年12月29日 16:00 改期会议",
            "会议" to "验证码 123456，会议已取消",
            "订单通知" to "您的订单已取消，无需支付。",
            "会议" to "项目评审会改到 2026年12月29日 16:00 或已取消"
        )
        for ((subj, text) in badCases) {
            assertNull(text, MeetingChangeParser.parse(InboxHeader(key, 200L, subj, "team", ""), text, now, zone))
        }
    }

    @Test fun matchIdentifiesUniqueAmbiguousAndNoneAndTaskBoardUpdatesInPlace() = runBlocking {
        val oldDue = at(2026, 12, 28, 14, 15)
        val task1 = AgentTaskState("项目评审会", TaskKind.REMINDER, oldDue, id = "m1")
        val task2 = AgentTaskState("项目评审会", TaskKind.REMINDER, at(2026, 12, 28, 14, 0), id = "m2")
        val change = requireNotNull(
            MeetingChangeParser.parse(headers[0], "项目评审会原定 2026年12月28日 14:30 改为 2026年12月29日 16:00。", now, zone)
        )
        val unique = MeetingChangeParser.match(change, listOf(task1)) as MeetingMatch.Unique
        assertEquals("m1", unique.task.id)
        assertEquals(15, unique.inferredLeadMinutes)
        assertTrue(MeetingChangeParser.match(change, listOf(task1, task2)) is MeetingMatch.Ambiguous)
        assertSame(MeetingMatch.None, MeetingChangeParser.match(change, emptyList()))

        var mail = Mailbox(tasks = listOf(task1))
        val scheduled = mutableMapOf<String, Long>()
        val board = TaskBoard(
            Mutex(),
            { mail },
            { mail = it; true },
            object : MailDelivery {
                override fun schedule(time: Long) = Unit
                override fun dismiss() = Unit
                override fun notifyUser() = Unit
                override fun task(id: String, at: Long, cloud: Boolean, replace: Boolean) {
                    if (at > 0) scheduled[id] = at else scheduled.remove(id)
                }
            },
            { now },
            { LetterAccess() },
            { null },
            TaskExecutor { StepResult(TaskPhase.DONE, it.goal) },
            { "local" }
        )

        val newDue = at(2026, 12, 29, 15, 45)
        assertTrue(board.rescheduleMeetingReminder(task1, newDue))
        assertEquals(1, mail.tasks.size)
        assertEquals("m1", mail.tasks.single().id)
        assertEquals(newDue, mail.tasks.single().due)
        assertEquals(newDue, scheduled["m1"])

        val updated = mail.tasks.single()
        assertFalse(board.rescheduleMeetingReminder(task1, newDue)) // stale version rejected
        assertTrue(board.cancelMeetingReminder(updated))
        assertEquals(1, mail.tasks.size)
        assertTrue(mail.tasks.single().handled)
        assertEquals(0L, mail.tasks.single().scheduledWork)
        assertNull(scheduled["m1"])
    }

    @Test fun changedCalendarRechecksTheOriginalAndNeverLaunchesAcrossPause() = runBlocking {
        val c = chat { emptyList() }
        c.say("查信")
        c.say("把第一封邮件里的会议改期")
        val first = requireNotNull(c.meetingChange)
        c.captureAllowed = { false }
        c.openChangedCalendar(first) { error("paused") }
        c.idle()
        assertNull(c.meetingChange)
        c.captureAllowed = { true }
        c.openChangedCalendar(first) { error("stale approval") }
        c.say("把第一封邮件里的会议改期")
        val second = requireNotNull(c.meetingChange)
        val original = requireNotNull(bodies[102L])
        bodies[102L] = MailBody(MailCheck.OK, "会议再次改期")
        c.openChangedCalendar(second) { error("changed source") }
        c.idle()
        assertNull(c.meetingChange)
        bodies[102L] = original
        c.say("把第一封邮件里的会议改期")
        var launches = 0
        c.openChangedCalendar(requireNotNull(c.meetingChange)) {
            assertEquals(at(2026, 12, 29, 16, 0), it.step.start)
            launches++
            true
        }
        c.idle()
        assertEquals(1, launches)
    }

    @Test fun connectorChatHandlesRescheduleRetryCancelAmbiguityAndBackgroundClear() = runBlocking {
        val task1 = AgentTaskState("项目评审会", TaskKind.REMINDER, at(2026, 12, 28, 14, 15), id = "m1")
        val task2 = AgentTaskState("项目评审会", TaskKind.REMINDER, at(2026, 12, 28, 14, 0), id = "m2")
        var currentTasks = listOf(task1)
        val c = chat { currentTasks }

        // Reschedule unique with transient network failure on verify -> keeps retryable card.
        c.say("查信")
        assertEquals("after check: msg=${c.message} summary=${c.summary}", 2, c.rows.size)
        c.say("把第一封邮件里的会议改期")
        val pending = requireNotNull(c.meetingChange) {
            "msg=${c.message} rows=${c.rows.size} sel=${c.selected?.header?.uid} body=${c.body?.check} tool=${c.tool}"
        }
        assertEquals(MeetingChangeKind.RESCHEDULE, pending.change.kind)
        assertEquals("m1", pending.selectedTask?.id)
        assertEquals(at(2026, 12, 29, 15, 45), pending.newDue)

        val origBody = bodies[102L]!!
        bodies[102L] = MailBody(MailCheck.NETWORK)
        var committed = 0
        c.applyMeetingChange(pending) { committed++; true }
        c.idle()
        assertEquals(0, committed)
        assertTrue(requireNotNull(c.meetingChange).status.contains("暂时无法核对"))

        bodies[102L] = origBody
        c.applyMeetingChange(requireNotNull(c.meetingChange)) { committed++; true }
        c.idle()
        assertEquals(1, committed)
        assertTrue(requireNotNull(c.meetingChange).applied)

        // Cancel ambiguous -> requires explicit candidate pick.
        currentTasks = listOf(task1, task2)
        c.say("按第二封邮件取消会议提醒")
        val cancelPending = requireNotNull(c.meetingChange)
        assertTrue(cancelPending.match is MeetingMatch.Ambiguous)
        assertNull(cancelPending.selectedTask)
        c.chooseMeetingCandidate(task2)
        assertEquals("m2", requireNotNull(c.meetingChange).selectedTask?.id)

        // Backgrounding clears meetingChange.
        c.stopForBackground()
        assertNull(c.meetingChange)
    }
}
