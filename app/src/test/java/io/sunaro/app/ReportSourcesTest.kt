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

class ReportSourcesTest {
    private val time = LocalDateTime.of(2026, 1, 10, 10, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val grant = LetterAccess(since = time, cloudSince = time, destination = "fixture")
    private val task = AgentTaskState("sample", TaskKind.DRAFT, time, destination = grant.destination, approvedAt = time)
    private val source = Evidence("new title", "new material")
    private val body = "unchanged [S1]"
    private var mailbox = Mailbox()
    private val delivery = object : MailDelivery {
        override fun schedule(time: Long) = Unit
        override fun notifyUser() = Unit
        override fun dismiss() = Unit
    }

    @Test fun oldTextCannotUseLaterSourcesUntilAReportIsActuallyReturned() = runBlocking {
        var response = "REVIEW\n$body"
        val board = TaskBoard(Mutex(), { mailbox }, { mailbox = it; true }, delivery, { time },
            { grant }, { grant.destination }, TaskExecutor { ProjectPlan.decode(response, it) }, { "interrupted" })
        assertTrue(board.create(task))
        board.run(task.id)
        val initial = mailbox.tasks.single()
        assertEquals(body, initial.reportNote())
        assertTrue(board.update(initial, TaskEvent.EDITED, "compare", grant, listOf(source)))
        val queued = mailbox.tasks.single()
        assertEquals(listOf(source), queued.evidence)
        assertEquals(body, queued.reportNote())
        response = "REVIEW"
        board.run(task.id)
        val interrupted = mailbox.tasks.single()
        assertEquals(TaskPhase.INTERRUPTED, interrupted.phase)
        assertEquals(body, interrupted.reportNote())
        assertTrue(board.update(interrupted, TaskEvent.RESUMED))
        response = "REVIEW\n$body"
        board.run(task.id)
        val restored = CoreJson.decodeFromString(Mailbox.serializer(),
            CoreJson.encodeToString(Mailbox.serializer(), mailbox))
        val final = restored.tasks.single()
        assertEquals(listOf(0, 1), final.versionSourceCounts)
        assertTrue(final.referencesAt(0).isEmpty())
        assertEquals(listOf(1), final.referencesAt(1))
        assertTrue(final.reportNote().contains(source.title))
        assertTrue(restored.messages.first().citedSources.isEmpty())
        assertEquals(listOf(1), restored.messages.last().citedSources)
    }

    @Test fun legacyDraftKeepsTextWithoutInventingLinksOrLosingNewEvidence() {
        val old = task.copy(output = body, versions = listOf(body), evidence = listOf(source))
        assertTrue(old.reportMaterials().isEmpty())
        assertEquals(body, old.reportNote())
        val asked = old.copy(phase = TaskPhase.WAITING)
            .withProgress(old, DraftProtocol.decode("ASK\n$body", body))
        assertEquals(body, asked.reportNote())
        assertEquals(listOf(source), asked.evidence)
        val next = old.copy(phase = TaskPhase.REVIEW)
            .withProgress(old, DraftProtocol.decode("REVIEW\n$body", body))
        assertTrue(next.referencesAt(0).isEmpty())
        assertEquals(listOf(source), next.reportMaterials())
        assertEquals(listOf(1), next.referencesAt(1))
    }

    @Test fun oneRemainingSlotStillLetsTheUserChooseAnySingleResult() = runBlocking {
        val candidates = (1..3).map { Evidence("row $it", "excerpt $it") }
        val existing = (1..5).map { Evidence("article $it", "current $it") }
        val board = TaskBoard(Mutex(), { mailbox }, { mailbox = it; true }, delivery, { time },
            { grant }, { grant.destination }, TaskExecutor { Research.decode("ASK_WIKI\nsolar\ncompare", it) },
            { "interrupted" }) { _, allowed -> check(allowed()); candidates }
        assertTrue(board.create(task.copy(evidence = existing)))
        board.run(task.id)
        val waiting = mailbox.tasks.single()
        assertTrue(board.approveSearch(waiting, requireNotNull(waiting.proposed)))
        val choosing = mailbox.tasks.single()
        assertEquals(candidates, choosing.candidates)
        assertEquals(existing, choosing.evidence)
        assertFalse(board.update(choosing, TaskEvent.EDITED, "compare", grant, candidates.take(2)))
        assertTrue(board.update(choosing, TaskEvent.EDITED, "compare", grant, candidates.takeLast(1)))
        assertEquals(existing + candidates.last(), mailbox.tasks.single().evidence)
        assertTrue(mailbox.tasks.single().candidates.isEmpty())
        assertEquals(1, mailbox.attempts)
    }
}
