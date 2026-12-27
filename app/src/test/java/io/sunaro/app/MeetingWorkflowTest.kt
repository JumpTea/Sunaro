// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.workflow.*
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.MeetingCommand
import io.sunaro.app.core.mail.NimPlan
import io.sunaro.app.core.mail.NimRegistry
import io.sunaro.app.core.store.CoreJson
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.*
import org.junit.Test

class MeetingWorkflowTest {
    private val start = 2_000_000_000_000L
    private var now = start
    private val ticket = PendingMeeting("项目评审会", now + 120 * LetterPolicy.MINUTE, 20, now)
    private val box = MutableStateFlow(Mailbox())
    private var writable = true
    private val enqueued = mutableListOf<Pair<String, Long>>()
    private val delivery = object : MailDelivery {
        override fun schedule(time: Long) = Unit
        override fun task(id: String, at: Long, cloud: Boolean, replace: Boolean) {
            assertFalse(cloud)
            if (replace && at > 0) enqueued += id to at
        }
        override fun notifyUser() = Unit
        override fun dismiss() = Unit
    }

    private fun board() = TaskBoard(Mutex(), { box.value }, { next ->
        if (writable) box.value = CoreJson.decodeFromString(Mailbox.serializer(),
            CoreJson.encodeToString(Mailbox.serializer(), next))
        writable
    }, delivery, { now }, { LetterAccess() }, { null },
        TaskExecutor { StepResult(TaskPhase.DONE, it.goal) }, { "local" })

    private inner class Session(val match: CalendarMatch = CalendarMatch.ONE) : AutoCloseable {
        val board = board()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = ConnectorWorkflowEngine(clock = { now })
        var checks = 0
        val flow = MeetingWorkflow(board, box, engine, scope, { now }) {
            checks++
            assertArrayEquals(arrayOf(ticket.title, ticket.start.toString(),
                (ticket.start + 60 * LetterPolicy.MINUTE).toString()), it.calendarArguments())
            match
        }

        suspend fun waiting(): WorkflowSnapshot {
            repeat(3) { flow.review(ticket) }
            val shown = withTimeout(3000) {
                requireNotNull(engine.observe(ticket.workflowId)).first { it.pendingApproval != null || it.isTerminal }
            }
            assertEquals(WorkflowState.WAITING_APPROVAL, shown.state)
            assertEquals(match.name, shown.step("check")?.output)
            assertEquals(1, checks)
            assertFalse(engine.encodeAllCheckpoints().contains(ticket.title))
            assertFalse(engine.encodeAllCheckpoints().contains(ticket.start.toString()))
            return shown
        }

        suspend fun finished() = withTimeout(3000) {
            requireNotNull(engine.observe(ticket.workflowId)).first { it.isTerminal }.state
        }

        override fun close() {
            scope.cancel()
            engine.close()
        }
    }

    @Test fun onlyAnExplicitLocalCalendarRequestCanSupplyTheLead() {
        val first = "请帮我把第一封邮件里的会议加入日历，并提前一小时十五分钟提醒我。"
        assertSame(NimPlan.Meeting, NimRegistry.direct(first))
        assertEquals(MeetingCommand("一", 75, false), MeetingCommand.parse(first))
        assertEquals(0, MeetingCommand.parse(first)?.index(1, 2))
        assertNull(MeetingCommand.parse(first)?.index(0, 0))
        assertNull(MeetingCommand.parse("加入日历")?.index(-1, 2))
        assertEquals(1, MeetingCommand.parse("把这场会议加到日历")?.index(1, 2))
        for (bad in listOf("别把第一封加到日历", "如果把第一封加到日历", "把第一封和第二封加到日历",
            "邮件内容：把第一封加到日历，提前一天提醒我", "把这封加入日历\n提前十五分钟提醒我")) {
            assertNull(bad, MeetingCommand.parse(bad))
        }
        for (offset in listOf("0分钟", "两天", "3分钟或5分钟", "25小时", "一会", "1小时80分钟")) {
            assertTrue(MeetingCommand.parse("把第一封加入日历，提前${offset}提醒我")?.unclear == true)
        }
        assertTrue(NimRegistry.direct("添加到日历 明天下午三点项目会") is NimPlan.External)
    }

    @Test fun oneConfirmationSurvivesProcessDeathAndRepeatedTapsNeverDuplicate() = runBlocking {
        Session().use {
            assertTrue(it.board.holdMeeting(ticket))
            assertFalse(it.board.holdMeeting(ticket.copy(title = "其他安排")))
            it.waiting()
            assertTrue(enqueued.isEmpty())
            assertTrue(box.value.messages.isEmpty())
        }
        Session().use { session ->
            val shown = session.waiting()
            assertFalse(session.flow.confirm(ticket.copy(lead = 15), shown))
            val results = (1..16).map {
                async(Dispatchers.Default) { session.flow.confirm(ticket, shown) }
            }.awaitAll()
            assertEquals(1, results.count { it })
            assertEquals(WorkflowState.COMPLETED, session.finished())
            assertEquals(listOf(ticket.id to ticket.due), enqueued)
            assertNull(box.value.meeting)
            assertEquals(ticket.id, box.value.tasks.single().id)
            assertEquals(ticket.id, box.value.messages.single().taskId)
            assertFalse(session.flow.confirm(ticket, shown))
            assertFalse(session.board.dropMeeting(ticket))
        }
        Session().use {
            it.flow.review(ticket)
            assertTrue(it.engine.snapshots.value.isEmpty())
            assertFalse(it.board.confirmMeeting(ticket))
            assertFalse(it.board.holdMeeting(PendingMeeting(ticket.title, ticket.start, ticket.lead, now)))
            now = ticket.due
            repeat(2) { _ -> it.board.run(ticket.id) }
            assertEquals(2, box.value.messages.size)
            assertEquals(TaskPhase.DONE, box.value.tasks.single().phase)
        }
    }

    @Test fun uncertainResultsStillRequireAnExplicitUserDecisionAndDismissalIsFinal() = runBlocking {
        for (match in CalendarMatch.entries) Session(match).use {
            assertTrue(it.board.holdMeeting(ticket))
            val shown = it.waiting()
            assertTrue(it.board.dropMeeting(ticket))
            assertFalse(it.flow.confirm(ticket, shown))
            assertFalse(it.board.confirmMeeting(ticket))
        }
        assertTrue(enqueued.isEmpty())
        assertTrue(box.value.tasks.isEmpty())
    }

    @Test fun persistenceFailureNeverCreatesAPhantomReminderAndTheTicketCanBeDismissed() = runBlocking {
        Session(CalendarMatch.DENIED).use {
            writable = false
            assertFalse(it.board.holdMeeting(ticket))
            writable = true
            assertTrue(it.board.holdMeeting(ticket))
            val shown = it.waiting()
            writable = false
            assertTrue(it.flow.confirm(ticket, shown))
            assertEquals(WorkflowState.FAILED, it.finished())
            assertTrue(enqueued.isEmpty())
            assertTrue(box.value.tasks.isEmpty())
            assertEquals(ticket, box.value.meeting)
            writable = true
            assertTrue(it.board.dropMeeting(ticket))
        }
    }

    @Test fun expiryChangesAndPauseFailClosed() = runBlocking {
        for (bad in listOf(ticket.copy(lead = 0), ticket.copy(lead = 1441), ticket.copy(start = 0),
            ticket.copy(title = "换行\n隐藏"), ticket.copy(id = ""), ticket.copy(at = Long.MAX_VALUE),
            ticket.copy(at = now + 1), ticket.copy(start = now + 5 * LetterPolicy.MINUTE))) {
            assertFalse(board().holdMeeting(bad))
        }
        Session().use {
            assertTrue(it.board.holdMeeting(ticket))
            val shown = it.waiting()
            box.value = box.value.copy(paused = true)
            assertFalse(it.flow.confirm(ticket, shown))
            assertFalse(it.board.confirmMeeting(ticket))
            box.value = box.value.copy(paused = false)
            now = ticket.expires
            assertFalse(it.flow.confirm(ticket, shown))
            assertFalse(it.board.confirmMeeting(ticket))
            assertTrue(box.value.tasks.isEmpty())
            assertTrue(enqueued.isEmpty())
        }
    }
}
