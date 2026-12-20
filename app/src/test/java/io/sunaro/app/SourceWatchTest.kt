// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import io.sunaro.app.core.store.CoreJson
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class SourceWatchTest {
    private val start = LocalDateTime.of(2026, 12, 14, 9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private var time = start
    private var grant = LetterAccess(since = time, cloudSince = time, destination = "fixture", notify = true)
    private val wiki = Evidence("光", "摘录", "https://zh.wikipedia.org/?curid=41", 30)
    private val paper = Evidence("Notes", "Summary", "https://arxiv.org/abs/2012.00101v3")
    private val initial = AgentTaskState("示例研究", TaskKind.DRAFT, start, destination = "fixture", approvedAt = start,
        evidence = listOf(wiki, paper, Evidence("private", "text")), output = "资料 [S1] [S2]",
        versions = listOf("资料 [S1] [S2]"), versionSourceCounts = listOf(3))
        .transition(start, TaskPhase.REVIEW, TaskEvent.READY).transition(start, TaskPhase.DONE, TaskEvent.COMPLETED)
    private var mail = Mailbox(tasks = listOf(initial), attempts = 2)
    private val task get() = mail.tasks.single()
    private var sent = 0
    private var notices = 0
    private var next = 0L
    private var store = true
    private var failOnce = false
    private var localWake = 0L
    private var calls = 0
    private var response: suspend (RevisionSource, suspend () -> Boolean) -> Evidence? = { _, allowed ->
        check(allowed())
        sent++
        wiki
    }
    private val delivery = object : MailDelivery {
        override fun schedule(time: Long) = Unit
        override fun dismiss() = Unit
        override fun notifyUser() { notices++ }
        override fun task(id: String, at: Long, cloud: Boolean, replace: Boolean) {
            if (cloud) next = at else localWake = at
        }
    }
    private fun instance() = TaskBoard(Mutex(), { mail }, {
        val saved = store && !failOnce
        failOnce = false
        if (saved) mail = it
        saved
    },
        delivery, { time }, { grant }, { "fixture" }, TaskExecutor { calls++; error("no model") }, { "update" },
        latest = { source, gate -> response(source, gate) })
    private val board = instance()

    @Test fun onlyNumberedReviewedPublicVersionsWithExactIdentityAreEligible() {
        val sources = task.watchableSources()
        assertEquals(setOf(1, 2), sources.keys)
        val first = sources.getValue(1)
        assertEquals("zh.wikipedia.org", first.requestHost)
        assertTrue(first.endpoint().startsWith("https://zh.wikipedia.org/w/api.php?"))
        assertTrue(first.endpoint().contains("pageids=41"))
        assertFalse(first.endpoint().contains("摘录"))
        assertFalse(first.accepts(wiki.copy(revision = 29)))
        assertFalse(first.accepts(wiki.copy(url = "https://en.wikipedia.org/?curid=41")))
        assertTrue(first.accepts(wiki.copy(revision = 31)))
        val second = sources.getValue(2)
        assertEquals("export.arxiv.org", second.requestHost)
        assertEquals("https://export.arxiv.org/api/query?id_list=2012.00101&max_results=1", second.endpoint())
        assertFalse(second.accepts(paper.copy(url = "https://arxiv.org/abs/2012.00101v2")))
        assertTrue(second.accepts(paper.copy(url = "https://arxiv.org/abs/2012.00101v4")))
        assertFalse(second.accepts(paper.copy(url = "https://arxiv.org/abs/2012.00102v4")))
        assertNull(RevisionSource.from(wiki.copy(revision = 0)))
        assertNull(RevisionSource.from(paper.copy(url = "https://arxiv.org/abs/2012.00101")))
        assertTrue(task.copy(phase = TaskPhase.REVIEW).watchableSources().isEmpty())
        assertTrue(task.copy(versionSourceCounts = emptyList()).watchableSources().isEmpty())
        assertEquals(setOf(1), task.copy(versionSourceCounts = listOf(1)).watchableSources().keys)
    }

    @Test fun requiresScopeAndFreshGrantAndDurableReservation() = runBlocking {
        assertFalse(board.checks.start(task, 3, 1, 1))
        assertFalse(board.checks.start(task, 1, 2, 1))
        assertFalse(board.checks.start(task, 1, 1, 4))
        grant = grant.copy(cloudSince = start + 1)
        assertFalse(board.checks.start(task, 1, 1, 1))
        grant = grant.copy(cloudSince = start)
        store = false
        assertFalse(board.checks.start(task, 1, 1, 1))
        assertEquals(0L, next)
        store = true
        assertTrue(board.checks.start(task, 1, 1, 3))
        assertFalse(board.checks.start(task, 2, 7, 1))
        assertFalse(board.checks.stop(initial))
        time = next
        store = false
        board.run(task.id)
        assertEquals(0, sent)
        assertTrue(task.watch!!.waiting)
    }

    @Test fun changedVersionIsOneReviewWithNoModelOrOriginalChanges() = runBlocking {
        assertTrue(board.checks.start(task, 1, 1, 3))
        val originalNote = task.reportNote()
        board.run(task.id)
        assertEquals(0, sent)
        time = next
        board.run(task.id)
        assertEquals(1, sent)
        assertEquals(2, task.watch!!.remaining)
        assertTrue(mail.messages.isEmpty())
        val newer = wiki.copy(revision = 31, excerpt = "新版摘录")
        response = { _, allowed -> check(allowed()); sent++; newer }
        time = next
        coroutineScope { repeat(3) { launch { board.run(initial.id) } } }
        assertEquals(2, sent)
        assertEquals(1, notices)
        assertEquals(0, calls)
        assertEquals(2, mail.attempts)
        assertEquals("update", mail.messages.single().text)
        assertEquals(task.id, mail.messages.single().taskId)
        assertEquals(initial.output, task.output)
        assertEquals(initial.evidence, task.evidence)
        assertEquals(originalNote, task.reportNote())
        assertEquals(newer, task.watch!!.changed)
        assertEquals(task.id, mail.activities(true).single().id)
        assertFalse(board.checks.start(task, 1, 1, 1))
        assertTrue(board.checks.markSeen(task))
        assertFalse(board.checks.markSeen(task))
        assertTrue(mail.activities(true).isEmpty())
        assertTrue(task.hasReviewedReport(null))
        assertTrue(board.remove(task))
        assertTrue(mail.tasks.isEmpty() && mail.messages.isEmpty())
    }

    @Test fun noChangeStopsAfterConfirmedCountAcrossRestart() = runBlocking {
        assertTrue(board.checks.start(task, 1, 7, 3))
        repeat(3) {
            mail = CoreJson.decodeFromString(Mailbox.serializer(), CoreJson.encodeToString(Mailbox.serializer(), mail))
            val restored = instance()
            restored.restore()
            assertTrue(next > time)
            time = next
            restored.run(initial.id)
        }
        board.run(initial.id)
        assertEquals(3, sent)
        assertFalse(task.watch!!.active)
        assertEquals(0L, task.scheduledWork)
        assertEquals(0, notices)
        assertTrue(mail.messages.isEmpty())
    }

    @Test fun stopDuringQueueOrDeleteDuringReadDropsResults() = runBlocking {
        for (remove in listOf(false, true)) {
            val queued = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            response = { _, allowed ->
                if (remove) check(allowed())
                queued.complete(Unit)
                release.await()
                if (!remove && allowed()) sent++
                wiki.copy(revision = 31)
            }
            assertTrue(board.checks.start(task, 1, 1, 3))
            time = next
            val work = launch { board.run(initial.id) }
            queued.await()
            if (remove) assertTrue(board.remove(task)) else assertTrue(board.checks.stop(task))
            release.complete(Unit)
            work.join()
            assertEquals(0L, next)
            assertTrue(mail.messages.isEmpty())
        }
        assertEquals(0, sent)
        assertTrue(mail.tasks.isEmpty())
    }

    @Test fun lossOfConsentExpiryAndUnexpectedReplyStopWithoutReplay() = runBlocking {
        assertTrue(board.checks.start(task, 1, 1, 1))
        time = task.watch!!.expires
        board.run(initial.id)
        assertEquals(TaskEvent.WATCH_EXPIRED, task.timeline.last().event)
        assertEquals(0, sent)
        assertTrue(board.checks.start(task, 1, 1, 1))
        mail = mail.reconcileProjects(grant.offline(), time)
        assertEquals(TaskPhase.DONE, task.phase)
        assertNull(task.watch)
        board.run(initial.id)
        assertEquals(0, sent)
        assertTrue(board.checks.start(task, 1, 1, 1))
        time = next
        response = { _, allowed -> check(allowed()); sent++; paper }
        board.run(initial.id)
        board.run(initial.id)
        assertEquals(1, sent)
        assertEquals(TaskEvent.WATCH_FAILED, task.timeline.last().event)
        assertTrue(task.hasReviewedReport(null))
        assertTrue(mail.messages.isEmpty())
    }

    @Test fun interruptedCheckNeverRestartsAndDoesNotInvalidateReview() = runBlocking {
        response = { _, allowed ->
            check(allowed())
            assertEquals(0, task.watch!!.remaining)
            instance().restore()
            wiki.copy(revision = 32)
        }
        assertTrue(board.checks.start(task, 1, 1, 1))
        time = next
        board.run(initial.id)
        assertNull(task.watch)
        assertFalse(task.needsDecision)
        assertTrue(task.hasReviewedReport(null))
        assertTrue(mail.messages.isEmpty())
    }

    private suspend fun query(citation: Int, responseItem: Evidence?, expectedVersion: Long) {
        assertTrue(board.checks.start(task, citation, 1, 1))
        time = next
        response = { source, allowed ->
            assertTrue(allowed())
            assertEquals(expectedVersion, source.version)
            responseItem
        }
        board.run(task.id)
    }

    @Test fun readingThenRearmingUsesLastSeenRevisionAndPreservesOriginalReport() = runBlocking {
        val first = wiki.copy(revision = 31, excerpt = "更新一")
        query(1, first, 30)
        assertTrue(board.checks.markSeen(task))
        query(1, first, 31)
        assertEquals(TaskEvent.WATCH_SAME, task.timeline.last().event)
        assertEquals(1, notices)
        assertEquals(1, mail.messages.size)
        assertFalse(task.needsDecision)
        assertEquals(first, task.watch!!.previous[1])
        query(1, wiki, 31)
        assertEquals(TaskEvent.WATCH_FAILED, task.timeline.last().event)
        assertEquals(first, task.watch!!.previous[1])
        val second = wiki.copy(revision = 32, excerpt = "更新二")
        query(1, second, 31)
        assertEquals(first, task.watch!!.previous[1])
        assertEquals(second, task.watch!!.changed)
        assertTrue(task.needsDecision)
        assertTrue(board.checks.markSeen(task))
        assertEquals(mapOf(1 to second), task.watch!!.readUpdates(task.watchableSources()))
        assertEquals(2, notices)
        assertEquals(initial.reportNote(), task.reportNote())
        assertEquals(0, calls)
    }

    @Test fun eachSourceKeepsItsOwnLastReadExcerptAcrossSwitchRestartAndStop() = runBlocking {
        val latestWiki = wiki.copy(revision = 31)
        val latestPaper = paper.copy(url = "https://arxiv.org/abs/2012.00101v4")
        query(1, latestWiki, 30)
        assertTrue(board.checks.markSeen(task))
        query(2, latestPaper, 3)
        assertTrue(board.checks.markSeen(task))
        val expected = mapOf(1 to latestWiki, 2 to latestPaper)
        assertTrue(board.checks.start(task, 1, 1, 2))
        mail = CoreJson.decodeFromString(Mailbox.serializer(), CoreJson.encodeToString(Mailbox.serializer(), mail))
        val restored = instance()
        restored.restore()
        time = next
        response = { source, allowed ->
            assertTrue(allowed())
            assertEquals(31L, source.version)
            latestWiki
        }
        restored.run(initial.id)
        assertTrue(task.watch!!.active)
        assertEquals(2, notices)
        assertTrue(restored.checks.stop(task))
        assertFalse(task.watch!!.active)
        assertEquals(expected, task.watch!!.previous)
        query(2, latestPaper, 4)
        assertEquals(expected, task.watch!!.previous)
        assertEquals(2, notices)
    }

    @Test fun duplicateCitationForTheSamePageDoesNotProduceASecondNotice() = runBlocking {
        val old = wiki.copy(revision = 29, excerpt = "旧版本")
        mail = mail.copy(tasks = listOf(initial.copy(evidence = listOf(wiki, old) + initial.evidence.last())))
        val update = wiki.copy(revision = 31)
        query(1, update, 30)
        assertTrue(board.checks.markSeen(task))
        query(2, update, 31)
        assertEquals(1, notices)
        assertFalse(task.watch!!.needsReview)
        val newer = wiki.copy(revision = 32)
        query(2, newer, 31)
        assertTrue(board.checks.markSeen(task))
        assertEquals(mapOf(2 to newer), task.watch!!.readUpdates(task.watchableSources()))
    }

    @Test fun revokeWhileQueuedBlocksDispatchAndLateResultsWithoutErasingReadUpdate() = runBlocking {
        val update = wiki.copy(revision = 31)
        query(1, update, 30)
        assertTrue(board.checks.markSeen(task))
        assertTrue(board.checks.start(task, 1, 1, 3))
        time = next
        response = { _, allowed ->
            grant = grant.offline()
            assertFalse(allowed())
            wiki.copy(revision = 32)
        }
        board.run(initial.id)
        assertEquals(TaskEvent.WATCH_STOPPED, task.timeline.last().event)
        assertEquals(update, task.watch!!.previous[1])
        assertFalse(task.watch!!.active)
        assertEquals(1, notices)
        assertEquals(1, mail.messages.size)
    }

    @Test fun processLossOnSecondRoundPreservesReadChangeWithoutRetrying() = runBlocking {
        val update = wiki.copy(revision = 31)
        query(1, update, 30)
        assertTrue(board.checks.markSeen(task))
        assertTrue(board.checks.start(task, 1, 1, 2))
        time = next
        response = { _, allowed ->
            assertTrue(allowed())
            instance().restore()
            assertFalse(allowed())
            wiki.copy(revision = 32)
        }
        board.run(initial.id)
        assertEquals(TaskEvent.WATCH_FAILED, task.timeline.last().event)
        assertEquals(update, task.watch!!.previous[1])
        assertEquals(0L, task.scheduledWork)
        assertEquals(1, notices)
    }

    @Test fun failedUpdateWriteKeepsReviewedVersionAndStopsWithoutReplaying() = runBlocking {
        val read = wiki.copy(revision = 31)
        query(1, read, 30)
        assertTrue(board.checks.markSeen(task))
        assertTrue(board.checks.start(task, 1, 1, 2))
        time = next
        response = { _, allowed ->
            assertTrue(allowed())
            sent++
            failOnce = true
            wiki.copy(revision = 32)
        }
        board.run(initial.id)
        assertEquals(TaskEvent.WATCH_FAILED, task.timeline.last().event)
        assertEquals(TaskPhase.DONE, task.phase)
        assertEquals(read, task.watch!!.previous[1])
        assertFalse(task.watch!!.active)
        assertEquals(0L, localWake)
        board.run(initial.id)
        assertEquals(1, sent)
        assertEquals(1, notices)
        assertEquals(1, mail.messages.size)
        assertEquals(2, mail.attempts)
        assertEquals(0, calls)
    }

    @Test fun persistentStorageFailureRecoversOnSameBoardWithoutRetryingEitherResult() = runBlocking {
        for (result in listOf(null, wiki.copy(revision = 32))) {
            assertTrue(board.checks.start(task, 1, 1, 2))
            time = next
            response = { _, allowed ->
                assertTrue(allowed())
                sent++
                store = false
                result
            }
            board.run(initial.id)
            assertTrue(task.watch!!.checking)
            assertTrue(localWake > time)
            store = true
            time = localWake
            board.run(initial.id)
            assertNull(task.watch)
            assertEquals(TaskEvent.WATCH_FAILED, task.timeline.last().event)
            assertEquals(TaskPhase.DONE, task.phase)
            assertTrue(task.hasReviewedReport(null))
        }
        assertEquals(2, sent)
        assertEquals(0, notices)
        assertTrue(mail.messages.isEmpty())
        assertEquals(2, mail.attempts)
        assertEquals(0, calls)
    }
}
