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

internal const val NOTIFICATION_TITLE_MAX_CHARS = 200
internal const val NOTIFICATION_BODY_MAX_CHARS = 220

internal fun takeSafely(raw: String, maxCodeUnits: Int): String {
    if (maxCodeUnits <= 0) return ""
    if (raw.length <= maxCodeUnits) return raw
    var end = maxCodeUnits
    while (end > 0 && raw[end - 1].isHighSurrogate()) end--
    return raw.substring(0, end)
}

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

        val cleanTitle = takeSafely(stripCountSuffix(title).trim(), NOTIFICATION_TITLE_MAX_CHARS)
            .ifBlank { takeSafely(sbn.key, NOTIFICATION_TITLE_MAX_CHARS) }
        val item = InfoItem(
            id = "notif:${sbn.key}:${sbn.postTime}",
            kind = InfoSourceKind.NOTIFICATION,
            sourcePkg = pkg,
            sourceLabel = appLabel,
            title = takeSafely(title, NOTIFICATION_TITLE_MAX_CHARS),
            body = takeSafely(body, NOTIFICATION_BODY_MAX_CHARS),
            timestamp = sbn.postTime,
            threadKey = "$pkg|$cleanTitle"
        )
        if (!core.infoBuffer.add(item)) return false
        if (!bypassRateLimit) {
            runCatching { core.mobileHub.postNewNotification(notification, item, body) }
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

    private fun stripCountSuffix(raw: String): String {
        val end = raw.indexOfLast { !it.isWhitespace() } + 1
        if (end <= 0) return raw
        val expectedOpen = when (raw[end - 1]) {
            ')' -> '('
            '）' -> '（'
            else -> return raw
        }
        val searchFrom = maxOf(0, end - MAX_COUNT_SUFFIX_CHARS)
        var openIdx = -1
        for (i in end - 2 downTo searchFrom) {
            if (raw[i] == expectedOpen) {
                openIdx = i
                break
            }
        }
        if (openIdx < 0) return raw
        if (!isNewMessageCount(raw.substring(openIdx + 1, end - 1))) return raw
        var cut = openIdx
        while (cut > 0 && raw[cut - 1].isWhitespace()) cut--
        return raw.substring(0, cut)
    }

    private fun isNewMessageCount(inner: String): Boolean {
        var i = 0
        fun skipWhitespace() {
            while (i < inner.length && inner[i].isWhitespace()) i++
        }
        skipWhitespace()
        val digitsStart = i
        while (i < inner.length && (inner[i] in '0'..'9' || inner[i] in '０'..'９')) i++
        if (i == digitsStart) return false
        skipWhitespace()
        if (i < inner.length && inner[i] == '+') i++
        skipWhitespace()
        if (!inner.startsWith("条", i)) return false
        i += 1
        if (inner.startsWith("以上", i)) i += 2
        if (!inner.startsWith("新消息", i)) return false
        i += 3
        skipWhitespace()
        return i == inner.length
    }

    companion object {
        private const val MAX_COUNT_SUFFIX_CHARS = 128

        @Volatile
        private var activeInstance: WeakReference<NotificationTapService>? = null

        internal fun listener(): NotificationTapService? = activeInstance?.get()

        fun syncActiveNotifications(): Int =
            activeInstance?.get()?.ingestActiveNotifications() ?: 0
    }
}
