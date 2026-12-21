// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
internal data class WatchState(
    val validity: Long = 0, val uid: Long = 0,
    val messages: List<String> = emptyList(), val lastReply: Long = 0,
    val uncertain: Boolean = false, val notice: String = ""
) {
    fun plan(account: MailAccount, page: InboxPage, now: Long, own: List<String>):
        Pair<WatchState, MailSubmission?>? {
        if (account.paused || account.watchId.isBlank() || account.incoming != MailCheck.OK ||
            page.check != MailCheck.OK || page.expired || page.rows.size > 100) return null
        if (page.rows.isEmpty()) {
            // Only a confirmed empty mailbox establishes a baseline. Never rewind a live UID cursor.
            val empty = page.emptyInbox ?: return null
            if (!empty.belongsTo(account) || empty.validity == validity) return null
            return copy(validity = empty.validity, uid = 0, notice = "") to null
        }
        val key = page.rows.first().key
        if (page.rows.any { it.key != key } || !InboxCursor(key, page.rows.map { it.uid }).belongsTo(account)) return null
        val newest = page.rows.first().uid
        if (key.validity != validity) return copy(validity = key.validity, uid = newest, notice = "") to null
        if (newest <= uid) return null
        val next = copy(uid = newest, notice = if (account.alerts) UUID.randomUUID().toString() else "")
        val to = account.autoTo
        if (uncertain || account.outgoing != MailCheck.OK || MailService.resolve(account.address) == null ||
            !MailDraft.validAddress(to) || own.any { it.equals(to, true) } ||
            now !in VALID_CLOCK || lastReply > now || lastReply > now - 86_400_000L ||
            messages.size >= 256 ||
            BOTTOM_ADDRESS.containsMatchIn(to)) return next to null
        val origin = page.rows.firstNotNullOfOrNull { row ->
            row.automaticOrigin?.takeIf { row.uid > uid && !row.answeredFlag &&
                it.uid == row.uid && it.validity == validity && it.current(account, to) &&
                it.messageId !in messages && it.references.size == 1 }
        } ?: return next to null
        // Never copy mail content into the reply or pass it to an agent.
        val reply = MailDraft(to, "收到来信", "您好，邮件已收到。这是自动回执，请勿回复。")
        return next.copy(messages = messages + origin.messageId, lastReply = now, uncertain = true) to
            MailSubmission(account.address, reply, DispatchRecord(UUID.randomUUID().toString(),
                account.version, now), origin, automatic = true)
    }

    private companion object {
        // RFC 5322 Date must stay a four-digit year; never emit an overflowing timestamp.
        val VALID_CLOCK = -62_135_596_800_000L..253_402_300_799_999L
        val BOTTOM_ADDRESS = Regex(
            "(?i)do[-_.]?not[-_.]?reply|no[-_.]?reply|mailer-daemon|postmaster|bounces?"
        )
    }
}

// Follow only the frozen UID list. A failed page must never advance the stored cursor.
internal suspend fun MailAccounts.watchWindow(account: MailAccount, previous: WatchState,
    enabled: () -> Boolean): InboxPage? {
    if (!enabled()) return null
    val first = page(account) ?: return null
    val key = first.rows.firstOrNull()?.key ?: return first
    if (first.check != MailCheck.OK || first.expired || key.validity != previous.validity ||
        account.autoTo.isBlank() || previous.uncertain) return first
    val rows = first.rows.toMutableList()
    var cursor = first.next
    while (cursor != null && cursor.remaining.firstOrNull()?.let { it > previous.uid } == true) {
        if (!enabled() || cursor.key != key || !cursor.belongsTo(account) ||
            rows.size + cursor.remaining.size > 100) return null
        val tail = page(account, cursor) ?: return null
        if (tail.check != MailCheck.OK || tail.expired || tail.rows.isEmpty() ||
            tail.rows.any { it.key != key } ||
            tail.rows.map { it.uid } + tail.next?.remaining.orEmpty() != cursor.remaining) return null
        rows += tail.rows
        cursor = tail.next
    }
    return InboxPage(MailCheck.OK, rows)
}
