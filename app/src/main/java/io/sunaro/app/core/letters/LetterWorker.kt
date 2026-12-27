// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.work.*
import io.sunaro.app.R
import io.sunaro.app.core.CoreHost
import io.sunaro.app.core.desk.DeskLaunchContract
import java.util.concurrent.TimeUnit

class LetterWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val letters = (applicationContext as? CoreHost)?.core?.letters ?: return Result.failure()
        val id = inputData.getString("project")
        val routineId = inputData.getString("routine")
        when {
            inputData.getBoolean("page-monitor", false) -> letters.tools.check()
            inputData.getBoolean("mail-part", false) -> {
                if (!letters.deliverNext() && runAttemptCount == 0) return Result.retry()
            }
            routineId != null && routineId.isNotBlank() -> runRoutineBackground(letters, routineId)
            id != null && id.isNotBlank() -> letters.tasks.run(id)
            runAttemptCount == 0 -> letters.deliver()
        }
        return Result.success()
    }

    /**
     * Background routine execution gate:
     * - Enforces live tier & cloud-revocation policy before doing anything.
     * - Re-checks live tier, pause state, and valid unexpired grant before every step.
     * - Never launches Activity-intent steps (OPEN_CALENDAR_DRAFT) from the background.
     */
    private suspend fun runRoutineBackground(letters: LetterBox, routineId: String) {
        val now = System.currentTimeMillis()
        if (LetterPolicy.daytime(now) != now) return
        letters.tools.enforceTrustPolicy()
        val (boxPaused, routine) = letters.tools.readRoutineSnapshot(routineId)
        if (boxPaused || routine == null || routine.paused) return
        val tier = letters.tools.currentRoutineTier()
        if (tier !in 1..2) return
        val receipts = mutableListOf<RoutineActionReceipt>()
        var autoCount = 0
        var trustedCount = 0
        var confirmCount = 0
        for (step in routine.steps) {
            if (!step.kind.isBackgroundSafe) {
                confirmCount++
                receipts += RoutineActionReceipt.safeCreate(
                    stepKind = step.kind,
                    autoExecuted = false,
                    summary = "${step.kind.label}需前台操作，后台已跳过",
                    rollbackKind = RoutineRollbackKind.EXTERNAL_MANUAL
                )
                continue
            }
            val allowed = letters.tools.canAutoExecuteStepInBackground(routineId, step.kind)
            if (!allowed) {
                confirmCount++
                continue
            }
            if (step.effectiveAutoRun) {
                autoCount++
            } else {
                trustedCount++
                receipts += RoutineActionReceipt.safeCreate(
                    stepKind = step.kind,
                    autoExecuted = false,
                    summary = "${step.kind.label}已通过后台校验，等待前台执行回执",
                    rollbackKind = RoutineRollbackKind.EXTERNAL_MANUAL
                )
            }
        }
        val summary = "后台校验：自动只读 $autoCount 步" +
            (if (trustedCount > 0) " · 信任校验 $trustedCount 步" else "") +
            " · 需确认/前台 $confirmCount 步"
        letters.tools.recordRoutineRun(
            routineId,
            RoutineRunRecord(
                at = now,
                mode = RoutineRunMode.EXECUTE,
                summary = summary,
                autoSteps = autoCount,
                confirmationSteps = confirmCount,
                pausedBlocked = false,
                tierAtRun = tier,
                trustedAutoSteps = trustedCount,
                receipts = receipts
            )
        )
    }
}

internal interface MailDelivery {
    fun schedule(time: Long)
    fun part(time: Long) {}
    fun ensure(time: Long) = schedule(time)
    fun task(id: String, at: Long, cloud: Boolean, replace: Boolean = true) {}
    fun monitor(enabled: Boolean) {}
    fun dismiss()
    fun dismissMail() {}
    fun notifyUser()
}

internal fun canPostLetter(enabled: Boolean, permission: Boolean) = enabled && permission

internal class LetterDelivery(private val context: Context) : MailDelivery {
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    override fun schedule(time: Long) = enqueue(time, ExistingWorkPolicy.REPLACE)
    override fun ensure(time: Long) = enqueue(time, ExistingWorkPolicy.KEEP)

    private fun delay(time: Long): Long {
        val now = System.currentTimeMillis()
        if (time <= now) return 0L
        return try {
            Math.subtractExact(time, now)
        } catch (_: ArithmeticException) {
            Long.MAX_VALUE
        }
    }

    // No text, identifiers or prompts in the worker's database. The worker cannot run a model.
    override fun part(time: Long) {
        val work = WorkManager.getInstance(context)
        if (time <= 0) {
            work.cancelUniqueWork(REMAINDER)
            return
        }
        val request = OneTimeWorkRequestBuilder<LetterWorker>()
            .setInputData(workDataOf("mail-part" to true))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .setInitialDelay(delay(time), TimeUnit.MILLISECONDS)
            .build()
        work.enqueueUniqueWork(REMAINDER, ExistingWorkPolicy.REPLACE, request)
    }

    private fun enqueue(time: Long, policy: ExistingWorkPolicy) {
        val work = WorkManager.getInstance(context)
        if (time <= 0L) {
            work.cancelUniqueWork(CHANNEL)
            return
        }
        val request = OneTimeWorkRequestBuilder<LetterWorker>()
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .setInitialDelay(delay(time), TimeUnit.MILLISECONDS)
            .build()
        work.enqueueUniqueWork(CHANNEL, policy, request)
    }

    override fun task(id: String, at: Long, cloud: Boolean, replace: Boolean) {
        val manager = WorkManager.getInstance(context)
        val key = "nim-project-$id"
        if (at <= 0) {
            manager.cancelUniqueWork(key)
            return
        }
        // A local reminder needs neither a network nor a battery-level gate.
        val constraints = Constraints.Builder()
        if (cloud) constraints.setRequiresBatteryNotLow(true).setRequiredNetworkType(NetworkType.CONNECTED)
        val work = OneTimeWorkRequestBuilder<LetterWorker>()
            .setInputData(workDataOf("project" to id))
            .setInitialDelay(delay(at), TimeUnit.MILLISECONDS)
            .setConstraints(constraints.build()).build()
        manager.enqueueUniqueWork(key, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, work)
    }

    override fun monitor(enabled: Boolean) {
        val manager = WorkManager.getInstance(context)
        val key = "nim-page-monitor"
        if (!enabled) {
            manager.cancelUniqueWork(key)
            return
        }
        val request = PeriodicWorkRequestBuilder<LetterWorker>(1, TimeUnit.HOURS)
            .setInputData(workDataOf("page-monitor" to true))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true).build())
            .build()
        manager.enqueueUniquePeriodicWork(key, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    override fun dismiss() = manager.cancel(ID)

    override fun notifyUser() = notifyMessage(ID, R.string.mail_unread)
    fun testBanner() = notifyMessage(TEST_ID, R.string.nim_test_banner_text)
    override fun dismissMail() {
        runCatching { manager.cancel(MAIL_ID) }
    }
    internal fun notifyMail() = notifyMessage(MAIL_ID, R.string.nim_watch_new)
    private fun notifyMessage(notificationId: Int, message: Int) {
        val permission = android.os.Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!canPostLetter(manager.areNotificationsEnabled(), permission)) return
        ensureChannel(context)
        if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return
        val title = context.getString(R.string.nim_name)
        val text = context.getString(message)
        val now = System.currentTimeMillis()
        val style = if (android.os.Build.VERSION.SDK_INT >= 28) {
            val self = Person.Builder().setName(context.getString(R.string.nim_self)).build()
            val nim = Person.Builder().setName(title).setKey("nim").build()
            Notification.MessagingStyle(self).addMessage(text, now, nim)
        } else {
            @Suppress("DEPRECATION")
            Notification.MessagingStyle(context.getString(R.string.nim_self)).addMessage(text, now, title)
        }
        val intent = DeskLaunchContract.mainIntent(context)
        intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        intent.putExtra(DeskLaunchContract.EXTRA_OPEN_TARGET, DeskLaunchContract.TARGET_LETTERS)
        val pending = PendingIntent.getActivity(context, notificationId, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, CHANNEL)
            .setTimeoutAfter(if (notificationId == TEST_ID) 30000L else 0L)
            .setSmallIcon(R.drawable.ic_letter).setAutoCancel(true).setContentIntent(pending)
            .setCategory(Notification.CATEGORY_MESSAGE).setStyle(style)
            .setContentTitle(title).setContentText(text)
            .setVisibility(Notification.VISIBILITY_PRIVATE).build()
        try {
            manager.notify(notificationId, notification)
        } catch (_: SecurityException) {
            // Permission may be revoked between the check and the binder call.
        }
    }

    companion object {
        internal const val CHANNEL = "companion_letters"
        fun ensureChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL) == null) {
                manager.createNotificationChannel(NotificationChannel(CHANNEL,
                    context.getString(R.string.mail_title), NotificationManager.IMPORTANCE_HIGH))
            }
        }
        private const val TEST_ID = 7633
        private const val MAIL_ID = 7632
        private const val ID = 7631
        private const val REMAINDER = "nim-next-message"
    }
}
