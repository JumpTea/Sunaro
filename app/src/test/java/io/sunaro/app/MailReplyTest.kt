// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.digest.*
import io.sunaro.app.core.mail.*
import org.junit.Assert.*
import org.junit.Test

class MailReplyTest {
    private val allowed = InboxAccess(notifications = true)
    private val item = InfoItem("sample", InfoSourceKind.NOTIFICATION, "com.google.android.gm",
        "Mail", "Sample", "请确认时间。")
    private var sent = 0
    private val action = MailReply(item) {
        sent++
        MailReplyResult.HANDED_OFF
    }

    @Test fun requiresAnExactNoticeAndFreshExplicitReview() {
        assertTrue(MailReply.eligible(item, allowed))
        assertFalse(MailReply.eligible(item.copy(body = "无需回复"), allowed))
        assertFalse(MailReply.eligible(item.copy(handled = true), allowed))
        assertFalse(MailReply.eligible(item.copy(sourcePkg = "example.org"), allowed))
        assertEquals(MailReplyResult.EXPIRED, action.confirm(item, "draft", "draft", InboxAccess()))
        assertEquals(MailReplyResult.EXPIRED, action.confirm(item.copy(body = "changed"), "draft", "draft", allowed))
        assertEquals(MailReplyResult.EXPIRED, action.confirm(item, "draft", "edited", allowed))
        assertEquals(MailReplyResult.EXPIRED, action.confirm(item, "验证码 1234", "验证码 1234", allowed))
        assertEquals(0, sent)
        assertEquals(MailReplyResult.HANDED_OFF, action.confirm(item, "draft", "draft", allowed))
        assertEquals(MailReplyResult.EXPIRED, action.confirm(item, "draft", "draft", allowed))
        assertEquals(1, sent)
    }

    @Test fun importantNoticeStillRequiresLiveAccessAndOnlyOneReviewedHandoff() {
        val weights = mapOf(item.sourcePkg to 0.9)
        val other = item.copy(id = "other", sourcePkg = "example.org")
        val first = listOf(other, item).inPriorityOrder(weights).first()
        assertEquals(item, first)
        assertEquals(InfoPriority.IMPORTANT, first.priority(weights))
        val preview = MailIntake.notifications(listOf(first), allowed).single().preview
        val text = ReplyTone.RECEIVED.draft(preview) { "已收到，谢谢。" }
        assertEquals(MailReplyResult.EXPIRED, action.confirm(first, text, text, InboxAccess()))
        assertEquals(0, sent)
        assertEquals(MailReplyResult.HANDED_OFF, action.confirm(first, text, text, allowed))
        assertEquals(MailReplyResult.EXPIRED, action.confirm(first, text, text, allowed))
        assertEquals(1, sent)
    }

    @Test fun excludesReplyAllAndAmbiguousActions() {
        assertTrue(MailReply.singleReply("回复"))
        assertTrue(MailReply.singleReply("REPLY"))
        assertFalse(MailReply.singleReply("Reply All"))
        assertFalse(MailReply.singleReply("回复全部"))
        assertFalse(MailReply.singleReply("转发"))
    }

    @Test fun conflictingHeadersCannotReplaceTheNotificationSenderOrAuthorizeInlineReply() {
        for (header in listOf("From", "发件人", "Reply-To", "回复至", "Cc", "收件人")) {
            val conflict = item.copy(body = "$header: other@example.invalid\n请确认时间。")
            val preview = MailIntake.notifications(listOf(conflict), allowed).single().preview
            assertEquals(item.title, preview.sender)
            assertTrue(preview.address.isEmpty())
            assertFalse(MailReply.eligible(conflict, allowed))
            val reply = MailReply(conflict) { fail("ambiguous recipient"); MailReplyResult.UNKNOWN }
            assertEquals(MailReplyResult.EXPIRED, reply.confirm(conflict, "draft", "draft", allowed))
        }
        assertFalse(MailReply.eligible(item.copy(title = "one@example.invalid, two@example.invalid"), allowed))
    }
}
