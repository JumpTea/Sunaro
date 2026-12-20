// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.core.hub.DraftParser
import io.sunaro.app.core.letters.AppStep
import io.sunaro.app.core.letters.ToolPlan
import java.security.MessageDigest
import java.time.ZoneId
import java.util.Base64

/** A short-lived authorization for one reviewed copy. No server read or account details in the queue. */
internal class MailMeetings {
    private class Grant(val key: InboxKey, val start: Long, val approvedAt: Long)
    private val grants = linkedMapOf<String, Grant>()

    fun preview(header: InboxHeader, body: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): AppStep? {
        val draft = DraftParser.fromMailbox(header.subject, body, now, zone) ?: return null
        val key = header.key
        val digest = MessageDigest.getInstance("SHA-256")
        for (field in listOf("mailbox-v1", key.accountId, key.version, key.folder, key.validity.toString(),
            header.uid.toString(), header.subject, header.from, header.date, body)) {
            digest.update(field.length.toString().toByteArray())
            digest.update(':'.code.toByte())
            digest.update(field.toByteArray())
        }
        return ToolPlan.calendar(draft).copy(mailVersion = Base64.getEncoder().encodeToString(digest.digest()))
    }

    @Synchronized
    fun approve(account: MailAccount, header: InboxHeader, body: String, now: Long,
        zone: ZoneId = ZoneId.systemDefault()): AppStep? {
        if (!InboxCursor(header.key, listOf(header.uid)).belongsTo(account)) return null
        val step = preview(header, body, now, zone) ?: return null
        val version = requireNotNull(step.mailVersion)
        grants.remove(version)
        grants[version] = Grant(header.key, requireNotNull(step.start), now)
        while (grants.size > 5) grants.remove(grants.keys.first())
        return step
    }

    @Synchronized
    fun current(step: AppStep, now: Long): Boolean {
        val grant = grants[step.mailVersion] ?: return false
        return grant.start == step.start && grant.start > now && now - grant.approvedAt in 0L until 900_000L
    }

    @Synchronized
    fun revoke(id: String) {
        grants.entries.removeAll { it.value.key.accountId == id }
    }

    @Synchronized
    fun retain(accounts: List<MailAccount>) {
        grants.entries.removeAll { entry ->
            accounts.none { !it.paused && it.id == entry.value.key.accountId && it.version == entry.value.key.version }
        }
    }
}
