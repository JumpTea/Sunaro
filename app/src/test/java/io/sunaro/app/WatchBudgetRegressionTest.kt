// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime
import java.time.ZoneId

class WatchBudgetRegressionTest {
    @get:Rule val temp = TemporaryFolder()

    private class Fixture(private val store: JsonStore, private val scope: CoroutineScope) :
        BrainProvider, MailDelivery {
        private val settings = CoreSettingsRepository(store)
        private val config = BrainConfig("https://offline.invalid", "fixture")
        val start = LocalDateTime.of(2026, 12, 14, 9, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        var now = start
        val tomorrow = LetterPolicy.day(start) + 1
        val grant = LetterAccess(since = start, cloudSince = start, destination = LetterTarget.api(config)!!.id)
        var sent = 0
        var wake = 0L
        var during: suspend () -> Unit = {}

        fun open(mail: Mailbox, access: LetterAccess): LetterBox {
            check(settings.update { it.copy(brain = config) })
            check(settings.update { it.copy(letters = access) })
            check(store.write("letters", Mailbox.serializer(), mail))
            return LetterBox(this, { "offline" }, { arrayOf("fixture") }, settings, store,
                BrainRouter(this, MimicBrain()), SessionRepository(store), scope) { now }
        }

        override val mode = BrainMode.CLOUD
        override fun isReady() = true
        override fun stream(request: BrainRequest) = flow {
            sent++
            during()
            emit(BrainChunk.Token(if (settings.current().letters.reflects) "IDEA\n先练一段" else "REVIEW\n报告"))
            emit(BrainChunk.Done)
        }
        override fun schedule(time: Long) { wake = time }
        override fun dismiss() = Unit
        override fun notifyUser() = Unit
    }

    @Test fun reflectionWaitsForRecordedDayThenUsesOnlyRemainingSlot() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            val access = grant.copy(reflectSince = start)
            val pending = Reflection.add(Mailbox(day = tomorrow, attempts = 2), "计划练琴", "", start, access)
            now = Reflection.wake(pending, now)
            val box = open(pending, access)
            box.deliver()
            assertEquals(0, sent)
            assertEquals(pending, box.state.value)
            assertEquals(tomorrow, LetterPolicy.day(wake))
            now = wake
            box.deliver()
            assertEquals(1, sent)
            assertEquals(ThoughtStage.SHARED, box.state.value.thoughts.single().stage)
            assertEquals(tomorrow, box.state.value.day)
            assertEquals(3, box.state.value.attempts)
        }
    }

    @Test fun localOnlyDeliveryPreservesFutureCloudCharges() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            val access = grant.offline()
            val pending = LetterPolicy.queue(Mailbox(day = tomorrow, attempts = 3), "计划练琴", "", start, access)
            now = pending.due
            val box = open(pending, access)
            box.deliver()
            val result = box.state.value
            assertEquals("offline", result.messages.single().text)
            assertEquals(now, result.lastAttempt)
            assertEquals(tomorrow, result.day)
            assertEquals(3, result.attempts)
            assertEquals(0, sent)
        }
    }

    @Test fun duplicateResumeDuringRequestDoesNotInterruptAnAlreadyResumedProject() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            val box = open(Mailbox(paused = true), grant)
            box.pause(false).join()
            val draft = AgentTaskState("整理资料", TaskKind.DRAFT, start,
                destination = grant.destination, approvedAt = grant.cloudSince)
            assertTrue(box.tasks.create(draft))
            during = { box.pause(false).join() }
            box.tasks.run(draft.id)
            val result = box.state.value
            assertEquals(TaskPhase.REVIEW, result.tasks.single().phase)
            assertEquals("报告", result.tasks.single().output)
            assertEquals(1, result.attempts)
            assertEquals(1, sent)
        }
    }
}
