// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.core.letters.ToolWorkflow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MailMeetingsTest {
    private val account = MailAccount("id", "sample@qq.com", MailCheck.OK, MailCheck.OK, 0)
    private val header = InboxHeader(InboxKey(account.id, account.version, 11), 42, "项目例会", "team", "")
    private val body = "会议日期 2030年12月18日 14:30"
    private val now = 1800000000000L

    @Test fun previewIsNotApprovalAndRejectsAmbiguousDates() {
        val proofs = MailMeetings()
        val step = proofs.preview(header, body, now)!!
        assertFalse(proofs.current(step, now))
        assertEquals(44, step.mailVersion!!.length)
        assertFalse(step.toString().contains(account.address))
        for (unsafe in listOf("明天 14:30", "12月18日 14:30", "取消$body", "$body 或 14:45", "验证码 $body",
            body.repeat(15))) assertNull(proofs.preview(header, unsafe, now))
    }

    @Test fun onlySameMessageAndTimeCanRenewAcrossRestart() {
        val proofs = MailMeetings()
        val step = proofs.approve(account, header, body, now)!!
        assertTrue(proofs.current(step, now))
        assertFalse(proofs.current(step, now + 900000))
        assertFalse(proofs.current(step.copy(start = step.start!! + 1), now))
        val flow = ToolWorkflow().enqueue(listOf(step))!!
        assertNull(flow.enqueue(listOf(step)))
        val restored = MailMeetings()
        assertFalse(restored.current(step, now))
        restored.approve(account, header, "$body 改", now)
        assertFalse(restored.current(step, now))
        restored.approve(account, header, body, now)
        assertTrue(restored.current(step, now))
        restored.retain(listOf(account.copy(version = "replaced")))
        assertFalse(restored.current(step, now))
    }

    @Test fun pauseInvalidatesMeetingEvenIfMailboxThenResumes() = runBlocking {
        val manager = MailAccounts(object : MailVault {
            override fun load() = VaultSnapshot(listOf(MailCredential(account, "fake-only")))
            override fun write(id: String, value: MailCredential?) = true
        })
        val step = manager.approveMeeting(account, header, body, now)!!
        assertEquals(MailChange.SAVED, manager.change(account, false))
        assertFalse(manager.meetings.current(step, now))
        assertEquals(MailChange.SAVED, manager.change(manager.list().single(), false))
        assertNull(manager.approveMeeting(manager.list().single(), header, body, now))
        assertNull(manager.approveMeeting(account, header, body, now))
    }
}
