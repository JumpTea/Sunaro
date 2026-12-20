// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.mail.*
import org.junit.Assert.*
import org.junit.Test

class MailBriefTest {
    private val account = MailAccount("sample", "sample@example.org", MailCheck.OK, MailCheck.OK, 0)
    private fun row(id: Long, subject: String, answered: Boolean = false) = AccountHeader(account,
        InboxHeader(InboxKey(account.id, account.version, 10), id, subject, "Team",
            "Thu, 01 Jan 2026 04:00:00 GMT", answeredFlag = answered))

    @Test fun briefPreservesOrdinalsAndSkipsNotificationsAndAnsweredMail() {
        val rows = listOf(row(8, "自动通知：请确认"), row(7, "日程", true), row(6, "请回复"), row(5, "会议"))
        val text = mailBrief(MailPeriod.TODAY, rows, CombinedInbox(rows, emptyList()))
        assertTrue("今天查到 4 封" in text && "第3、4封" in text)
        assertFalse("请回复" in text || account.address in text)
    }

    @Test fun emptyPartialSliceDoesNotClaimTheMailboxIsEmpty() {
        val result = CombinedInbox(emptyList(), listOf(account), interrupted = setOf(account))
        val text = mailBrief(null, emptyList(), result)
        assertTrue("不完整" in text && "部分邮箱未读到" in text && "暂未" in text)
        assertFalse("没有" in text)
    }
}
