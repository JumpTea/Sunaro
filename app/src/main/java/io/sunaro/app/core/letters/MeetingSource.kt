// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.hub.DraftParser
import io.sunaro.app.core.mail.MailIntake
import java.security.MessageDigest
import java.util.Base64

/** Keep only a digest in the encrypted queue. A notification identifies no signed-in account. */
internal object MeetingSource {
    private fun version(item: InfoItem): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (field in listOf(item.sourcePkg, item.id, item.threadKey, item.timestamp.toString(), item.title, item.body)) {
            // Length-prefixed UTF-16 code units keep distinct unpaired surrogates distinct from '?'.
            val length = field.length
            digest.update((length ushr 24).toByte())
            digest.update((length ushr 16).toByte())
            digest.update((length ushr 8).toByte())
            digest.update(length.toByte())
            for (ch in field) {
                val code = ch.code
                digest.update((code ushr 8).toByte())
                digest.update(code.toByte())
            }
        }
        return Base64.getEncoder().encodeToString(digest.digest())
    }

    fun drafts(items: List<InfoItem>, access: InboxAccess, now: Long): List<AppStep> {
        val notices = MailIntake.notifications(items, access)
        return notices.mapIndexedNotNull { index, (item) ->
            if (item.handled) return@mapIndexedNotNull null
            val shadowed = notices.withIndex().any { (otherIndex, notice) ->
                val other = notice.item
                otherIndex != index && !other.handled &&
                    other.sourcePkg == item.sourcePkg &&
                    other.normalizedThreadKey() == item.normalizedThreadKey() &&
                    (other.timestamp > item.timestamp ||
                        (other.timestamp == item.timestamp && (other.id < item.id ||
                            (other.id == item.id && otherIndex < index))))
            }
            if (shadowed) return@mapIndexedNotNull null
            val meeting = DraftParser.parse(item, now) ?: return@mapIndexedNotNull null
            ToolPlan.calendar(meeting).copy(mailVersion = version(item))
        }
    }

    // The user may have edited the title. The source version and meeting time must still match.
    fun current(step: AppStep, items: List<InfoItem>, access: InboxAccess, now: Long) =
        step.mailVersion != null && drafts(items, access, now).any {
            it.mailVersion == step.mailVersion && it.start == step.start
        }
}
