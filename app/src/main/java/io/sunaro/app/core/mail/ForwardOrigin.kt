// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import kotlinx.serialization.Serializable

/** Identifies the local source snapshot only. No original addresses or thread headers go on the wire. */
@Serializable
internal class ForwardOrigin(
    private val accountId: String, private val version: String, private val validity: Long, private val uid: Long
) {
    fun current(account: MailAccount) =
        InboxCursor(InboxKey(accountId, version, validity), listOf(uid)).belongsTo(account) &&
            !account.paused && account.incoming == MailCheck.OK && account.outgoing == MailCheck.OK
}

internal class ForwardDraft private constructor(val source: ForwardOrigin, val draft: MailDraft) {
    companion object {
        fun prepare(account: MailAccount, header: InboxHeader, body: MailBody): ForwardDraft? {
            if (body.expired || body.check != MailCheck.OK || body.firstPartOnly || header.key.folder != "INBOX") return null
            val text = body.text ?: return null
            if (hasInvisibleMark(text)) return null
            val key = header.key
            val origin = ForwardOrigin(key.accountId, key.version, key.validity, header.uid)
            if (!origin.current(account)) return null
            val subject = header.subject
            if (subject.isBlank() || hasInvisibleMark(subject)) return null
            val draft = MailDraft("", if (subject.startsWith("Fwd:", true)) subject else "Fwd: $subject", text)
            if (!draft.validBody || !draft.validSubject) return null
            return ForwardDraft(origin, draft)
        }
    }
}
