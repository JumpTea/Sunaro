// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.device

import java.util.concurrent.atomic.AtomicBoolean
import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.DeferralPermission
import io.sunaro.app.core.evolution.DreamRecord
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable
internal data class ScheduleEntry(
    val time: Long,
    val trigger: String,
    val outcome: String,
    val reason: String
)

internal enum class ScheduleResult { DISABLED, BUSY, DEFERRED, COMPLETED, FAILED }

internal class MemorySchedule(
    private val store: JsonStore,
    private val settings: () -> CoreSettings,
    private val sample: () -> DeviceState,
    private val dream: suspend (String) -> Result<DreamRecord>
) {
    private val key = "memory_schedule"
    private val serializer = ListSerializer(ScheduleEntry.serializer())
    private val history = MutableStateFlow(store.readOrDefault(key, serializer) { emptyList() }.take(12))
    val entries = history.asStateFlow()
    private val running = AtomicBoolean()
    private val unsaved = MutableStateFlow(false)
    val writeFailed = unsaved.asStateFlow()
    private var generation = 0L

    suspend fun clear(): Boolean = withContext(Dispatchers.IO) {
        synchronized(history) {
            if (!store.delete(key)) return@synchronized false
            generation++
            history.value = emptyList()
            unsaved.value = false
            true
        }
    }

    private suspend fun record(startGeneration: Long, entry: ScheduleEntry) = withContext(Dispatchers.IO) {
        synchronized(history) {
            if (generation != startGeneration || settings().memoryDeferral != DeferralPermission.ALLOWED) return@synchronized
            history.value = (listOf(entry) + history.value).take(12)
            // A failed audit write must never cause the completed job to run twice.
            unsaved.value = !runCatching { store.write(key, serializer, history.value) }.getOrDefault(false)
        }
    }

    suspend fun run(periodic: Boolean, attempt: Int = 0): ScheduleResult {
        if (!running.compareAndSet(false, true)) return ScheduleResult.BUSY
        return try {
            runOnce(periodic, attempt)
        } finally {
            running.set(false)
        }
    }

    private suspend fun runOnce(periodic: Boolean, attempt: Int): ScheduleResult {
        val startGeneration = synchronized(history) { generation }
        val current = settings()
        if (!current.dreamingEnabled || !current.access.useMemory || current.access.sharedPages.isEmpty()) return ScheduleResult.DISABLED
        val allowed = current.memoryDeferral == DeferralPermission.ALLOWED
        val trigger = when {
            !periodic -> "对话累积"
            attempt > 0 -> "定时重试 $attempt"
            else -> "定时触发"
        }
        val next = if (periodic && attempt < 2) "稍后重试" else "下次触发再检查"
        val state by lazy(sample)
        if (shouldDeferMemory(current.memoryDeferral) { state }) {
            record(startGeneration, ScheduleEntry(System.currentTimeMillis(), trigger, "暂缓 · $next", state.reasons.joinToString("、")))
            return ScheduleResult.DEFERRED
        }
        val result = try {
            dream(if (periodic) "periodic" else "turn_threshold")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        val cancellation = result.exceptionOrNull()
        if (cancellation is CancellationException) throw cancellation
        val finished = result.getOrNull()
        if (allowed) {
            val outcome = when {
                finished == null -> "未完成 · $next"
                finished.mode == "SKIPPED" -> "暂无新增内容，已跳过"
                finished.mode == "CLOUD" -> "云端整理完成"
                else -> "本地整理完成"
            }
            record(startGeneration, ScheduleEntry(System.currentTimeMillis(), trigger, outcome, "未检测到暂缓条件"))
        }
        return if (finished == null) ScheduleResult.FAILED else ScheduleResult.COMPLETED
    }
}
