// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.NotificationFilterConfig
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.mail.*
import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import java.net.URLDecoder

class MailAssistantTest {
    private val from = "周老师 <reading+group@example.invalid>"
    private val sample = "发件人：$from\r\n收件人：小宋 <someone@example.invalid>\r\n主题：读书会改期\r\n\r\n" +
        "你好！周五下午三点在阅览室。能否参加，请尽快确认。"
    private val allowed = InboxAccess(notifications = true)
    private val notice = InfoItem("letter", InfoSourceKind.NOTIFICATION, "com.google.android.gm", "Mail",
        from, "读书会改期\n周五下午三点在阅览室，请确认。", timestamp = 123)

    @Test fun clearHeadersAndTimingAreUsefulWithoutInferringRecipientsFromBody() {
        val mail = requireNotNull(MailIntake.parse(sample))
        assertEquals(from, mail.sender)
        assertEquals("reading+group@example.invalid", mail.address)
        assertEquals("读书会改期", mail.subject)
        assertEquals("周五下午三点", mail.timeCue)
        assertTrue(mail.needsReply)
        assertTrue(mail.important)
        assertEquals("能否参加，请尽快确认。", mail.highlight)
        assertFalse(mail.body.contains("someone"))
        val draft = MailDraft.from(mail, "谢谢，收到")
        assertEquals("Re: 读书会改期", draft.subject)
        assertEquals(mail.address, draft.to)
        val accept = ReplyTone.ACCEPT.draft(mail) { if (it == R.string.mail_accept_time) "确认 %1\$s" else "OK" }
        assertEquals("确认 周五下午三点", accept)
    }

    @Test fun noTimeInventedOrDeadlinePassedAsAnAppointment() {
        val mail = requireNotNull(MailIntake.parse("主题：核对资料\n请明天下午四点前回复"))
        assertEquals("明天下午四点前", mail.timeCue)
        assertFalse(mail.canConfirmTime)
        assertEquals("generic", ReplyTone.ASK.draft(mail) { if (it == R.string.mail_ask_body) "generic" else "wrong" })
        assertTrue(MailIntake.parse("麻烦核对订单，要确认吗？")!!.timeCue.isEmpty())
    }

    @Test fun rescheduledInvitationsDoNotSuggestConfirmingTheSupersededTime() {
        val revised = requireNotNull(MailIntake.parse("主题：周四读书会\n会议改到周五下午三点。"))
        assertFalse(revised.canConfirmTime)
        assertTrue(revised.timeCue.isEmpty())
        val precise = requireNotNull(MailIntake.parse("主题：周五读书会\n周五下午三点见。"))
        assertTrue(precise.canConfirmTime)
        assertEquals("周五下午三点", precise.timeCue)
    }

    @Test fun englishHeadersAndQuotedChainsRespectFirstMessageBoundaries() {
        val parsed = requireNotNull(MailIntake.parse(
            "From: Team <fiction@example.invalid>\nSubject: Re: schedule\n\nPlease confirm the venue.\n" +
            "-----Original Message-----\nFrom: Other <wrong@example.invalid>\nUrgent!"))
        assertTrue(parsed.needsReply)
        assertFalse(parsed.important)
        assertEquals("fiction@example.invalid", parsed.address)
        assertEquals("Please confirm the venue.", parsed.body)
        assertEquals("Re: schedule", MailDraft.from(parsed, "first").subject)
        assertTrue(MailIntake.parse("Subject: reading\n\n请回复到 contact@example.invalid")!!.address.isEmpty())
        assertTrue(MailIntake.parse("主题：问题\n\nFrom: fake@example.invalid")!!.address.isEmpty())
    }

    @Test fun notificationPrivacyMustSurviveRevocationMuteAndAppLabelSpoofing() {
        val preview = MailIntake.notifications(listOf(notice), allowed).single()
        assertEquals("reading+group@example.invalid", preview.preview.address)
        assertEquals("读书会改期", preview.preview.subject)
        assertTrue(preview.preview.needsReply)
        assertTrue(MailIntake.notifications(listOf(notice), InboxAccess()).isEmpty())
        val muted = allowed.copy(filter = NotificationFilterConfig(mutedPackages = setOf(notice.sourcePkg)))
        assertTrue(MailIntake.notifications(listOf(notice), muted).isEmpty())
        val others = listOf(notice.copy(sourcePkg = "not.a.mail.app", sourceLabel = "Gmail"),
            notice.copy(kind = InfoSourceKind.CALL_LOG), notice.copy(kind = InfoSourceKind.TRANSCRIPT),
            notice.copy(title = "3 封新邮件"), notice.copy(title = "8 new messages"), notice.copy(body = ""))
        assertTrue(MailIntake.notifications(others, allowed.copy(calls = true, folder = "yes")).isEmpty())
    }

    @Test fun sensitiveContentIsExcludedEvenWhenBroaderNotificationFilterIsOff() {
        val access = allowed.copy(filter = NotificationFilterConfig(blockOtpCodes = false))
        for (secret in listOf("验证码 123 456", "登录码", "一次性密码", "Verification Code", "sign-in link",
            "Security code", "One-Time Password", "recover password token=example", "OTP", "动态口令",
            "-----BEGIN " + "PRIVATE KEY-----", "重置密码")) {
            assertEquals(secret, MailBlock.SENSITIVE, MailIntake.blocked("$sample\n$secret"))
            assertTrue(MailIntake.notifications(listOf(notice.copy(title = secret)), access).isEmpty())
            assertTrue(MailIntake.notifications(listOf(notice.copy(body = secret)), access).isEmpty())
            assertNull(MailDraft("test@example.invalid", "地址核对", secret).mailto())
        }
    }

    @Test fun groupNoticesDuplicateHeadersAndAutomaticSendersAreNeverTrustedAsReplyAddresses() {
        val examples = listOf(
            "From: robot@example.invalid\nReply-To: other@example.invalid\nHello",
            "发件人：联系人 <first@example.invalid>\n发件人: second@example.invalid\nhello",
            "From: first@example.invalid,second@example.invalid\nHello",
            "发件人：请勿回复 <noreply@example.invalid>\n请回复",
            "From: Team <no-reply@example.invalid>\nCan you confirm?"
        )
        for (text in examples) assertEquals("", MailIntake.parse(text)!!.address)
        for (text in examples.takeLast(2)) {
            assertTrue(MailIntake.parse(text)!!.noReply)
            assertFalse(MailIntake.parse(text)!!.needsReply)
        }
        val fakeHeader = notice.copy(body = "From: other@example.invalid\nSubject: Hi\nPlease reply")
        assertTrue(MailIntake.notifications(listOf(fakeHeader), allowed).single().preview.address.isEmpty())
    }

    @Test fun urgentPendingItemsAppearBeforeOrdinaryAndHandledMailWithDedupeAndBoundedRetention() {
        val more = List(60) { notice.copy(id = "m$it", timestamp = 100L + it, body = "每周读书清单 $it") }
        val reported = notice.copy(id = "handled", timestamp = 999, handled = true, body = "紧急，请确认")
        val urgent = notice.copy(id = "urgent", body = "截止时间有变化")
        val duplicate = notice.copy(id = "same")
        val review = MailIntake.notifications(listOf(reported, urgent, notice, duplicate) + more, allowed)
        assertEquals(40, review.size)
        assertEquals("letter", review.first().item.id)
        assertEquals("urgent", review[1].item.id)
        assertEquals("m59", review[2].item.id)
        assertTrue(review.none { it.item.handled || it.item.id == "same" })
    }

    @Test fun sizeAndUnicodeBoundariesRejectBrokenAndHiddenText() {
        assertEquals(MailBlock.EMPTY, MailIntake.blocked(" \n "))
        assertEquals(MailBlock.TOO_LONG, MailIntake.blocked("a".repeat(12_001)))
        assertEquals(MailBlock.INVALID, MailIntake.blocked("oops\u0000"))
        assertEquals(MailBlock.INVALID, MailIntake.blocked("a\u202Eexample"))
        assertEquals(MailBlock.INVALID, MailIntake.blocked("broken\uD800"))
        val preview = requireNotNull(MailIntake.parse("李".repeat(118) + "🌿正文"))
        assertFalse(preview.subject.contains('\uD83C'))
        assertTrue(preview.subject.endsWith("…"))
        assertNotNull(MailIntake.parse("a".repeat(12_000)))
    }

    @Test fun addressCannotInsertRecipientsHeadersOrOtherSchemes() {
        val valid = MailDraft("topic+reading@example.invalid", "主题", "正文")
        assertTrue(valid.validTo)
        for (wrong in listOf("", "mailto:test@example.invalid", "a@example.invalid?cc=b@example.invalid",
            "a@example.invalid,b@example.invalid", "a@example.invalid\nbcc:other@example.invalid",
            "topic%40test@example.invalid", "a@example.", "a@example", "a@-b.invalid",
            "a..b@example.invalid", ".me@example.invalid", "a@b..example.invalid", "name <a@example.invalid>")) {
            assertNull(wrong, valid.copy(to = wrong).mailto())
        }
        for (bad in listOf("\tBcc: x", "subject%0aheader", "subject%250Dheader", "first\r\nsecond",
            "x".repeat(161), "", "验证码 111111")) assertNull(valid.copy(subject = bad).mailto())
        assertNull(valid.copy(body = "x".repeat(2001)).mailto())
        assertNull(valid.copy(body = "first\rsecond").mailto())
    }

    @Test fun mailtoEncodesOnlyVisibleDraftWithNoOriginalTextOrExtraHeaders() {
        val result = requireNotNull(MailDraft("name+book@example.invalid",
            "Re: 汉字 & ?cc=other@example.invalid#标题", "小组 + 讨论\n&bcc=hidden@example.invalid 🌱").mailto())
        assertEquals("mailto", URI.create(result).scheme)
        assertTrue(result.startsWith("mailto:name%2Bbook@example.invalid?subject="))
        assertFalse(result.contains("#"))
        val values = result.substringAfter("?").split("&")
        assertEquals(listOf("subject", "body"), values.map { it.substringBefore("=") })
        assertEquals("Re: 汉字 & ?cc=other@example.invalid#标题", URLDecoder.decode(values.first().substringAfter("="), "UTF-8"))
        assertEquals("小组 + 讨论\r\n&bcc=hidden@example.invalid 🌱", URLDecoder.decode(values.last().substringAfter("="), "UTF-8"))
        val draft = MailDraft.from(requireNotNull(MailIntake.parse(sample)), "新草稿")
        assertFalse(URLDecoder.decode(draft.mailto()!!, "UTF-8").contains("阅览室"))
    }
}
