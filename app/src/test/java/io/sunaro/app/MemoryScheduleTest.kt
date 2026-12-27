// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.device.*
import io.sunaro.app.core.evolution.DreamRecord
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class MemoryScheduleTest {
    private var config = CoreSettings(dreamingEnabled = true)
    private fun completed() = Result.success(DreamRecord(mode = "LOCAL", summary = "summary"))

    @Test fun preservesPeriodicAndThresholdTriggersAndChecksConsentEveryTime() = runBlocking {
        val seen = mutableListOf<String>()
        val scheduler = MemorySchedule({ config }) { seen += it; completed() }
        assertEquals(ScheduleResult.COMPLETED, scheduler.run(periodic = true))
        assertEquals(ScheduleResult.COMPLETED, scheduler.run(periodic = false))
        val enabled = config
        for (off in listOf(
            enabled.copy(dreamingEnabled = false),
            enabled.copy(access = enabled.access.copy(useMemory = false)),
            enabled.copy(access = enabled.access.copy(sharedPages = emptySet()))
        )) {
            config = off
            assertEquals(ScheduleResult.DISABLED, scheduler.run(periodic = true))
        }
        assertEquals(listOf("periodic", "turn_threshold"), seen)
    }

    @Test fun failuresDoNotPermanentlyBlockDreams() = runBlocking {
        var attempts = 0
        val scheduler = MemorySchedule({ config }) {
            when (++attempts) {
                1 -> error("failed")
                2 -> Result.failure(IllegalStateException())
                else -> completed()
            }
        }
        assertEquals(ScheduleResult.FAILED, scheduler.run(false))
        assertEquals(ScheduleResult.FAILED, scheduler.run(true))
        assertEquals(ScheduleResult.COMPLETED, scheduler.run(false))
    }

    @Test fun simultaneousTriggersAndCancellationReleaseTheGuard() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val scheduler = MemorySchedule({ config }) {
            started.complete(Unit)
            gate.await()
            completed()
        }
        val task = async { scheduler.run(true) }
        withTimeout(2_000) { started.await() }
        assertEquals(ScheduleResult.BUSY, scheduler.run(false))
        task.cancelAndJoin()
        gate.complete(Unit)
        assertEquals(ScheduleResult.COMPLETED, scheduler.run(true))
    }
}
