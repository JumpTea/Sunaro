// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.device

import java.util.concurrent.atomic.AtomicBoolean
import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.evolution.DreamRecord
import kotlinx.coroutines.CancellationException

internal enum class ScheduleResult { DISABLED, BUSY, COMPLETED, FAILED }

internal class MemorySchedule(
    private val settings: () -> CoreSettings,
    private val dream: suspend (String) -> Result<DreamRecord>
) {
    private val running = AtomicBoolean()

    suspend fun run(periodic: Boolean): ScheduleResult {
        if (!running.compareAndSet(false, true)) return ScheduleResult.BUSY
        try {
            val current = settings()
            if (!current.dreamingEnabled || !current.access.useMemory || current.access.sharedPages.isEmpty()) {
                return ScheduleResult.DISABLED
            }
            dream(if (periodic) "periodic" else "turn_threshold").getOrThrow()
            return ScheduleResult.COMPLETED
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return ScheduleResult.FAILED
        } finally {
            running.set(false)
        }
    }
}
