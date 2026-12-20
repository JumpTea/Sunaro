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
            digest.update("${field.length}:$field".toByteArray())
        }
        return Base64.getEncoder().encodeToString(digest.digest())
    }

    fun drafts(items: List<InfoItem>, access: InboxAccess, now: Long): List<AppStep> =
        MailIntake.notifications(items, access).mapNotNull { (item) ->
            if (item.handled || items.any { other ->
                    other !== item && other.sourcePkg == item.sourcePkg &&
                        other.normalizedThreadKey() == item.normalizedThreadKey() && other.timestamp >= item.timestamp
                }) return@mapNotNull null
            val meeting = DraftParser.parse(item, now) ?: return@mapNotNull null
            ToolPlan.calendar(meeting).copy(mailVersion = version(item))
        }

    // The user may have edited the title. The source version and meeting time must still match.
    fun current(step: AppStep, items: List<InfoItem>, access: InboxAccess, now: Long) =
        step.mailVersion != null && drafts(items, access, now).any {
            it.mailVersion == step.mailVersion && it.start == step.start
        }
}
