// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.letters.NimTool
import io.sunaro.app.core.digest.InfoSourceKind
import java.util.concurrent.atomic.AtomicBoolean

/** A short-lived reply to one visible notification. Never stored, scheduled or exposed to the model. */
internal class MailReply private constructor(
    private val item: InfoItem,
    private val tool: NimTool?,
    private val action: (String, () -> Boolean) -> MailReplyResult
) {
    constructor(item: InfoItem, tool: NimTool? = null, action: (String) -> MailReplyResult) :
        this(item, tool, { text, allowed -> if (allowed()) action(text) else MailReplyResult.EXPIRED })

    private val used = AtomicBoolean()

    fun confirm(
        visible: InfoItem,
        reviewed: String,
        current: String,
        access: InboxAccess,
        allowed: () -> Boolean = { true }
    ): MailReplyResult {
        if (reviewed != current || visible != item || !eligible(item, access, tool) ||
            !MailDraft("", "", reviewed).validBody || !used.compareAndSet(false, true)) {
            return MailReplyResult.EXPIRED
        }
        return action(reviewed, allowed)
    }

    companion object {
        fun guarded(item: InfoItem, action: (String, () -> Boolean) -> MailReplyResult) =
            MailReply(item, channel(item), action)

        fun channel(item: InfoItem): NimTool? = when (item.sourcePkg) {
            "com.Slack" -> NimTool.SLACK
            "com.google.android.apps.messaging", "com.android.mms", "com.samsung.android.messaging" -> NimTool.SMS
            else -> null
        }

        fun eligible(item: InfoItem, access: InboxAccess, tool: NimTool? = null): Boolean {
            if (tool != null) return channel(item) == tool && item.kind == InfoSourceKind.NOTIFICATION &&
                access.allows(item) && item.title.isNotBlank() && item.body.isNotBlank() && !item.handled &&
                MailIntake.blocked(item.body) == null && MailIntake.blocked(item.title) == null &&
                MailIntake.blocked(item.title + "\n" + item.body) == null

            val mail = MailIntake.notifications(listOf(item), access).singleOrNull()?.preview ?: return false
            return !mail.noReply && !mail.ambiguousReply && !item.handled &&
                item.title.isNotBlank() && item.body.isNotBlank()
        }

        fun singleReply(title: String): Boolean = title.trim().lowercase() in setOf("回复", "回覆", "reply")
    }
}

internal enum class MailReplyResult { HANDED_OFF, EXPIRED, UNKNOWN }
