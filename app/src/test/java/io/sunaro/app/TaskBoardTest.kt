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

class TaskBoardTest {
    private var time = LocalDateTime.of(2026, 12, 14, 9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private var mailbox = Mailbox()
    private var grant = LetterAccess(since = time, cloudSince = time, destination = "test", notify = true)
    private var calls = 0
    private var notices = 0
    private var failStorage = false
    private var respond: suspend (AgentTaskState) -> StepResult = { StepResult(TaskPhase.DONE, it.goal) }
    private val tasks = mutableMapOf<String, Long>()
    private val scheduler = object : MailDelivery {
        override fun schedule(time: Long) = Unit
        override fun dismiss() = Unit
        override fun notifyUser() { notices++ }
        override fun task(id: String, at: Long, cloud: Boolean, replace: Boolean) { tasks[id] = at }
    }

    private fun board() = TaskBoard(Mutex(), { mailbox }, {
        if (!failStorage) mailbox = it
        !failStorage
    }, scheduler, { time }, { grant }, { "test" }, TaskExecutor { calls++; respond(it) }, { "interrupted" })

    private fun draft() = AgentTaskState("虚构样例", TaskKind.DRAFT, time, destination = grant.destination, approvedAt = grant.cloudSince)

    @Test fun stoppedManualSearchIsDistinctFromFailureAndCannotReplay() = runBlocking {
        val running = CompletableDeferred<Unit>()
        val service = TaskBoard(Mutex(), { mailbox }, { mailbox = it; true }, scheduler, { time },
            { grant }, { "test" }, TaskExecutor { Research.decode("ASK_WIKI\nsolar\ncompare", it) }, { "failed" }) { _, authorized ->
            check(authorized())
            running.complete(Unit)
            awaitCancellation()
        }
        val task = draft()
        assertTrue(service.create(task))
        service.run(task.id)
        val pending = mailbox.tasks.single()
        val query = requireNotNull(pending.proposed)
        val request = launch { service.approveSearch(pending, query) }
        withTimeout(5_000) { running.await() }
        request.cancelAndJoin()
        val after = mailbox.tasks.single()
        assertEquals(TaskEvent.SEARCH_CANCELLED, after.timeline.last().event)
        assertEquals(TaskPhase.WAITING, after.phase)
        assertNull(after.proposed)
        assertTrue(after.candidates.isEmpty())
        assertFalse(service.approveSearch(pending, query))
        assertFalse(service.approveSearch(after, query))
        assertEquals(1, mailbox.attempts)
    }

    @Test fun revokeWhileManualRequestWaitsForTheSiteLimit() = runBlocking {
        val queued = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var sent = 0
        val service = TaskBoard(Mutex(), { mailbox }, { mailbox = it; true }, scheduler, { time },
            { grant }, { "test" }, TaskExecutor { Research.decode("ASK_ARXIV\nsolar\ncompare", it) }, { "failed" }) { _, authorized ->
            queued.complete(Unit)
            release.await()
            check(authorized())
            sent++
            emptyList()
        }
        val task = draft()
        assertTrue(service.create(task))
        service.run(task.id)
        val pending = mailbox.tasks.single()
        val result = async { service.approveSearch(pending, requireNotNull(pending.proposed)) }
        withTimeout(5_000) { queued.await() }
        grant = grant.stop()
        release.complete(Unit)
        assertTrue(result.await())
        assertEquals(0, sent)
        assertEquals(TaskEvent.SEARCH_FAILED, mailbox.activities(true).single().event)
        assertFalse(service.approveSearch(pending, requireNotNull(pending.proposed)))
    }

    @Test fun removedProjectCannotSendAnAlreadyQueuedAutomaticRequest() = runBlocking {
        val queued = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var sent = 0
        val service = TaskBoard(Mutex(), { mailbox }, { mailbox = it; true }, scheduler, { time },
            { grant }, { "test" }, TaskExecutor { Research.decode("LOOKUP\ncompare", it) }, { "failed" }) { _, authorized ->
            queued.complete(Unit)
            release.await()
            check(authorized())
            sent++
            emptyList()
        }
        val task = draft().copy(lookup = Lookup("solar", true))
        assertTrue(service.create(task))
        val result = launch { service.run(task.id) }
        withTimeout(5_000) { queued.await() }
        assertTrue(service.remove(mailbox.tasks.single()))
        release.complete(Unit)
        result.join()
        assertEquals(0, sent)
        assertTrue(mailbox.tasks.isEmpty())
        assertTrue(mailbox.messages.isEmpty())
    }

    @Test fun independentRecurringTasksSurviveRestartWithoutCatchupBursts() = runBlocking {
        val first = board()
        val daily = AgentTaskState("one", TaskKind.REMINDER, time, 1)
        val weekly = AgentTaskState("two", TaskKind.CHECKLIST, time, 7)
        assertTrue(first.create(daily))
        assertTrue(first.create(weekly))
        time += 3 * 24 * 60 * LetterPolicy.MINUTE
        val restored = board()
        restored.run(daily.id)
        restored.run(daily.id)
        restored.run(weekly.id)
        assertEquals(2, calls)
        assertEquals(0, mailbox.attempts)
        assertEquals(2, mailbox.messages.size)
        assertTrue(tasks.getValue(daily.id) in (time + 1) until tasks.getValue(weekly.id))
        assertTrue(restored.update(mailbox.tasks.first(), TaskEvent.PAUSED))
        assertEquals(0L, tasks[weekly.id])
    }

    @Test fun noPaidRetryAfterProcessLossOrFailedReservation() = runBlocking {
        val service = board()
        val item = draft()
        assertTrue(service.create(item))
        failStorage = true
        service.run(item.id)
        assertEquals(0, calls)
        failStorage = false
        mailbox = mailbox.copy(tasks = listOf(item.copy(phase = TaskPhase.RUNNING)))
        board().run(item.id)
        assertEquals(TaskPhase.INTERRUPTED, mailbox.tasks.single().phase)
        assertEquals(0, calls)
    }

    @Test fun cloudStepsShareBudgetAndStopAtReview() = runBlocking {
        val service = board()
        val item = draft()
        assertTrue(service.create(item))
        mailbox = mailbox.copy(day = LetterPolicy.day(time), attempts = 3)
        service.run(item.id)
        assertEquals(TaskPhase.BUDGET, mailbox.tasks.single().phase)
        assertEquals(0, calls)
        time = mailbox.tasks.single().due
        respond = { StepResult(TaskPhase.QUEUED, "draft $calls") }
        repeat(3) { service.run(item.id); time += 16 * LetterPolicy.MINUTE }
        assertEquals(3, calls)
        assertEquals(TaskPhase.REVIEW, mailbox.tasks.single().phase)
        assertEquals(1, mailbox.messages.size)
        assertEquals(1, notices)
        service.run(item.id)
        assertEquals(3, calls)
    }

    @Test fun pauseOrRevocationInvalidatesLateOutput() = runBlocking {
        val service = board()
        val item = draft()
        service.create(item)
        respond = {
            assertTrue(service.update(mailbox.tasks.single(), TaskEvent.PAUSED))
            StepResult(TaskPhase.REVIEW, "late")
        }
        service.run(item.id)
        assertTrue(mailbox.messages.isEmpty())
        assertEquals(TaskPhase.PAUSED, mailbox.tasks.single().phase)
        grant = grant.stop()
        assertFalse(service.update(mailbox.tasks.single(), TaskEvent.RESUMED))
    }

    @Test fun userReplyRestartsOnlySelectedGoalAndDeletionClearsAssociatedResults() = runBlocking {
        val service = board()
        val item = draft()
        service.create(item)
        respond = { StepResult(TaskPhase.WAITING, "which format?") }
        service.run(item.id)
        val waiting = mailbox.tasks.single()
        assertTrue(service.update(waiting, TaskEvent.EDITED, "plain text"))
        assertFalse(service.update(waiting, TaskEvent.EDITED, "old"))
        respond = { StepResult(TaskPhase.REVIEW, it.instructions) }
        service.run(item.id)
        assertEquals("plain text", mailbox.tasks.single().output)
        service.remove(mailbox.tasks.single())
        assertTrue(mailbox.messages.isEmpty())
        assertTrue(mailbox.tasks.isEmpty())
    }

    @Test fun spacedFollowUpIsBoundedByTheGrant() = runBlocking {
        val service = board()
        val task = draft().copy(maxSteps = 2, repeatDays = 1)
        assertTrue(service.create(task))
        respond = { StepResult(TaskPhase.QUEUED, "draft $calls") }
        service.run(task.id)
        service.run(task.id)
        assertEquals(1, calls)
        time = mailbox.tasks.single().due
        assertTrue(time - task.scheduled >= 23 * 60 * LetterPolicy.MINUTE)
        service.run(task.id)
        assertEquals(TaskPhase.REVIEW, mailbox.tasks.single().phase)
        assertEquals(listOf("draft 1", "draft 2"), mailbox.tasks.single().versions)
    }

    @Test fun fabricatedCitationStopsBeforeNextCharge() = runBlocking {
        val service = board()
        val task = draft().copy(evidence = listOf(Evidence("Title", "Body")))
        assertTrue(service.create(task))
        respond = { StepResult(TaskPhase.QUEUED, "claim [S2]") }
        service.run(task.id)
        assertEquals(TaskPhase.WAITING, mailbox.tasks.single().phase)
        time += 20 * LetterPolicy.MINUTE
        service.run(task.id)
        assertEquals(1, calls)
    }

    private val wiki = Lookup("太阳能", false)
    private val papers = Lookup("solar energy", true)
    private fun paired(search: suspend (Lookup) -> List<Evidence>) =
        TaskBoard(Mutex(), { mailbox }, { mailbox = it; true }, scheduler, { time },
            { grant }, { "test" }, TaskExecutor {
                if (it.steps == 0) Research.decode("LOOKUP\ncross-check", it)
                else ProjectPlan.decode("REVIEW\ncompared [S2] [S3]", it)
            }, { "no results" }) { query, authorized ->
                check(authorized())
                search(query)
            }

    @Test fun pairedSourcesKeepNumberingAndRequireBothCitationsAfterRestart() = runBlocking {
        val seen = mutableListOf<Lookup>()
        val service = paired { q ->
            seen += q
            assertNull(mailbox.tasks.single().secondLookup)
            (1..3).map { Evidence("title", q.words + it) }
        }
        val task = draft().copy(lookup = wiki, secondLookup = papers, evidence = listOf(Evidence("local", "first")))
        assertTrue(service.create(task))
        service.run(task.id)
        val next = mailbox.tasks.single()
        assertEquals(listOf(wiki, papers), seen)
        assertEquals(listOf(2, 4, 6), next.checks.first().ids)
        assertEquals(listOf(3, 5), next.checks.last().ids)
        assertEquals("first", next.evidence.first().excerpt)
        assertEquals(1, mailbox.attempts)
        assertEquals(TaskPhase.WAITING, next.resultState(StepResult(TaskPhase.REVIEW, "[S2] [S4]")))
        assertTrue(next.request().turns.last().content.contains("arXiv"))
        mailbox = CoreJson.decodeFromString(Mailbox.serializer(), CoreJson.encodeToString(Mailbox.serializer(), mailbox))
        time = next.due
        paired { error("grant spent") }.run(task.id)
        assertEquals(TaskPhase.REVIEW, mailbox.tasks.single().phase)
        assertEquals(2, mailbox.attempts)
    }

    @Test fun partialFailureIsRecordedAndNeverCreditedAsEvidence() = runBlocking {
        val service = paired { q -> if (q == wiki) throw java.io.IOException() else listOf(Evidence("A", "one")) }
        val task = draft().copy(lookup = wiki, secondLookup = papers)
        assertTrue(service.create(task))
        service.run(task.id)
        val next = mailbox.tasks.single()
        assertEquals(TaskPhase.QUEUED, next.phase)
        assertTrue(next.checkContext().contains("Wikipedia 请求失败"))
        assertTrue(next.citationsComplete("[S1]"))
        assertFalse(next.citationsComplete("[S2]"))
    }

    @Test fun revokingBetweenSitesStopsSecondLookupAndDiscardsFirstResult() = runBlocking {
        val service = paired {
            calls++
            grant = grant.copy(cloudSince = 0)
            listOf(Evidence("A", "one"))
        }
        val task = draft().copy(lookup = wiki, secondLookup = papers)
        assertTrue(service.create(task))
        service.run(task.id)
        assertEquals(1, calls)
        assertEquals(TaskPhase.PAUSED, mailbox.tasks.single().phase)
        assertTrue(mailbox.tasks.single().evidence.isEmpty())
    }

    @Test fun invalidExtraGrantCannotRunAndEmptySourcesPause() = runBlocking {
        val service = paired { emptyList() }
        val task = draft().copy(lookup = wiki, secondLookup = papers)
        assertFalse(service.create(task.copy(lookup = null)))
        assertFalse(service.create(task.copy(secondLookup = wiki)))
        assertFalse(service.create(task.copy(secondLookup = Lookup("密码", true))))
        assertFalse(service.create(task.copy(evidence = (1..5).map { Evidence("a", it.toString()) })))
        assertTrue(service.create(task))
        service.run(task.id)
        val next = mailbox.tasks.single()
        assertEquals(2, next.checks.size)
        assertTrue(next.checks.all { it.ids.isEmpty() && !it.failed })
        assertEquals(TaskPhase.WAITING, next.phase)
    }

    @Test fun oldReportsOnlyKeepTheSourceNumbersAvailableAtDelivery() = runBlocking {
        val service = board()
        val task = draft().copy(evidence = listOf(Evidence("a", "first")))
        respond = { StepResult(TaskPhase.REVIEW, "review [S1]") }
        assertTrue(service.create(task))
        service.run(task.id)
        val first = mailbox.messages.single()
        assertEquals(listOf(1), first.citedSources)
        assertTrue(service.update(mailbox.tasks.single(), TaskEvent.EDITED, "compare", grant,
            listOf(Evidence("b", "second"))))
        respond = { StepResult(TaskPhase.REVIEW, "new [S2] vs [S1]") }
        service.run(task.id)
        assertEquals(first, mailbox.messages.first())
        assertEquals(listOf(2, 1), mailbox.messages.last().citedSources)
        val restored = CoreJson.decodeFromString(Mailbox.serializer(),
            CoreJson.encodeToString(Mailbox.serializer(), mailbox)).tasks.single()
        assertEquals(listOf(1), restored.referencesAt(0))
        assertEquals(listOf(2, 1), restored.referencesAt(1))
    }

    @Test fun invalidOldSourceDoesNotBecomeAReferenceAfterAddingMaterials() {
        val old = draft().copy(evidence = listOf(Evidence("A", "first")), phase = TaskPhase.WAITING)
        val bad = StepResult(TaskPhase.REVIEW, "unavailable [S2]")
        val next = old.withProgress(old, bad).copy(evidence = old.evidence + Evidence("B", "second"))
        assertTrue(next.referencesAt(0).isEmpty())
        val legacy = next.copy(versionSourceCounts = emptyList())
        val fresh = legacy.withProgress(legacy, StepResult(TaskPhase.REVIEW, "correct [S1] [S2]"))
        assertTrue(fresh.referencesAt(0).isEmpty())
        assertEquals(listOf(1, 2), fresh.referencesAt(1))
        val history = (1..6).fold(fresh) { last, id ->
            last.withProgress(last, StepResult(TaskPhase.REVIEW, "draft $id [S1] [S2]"))
        }
        assertEquals(5, history.versions.size)
        assertEquals(List(5) { 2 }, history.versionSourceCounts)
        assertTrue(history.referencesAt(5).isEmpty())
    }

    @Test fun revisionWithNewSourcesRequiresFreshSnapshotAndSavesOnlyOnce() = runBlocking {
        val service = board()
        val a = Evidence("A", "first")
        val b = Evidence("B", "second")
        val task = draft().copy(evidence = listOf(a))
        respond = { StepResult(TaskPhase.REVIEW, "report [S1]") }
        assertTrue(service.create(task))
        service.run(task.id)
        val original = mailbox.tasks.single()
        assertFalse(service.update(original, TaskEvent.EDITED, "new", grant, listOf(a)))
        assertFalse(service.update(original, TaskEvent.EDITED, "new", grant.stop(), listOf(b)))
        failStorage = true
        assertFalse(service.update(original, TaskEvent.EDITED, "new", grant, listOf(b)))
        assertEquals(original, mailbox.tasks.single())
        failStorage = false
        assertTrue(service.update(original, TaskEvent.EDITED, "new", grant, listOf(b)))
        assertFalse(service.update(original, TaskEvent.EDITED, "new", grant, listOf(b)))
        assertEquals(listOf(a, b), mailbox.tasks.single().evidence)
        assertEquals(1, mailbox.attempts)
    }

    @Test fun lookupUsesOnlyExactApprovedWordsOnce() = runBlocking {
        val permit = Lookup("solar", false)
        var queries = 0
        val service = TaskBoard(Mutex(), { mailbox }, { mailbox = it; true }, scheduler, { time },
            { grant }, { "test" }, TaskExecutor { Research.decode("LOOKUP\nmodel words", it) }, { "failed" }) { query, authorized ->
                assertTrue(authorized())
                assertEquals(permit, query)
                queries++
                listOf(Evidence("A", "solar energy"))
            }
        val task = draft().copy(lookup = permit)
        assertTrue(service.create(task))
        service.run(task.id)
        val progressed = mailbox.tasks.single()
        assertEquals(TaskPhase.QUEUED, progressed.phase)
        assertEquals(1, progressed.evidence.size)
        assertNull(progressed.lookup)
        assertEquals(permit, progressed.lookupRecord)
        time = progressed.due
        service.run(task.id)
        assertEquals(TaskPhase.WAITING, mailbox.tasks.single().phase)
        assertEquals(1, queries)
        assertEquals(2, mailbox.attempts)
    }

    @Test fun approvalIsBoundToCurrentProjectAndDoesNotPayForContinuation() = runBlocking {
        var searches = 0
        val service = TaskBoard(Mutex(), { mailbox }, { mailbox = it; true }, scheduler, { time },
            { grant }, { "test" }, TaskExecutor { Research.decode("ASK_WIKI\nsolar\nneed references", it) }, { "failed" }) { query, authorized ->
                assertTrue(authorized())
                assertEquals("solar energy", query.words)
                searches++
                listOf(Evidence("A", "solar energy"))
            }
        val task = draft()
        service.create(task)
        service.run(task.id)
        val pending = mailbox.tasks.single()
        assertEquals(0, searches)
        assertEquals(TaskEvent.SEARCH_REQUESTED, mailbox.activities(true).single().event)
        val query = Lookup("solar energy", false)
        assertTrue(service.approveSearch(pending, query))
        assertFalse(service.approveSearch(pending, query))
        assertEquals(1, searches)
        assertEquals(1, mailbox.attempts)
        val review = mailbox.tasks.single()
        assertEquals(TaskPhase.WAITING, review.phase)
        assertTrue(review.evidence.isEmpty())
        assertEquals(1, review.candidates.size)
        assertEquals(TaskEvent.SEARCH_RESULTS, mailbox.activities(true).single().event)
        assertFalse(review.runnable)
        assertTrue(service.update(review, TaskEvent.EDITED, "compare", grant, review.candidates))
        assertEquals(review.candidates, mailbox.tasks.single().evidence)
        assertTrue(mailbox.tasks.single().candidates.isEmpty())
    }

    @Test fun deniedOrStaleSearchNeverRuns() = runBlocking {
        val service = board()
        val task = draft()
        service.create(task)
        respond = { Research.decode("ASK_ARXIV\nsolar\ncompare", it) }
        service.run(task.id)
        val pending = mailbox.tasks.single()
        assertEquals(Lookup("solar", true), pending.proposed)
        assertTrue(service.update(pending, TaskEvent.SEARCH_DECLINED))
        assertFalse(service.approveSearch(pending, pending.proposed!!))
        val stopped = mailbox.tasks.single()
        assertTrue(stopped.declined)
        assertEquals(TaskPhase.PAUSED, stopped.phase)
        assertNull(Research.decode("ASK_WIKI\nsolar\ntry again", stopped).proposed)
        assertNull(Research.decode("ASK_WIKI\n验证码\nwhy", task).proposed)
        assertTrue(mailbox.activities(true).isEmpty())
    }

    @Test fun activityMergesProjectsAndThoughtsWithoutRevivingOldRequests() {
        val review = draft().transition(3, TaskPhase.WAITING, TaskEvent.QUESTION)
            .transition(8, TaskPhase.REVIEW, TaskEvent.READY)
        val done = draft().transition(1, TaskPhase.WAITING, TaskEvent.QUESTION)
            .transition(5, TaskPhase.DONE, TaskEvent.COMPLETED)
        val idea = Thought("", "idea", 6, 0, stage = ThoughtStage.WAITING)
        val box = Mailbox(tasks = listOf(done, review), thoughts = listOf(idea))
        assertEquals(listOf(8L, 6L, 5L, 3L, 1L), box.activities(false).map { it.time })
        assertEquals(listOf(review.id, idea.id), box.activities(true).map { it.id })
        assertEquals(listOf(done.id, done.id), box.copy(tasks = listOf(done), thoughts = emptyList())
            .activities(false).map { it.id })
    }

    @Test fun withdrawnOrChangedApprovalCannotDispatchOrPublish() = runBlocking {
        var searches = 0
        val service = TaskBoard(Mutex(), { mailbox }, { mailbox = it; true }, scheduler, { time },
            { grant }, { "test" }, TaskExecutor { Research.decode("ASK_ARXIV\nsolar\ncompare", it) }, { "failed" }) { _, authorized ->
                assertTrue(authorized())
                searches++
                grant = grant.stop()
                listOf(Evidence("discard", "late"))
            }
        val task = draft()
        service.create(task)
        service.run(task.id)
        val pending = mailbox.tasks.single()
        val query = requireNotNull(pending.proposed)
        assertFalse(service.approveSearch(pending, query.copy(papers = false)))
        assertTrue(service.approveSearch(pending, query))
        assertEquals(1, searches)
        assertEquals(TaskEvent.SEARCH_FAILED, mailbox.activities(true).single().event)
        assertTrue(mailbox.tasks.single().candidates.isEmpty())
        assertFalse(service.approveSearch(pending, query))
    }

    @Test fun oldProjectCannotWriteAgainAfterReview() = runBlocking {
        val service = board()
        val task = draft()
        respond = { StepResult(TaskPhase.REVIEW, "result") }
        service.create(task)
        service.run(task.id)
        val review = mailbox.tasks.single()
        var writes = 0
        assertFalse(service.recordNote(review, true) { false })
        assertTrue(service.recordNote(review, true) { writes++; true })
        assertFalse(service.recordNote(review, true) { writes++; true })
        assertEquals(1, writes)
        assertEquals(TaskEvent.NOTE_REPLACED, mailbox.activities(false).first().event)
    }

    @Test fun projectDeliversPlansAndUserCanRedirectWithoutAnotherCall() = runBlocking {
        val service = board()
        val task = draft()
        assertTrue(service.create(task))
        respond = { ProjectPlan.decode("CONTINUE\nPLAN [\"research\",\"outline\",\"draft\"]\nfirst", it) }
        service.run(task.id)
        val first = mailbox.tasks.single()
        assertEquals(listOf("research"), first.plan.produced)
        assertEquals("first", first.output)
        assertEquals(1, first.reservedSteps)
        assertFalse(service.revisePlan(first, listOf("a", "b", "c")))
        assertTrue(service.revisePlan(first, listOf("compare", "report")))
        assertFalse(service.revisePlan(first, listOf("stale")))
        assertEquals(1, calls)
        val restored = board()
        time = first.due
        var seen = ""
        respond = {
            seen = it.request().turns.last().content
            ProjectPlan.decode("CONTINUE\nsecond", it)
        }
        restored.run(task.id)
        assertTrue(seen.contains("compare") && !seen.contains("outline"))
        assertEquals(listOf("report"), mailbox.tasks.single().plan.remaining)
        time = mailbox.tasks.single().due
        respond = { ProjectPlan.decode("REVIEW\nfinal", it) }
        restored.run(task.id)
        val end = mailbox.tasks.single()
        assertEquals(listOf("research", "compare", "report"), end.plan.produced)
        assertEquals(3, end.reservedSteps)
        assertEquals(TaskPhase.REVIEW, end.phase)
        assertEquals(3, calls)
        assertEquals(1, notices)
    }

    @Test fun interruptedCallDoesNotReopenPaidAllowance() = runBlocking {
        val service = board()
        val item = draft().copy(maxSteps = 1)
        service.create(item)
        respond = { error("offline") }
        service.run(item.id)
        val failed = mailbox.tasks.single()
        assertEquals(1, failed.reservedSteps)
        assertFalse(service.update(failed, TaskEvent.RESUMED))
        assertTrue(service.update(failed, TaskEvent.EDITED, "retry"))
        assertEquals(0, mailbox.tasks.single().reservedSteps)
        assertEquals(1, mailbox.attempts)
    }

    @Test fun clarificationDoesNotOverwriteTheDraft() = runBlocking {
        val service = board()
        val item = draft()
        service.create(item)
        respond = { ProjectPlan.decode("CONTINUE\nPLAN [\"draft\",\"review\"]\nfirst", it) }
        service.run(item.id)
        time = mailbox.tasks.single().due
        respond = { ProjectPlan.decode("ASK\nwhich note?", it) }
        service.run(item.id)
        val waiting = mailbox.tasks.single()
        assertEquals("first", waiting.output)
        assertEquals(listOf("first"), waiting.versions)
        assertEquals("which note?", waiting.plan.question)
        assertEquals("which note?", mailbox.messages.last().text)
    }

    @Test fun invalidPlanCannotExtendWork() {
        val invalid = "CONTINUE\nPLAN [\"a\",\"a\"]\npartial"
        assertEquals(TaskPhase.REVIEW, ProjectPlan.decode(invalid, draft()).state)
        assertEquals(TaskPhase.INTERRUPTED, ProjectPlan.decode("CONTINUE\nPLAN []", draft()).state)
        assertEquals(TaskPhase.REVIEW, ProjectPlan.decode("CONTINUE\nPLAN [\"a\",\"b\"]\nfirst",
            draft().copy(maxSteps = 1)).state)
    }

    @Test fun projectUsesOneApprovedToolAndKeepsDraftThroughClarification() = runBlocking {
        val requests = mutableListOf<String>()
        var queries = 0
        val service = TaskBoard(Mutex(), { mailbox }, { mailbox = it; true }, scheduler, { time },
            { grant }, { "test" }, TaskExecutor { task ->
                requests += task.request().turns.last().content
                val output = when (requests.size) {
                    1 -> "CONTINUE\nPLAN [\"初稿\",\"比较资料\"]\n首版草稿"
                    2 -> "LOOKUP\n缺少依据"
                    3 -> "ASK\n是否需要自己的笔记？"
                    else -> "REVIEW\n公开资料 [S1] 与笔记 [S2] 对照"
                }
                ProjectPlan.decode(output, task)
            }, { "failed" }) { _, authorized ->
                assertTrue(authorized())
                queries++
                listOf(Evidence("Article", "public excerpt"))
            }
        val task = draft().copy(lookup = Lookup("solar", false))
        assertTrue(service.create(task))
        repeat(3) {
            service.run(task.id)
            time += 16 * LetterPolicy.MINUTE
        }
        val waiting = mailbox.tasks.single()
        assertEquals(TaskPhase.WAITING, waiting.phase)
        assertEquals(1, queries)
        assertEquals(3, waiting.reservedSteps)
        assertTrue(requests.last().contains("public excerpt"))
        assertTrue(requests.last().contains("比较资料"))
        assertEquals("首版草稿", waiting.output)
        assertEquals("是否需要自己的笔记？", waiting.plan.question)
        assertTrue(service.update(waiting, TaskEvent.EDITED, "需要", grant, listOf(Evidence("Note", "my selection"))))
        service.run(task.id)
        assertEquals(TaskPhase.BUDGET, mailbox.tasks.single().phase)
        assertEquals(3, requests.size)
        time = mailbox.tasks.single().due
        service.run(task.id)
        assertEquals(TaskPhase.REVIEW, mailbox.tasks.single().phase)
        assertEquals(1, queries)
        assertEquals(4, requests.size)
        assertTrue(requests.last().contains("my selection"))
        assertTrue(requests.last().contains("是否需要自己的笔记？"))
        assertTrue(requests.last().contains("首版草稿"))
    }

    @Test fun legacyDefaultsAndInertUnknownActions() {
        val old = CoreJson.decodeFromString(Mailbox.serializer(), """{"attempts":3}""")
        assertTrue(old.tasks.isEmpty())
        assertFalse(old.paused)
        assertFalse(CoreJson.decodeFromString(LetterAccess.serializer(), """{"limit":8}""").uncapped)
        assertEquals(TaskPhase.REVIEW, DraftProtocol.decode("SEND\nexample", "").state)
        assertEquals(TaskPhase.REVIEW, DraftProtocol.decode("CONTINUE\nsame", "same").state)
        assertEquals(listOf("A", "B"), DraftProtocol.pendingItems("- [ ] A\n[x] C\nA\n✓D\nB"))
    }
}
