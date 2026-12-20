// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.plugins.infotap

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.digest.NotificationFilter
import io.sunaro.app.core.emanator
import io.sunaro.app.core.hub.postNewNotification
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

/**
 * Passive notification metadata collector feeding [InfoBuffer] and [SignalBus].
 * Requires explicit user opt-in in Android Notification Access settings.
 */
class NotificationTapService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = WeakReference(this)
        val core = applicationContext.emanator()
        core.scope.launch { core.mobileHub.refresh() }
        ingestActiveNotifications()
    }

    override fun onListenerDisconnected() {
        activeInstance = null
        val core = applicationContext.emanator()
        core.scope.launch { core.mobileHub.refresh() }
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        ingestStatusBarNotification(sbn, bypassRateLimit = false)
    }

    private fun ingestActiveNotifications(): Int {
        val active = runCatching { activeNotifications }.getOrNull() ?: return 0
        var count = 0
        for (sbn in active) {
            if (ingestStatusBarNotification(sbn, bypassRateLimit = true)) count++
        }
        return count
    }

    private fun ingestStatusBarNotification(
        sbn: StatusBarNotification,
        bypassRateLimit: Boolean
    ): Boolean {
        val pkg = sbn.packageName ?: return false
        if (pkg == packageName) return false
        if (sbn.isOngoing) return false

        val notification = sbn.notification ?: return false
        val cat = notification.category
        if (cat == Notification.CATEGORY_PROGRESS ||
            cat == Notification.CATEGORY_SERVICE ||
            cat == Notification.CATEGORY_TRANSPORT
        ) return false
        val extras = notification.extras ?: return false
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()
            .orEmpty()

        val plainText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
            ?.takeLast(4)
            ?.joinToString(" / ")
            .orEmpty()

        val isGroupSummary = (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val body = when {
            isGroupSummary && textLines.isNotEmpty() -> textLines
            isGroupSummary && bigText.length > plainText.length -> bigText
            isGroupSummary -> return false
            bigText.length > plainText.length -> bigText
            plainText.isNotEmpty() -> plainText
            else -> textLines
        }

        if (title.isEmpty() && body.isEmpty()) return false

        val core = runCatching { applicationContext.emanator() }.getOrNull() ?: return false
        if (!core.notifFilter.shouldAccept(pkg, title, body, sbn.postTime, bypassRateLimit = bypassRateLimit)) {
            return false
        }

        val pmLabel = runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrNull()
        val appLabel = NotificationFilter.resolveReadableAppLabel(
            pkg = pkg,
            pmLabel = pmLabel,
            substName = extras.getString("android.substName")
        )

        val cleanTitle = title.replace(COUNT_SUFFIX_REGEX, "").trim().ifBlank { sbn.key }
        val item = InfoItem(
            id = "notif:${sbn.key}:${sbn.postTime}",
            kind = InfoSourceKind.NOTIFICATION,
            sourcePkg = pkg,
            sourceLabel = appLabel,
            title = title,
            body = body.take(220),
            timestamp = sbn.postTime,
            threadKey = "$pkg|$cleanTitle"
        )
        if (!core.infoBuffer.add(item)) return false
        if (!bypassRateLimit) {
            core.mobileHub.postNewNotification(notification, item, body)
            core.bus.tryEmit(
                Signal(
                    topic = Topics.INFO_NOTIFICATION,
                    tags = mapOf(
                        "pkg" to pkg,
                        "label" to appLabel
                    )
                )
            )
        }
        return true
    }

    companion object {
        private val COUNT_SUFFIX_REGEX = Regex("\\s*[（(]\\s*\\d+\\+?\\s*条(?:以上)?新消息\\s*[)）]\\s*$")

        @Volatile
        private var activeInstance: WeakReference<NotificationTapService>? = null

        internal fun listener(): NotificationTapService? = activeInstance?.get()

        fun syncActiveNotifications(): Int =
            activeInstance?.get()?.ingestActiveNotifications() ?: 0
    }
}
