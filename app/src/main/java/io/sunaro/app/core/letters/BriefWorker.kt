// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.*
import io.sunaro.app.R
import io.sunaro.app.core.CoreHost
import io.sunaro.app.core.desk.DeskLaunchContract
import java.util.concurrent.TimeUnit

private const val DAILY = "nim-brief-day"
private const val RETRY = "nim-brief-retry"
private const val PURGE = "nim-brief-expire"
private const val NOTICE = 7634

/** WorkManager gets scheduling information only. All grants, cursors and content live in the encrypted store. */
internal class AndroidBriefDelivery(private val app: Context) : BriefDelivery {
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val work get() = WorkManager.getInstance(app)

    override fun schedule(due: Long?, retryDay: Long?, purgeAt: Long?) {
        enqueue(DAILY, due)
        enqueue(RETRY, retryDay)
        enqueue(PURGE, purgeAt)
    }

    private fun enqueue(tag: String, value: Long?) {
        if (value == null) {
            work.cancelAllWorkByTag(tag)
        } else {
            // KEEP coalesces the same occurrence, even across process restarts. Old jobs recheck
            // the encrypted schedule at dispatch. A cancelled occurrence can be scheduled again.
            val delay = if (tag == RETRY) 60_000L else (value - System.currentTimeMillis()).coerceAtLeast(0)
            val builder = OneTimeWorkRequestBuilder<BriefWorker>().addTag(tag)
                .setInputData(workDataOf(tag to value)).setInitialDelay(delay, TimeUnit.MILLISECONDS)
            if (tag == RETRY) builder.setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 5, TimeUnit.MINUTES)
            work.enqueueUniqueWork("$tag-$value", ExistingWorkPolicy.KEEP, builder.build())
        }
    }

    override fun dismiss() = manager.cancel(NOTICE)

    override fun publish(count: Int) {
        if (!manager.areNotificationsEnabled() || Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        LetterDelivery.ensureChannel(app)
        val intent = DeskLaunchContract.mainIntent(app).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(DeskLaunchContract.EXTRA_OPEN_TARGET, DeskLaunchContract.TARGET_MORNING)
        val pending = PendingIntent.getActivity(app, NOTICE, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notice = Notification.Builder(app, LetterDelivery.CHANNEL).setSmallIcon(R.drawable.ic_letter)
            .setContentTitle("晨报已就绪").setContentText("$count 项待确认").setContentIntent(pending)
            .setAutoCancel(true).setVisibility(Notification.VISIBILITY_PUBLIC).setTimeoutAfter(BRIEF_DAY).build()
        try { manager.notify(NOTICE, notice) } catch (_: SecurityException) { /* permission changed */ }
    }
}

class BriefWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val box = (applicationContext as? CoreHost)?.core?.letters ?: return Result.failure()
        val briefs = box.briefings ?: return Result.failure()
        val active = box.backgroundAllowed()
        val retryDay = inputData.getLong(RETRY, -1)
        val due = inputData.getLong(DAILY, -1)
        val purge = inputData.getLong(PURGE, -1)
        when {
            purge > 0 -> briefs.reconcile()
            !active -> briefs.reconcile(boundary = due <= 0 && retryDay <= 0)
            retryDay > 0 -> if (briefs.deliver(retryDay, retry = true)) {
                box.reviewProjects()
                return Result.retry()
            }
            due > 0 -> briefs.deliver(due, retry = false)
            else -> briefs.reconcile(boundary = true)
        }
        box.reviewProjects()
        return Result.success()
    }
}

class BriefTimeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED)) return
        val request = OneTimeWorkRequestBuilder<BriefWorker>().build()
        WorkManager.getInstance(context).enqueueUniqueWork("nim-brief-clock", ExistingWorkPolicy.REPLACE, request)
    }
}
