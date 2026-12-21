// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.evolution

import android.content.Context
import io.sunaro.app.core.device.ScheduleResult
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.sunaro.app.core.CoreHost
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Low-power periodic WorkManager worker running Dreaming cross-session memory consolidation.
 */
class DreamSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val host = applicationContext as? CoreHost ?: return Result.success()
        return try {
            when (host.core.memorySchedule.run(periodic = true, attempt = runAttemptCount)) {
                ScheduleResult.DISABLED, ScheduleResult.BUSY -> Result.success()
                ScheduleResult.DEFERRED, ScheduleResult.FAILED ->
                    if (runAttemptCount < 2) Result.retry() else Result.success()
                ScheduleResult.COMPLETED -> {
                    try {
                        host.core.synthesizer.synthesizeIfEligible()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // The dream has already completed. Do not replay it for a proposal failure.
                    }
                    Result.success()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            if (runAttemptCount < 2) Result.retry() else Result.success()
        }
    }
}

object DreamWorkScheduler {
    private const val UNIQUE_WORK_NAME = "sunaro.memory.dream.periodic"

    fun sync(context: Context, enabled: Boolean, intervalHours: Int) {
        val wm = runCatching { WorkManager.getInstance(context.applicationContext) }.getOrNull() ?: return
        if (!enabled) {
            runCatching { wm.cancelUniqueWork(UNIQUE_WORK_NAME) }
            return
        }
        val safeHours = intervalHours.coerceIn(6, 48).toLong()
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .build()

        val request = PeriodicWorkRequestBuilder<DreamSyncWorker>(safeHours, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()

        runCatching {
            wm.enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }
}
