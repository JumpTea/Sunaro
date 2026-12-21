// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import android.app.Notification
import androidx.core.app.NotificationCompat
import io.sunaro.app.core.digest.InfoItem

/** A fresh post may be an old conversation republished as a summary. Never backfill its history. */
internal fun MobileHub.postNewNotification(notification: Notification, item: InfoItem, original: String) {
    if (!config.allows(Scene.INBOX) || notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
    val at = runCatching {
        val extras = notification.extras ?: return
        if (!extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).isNullOrEmpty()) return
        if (extras.containsKey(Notification.EXTRA_MESSAGES) || extras.containsKey(Notification.EXTRA_HISTORIC_MESSAGES)) {
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
            val latest = style?.messages?.lastOrNull() ?: return
            if (latest.text?.toString()?.trim() != original.trim()) return
            latest.timestamp.takeIf { it > 0 } ?: item.timestamp
        } else item.timestamp
    }.getOrNull() ?: return
    posted(item, notification.category, original, at)
}
