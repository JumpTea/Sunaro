// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import io.sunaro.app.core.store.CoreJson
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class ProjectGrantTest {
    private var time = LocalDateTime.of(2026, 12, 14, 9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private var access = LetterAccess(since = time, cloudSince = time, destination = "first")
    private var target = access.destination
    private var mail = Mailbox()
    private var writable = true
    private val calls = mutableListOf<String>()
    private val draft = AgentTaskState("sample", TaskKind.DRAFT, time, approvedAt = time, destination = target)
    private val task get() = mail.tasks.single()
    private val delivery = object : MailDelivery {
        override fun notifyUser() = Unit
        override fun dismiss() = Unit
        override fun schedule(time: Long) = Unit
        override fun task(id: String, at: Long, cloud: Boolean, replace: Boolean) = Unit
    }
    private val board = TaskBoard(Mutex(), { mail }, {
        if (writable) mail = it
        writable
    }, delivery, { time }, { access }, { target }, TaskExecutor {
        calls += it.destination
        StepResult(TaskPhase.REVIEW, "sample output")
    }, { "interrupted" })

    @Test fun resumeRequiresFreshGrantEvenWhenSameServiceWasReconnected() = runBlocking {
        assertTrue(board.create(draft))
        assertTrue(board.update(task, TaskEvent.PAUSED))
        val paused = task
        val old = access
        access = access.copy(cloudSince = ++time)
        assertFalse(board.update(paused, TaskEvent.RESUMED))
        assertFalse(board.update(paused, TaskEvent.RESUMED, expected = old))
        assertFalse(board.update(paused, TaskEvent.RESUMED, "ignored input", access))
        assertTrue(board.update(paused, TaskEvent.RESUMED, expected = access))
        assertFalse(board.update(paused, TaskEvent.RESUMED, expected = access))
        assertEquals(access.cloudSince, task.approvedAt)
        board.run(task.id)
        assertEquals(listOf("first"), calls)
    }

    @Test fun newDestinationCannotInheritApprovalOrReplayQueuedEdit() = runBlocking {
        assertTrue(board.create(draft))
        assertFalse(board.update(task, TaskEvent.EDITED, "already queued"))
        board.run(task.id)
        val review = task
        val old = access
        access = access.copy(destination = "second", cloudSince = ++time)
        assertFalse(board.update(review, TaskEvent.EDITED, "wrong target", access))
        target = access.destination
        assertFalse(board.update(review, TaskEvent.EDITED, "no fresh approval"))
        assertFalse(board.update(review, TaskEvent.EDITED, "expired", old))
        assertFalse(board.update(review, TaskEvent.EDITED, "x".repeat(801), access))
        assertTrue(board.update(review, TaskEvent.EDITED, "approved", access))
        assertFalse(board.update(review, TaskEvent.EDITED, "approved", access))
        assertFalse(board.update(task, TaskEvent.EDITED, "approved", access))
        board.run(task.id)
        board.run(task.id)
        assertEquals(listOf("first", "second"), calls)
    }

    @Test fun invitationAndHistoricalReportsRemainSeparateThroughRevisionAndRemoval() = runBlocking {
        val offer = ResearchOffer("compare solar panels", Lookup("solar", false))
        val origin = Letter("proposal", time, offer = offer)
        val unrelated = Letter("unrelated", time, taskId = "other")
        mail = mail.copy(messages = listOf(unrelated, origin))
        assertTrue(board.create(draft, offer))
        assertFalse(board.create(draft.copy(id = "another"), offer))
        board.run(task.id)
        val first = mail.messages.last()
        assertEquals(first.time, task.latestReportAt)
        val before = mail
        writable = false
        assertFalse(board.update(task, TaskEvent.EDITED, "revise"))
        assertEquals(before, mail)
        writable = true
        time++
        assertTrue(board.update(task, TaskEvent.EDITED, "revise"))
        assertEquals(0L, task.latestReportAt)
        assertEquals(first, mail.messages.last())
        board.run(task.id)
        mail = CoreJson.decodeFromString(Mailbox.serializer(), CoreJson.encodeToString(Mailbox.serializer(), mail))
        assertEquals(listOf(first.time, time), mail.messages.filter { it.taskId == draft.id }.map { it.time })
        assertEquals(time, task.latestReportAt)
        assertEquals(draft.id, mail.messages[1].projectRef)
        assertTrue(board.remove(task))
        assertEquals(listOf(unrelated, origin.copy(offer = null, offerClosed = true)), mail.messages)
        assertFalse(board.create(draft, offer))
    }
}
