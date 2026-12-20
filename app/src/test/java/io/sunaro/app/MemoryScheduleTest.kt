// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.DeferralPermission
import io.sunaro.app.core.device.*
import io.sunaro.app.core.evolution.DreamRecord
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MemoryScheduleTest {
    @get:Rule val folder = TemporaryFolder()
    private var config = CoreSettings(dreamingEnabled = true, memoryDeferral = DeferralPermission.ALLOWED)
    private var state = DeviceState(percent = 15)
    private var reads = 0
    private var runs = 0
    private var fail = false

    private fun scheduler() = MemorySchedule(JsonStore(folder.root), { config }, { reads++; state }) {
        runs++
        if (fail) error("private failure")
        Result.success(DreamRecord(mode = "LOCAL", summary = "private summary"))
    }

    @Test fun defersAndRecoversWithoutStoringContent() = runBlocking {
        val scheduler = scheduler()
        assertEquals(ScheduleResult.DEFERRED, scheduler.run(true))
        assertEquals(0, runs)
        state = DeviceState(plugged = true, percent = 15)
        assertEquals(ScheduleResult.COMPLETED, scheduler.run(true, 1))
        assertEquals(1, runs)
        fail = true
        assertEquals(ScheduleResult.FAILED, scheduler.run(false))
        val entries = scheduler().entries.value
        assertEquals(3, entries.size)
        assertTrue(entries.last().reason.contains("电量"))
        assertTrue(entries[1].trigger.contains("重试"))
        assertFalse(folder.root.listFiles()!!.single().readText().contains("private"))
    }

    @Test fun disabledOrDeclinedSkipsSamplingAndLogging() = runBlocking {
        val scheduler = scheduler()
        config = config.copy(dreamingEnabled = false)
        assertEquals(ScheduleResult.DISABLED, scheduler.run(true))
        config = config.copy(dreamingEnabled = true, memoryDeferral = DeferralPermission.DECLINED)
        assertEquals(ScheduleResult.COMPLETED, scheduler.run(false))
        assertEquals(1, runs)
        assertEquals(0, reads)
        assertTrue(scheduler.entries.value.isEmpty())
    }

    @Test fun auditFailureIsVisibleWithoutRetryingCompletedWork() = runBlocking {
        val scheduler = scheduler()
        state = DeviceState(plugged = true)
        val blocker = folder.newFolder("memory_schedule.json.tmp")
        blocker.resolve("occupied").writeText("test")
        assertEquals(ScheduleResult.COMPLETED, scheduler.run(true))
        assertTrue(scheduler.writeFailed.value)
        assertEquals(1, runs)
        assertEquals(1, scheduler.entries.value.size)
        assertTrue(scheduler().entries.value.isEmpty())
        assertTrue(blocker.deleteRecursively())
        state = DeviceState(percent = 10)
        assertEquals(ScheduleResult.DEFERRED, scheduler.run(true))
        assertFalse(scheduler.writeFailed.value)
        assertEquals(1, runs)
        assertEquals(2, scheduler().entries.value.size)
    }

    @Test fun simultaneousTriggersAndClearDoNotReplayOrRestoreHistory() = runBlocking {
        withTimeout(3000L) {
            val start = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val scheduler = MemorySchedule(JsonStore(folder.root), { config }, { DeviceState(plugged = true) }) {
                runs++
                start.complete(Unit)
                finish.await()
                Result.success(DreamRecord(mode = "LOCAL", summary = "done"))
            }
            val active = async { scheduler.run(false) }
            start.await()
            assertEquals(ScheduleResult.BUSY, scheduler.run(true))
            assertTrue(scheduler.clear())
            finish.complete(Unit)
            assertEquals(ScheduleResult.COMPLETED, active.await())
            assertEquals(1, runs)
            assertTrue(scheduler.entries.value.isEmpty())
            assertTrue(scheduler().entries.value.isEmpty())
        }
    }

    @Test fun cancellationReleasesGuardAndRevocationPreventsLateLogging() = runBlocking {
        withTimeout(3000L) {
            val start = CompletableDeferred<Unit>()
            val scheduler = MemorySchedule(JsonStore(folder.root), { config }, { DeviceState(plugged = true) }) {
                runs++
                if (runs == 1) {
                    start.complete(Unit)
                    kotlinx.coroutines.awaitCancellation()
                }
                config = config.copy(memoryDeferral = DeferralPermission.DECLINED)
                Result.success(DreamRecord(mode = "LOCAL", summary = "done"))
            }
            val active = async { scheduler.run(true) }
            start.await()
            active.cancelAndJoin()
            assertTrue(active.isCancelled)
            assertEquals(ScheduleResult.COMPLETED, scheduler.run(false))
            assertEquals(2, runs)
            assertTrue(scheduler.entries.value.isEmpty())
        }
    }

    @Test fun capsHistoryAndClearsAcrossRestarts() = runBlocking {
        val scheduler = scheduler()
        repeat(14) { scheduler.run(false) }
        assertEquals(12, scheduler().entries.value.size)
        assertTrue(scheduler.clear())
        assertTrue(scheduler().entries.value.isEmpty())
    }
}
