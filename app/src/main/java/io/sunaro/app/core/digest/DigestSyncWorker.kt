// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.digest

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.sunaro.app.core.emanator
import kotlinx.coroutines.CancellationException

/**
 * Low-power background [CoroutineWorker] that distills pending notifications,
 * call log metadata, and opt-in local recording transcripts, then pushes the
 * updated [io.sunaro.app.core.desk.DeskSnapshot] to the desktop Glance widget.
 */
class DigestSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val core = applicationContext.emanator()
            if (!core.settings.current().backgroundDigestEnabled) return Result.success()
            val refreshed = core.digest.refresh()
            core.desk.publishCurrent(
                signals = core.bus.latest.value,
                mood = core.conversation.mood.value,
                brainMode = core.brain.mode.value,
                digest = refreshed,
                reflexCount = core.reflex.fireCount.value
            )
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            if (runAttemptCount < 2) Result.retry() else Result.success()
        }
    }
}
