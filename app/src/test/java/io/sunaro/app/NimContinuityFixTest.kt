// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.AppStep
import io.sunaro.app.core.letters.NimTool
import io.sunaro.app.core.mail.*
import io.sunaro.app.ui.letters.ConnectorChat
import io.sunaro.app.ui.letters.HANDOFF_TTL_MS
import io.sunaro.app.ui.letters.HandoffKind
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class NimContinuityFixTest {
    private val account = MailAccount("sender", "sender@qq.com", MailCheck.OK, MailCheck.OK, 0)
    private val stamp = DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now())
    private val row = AccountHeader(account, InboxHeader(InboxKey(account.id, account.version, 8), 23,
        "会议确认", "Display only", stamp))
    private val origin = ReplyOrigin(account.id, account.version, 8, 23, "test@example.org", "<one@example.org>")
    private val contents = mutableListOf<MailCredential>()
    private var sends = 0
    private var bodyText = "秘密原信正文"
    private val vault = object : MailVault {
        override fun load() = VaultSnapshot(contents.toList())
        override fun write(id: String, value: MailCredential?): Boolean {
            contents.removeAll { it.account.id == id }
            if (value != null) contents.add(value)
            return true
        }
    }
    private val provider = object : MailProvider {
        override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
        override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?) =
            InboxPage(MailCheck.OK, listOf(row.header))
        override suspend fun body(account: MailAccount, code: String, header: InboxHeader) =
            MailBody(MailCheck.OK, bodyText, reply = origin)
        override suspend fun send(message: MailSubmission, code: String): Delivery {
            sends++
            return Delivery.ACCEPTED
        }
    }

    private fun bind() {
        contents.add(MailCredential(account, "fixture"))
    }

    private suspend fun ConnectorChat.say(text: String, local: (NimPlan) -> String = { "此功能暂不可用。" }) {
        assertTrue(accept(text, HomeMailRequest.nim(text), local = local))
        withTimeout(5000) { while (busy) yield() }
    }

    private suspend fun ConnectorChat.settle() {
        withTimeout(5000) { while (busy) yield() }
    }

    @Test fun briefSnapshotKeepsCalendarMailAndTasksInHistory() = runBlocking {
        bind()
        val agenda = "待处理 · 1\n• 明天的项目会议"
        val chat = ConnectorChat(MailAccounts(vault, provider), this, { true }) { _, _ -> null }
        chat.readSlots = { _, _ -> emptyList() }
        chat.say("今日简报") { action -> if (action == NimPlan.Agenda) agenda else "此功能暂不可用。" }
        val calendar = chat.time
        val summary = chat.summary
        val tasks = chat.message
        assertTrue(calendar.contains("今天"))
        assertTrue(summary.contains("今天"))
        assertEquals(agenda, tasks)
        assertTrue(chat.history.none { it.brief != null })

        chat.say("第一封")
        val snapshot = chat.history.mapNotNull { it.brief }.single()
        assertEquals(calendar, snapshot.calendar)
        assertEquals(summary, snapshot.summary)
        assertEquals(summary, snapshot.mail)
        assertEquals(tasks, snapshot.tasks)
        val card = snapshot.text()
        assertTrue(card.contains("日程") && card.contains(calendar))
        assertTrue(card.contains("来信") && card.contains(summary))
        assertTrue(card.contains("待办") && card.contains(tasks))
        assertFalse(card.contains("未读取"))
        assertEquals(0, sends)

        // The non-Read reset path must preserve the same complete brief snapshot too.
        chat.say("今日简报") { action -> if (action == NimPlan.Agenda) agenda else "此功能暂不可用。" }
        val latest = chat.time to chat.summary
        chat.say("还剩什么") { action -> if (action == NimPlan.Agenda) agenda else "此功能暂不可用。" }
        val preserved = chat.history.mapNotNull { it.brief }.last()
        assertEquals(latest.first, preserved.calendar)
        assertEquals(latest.second, preserved.summary)
        assertEquals(agenda, preserved.tasks)
    }

    @Test fun explicitConnectReturnRechecksRealAccountsAndGivesFeedback() = runBlocking {
        val chat = ConnectorChat(MailAccounts(vault, provider), this, { false }) { _, _ -> null }
        chat.say("连接邮箱")
        assertEquals(NimPlan.ConnectMail, chat.tool)
        assertTrue(chat.claimLaunch(NimPlan.ConnectMail))
        chat.resumeMailbox()
        chat.settle()
        assertTrue(chat.message.contains("仍未绑定"))
        assertTrue(chat.manage)

        bind()
        chat.say("连接邮箱")
        assertTrue(chat.claimLaunch(NimPlan.ConnectMail))
        chat.resumeMailbox()
        chat.settle()
        assertTrue(chat.message.contains("已连接"))
        assertTrue(chat.message.contains("查信"))
        assertTrue(chat.message.contains("写信"))
        assertFalse(chat.manage)
        assertEquals(0, sends)
    }

    @Test fun retryFromManageButtonAfterFailedConnectStillReportsConnected() = runBlocking {
        val chat = ConnectorChat(MailAccounts(vault, provider), this, { false }) { _, _ -> null }
        chat.say("连接邮箱")
        assertTrue(chat.claimLaunch(NimPlan.ConnectMail))
        chat.resumeMailbox()
        chat.settle()
        assertTrue(chat.message.contains("仍未绑定"))
        assertTrue(chat.manage)

        bind()
        chat.resumeMailbox()
        chat.settle()
        assertTrue(chat.message.contains("已连接"))
        assertFalse(chat.manage)
        assertEquals(0, sends)
    }

    @Test fun accountHandoffAcrossStopStillResumesConnectCheck() = runBlocking {
        var now = 1_000_000L
        val chat = ConnectorChat(MailAccounts(vault, provider), this, { false }) { _, _ -> null }
        chat.clock = { now }
        chat.say("连接邮箱")
        assertTrue(chat.claimLaunch(NimPlan.ConnectMail))
        chat.armAccountHandoff(now)
        chat.stopForBackground(now + 1_000)
        assertFalse(chat.active)
        val receipt = requireNotNull(chat.handoffReceipt)
        assertEquals(HandoffKind.ACCOUNT, receipt.kind)
        assertFalse(receipt.text().contains(account.address))
        assertFalse(receipt.text().contains("fixture"))
        assertNotNull(chat.resumeFromBackground(now + 2_000))

        bind()
        chat.resumeMailbox()
        chat.settle()
        assertTrue(chat.handoffReceipt?.status?.contains("已连接") == true)
        assertFalse(chat.manage)
    }

    @Test fun briefMissingMailboxResumesAfterConnectWithoutLosingCalendarOrTasks() = runBlocking {
        val agenda = "待处理 · 1\n• 明天的项目会议"
        val chat = ConnectorChat(MailAccounts(vault, provider), this, { true }) { _, _ -> null }
        chat.readSlots = { _, _ -> emptyList() }
        chat.say("今日简报") { action -> if (action == NimPlan.Agenda) agenda else "此功能暂不可用。" }
        assertTrue(chat.summary.contains("还没有可读取的邮箱"))
        assertTrue(chat.manage)
        val calendar = chat.time
        assertTrue(calendar.contains("今天"))
        assertEquals(agenda, chat.message)

        // Returning without a valid mailbox must keep the completed parts and ask to connect again.
        chat.resumeMailbox()
        chat.settle()
        assertTrue(chat.summary.contains("仍未绑定"))
        assertTrue(chat.manage)
        assertEquals(calendar, chat.time)
        assertEquals(agenda, chat.message)

        bind()
        chat.resumeMailbox()
        chat.settle()
        assertFalse(chat.manage)
        assertEquals(1, chat.rows.size)
        assertFalse(chat.summary.contains("还没有"))
        val summary = chat.summary
        assertEquals(calendar, chat.time)
        assertEquals(agenda, chat.message)

        chat.say("第一封")
        val brief = chat.history.mapNotNull { it.brief }.single()
        assertEquals(calendar, brief.calendar)
        assertEquals(summary, brief.summary)
        assertEquals(agenda, brief.tasks)
        assertTrue(brief.text().contains(calendar))
        assertTrue(brief.text().contains(summary))
        assertTrue(brief.text().contains(agenda))
        assertNotNull(chat.body)
        assertEquals(0, sends)
    }

    @Test fun failedAccountHandoffKeepsReceiptAndRetrySucceeds() = runBlocking {
        var now = 3_000_000L
        val chat = ConnectorChat(MailAccounts(vault, provider), this, { false }) { _, _ -> null }
        chat.clock = { now }
        chat.say("连接邮箱")
        assertTrue(chat.claimLaunch(NimPlan.ConnectMail))
        chat.armAccountHandoff(now)
        chat.stopForBackground(now + 500)
        assertEquals(HandoffKind.ACCOUNT, chat.handoffReceipt?.kind)
        chat.resumeMailbox()
        chat.settle()
        assertFalse(chat.active)
        assertTrue(chat.manage)
        assertTrue(chat.handoffReceipt?.status?.orEmpty()?.contains("仍未绑定") == true)
        assertFalse(chat.handoffReceipt?.text().orEmpty().contains(account.address))

        bind()
        chat.resumeMailbox()
        chat.settle()
        assertFalse(chat.manage)
        assertTrue(chat.handoffReceipt?.status?.orEmpty()?.contains("已连接") == true)
        assertEquals(0, sends)
    }

    @Test fun expiredNonGapCalendarWindowIsRejectedWithoutReadingCalendar() = runBlocking {
        val zone = ZoneId.systemDefault()
        val late = LocalDate.now(zone).atTime(23, 0).atZone(zone).toInstant().toEpochMilli()
        var calendarReads = 0
        val chat = ConnectorChat(MailAccounts(vault, provider), this, { true }) { _, _ ->
            calendarReads++
            false
        }
        chat.clock = { late }
        chat.say("今天下午三点有空吗")
        assertTrue(chat.time.contains("这个时段已经过去了"))
        assertFalse(chat.time.contains("没有忙碌"))
        assertFalse(chat.time.contains("冲突"))
        assertEquals(0, calendarReads)
        assertEquals(0, sends)
    }

    @Test fun aNumberedMailCanBecomeAMeetingWithAnExplicitLeadInOneLocalTurn() = runBlocking {
        bind()
        bodyText = "会议日期 2099年12月18日 14:30"
        val chat = ConnectorChat(MailAccounts(vault, provider), this, { false }) { _, _ -> null }
        chat.say("查信")
        val command = "把第一封邮件里的会议加入日历，提前 15 分钟提醒我"
        assertNull(chat.modelInput(command, HomeMailRequest.nim(command)))
        chat.say(command)
        assertEquals(row.header, chat.selected?.header)
        val draft = requireNotNull(chat.meeting)
        assertEquals(15, chat.meetingLead)
        assertTrue(chat.message.contains("14:15"))
        assertTrue(chat.verifyMeeting(draft))
        chat.say("把这封邮件加入日历并提前半小时提醒我")
        assertFalse(chat.verifyMeeting(draft))
        assertEquals(30, chat.meetingLead)
        assertTrue(chat.message.contains("14:00"))
        chat.say("加入日历")
        assertNull(chat.meetingLead)
        assertNotNull(chat.meeting)
        chat.say("把第二封邮件里的会议加入日历，提前半小时提醒我")
        assertNull(chat.meeting)
        assertTrue(chat.message.contains("哪封"))
        assertEquals(0, sends)
    }

    @Test fun expiredCompoundMeetingCannotRollForwardOrLoseTheRequestedReminder() = runBlocking {
        bind()
        bodyText = "会议日期 2099年12月18日 14:30"
        var time = java.time.LocalDateTime.of(2099, 12, 18, 14, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val chat = ConnectorChat(MailAccounts(vault, provider), this, { false }) { _, _ -> null }
        chat.clock = { time }
        chat.say("查信")
        chat.say("把第一封加入日历，提前半小时提醒我")
        assertNull(chat.meeting)
        assertTrue(chat.message.contains("时间已过"))
        chat.say("把这封加到日历，提前几分钟提醒我")
        assertNull(chat.meeting)
        chat.say("把这封加到日历，提前十分钟提醒我")
        val action = requireNotNull(chat.meeting)
        time += 15 * 60_000
        assertFalse(chat.verifyMeeting(action))
        assertNull(chat.meeting)
        assertEquals(0, sends)
    }

    @Test fun meetingLinkRevalidatesAccountAndVersionBeforeHandoff() = runBlocking {
        bind()
        bodyText = "会议日期 2099年12月18日 14:30"
        val accounts = MailAccounts(vault, provider)
        val chat = ConnectorChat(accounts, this, { false }) { _, _ -> null }
        chat.say("查信")
        chat.say("第一封")
        chat.say("把这封邮件加入日历")
        val action = requireNotNull(chat.meeting)
        assertTrue(chat.verifyMeeting(action))
        assertSame(action, chat.meeting)
        assertEquals(MailChange.SAVED, accounts.change(accounts.list().single(), false))
        assertFalse(chat.verifyMeeting(action))
        assertNull(chat.meeting)
        assertNull(chat.body)
        assertTrue(chat.message.contains("重新读取原信"))
        assertEquals(0, sends)
    }

    @Test fun meetingDraftExpiresWhenItsStartTimePasses() = runBlocking {
        bind()
        bodyText = "会议日期 2099年12月18日 14:30"
        var now = 4_000_000_000_000L
        val chat = ConnectorChat(MailAccounts(vault, provider), this, { false }) { _, _ -> null }
        chat.clock = { now }
        chat.say("查信")
        chat.say("第一封")
        chat.say("把这封邮件加入日历")
        val action = requireNotNull(chat.meeting)
        now = requireNotNull(action.step.start) + 1
        assertFalse(chat.verifyMeeting(action))
        assertNull(chat.meeting)
        assertTrue(chat.message.contains("会议时间已过"))
        assertEquals(0, sends)
    }

    @Test fun handoffKeepsOnlyNonSensitiveReceiptAndOrdinaryStopClearsEverything() = runBlocking {
        bind()
        val chat = ConnectorChat(MailAccounts(vault, provider), this, { true }) { _, _ -> null }
        var now = 2_000_000L
        chat.clock = { now }
        chat.say("查信")
        chat.say("第一封")
        chat.say("回第一封，说机密回复内容")
        assertEquals("秘密原信正文", chat.body?.text)
        assertTrue(chat.reply?.body.orEmpty().contains("机密回复内容"))

        val sms = PhoneAction.Draft(AppStep(NimTool.SMS, "12025550100", "秘密短信正文"), "短信", "12025550100\n秘密短信正文")
        chat.armExternalHandoff(sms, now)
        chat.stopForBackground(now + 1_000)
        assertFalse(chat.active)
        assertNull(chat.body)
        assertNull(chat.reply)
        assertNull(chat.selected)
        assertTrue(chat.rows.isEmpty())
        assertTrue(chat.history.isEmpty())
        assertTrue(chat.summary.isEmpty())
        assertTrue(chat.time.isEmpty())
        assertTrue(chat.message.isEmpty())
        val receipt = requireNotNull(chat.handoffReceipt)
        assertEquals(HandoffKind.EXTERNAL, receipt.kind)
        assertEquals("短信", receipt.action)
        val envelopeText = receipt.action + receipt.status + receipt.text()
        assertFalse(envelopeText.contains("12025550100"))
        assertFalse(envelopeText.contains("秘密"))
        assertFalse(envelopeText.contains("机密"))
        assertFalse(envelopeText.contains(account.address))
        assertFalse(envelopeText.contains("fixture"))
        assertEquals(receipt, chat.resumeFromBackground(now + 2_000))
        assertEquals(0, sends)

        // A plain background transition without an active handoff clears everything with no receipt.
        now += 10_000
        chat.say("写邮件 secret@example.org 主题：机密主题 正文：机密草稿")
        assertTrue(chat.reply?.body.orEmpty().contains("机密草稿"))
        chat.stopForBackground(now + 1_000)
        assertFalse(chat.active)
        assertNull(chat.reply)
        assertNull(chat.body)
        assertTrue(chat.rows.isEmpty())
        assertTrue(chat.history.isEmpty())
        assertNull(chat.handoffReceipt)
        assertNull(chat.resumeFromBackground(now + 2_000))

        // Expired handoff markers are also treated as an ordinary background transition.
        chat.armHandoff(HandoffKind.EXTERNAL, "地图", "已交给地图查找。", now + 20_000)
        chat.stopForBackground(now + 20_000 + HANDOFF_TTL_MS + 1)
        assertNull(chat.handoffReceipt)
        assertNull(chat.resumeFromBackground(now + 20_000 + HANDOFF_TTL_MS + 2))

        // Map places never enter the minimal envelope.
        val map = PhoneAction.Map("西湖敏感地点")
        chat.armExternalHandoff(map, now + 30_000)
        chat.stopForBackground(now + 30_000 + 1_000)
        val mapReceipt = requireNotNull(chat.handoffReceipt)
        assertFalse((mapReceipt.action + mapReceipt.status + mapReceipt.text()).contains("西湖"))
        assertEquals("地图", mapReceipt.action)
        assertEquals(0, sends)
    }
}
