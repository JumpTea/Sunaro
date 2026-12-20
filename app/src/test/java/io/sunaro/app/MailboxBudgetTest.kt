// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList

class MailboxBudgetTest {
    @get:Rule val temp = TemporaryFolder()

    private class Fixture(private val store: JsonStore, private val scope: CoroutineScope, reflect: Boolean) :
        BrainProvider, MailDelivery {
        private val sessions = SessionRepository(store)
        private val config = BrainConfig("https://offline.invalid", "fixture")
        private val start = LocalDateTime.of(2026, 12, 10, 10, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val settings = CoreSettingsRepository(store)
        val access = LetterAccess(since = start, cloudSince = start, notify = true, limit = 1,
            reflectSince = if (reflect) start else 0, destination = LetterTarget.api(config)!!.id)
        val requests = CopyOnWriteArrayList<BrainRequest>()
        val searches = CopyOnWriteArrayList<Lookup>()
        private val started = CompletableDeferred<Unit>()
        private val reply = CompletableDeferred<String>()
        var nextReply = "REVIEW\n项目报告"
        var notices = 0
        var wake = 0L
        var time: Long
        val box: LetterBox

        init {
            check(settings.update { it.copy(brain = config) })
            check(settings.update { it.copy(letters = access) })
            val pending = if (reflect) Reflection.add(Mailbox(), "我打算练琴", "", start, access)
                else LetterPolicy.queue(Mailbox(), "我打算练琴", "", start, access)
            check(store.write("letters", Mailbox.serializer(), pending))
            time = if (reflect) Reflection.wake(pending, start) else pending.due
            box = open()
        }

        fun open(data: JsonStore = store) = LetterBox(this, { "fixture" }, { arrayOf("fixture") }, settings, data,
            BrainRouter(this, MimicBrain()), sessions, scope,
            search = { query, _ -> searches.add(query); emptyList() }) { time }

        fun saved() = store.readOrDefault("letters", Mailbox.serializer()) { error("missing reservation") }

        suspend fun create(): String {
            val task = AgentTaskState("整理书架", TaskKind.DRAFT, time, destination = access.destination,
                approvedAt = access.cloudSince, maxSteps = 1)
            assertTrue(box.tasks.create(task))
            return task.id
        }

        // Hold the first model response until the other operation has finished reserving its work.
        suspend fun duringRequest(answer: String, run: suspend () -> Unit, check: suspend () -> Unit) =
            coroutineScope {
                val pending = async { run() }
                started.await()
                try {
                    check()
                } finally {
                    reply.complete(answer)
                }
                pending.await()
            }

        override val mode = BrainMode.CLOUD
        override fun isReady() = true
        override fun stream(request: BrainRequest) = flow {
            requests.add(request)
            val answer = if (started.complete(Unit)) reply.await() else nextReply
            emit(BrainChunk.Token(answer))
            emit(BrainChunk.Done)
        }
        override fun schedule(time: Long) { wake = time }
        override fun dismiss() = Unit
        override fun notifyUser() { notices++ }
    }

    private fun exercise(reflect: Boolean = false, test: suspend Fixture.() -> Unit) = runBlocking {
        withTimeout(10_000) { Fixture(JsonStore(temp.root), this, reflect).test() }
    }

    @Test fun proactiveReservationDefersTheProjectAcrossRestartWithoutSpendingAStep() = exercise {
        val id = create()
        duringRequest("每天练习十分钟", { box.deliver() }) {
            assertEquals(1, saved().attempts)
            box.tasks.run(id)
            val deferred = saved().tasks.single()
            assertEquals(TaskPhase.BUDGET, deferred.phase)
            assertEquals(0, deferred.reservedSteps)
            assertEquals(LetterPolicy.day(time) + 1, LetterPolicy.day(deferred.due))
            assertEquals(1, requests.size)
        }
        val reopened = open()
        reopened.tasks.restore()
        reopened.deliver()
        reopened.tasks.run(id)
        assertEquals(1, requests.size)
        time = reopened.state.value.tasks.single().due
        reopened.tasks.run(id)
        reopened.tasks.run(id)
        assertEquals(2, requests.size)
        assertTrue(requests.last().turns.none { "每天练习十分钟" in it.content || "练琴" in it.content })
        val final = saved()
        assertEquals(1, final.attempts)
        assertEquals(LetterPolicy.day(time), final.day)
        assertEquals(TaskPhase.REVIEW, final.tasks.single().phase)
        assertEquals(1, final.tasks.single().reservedSteps)
        assertEquals(listOf("每天练习十分钟", "项目报告"), final.messages.map { it.text })
    }

    @Test fun projectReservationBlocksOrdinaryFollowUpButLocalReminderStillRuns() = exercise {
        val id = create()
        duringRequest("REVIEW\n项目报告", { box.tasks.run(id) }) {
            assertEquals(1, saved().attempts)
            box.deliver()
            assertEquals(1, requests.size)
            assertTrue(saved().messages.isEmpty())
            assertEquals("我打算练琴", saved().excerpt)
            assertEquals(LetterPolicy.day(time) + 1, LetterPolicy.day(wake))
            assertEquals(0L, saved().lastAttempt)
        }
        val reminder = AgentTaskState("整理清单", TaskKind.REMINDER, time)
        assertTrue(box.tasks.create(reminder))
        box.tasks.run(reminder.id)
        assertEquals(1, requests.size)
        assertEquals(1, saved().attempts)
        assertEquals(TaskPhase.DONE, saved().tasks.single { it.id == reminder.id }.phase)
        assertEquals(listOf(id, reminder.id), saved().messages.map { it.taskId })
        val reopened = open()
        val tomorrow = wake
        time = tomorrow - 60 * LetterPolicy.MINUTE
        reopened.deliver()
        assertEquals(tomorrow, wake)
        assertEquals(1, requests.size)
        time = tomorrow
        nextReply = "先练一段和弦"
        reopened.deliver()
        reopened.deliver()
        assertEquals(2, requests.size)
        assertTrue("练琴" in requests.last().turns.last().content)
        assertFalse("项目报告" in requests.last().turns.last().content)
        assertEquals(1, saved().attempts)
        assertEquals(LetterPolicy.day(time), saved().day)
        assertEquals("先练一段和弦", saved().messages.last().text)
        assertEquals(0L, saved().due)
    }

    @Test fun concurrentProjectConsumesFinalSlotWithoutAnExtraSixHourWake() = exercise {
        assertTrue(settings.update { it.copy(letters = access.copy(limit = 2)) })
        val id = create()
        duringRequest("练一段和弦", { box.deliver() }) { box.tasks.run(id) }
        assertEquals(2, requests.size)
        assertEquals(2, saved().attempts)
        assertEquals(0L, saved().due)
        assertEquals(0L, wake)
    }

    @Test fun deferredClueCannotCrossNewConsentOrOutliveItsThirtySixHours() = exercise {
        val id = create()
        duringRequest("REVIEW\n项目报告", { box.tasks.run(id) }) { box.deliver() }
        val pending = saved()
        val tomorrow = wake
        assertTrue(tomorrow > time)
        assertEquals(time, LetterPolicy.nextDelivery(pending, time, access.copy(limit = 2)))
        val blockedAgain = pending.copy(day = LetterPolicy.day(tomorrow))
        assertEquals(0L, LetterPolicy.nextDelivery(blockedAgain, tomorrow, access))
        assertTrue(settings.update { it.copy(letters = access.copy(cloudSince = time)) })
        time = tomorrow
        open().deliver()
        assertEquals(0L, saved().due)
        assertEquals(1, requests.size)
        assertEquals(pending.day, saved().day)
    }

    @Test fun reflectionCanResumeNextDayAfterAProjectTakesTheLastSlot() = exercise(reflect = true) {
        val id = create()
        duringRequest("REVIEW\n项目报告", { box.tasks.run(id) }) {
            box.deliver()
            assertEquals(1, requests.size)
            assertEquals(ThoughtStage.OPEN, saved().thoughts.single().stage)
            assertEquals(LetterPolicy.day(time) + 1, LetterPolicy.day(wake))
        }
        val reopened = open()
        reopened.tasks.restore()
        reopened.deliver()
        assertEquals(1, requests.size)
        time = wake
        nextReply = "IDEA\n先挑一段和弦"
        reopened.deliver()
        reopened.deliver()
        assertEquals(2, requests.size)
        assertTrue(requests.last().turns.last().content.contains("练琴"))
        assertTrue(requests.last().turns.none { "项目报告" in it.content || "整理书架" in it.content })
        assertEquals(1, saved().attempts)
        assertEquals(ThoughtStage.SHARED, saved().thoughts.single().stage)
        assertEquals(listOf("项目报告", "先挑一段和弦"), saved().messages.map { it.text })
    }

    @Test fun clearWhileReflectingDropsLateMailAndRetainsTheReservationAfterRestart() = exercise(reflect = true) {
        duringRequest("IDEA\n旧回复", { box.deliver() }) {
            val running = saved()
            assertEquals(ThoughtStage.CONSIDERING, running.thoughts.single().stage)
            box.clear().join()
            assertEquals(Mailbox(day = LetterPolicy.day(time), attempts = 1, lastAttempt = time), saved())
            create()
        }
        val reopened = open()
        reopened.tasks.restore()
        reopened.deliver()
        reopened.tasks.run(saved().tasks.single().id)
        assertEquals(TaskPhase.BUDGET, saved().tasks.single().phase)
        assertTrue(saved().messages.isEmpty())
        assertTrue(saved().thoughts.isEmpty())
        assertEquals(0, notices)
        assertEquals(1, requests.size)
    }

    @Test fun globalPauseInvalidatesBothLookupsBeforeALateReplyWithoutRefundingTheStep() = exercise {
        val active = AgentTaskState("比较观星位置", TaskKind.DRAFT, time, destination = access.destination,
            approvedAt = access.cloudSince, maxSteps = 2, lookup = Lookup("光污染", false),
            secondLookup = Lookup("sky brightness", true))
        val queued = active.copy(id = "later", scheduled = time + 100_000, due = time + 100_000)
        assertTrue(box.tasks.create(queued))
        assertTrue(box.tasks.create(active))
        val waiting = saved().tasks.single { it.id == queued.id }
        fun project() = saved().tasks.single { it.id == active.id }
        duringRequest("LOOKUP\n需要对照两份资料", { box.tasks.run(active.id) }) {
            val running = project()
            assertEquals(TaskPhase.RUNNING, running.phase)
            assertEquals(active.lookup, running.lookup)
            assertEquals(active.secondLookup, running.secondLookup)
            box.pause(true).join()
            val stopped = project()
            assertTrue(saved().paused)
            assertEquals(TaskPhase.INTERRUPTED, stopped.phase)
            assertNull(stopped.lookup)
            assertNull(stopped.secondLookup)
            assertEquals(1, stopped.reservedSteps)
            assertEquals(running.timeline, stopped.timeline.dropLast(1))
            assertEquals(TaskEvent.FAILED, stopped.timeline.last().event)
            assertEquals(1, saved().attempts)
            // Resume in this process before the former model response is released.
            box.pause(false).join()
            assertFalse(saved().paused)
            assertEquals(stopped, project())
            assertEquals(waiting, saved().tasks.single { it.id == queued.id })
        }
        box.tasks.run(active.id)
        assertEquals(TaskPhase.INTERRUPTED, project().phase)
        assertNull(project().lookupRecord)
        assertTrue(saved().messages.isEmpty())
        assertTrue(searches.isEmpty())
        assertEquals(1, requests.size)
        assertEquals(0, notices)
        assertTrue(box.tasks.update(project(), TaskEvent.RESUMED))
        box.tasks.run(active.id)
        assertEquals(TaskPhase.BUDGET, project().phase)
        assertEquals(1, project().reservedSteps)
        assertEquals(1, saved().attempts)
        assertEquals(1, requests.size)
        time = project().due
        box.tasks.run(active.id)
        assertEquals(TaskPhase.REVIEW, project().phase)
        assertEquals(2, project().reservedSteps)
        assertEquals(1, saved().attempts)
        assertEquals(2, requests.size)
        assertTrue(requests.last().turns.none { "sky brightness" in it.content })
        assertTrue(searches.isEmpty())
    }

    @Test fun manualReplyDuringPausedProjectIsSeparateAndCannotRestartFollowUps() = exercise {
        val id = create()
        nextReply = "手动回复"
        duringRequest("REVIEW\n迟到的报告", { box.tasks.run(id) }) {
            box.pause(true).join()
            assertEquals(TaskPhase.INTERRUPTED, saved().tasks.single().phase)
            box.send("我打算练习画画")
            box.busy.first { !it }
            assertEquals(2, requests.size)
            assertTrue(requests.last().turns.none { "整理书架" in it.content || "练琴" in it.content })
        }
        val reopened = open()
        reopened.tasks.restore()
        reopened.pause(false).join()
        reopened.deliver()
        reopened.tasks.run(id)
        val final = saved()
        assertEquals(listOf("我打算练习画画", "手动回复"), final.messages.map { it.text })
        assertEquals(1, final.attempts)
        assertEquals(0L, final.due)
        assertEquals(0, notices)
        assertEquals(2, requests.size)
    }

    @Test fun reauthorizingTheSameServiceDropsInFlightProjectAndDoesNotResetQuota() = exercise {
        val id = create()
        duringRequest("REVIEW\n迟到的报告", { box.tasks.run(id) }) {
            assertTrue(settings.update { it.copy(letters = access.offline()) })
            assertTrue(settings.update { it.copy(letters = access.copy(cloudSince = time)) })
        }
        val reopened = open()
        reopened.tasks.restore()
        val paused = saved().tasks.single()
        assertEquals(TaskPhase.PAUSED, paused.phase)
        assertFalse(reopened.tasks.update(paused, TaskEvent.EDITED, "重新整理", access))
        assertTrue(reopened.tasks.update(paused, TaskEvent.EDITED, "重新整理", settings.current().letters))
        reopened.tasks.run(id)
        assertEquals(TaskPhase.BUDGET, saved().tasks.single().phase)
        assertEquals(1, saved().attempts)
        assertTrue(saved().messages.isEmpty())
        assertEquals(0, notices)
        assertEquals(1, requests.size)
    }

    @Test fun restoringTheOnDiskReservationNeverRetriesAnUnfinishedProjectOrSpendsItAgain() = exercise {
        val id = create()
        val snapshot = JsonStore(temp.newFolder("interrupted"))
        duringRequest("REVIEW\n迟到的报告", { box.tasks.run(id) }) {
            val running = saved()
            assertEquals(TaskPhase.RUNNING, running.tasks.single().phase)
            assertTrue(snapshot.write("letters", Mailbox.serializer(), running))
            box.clear().join()
        }
        val reopened = open(snapshot)
        reopened.tasks.restore()
        reopened.tasks.run(id)
        reopened.deliver()
        val restored = reopened.state.value
        assertEquals(TaskPhase.INTERRUPTED, restored.tasks.single().phase)
        assertEquals(1, restored.tasks.single().reservedSteps)
        assertEquals(1, restored.attempts)
        assertTrue(restored.messages.isEmpty())
        assertTrue(saved().tasks.isEmpty())
        assertTrue(saved().messages.isEmpty())
        assertEquals(0, notices)
        assertEquals(1, requests.size)
    }

    @Test fun changingConsentWhileReplyingKeepsOnlyTheUserMessageAndNoScheduledFollowUp() = exercise {
        duringRequest("迟到的回复", {
            box.send("我打算练习画画")
            box.busy.first { !it }
        }) {
            box.send("误触的第二次发送")
            assertTrue(settings.update { it.copy(letters = access.offline()) })
            assertTrue(settings.update { it.copy(letters = access.copy(cloudSince = time + 1)) })
        }
        val reopened = open()
        reopened.tasks.restore()
        reopened.deliver()
        val final = reopened.state.value
        assertTrue(final.messages.single().mine)
        assertEquals("我打算练习画画", final.messages.single().text)
        assertEquals(0, final.attempts)
        assertEquals(0L, final.due)
        assertEquals(0, notices)
        assertEquals(1, requests.size)
    }
}
