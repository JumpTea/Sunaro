// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.MimicBrain
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.sync.SyncKind
import io.sunaro.app.core.sync.SyncRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class ReminderRecoveryRegressionTest {
    @get:Rule val temp = TemporaryFolder()
    private val morning = LocalDateTime.of(2026, 12, 14, 10, 0).atZone(ZoneId.systemDefault())
    private var now = morning.toInstant().toEpochMilli()
    private val reminder = AgentTaskState("核对排期", TaskKind.REMINDER, now + 10 * LetterPolicy.MINUTE, id = "review")
    private data class Wake(val id: String, val due: Long, val replace: Boolean)
    private val wakes = mutableListOf<Wake>()
    private var notices = 0
    private val delivery = object : MailDelivery {
        override fun schedule(time: Long) = Unit
        override fun dismiss() = Unit
        override fun notifyUser() { notices++ }
        override fun task(id: String, at: Long, cloud: Boolean, replace: Boolean) {
            if (at <= 0) return
            assertFalse("Local reminders must not request the cloud battery/network gate", cloud)
            wakes += Wake(id, at, replace)
        }
    }

    private fun CoroutineScope.open(notify: Boolean? = null): LetterBox {
        val store = JsonStore(temp.root)
        val settings = CoreSettingsRepository(store)
        if (notify != null) assertTrue(settings.update { it.copy(letters = it.letters.copy(notify = notify)) })
        return LetterBox(delivery, { "fixture" }, { emptyArray() }, settings, store,
            BrainRouter(MimicBrain(), MimicBrain()), SessionRepository(store), this, clock = { now })
    }

    @Test fun deletedLocalWorkCannotDeliverAnOfflineCopyImportedUnderTheSameId() = runBlocking {
        val box = open(notify = true)
        assertTrue(box.tasks.create(reminder))
        val original = box.state.value.tasks.single()
        val remote = SyncRecord(original.id, SyncKind.TASK_BOARD,
            requireNotNull(TaskContinuityReconciler.toSyncPayload(original, "tablet")),
            lamport = 1, updatedAt = now, deviceId = "tablet")
        assertTrue(box.tasks.remove(original))
        wakes.clear()
        assertEquals(1, box.tasks.reconcileFromSync(listOf(remote), "phone").importedNewCount)
        val imported = box.state.value
        assertTrue(imported.tasks.single().offline)

        now = original.due + LetterPolicy.MINUTE
        val restarted = open()
        repeat(2) { restarted.tasks.run(original.id) }
        assertEquals(imported, restarted.state.value)
        assertTrue(wakes.isEmpty())
        assertEquals(0, notices)
    }

    @Test fun rescheduledLocalReminderSurvivesDelayedWakeAndRetryWithoutDuplicateDelivery() = runBlocking {
        val box = open(notify = true)
        assertTrue(box.tasks.create(reminder))
        val later = reminder.due + 60 * LetterPolicy.MINUTE
        assertTrue(box.tasks.rescheduleMeetingReminder(box.state.value.tasks.single(), later))
        assertEquals(Wake(reminder.id, later, true), wakes.last())
        wakes.clear()
        now = reminder.due
        val restarted = open()
        restarted.tasks.restore()
        assertEquals(listOf(Wake(reminder.id, later, false)), wakes)
        restarted.tasks.run(reminder.id)
        assertEquals(box.state.value, restarted.state.value)
        assertEquals(0, notices)

        // Model a deferred worker by withholding its callback until well past the new due time.
        now = later + 90 * LetterPolicy.MINUTE
        restarted.tasks.run(reminder.id)
        wakes.clear()
        val retry = open()
        retry.tasks.run(reminder.id)
        val saved = retry.state.value
        assertEquals(TaskPhase.DONE, saved.tasks.single().phase)
        assertEquals(listOf(Letter(reminder.goal, now, taskId = reminder.id)), saved.messages.visibleReceipts())
        assertEquals(1, notices)
        assertTrue(wakes.isEmpty())
    }

    @Test fun pauseCycleInvalidatesCapturedPermissionEvenWhenOnlyTheFinalFrameIsObserved() = runBlocking {
        val box = open()
        assertFalse(box.canAct(box.state.value.pauseRevision))
        box.tasks.restore()
        val before = box.state.value.pauseRevision
        assertTrue(box.canAct(before))
        assertTrue(box.tasks.create(reminder))
        assertTrue(box.canAct(before))
        box.pause(true).join()
        assertFalse(box.canAct(box.state.value.pauseRevision))
        box.pause(false).join()
        val after = box.state.value.pauseRevision
        assertFalse(box.canAct(before))
        assertEquals(before + 2, after)
        assertTrue(box.canAct(after))
        box.pause(false).join()
        assertTrue(box.canAct(after))
        val restarted = open()
        restarted.tasks.restore()
        assertEquals(0L, restarted.state.value.pauseRevision)
    }

    @Test fun explicitReminderSurvivesGlobalPauseAndRestartWithoutRestartingNim() = runBlocking {
        val box = open(notify = true)
        assertTrue(box.tasks.create(reminder))
        box.pause(true).join()
        assertTrue(box.state.value.paused)
        assertFalse(box.tasks.create(reminder.copy(id = "new")))
        wakes.clear()
        val restarted = open()
        restarted.tasks.restore()
        assertEquals(listOf(Wake(reminder.id, reminder.due, false)), wakes)
        now = reminder.due
        repeat(2) { restarted.tasks.run(reminder.id) }
        val after = open()
        after.tasks.run(reminder.id)
        assertTrue(after.state.value.paused)
        assertEquals(TaskPhase.DONE, after.state.value.tasks.single().phase)
        assertEquals(reminder.id, after.state.value.messages.single().taskId)
        assertEquals(1, notices)
        assertEquals(0, after.state.value.attempts)
        assertFalse(reminder.copy(handled = true).alarmReminder)
        assertFalse(reminder.copy(offline = true).alarmReminder)
        assertFalse(reminder.copy(due = 0).alarmReminder)
        assertFalse(reminder.copy(phase = TaskPhase.PAUSED).alarmReminder)
    }

    @Test fun pausedReminderDuringQuietHoursRecordsOnceWithoutMorningReplay() = runBlocking {
        val due = morning.withHour(23).toInstant().toEpochMilli()
        val box = open(notify = true)
        assertTrue(box.tasks.create(reminder.copy(due = due, scheduled = due)))
        box.pause(true).join()
        now = due
        val restarted = open()
        restarted.tasks.run(reminder.id)
        val saved = restarted.state.value
        assertTrue(saved.paused)
        assertEquals(TaskPhase.DONE, saved.tasks.single().phase)
        assertEquals(Letter(reminder.goal, due, taskId = reminder.id), saved.messages.single())
        assertEquals(0, notices)
        now = morning.plusDays(1).toInstant().toEpochMilli()
        val retry = open()
        retry.tasks.run(reminder.id)
        assertEquals(saved, retry.state.value)
        assertEquals(0, notices)
    }

    @Test fun completedCancelledAndPausedRemindersStaySilentOnLateDelivery() = runBlocking {
        val box = open(notify = true)
        val paused = reminder.copy(id = "paused")
        val cancelled = reminder.copy(id = "cancelled")
        for (task in listOf(reminder, paused, cancelled)) assertTrue(box.tasks.create(task))
        fun saved(id: String) = box.state.value.tasks.single { it.id == id }
        assertTrue(box.tasks.update(saved(reminder.id), TaskEvent.COMPLETED))
        assertTrue(box.tasks.update(saved(paused.id), TaskEvent.PAUSED))
        assertTrue(box.tasks.cancelMeetingReminder(saved(cancelled.id)))
        wakes.clear()
        now = reminder.due + LetterPolicy.MINUTE
        val restarted = open()
        for (task in box.state.value.tasks) restarted.tasks.run(task.id)
        assertEquals(box.state.value, restarted.state.value)
        assertTrue(wakes.isEmpty())
        assertEquals(0, notices)
    }

    @Test fun revokingNotificationsKeepsTheLocalReportButReenablingCannotReplayIt() = runBlocking {
        assertTrue(open(notify = true).tasks.create(reminder))
        now = reminder.due
        val muted = open(notify = false)
        muted.tasks.run(reminder.id)
        assertEquals(reminder.id, muted.state.value.messages.single().taskId)
        val restored = open(notify = true)
        restored.tasks.run(reminder.id)
        assertEquals(muted.state.value, restored.state.value)
        assertEquals(0, notices)
    }

    @Test fun changingZonesPreservesTheInstantAndUsesQuietHoursAtDelivery() = runBlocking {
        val arrival = morning.withHour(23).withMinute(30)
        val due = arrival.toInstant().toEpochMilli()
        // Draft at 11:30 in a zone twelve hours away without changing the JVM's default zone.
        val offset = arrival.offset.totalSeconds
        val origin = ZoneOffset.ofTotalSeconds(offset + (if (offset < 0) 12 else -12) * 3600)
        now = due - 60 * LetterPolicy.MINUTE
        val draft = requireNotNull(NimErrand.from("今天11:30提醒我取书", now, origin))
        assertTrue(open(notify = true).tasks.createErrand(draft))
        wakes.clear()
        val restarted = open()
        restarted.tasks.restore()
        val id = restarted.state.value.tasks.single().id
        assertEquals(listOf(Wake(id, due, false)), wakes)
        now = due
        restarted.tasks.run(id)
        assertEquals(due, restarted.state.value.tasks.single().latestReportAt)
        now = morning.plusDays(1).toInstant().toEpochMilli()
        val retry = open()
        retry.tasks.run(id)
        assertEquals(restarted.state.value, retry.state.value)
        assertEquals(0, notices)
    }
}
