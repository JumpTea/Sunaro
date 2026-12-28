// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import android.content.Context
import androidx.work.*
import io.sunaro.app.core.CoreHost
import io.sunaro.app.core.letters.LetterDelivery
import io.sunaro.app.core.letters.LetterAccess
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

class NimMailWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val core = (applicationContext as? CoreHost)?.core ?: return Result.failure()
        val accounts = core.mailAccounts
        if (!core.letters.backgroundAllowed()) return Result.success()
        fun enabled() = core.settings.current().letters.checksMail && !core.letters.state.value.paused &&
            !core.letters.unreadable.value
        if (!enabled()) return Result.success()
        val directory = accounts.directory()
        val active = directory.accounts.filter { !it.paused && it.watchId.isNotBlank() }
        if (active.isEmpty() && directory.unavailable == 0) return Result.failure()
        val arrivals = mutableListOf<MailAccount>()
        for (account in active) {
            try {
                if (!enabled()) return Result.success()
                if (accounts.pollWatch(account, System.currentTimeMillis(), ::enabled)) arrivals += account
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Never retry SMTP from a worker failure.
            }
        }
        if (enabled() && arrivals.isNotEmpty() && hasActiveArrival(arrivals, accounts.list()) &&
            accounts.mailNotices.value.isNotEmpty() && mayNotifyMail(core.settings.current().letters)) {
            val delivery = LetterDelivery(applicationContext)
            delivery.notifyMail()
            if (!enabled() || !mayNotifyMail(core.settings.current().letters) || accounts.mailNotices.value.isEmpty())
                delivery.dismissMail()
        }
        return Result.success()
    }

    companion object {
        internal fun schedule(context: Context, enabled: Boolean) {
            val manager = WorkManager.getInstance(context)
            val key = "nim-mail-watch"
            if (!enabled) {
                manager.cancelUniqueWork(key)
                return
            }
            val work = PeriodicWorkRequestBuilder<NimMailWorker>(30, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            manager.enqueueUniquePeriodicWork(key, ExistingPeriodicWorkPolicy.KEEP, work)
        }
    }
}

internal fun mayNotifyMail(access: LetterAccess) = access.checksMail && access.notify

internal fun hasActiveArrival(arrivals: List<MailAccount>, current: List<MailAccount>) =
    arrivals.any { it.alerts && !it.paused && it.watchId.isNotBlank() && it in current }
