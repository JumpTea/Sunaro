// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class TaskRecoveryTest {
    private var time = LocalDateTime.of(2026, 12, 14, 9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private var target = "fixture"
    private var grant = LetterAccess(since = time, cloudSince = time, destination = target, notify = true)
    private val query = Lookup("rain", false)
    private val draft = AgentTaskState("sample", TaskKind.DRAFT, time, destination = target, approvedAt = time)
    private var mail = Mailbox()
    private val task get() = mail.tasks.single()
    private val pending = mutableMapOf<String, Long>()
    private var modelCalls = 0
    private var searches = 0
    private var notifications = 0
    private var badWrites = 0
    private var answer: suspend (AgentTaskState) -> StepResult = { StepResult(TaskPhase.REVIEW, "draft") }
    private var fetch: suspend () -> List<Evidence> = { listOf(Evidence("A", "a")) }
    private val delivery = object : MailDelivery {
        override fun schedule(time: Long) = Unit
        override fun dismiss() = Unit
        override fun notifyUser() { notifications++ }
        override fun task(id: String, at: Long, cloud: Boolean, replace: Boolean) {
            if (at > 0) pending[id] = at else pending.remove(id)
        }
    }
    private fun board() = TaskBoard(Mutex(), { mail }, {
        if (badWrites > 0) {
            badWrites--
            false
        } else {
            mail = it
            true
        }
    }, delivery, { time }, { grant }, { target }, TaskExecutor { modelCalls++; answer(it) }, { "interrupted" }) { _, permit ->
        check(permit())
        searches++
        fetch()
    }

    @Test fun revokedExcerptCannotReturnThroughStaleApprovalOrLateWork() = runBlocking {
        val donor = draft.copy(id = "local-only-donor", reviewed = true, phase = TaskPhase.DONE, output = "Selected text")
        val copy = ReviewedReport.preview(donor, draft.id, "old")!!.excerpt(0, 8, "selection")!!
        assertEquals(donor.id, copy.origin?.project)
        assertFalse(Research.prompt(listOf(copy)).contains(donor.id))
        val board = board()
        val recipient = draft.copy(evidence = listOf(copy, Evidence("other", "untouched")))
        assertFalse(board.create(recipient))
        mail = Mailbox(tasks = listOf(donor))
        assertTrue(board.create(recipient))
        val current = mail.tasks.first().copy(output = "old [S1]", versions = listOf("old [S1]"),
            checks = listOf(SourceCheck(query, listOf(2))), reservedSteps = 1)
        mail = mail.copy(tasks = listOf(current, donor))
        assertFalse(board.revokeCopy(current, 1))
        badWrites = 1
        assertFalse(board.revokeCopy(current, 0))
        assertEquals(current, mail.tasks.first())
        assertTrue(board.revokeCopy(current, 0))
        val clean = mail.tasks.first()
        assertEquals(TaskPhase.PAUSED, clean.phase)
        assertEquals(1, clean.reservedSteps)
        assertEquals(listOf(1), clean.checks.single().ids)
        assertTrue(clean.output.isEmpty() && clean.versions.isEmpty())
        assertEquals("untouched", clean.evidence.single().excerpt)
        assertEquals(donor, mail.tasks.last())
        assertFalse(board.revokeCopy(current, 0))
        assertFalse(board.update(current, TaskEvent.RESUMED))
        board.run(clean.id)
        assertEquals(0, modelCalls)
        assertFalse(pending.containsKey(clean.id))
    }

    @Test fun reviewedMailChecklistKeepsEachLineAndCreatesNoRemoteWork() = runBlocking {
        val board = board()
        val items = listOf("核对文案，保留链接", "确认时间、地点")
        assertTrue(board.saveChecklistLines(items))
        assertEquals(items, DraftProtocol.pendingItems(task.goal))
        assertEquals(task.id, mail.messages.single().taskId)
        assertEquals(TaskPhase.DONE, task.phase)
        assertEquals(0L, task.checklistCheckAt)
        assertFalse(board.saveChecklistLines(items))
        assertFalse(board.saveChecklistLines(listOf("重复", "重复")))
        assertFalse(board.saveChecklistLines(listOf("验证码 123456")))
        assertTrue(board.act(task, ErrandAction.Toggle(0)))
        assertEquals(setOf(0), task.checked)
        assertTrue(pending.isEmpty())
        assertEquals(0, searches + modelCalls + notifications)
    }

    @Test fun pausedMailboxRejectsBothCaptureDestinationsBeforeWriting() = runBlocking {
        mail = mail.copy(paused = true)
        val board = board()
        assertNull(board.saveLocalNote { error("paused") })
        assertFalse(board.saveChecklistLines(listOf("带资料")))
        assertEquals(TaskBoard.AgendaNoteSave.Paused, board.saveAgendaNote(emptyList()) { error("paused") })
        assertTrue(mail.tasks.isEmpty() && mail.messages.isEmpty())
    }

    @Test fun agendaNoteChecksStampsBeforeWritingAndRejectsStaleChanges() = runBlocking {
        val board = board()
        assertTrue(board.saveChecklistLines(listOf("核对文案", "确认排期")))
        val savedTask = mail.tasks.single()
        val stamps = AgendaSnapshot.stampsOf(mail.tasks)
        assertTrue(stamps.isNotEmpty())
        val writes = mutableListOf<String>()
        val ok = board.saveAgendaNote(stamps) {
            writes += "agenda"
            "note-1"
        }
        assertEquals(TaskBoard.AgendaNoteSave.Saved("note-1"), ok)
        assertEquals(listOf("agenda"), writes)

        // Toggle one item -> previous stamps are now stale and must not write.
        assertTrue(board.act(savedTask, ErrandAction.Toggle(0)))
        val stale = board.saveAgendaNote(stamps) {
            writes += "stale"
            "note-2"
        }
        assertEquals(TaskBoard.AgendaNoteSave.Stale, stale)
        assertEquals(listOf("agenda"), writes)

        // Empty stamps are always stale.
        assertEquals(TaskBoard.AgendaNoteSave.Stale, board.saveAgendaNote(emptyList()) { error("empty") })
    }

    @Test fun handledAndOfflineTasksNeverScheduleBackgroundWorkAndExpiredMeetingsDropOnRestore() = runBlocking {
        val handledReminder = AgentTaskState("已处理", TaskKind.REMINDER, time + 60_000L, handled = true)
        val offlineReminder = AgentTaskState("离线", TaskKind.REMINDER, time + 60_000L, offline = true)
        val handledChecklist = AgentTaskState("已完成清单", TaskKind.CHECKLIST, time - 60_000L,
            phase = TaskPhase.DONE, latestReportAt = time - 30_000L, handled = true, checklistCheckAt = time + 60_000L)
        val offlineChecklist = handledChecklist.copy(handled = false, offline = true)
        assertEquals(0L, handledReminder.scheduledWork)
        assertEquals(0L, offlineReminder.scheduledWork)
        assertEquals(0L, handledChecklist.scheduledWork)
        assertEquals(0L, offlineChecklist.scheduledWork)

        val validMeeting = PendingMeeting("项目例会", time + 2 * 3_600_000L, 15, time)
        assertTrue(validMeeting.valid(time))
        assertFalse(validMeeting.valid(validMeeting.expires))
        assertFalse(validMeeting.valid(time - 1L))
        mail = mail.copy(tasks = listOf(handledReminder, offlineReminder), meeting = validMeeting)
        val board = board()
        board.restore()
        assertTrue(pending.isEmpty())
    }

    @Test fun reviewedScreenshotTextBecomesOneLocalChecklistAcrossRestart() = runBlocking {
        val pages = listOf("□ 核对清单\n- [x] 已完成", "待办：确认⽇期\n□ 核对清单")
        val selected = ToolPlan.checklist(pages.joinToString("\n") { VisualMaterial.readingText(it) })
        assertEquals(listOf("核对清单", "确认日期"), selected)
        val errand = NimErrand(TaskKind.CHECKLIST, selected.joinToString("\n"))
        val saved = requireNotNull(board().saveChecklist(errand, false))
        val reopened = board()
        reopened.restore()
        assertNull(reopened.saveChecklist(errand, false))
        assertTrue(reopened.act(saved, ErrandAction.Toggle(1)))
        assertFalse(reopened.remove(saved))
        assertTrue(reopened.remove(task))
        assertTrue(mail.tasks.isEmpty())
        assertEquals(0, modelCalls + searches)
    }

    @Test fun localChecklistFollowIsAtomicAndUndoCannotDeleteAnEditedList() = runBlocking {
        val board = board()
        val extracted = ToolPlan.checklist("截图一\n□ 确认地点\n截图二\n待办：带相机\n□ 确认地点")
        assertEquals(listOf("确认地点", "带相机"), extracted)
        val errand = NimErrand(TaskKind.CHECKLIST, extracted.joinToString("\n"))
        val receipt = requireNotNull(board.saveChecklist(errand, true))
        assertEquals(time + 10 * LetterPolicy.MINUTE, pending[receipt.id])
        assertNull(board.saveChecklist(errand, true))
        assertTrue(board.act(receipt, ErrandAction.Toggle(0)))
        assertFalse(board.remove(receipt))
        time += 10 * LetterPolicy.MINUTE
        board.run(receipt.id)
        assertEquals(0L, task.checklistCheckAt)
        assertEquals(0, modelCalls)
        assertEquals(0, searches)
        assertTrue(board.remove(task))
        assertTrue(mail.tasks.isEmpty())
    }

    @Test fun insufficientEvidenceUsesOnlyReservedLookupAndNeverRepeatsIt() = runBlocking {
        val board = board()
        assertTrue(board.create(draft.copy(evidence = listOf(Evidence("Initial", "data")),
            lookup = query, maxSteps = 2)))
        answer = { StepResult(TaskPhase.REVIEW, "uncited") }
        board.run(draft.id)
        assertEquals(query, task.lookupRecord)
        assertEquals(1, searches)
        assertEquals(1, modelCalls)
        assertNull(task.lookup)
        time = task.due
        board.run(draft.id)
        assertEquals(1, searches)
        assertEquals(2, modelCalls)
        assertEquals(TaskPhase.WAITING, task.phase)
    }

    @Test fun failedResultWriteDoesNotLeaveOrReplayARunningTask() = runBlocking {
        val board = board()
        assertTrue(board.create(draft.copy(lookup = query, secondLookup = Lookup("rain", true))))
        answer = {
            badWrites = 1
            StepResult(TaskPhase.REVIEW, "not saved")
        }
        board.run(draft.id)
        assertEquals(TaskPhase.INTERRUPTED, task.phase)
        assertNull(task.lookup)
        assertNull(task.secondLookup)
        assertEquals(1, task.reservedSteps)
        assertTrue(mail.messages.isEmpty())
        assertEquals(0, notifications)
        board.run(draft.id)
        board.restore()
        assertEquals(1, modelCalls)
        assertEquals(1, mail.attempts)
        assertTrue(board.update(task, TaskEvent.RESUMED))
        assertEquals(1, task.reservedSteps)
    }

    @Test fun ongoingStorageFailureRecoversOnSameInstanceWithoutAbortingAnotherSearch() = runBlocking {
        val board = board()
        val other = draft.copy(id = "other")
        assertTrue(board.create(other))
        answer = { Research.decode("ASK_WIKI\nrain\nmore", it) }
        board.run(other.id)
        val waiting = task
        val ready = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        fetch = {
            ready.complete(Unit)
            withTimeout(5000) { resume.await() }
            listOf(Evidence("B", "b"))
        }
        val manual = async { board.approveSearch(waiting, query) }
        withTimeout(5000) { ready.await() }
        assertTrue(board.create(draft))
        answer = {
            badWrites = 10
            StepResult(TaskPhase.REVIEW, "not saved")
        }
        board.run(draft.id)
        badWrites = 0
        board.restore()
        resume.complete(Unit)
        assertTrue(manual.await())
        assertEquals(TaskPhase.INTERRUPTED, mail.tasks.single { it.id == draft.id }.phase)
        assertEquals(TaskEvent.SEARCH_RESULTS, mail.tasks.single { it.id == other.id }.timeline.last().event)
        board.run(draft.id)
        assertEquals(2, modelCalls)
        assertEquals(1, searches)
        assertEquals(2, mail.attempts)
    }

    @Test fun failedSearchReservationPreventsBothSitesAndClearsTheGrant() = runBlocking {
        val board = board()
        assertTrue(board.create(draft.copy(lookup = query, secondLookup = Lookup("water", true))))
        answer = {
            badWrites = 1
            Research.decode("LOOKUP\ncompare", it)
        }
        board.run(draft.id)
        assertEquals(TaskPhase.INTERRUPTED, task.phase)
        assertNull(task.lookup)
        assertNull(task.secondLookup)
        board.run(draft.id)
        assertEquals(1, modelCalls)
        assertEquals(0, searches)
        assertEquals(1, mail.attempts)
    }

    @Test fun failedSearchMergeKeepsConsumedGrantAndDoesNotScheduleAnExtraModelStep() = runBlocking {
        val board = board()
        assertTrue(board.create(draft.copy(lookup = query)))
        answer = { Research.decode("LOOKUP\ncompare", it) }
        fetch = { badWrites = 1; listOf(Evidence("A", "a")) }
        pending.clear()
        board.run(draft.id)
        assertEquals(TaskPhase.INTERRUPTED, task.phase)
        assertEquals(query, task.lookupRecord)
        assertNull(task.lookup)
        assertTrue(task.evidence.isEmpty())
        assertTrue(pending.isEmpty())
        time += 16 * LetterPolicy.MINUTE
        board.run(draft.id)
        assertEquals(1, modelCalls)
        assertEquals(1, searches)
    }

    @Test fun failedManualResultWriteCannotReopenTheApproval() = runBlocking {
        val board = board()
        assertTrue(board.create(draft))
        answer = { Research.decode("ASK_WIKI\nrain\ncheck", it) }
        board.run(draft.id)
        val waiting = task
        fetch = { badWrites = 1; listOf(Evidence("B", "b")) }
        assertFalse(board.approveSearch(waiting, query))
        assertEquals(TaskPhase.INTERRUPTED, task.phase)
        assertNull(task.proposed)
        assertEquals(query, task.lookupRecord)
        assertFalse(board.approveSearch(waiting, query))
        assertEquals(1, searches)
        assertEquals(1, modelCalls)
    }

    @Test fun restoreRechecksActiveServiceBeforeSchedulingFutureWork() = runBlocking {
        val later = time + 60 * LetterPolicy.MINUTE
        val local = AgentTaskState("reminder", TaskKind.REMINDER, later)
        val scheduled = draft.copy(scheduled = later, due = later, lookup = query)
        val waiting = draft.copy(id = "waiting", phase = TaskPhase.WAITING, proposed = query)
        mail = mail.copy(tasks = listOf(local, scheduled, waiting))
        target = "another"
        board().restore()
        assertEquals(mapOf(local.id to later), pending)
        val paused = mail.tasks.filter { it.cloud }
        assertTrue(paused.all { it.phase == TaskPhase.PAUSED && it.lookup == null && it.proposed == null })
        assertEquals(0, modelCalls)
    }

    @Test fun unrelatedMailboxSyncDoesNotCancelAnActiveStep() = runBlocking {
        val board = board()
        assertTrue(board.create(draft))
        answer = {
            assertEquals(TaskPhase.RUNNING, task.phase)
            board.syncLocked(mail)
            assertTrue(draft.id in pending)
            StepResult(TaskPhase.REVIEW, "complete")
        }
        board.run(draft.id)
        assertEquals(TaskPhase.REVIEW, task.phase)
        board.syncLocked(mail)
        assertTrue(pending.isEmpty())
    }

    @Test fun failedLocalInterruptionWriteRetriesOnlyTheMarker() = runBlocking {
        val board = board()
        assertTrue(board.create(draft))
        answer = {
            badWrites = 2
            StepResult(TaskPhase.REVIEW, "lost")
        }
        board.run(draft.id)
        assertEquals(TaskPhase.RUNNING, task.phase)
        time = pending.getValue(draft.id).also { assertTrue(it > time) }
        board.run(draft.id)
        assertEquals(TaskPhase.INTERRUPTED, task.phase)
        assertEquals(1, modelCalls)
        assertEquals(1, mail.attempts)
        assertEquals(1, task.reservedSteps)
        assertTrue(mail.messages.isEmpty())
        assertEquals(0, notifications)
    }

    @Test fun cancelledWorkAndProcessLossRetainChargesAndDropUnusedLookups() = runBlocking {
        val board = board()
        assertTrue(board.create(draft.copy(lookup = query)))
        answer = { throw CancellationException() }
        assertTrue(runCatching { board.run(draft.id) }.exceptionOrNull() is CancellationException)
        assertEquals(TaskPhase.INTERRUPTED, task.phase)
        assertNull(task.lookup)
        assertEquals(1, task.reservedSteps)
        mail = mail.copy(tasks = listOf(task.copy(phase = TaskPhase.RUNNING, lookup = query)))
        board().restore()
        assertEquals(TaskPhase.INTERRUPTED, task.phase)
        assertNull(task.lookup)
        assertEquals(1, mail.attempts)
    }

    @Test fun consumedOrDeclinedLookupInPersistedQueueCannotRunAgain() = runBlocking {
        for (invalid in listOf(draft.copy(lookup = query, lookupRecord = query),
            draft.copy(lookup = query, declined = true), draft.copy(secondLookup = query))) {
            mail = Mailbox(tasks = listOf(invalid))
            answer = { Research.decode("LOOKUP\nmore", it) }
            board().run(invalid.id)
            assertEquals(TaskPhase.INTERRUPTED, task.phase)
            assertNull(task.lookup)
            assertNull(task.secondLookup)
            assertEquals(0, modelCalls)
            assertEquals(0, searches)
        }
    }

    @Test fun unusedLookupExpiresWhenTheLastUsableResearchStepEnds() = runBlocking {
        val board = board()
        assertTrue(board.create(draft.copy(lookup = query, maxSteps = 2)))
        answer = { StepResult(TaskPhase.QUEUED, "first") }
        board.run(draft.id)
        assertEquals(TaskPhase.QUEUED, task.phase)
        assertNull(task.lookup)
        time = task.due
        answer = { StepResult(TaskPhase.REVIEW, "final") }
        board.run(draft.id)
        assertEquals(TaskPhase.REVIEW, task.phase)
        assertEquals(2, modelCalls)
        assertEquals(0, searches)
    }
}
