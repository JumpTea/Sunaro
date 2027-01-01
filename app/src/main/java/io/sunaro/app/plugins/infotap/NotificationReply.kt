// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.plugins.infotap

import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
import androidx.annotation.RequiresApi
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.emanator
import io.sunaro.app.core.mail.MailReply
import io.sunaro.app.core.mail.MailReplyResult

/** Only Android's explicit single-recipient reply action on the original, still live message. */
internal object NotificationReply {
    private data class Target(val action: PendingIntent, val key: String)

    private val attempted = linkedSetOf<String>()

    fun prepare(item: InfoItem): MailReply? {
        if (Build.VERSION.SDK_INT < 31) return null
        val snapshot = runCatching { lookup(item) }.getOrNull() ?: return null
        return MailReply.guarded(item) { text, allowed ->
            val live = runCatching { lookup(item) }.getOrNull()
            if (live != snapshot || !allowed() || !reserve(item.id)) MailReplyResult.EXPIRED
            else submit(live, text, allowed)
        }
    }

    @Synchronized
    private fun reserve(id: String): Boolean {
        if (!attempted.add(id)) return false
        if (attempted.size > 80) attempted.remove(attempted.first())
        return true
    }

    private fun notificationKey(item: InfoItem): String? {
        val key = item.id.removePrefix("notif:").removeSuffix(":${item.timestamp}")
        return key.takeIf { it.isNotBlank() && item.id == "notif:$it:${item.timestamp}" }
    }

    @RequiresApi(31)
    private fun lookup(item: InfoItem): Target? {
        val service = NotificationTapService.listener() ?: return null
        val guard = service.getSystemService(KeyguardManager::class.java) ?: return null
        if (guard.isDeviceLocked || guard.isKeyguardLocked) return null
        val core = service.applicationContext.emanator()
        val items = core.infoBuffer.itemsFlow.value
        val tool = MailReply.channel(item)
        val grants = core.letters.state.value
        if (tool != null && (grants.paused || !grants.permits(tool))) return null
        if (item !in items || !MailReply.eligible(item, InboxAccess.read(service, core.settings.current()), tool)) return null
        val key = notificationKey(item) ?: return null
        val keys = items.asSequence().filter { it.sourcePkg == item.sourcePkg }
            .mapNotNull(::notificationKey).distinct().toList().toTypedArray()
        val live = service.getActiveNotifications(keys) ?: return null
        val original = live.singleOrNull { it.key == key } ?: return null
        if (original.key != key || original.user != Process.myUserHandle() ||
            original.packageName != item.sourcePkg || original.postTime != item.timestamp ||
            original.isOngoing) return null
        val notification = original.notification
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 || notification.number > 1) return null
        val extras = notification.extras
        if (extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION) ||
            (extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.size ?: 0) > 1) return null
        if (tool != null && (extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) != null ||
                notification.category != Notification.CATEGORY_MESSAGE)) return null
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: return null
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val displayed = if (big.length > text.length) big else text
        if (takeSafely(title, NOTIFICATION_TITLE_MAX_CHARS) != item.title ||
            takeSafely(displayed, NOTIFICATION_BODY_MAX_CHARS) != item.body) return null
        val action = notification.actions?.singleOrNull {
            it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY
        } ?: return null
        if (action.isAuthenticationRequired || !MailReply.singleReply(action.title.toString())) return null
        val intent = action.actionIntent ?: return null
        if (intent.creatorPackage != item.sourcePkg || intent.creatorUserHandle != original.user ||
            intent.isImmutable || !intent.isBroadcast) return null
        // A reused mutable PendingIntent can be retargeted when another message arrives.
        if (live.any { other ->
                other.key != key && other.notification.actions?.any { it.actionIntent == intent } == true
            }) return null
        val input = action.remoteInputs?.singleOrNull() ?: return null
        if (!input.allowFreeFormInput || input.resultKey.isBlank()) return null
        return Target(intent, input.resultKey)
    }

    private fun submit(target: Target, body: String, allowed: () -> Boolean): MailReplyResult {
        val service = NotificationTapService.listener() ?: return MailReplyResult.EXPIRED
        return try {
            val intent = Intent()
            val input = RemoteInput.Builder(target.key).build()
            RemoteInput.addResultsToIntent(arrayOf(input), intent, Bundle().apply { putCharSequence(target.key, body) })
            if (!allowed()) return MailReplyResult.EXPIRED
            target.action.send(service, 0, intent)
            MailReplyResult.HANDED_OFF
        } catch (_: PendingIntent.CanceledException) {
            MailReplyResult.EXPIRED
        } catch (_: Exception) {
            MailReplyResult.UNKNOWN
        }
    }
}
