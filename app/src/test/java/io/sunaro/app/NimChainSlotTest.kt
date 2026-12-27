// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.AgentIntent
import io.sunaro.app.core.connectors.NimConnectorCommands
import io.sunaro.app.core.hub.BusySlot
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.*
import io.sunaro.app.ui.letters.CaptureCommit
import io.sunaro.app.ui.letters.CaptureReceipt
import io.sunaro.app.ui.letters.ConnectorChat
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class NimChainSlotTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    // Monday 2026-12-28 09:00 Asia/Shanghai
    private val today = LocalDate.of(2026, 12, 28)
    private fun at(day: LocalDate, hour: Int, minute: Int = 0) =
        day.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
    private val now = at(today, 9, 0)

    private val account = MailAccount("sample", "sample@qq.com", MailCheck.OK, MailCheck.OK, 0)
    private val key = InboxKey(account.id, account.version, 17)
    private val headers = listOf("本周进度", "评审要求").mapIndexed { i, title ->
        InboxHeader(key, 2L - i, title, "项目组", "")
    }
    private val mailBody = "待办事项：\n- [ ] 核对文案，保留链接\n- [ ] 确认排期"

    private fun CoroutineScope.chat(busyProvider: (Long, Long) -> List<BusySlot>?): ConnectorChat {
        val accounts = MailAccounts(object : MailVault {
            override fun load() = VaultSnapshot(listOf(MailCredential(account, "fixture")))
            override fun write(id: String, value: MailCredential?) = false
        }, object : MailProvider {
            override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
            override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?) =
                InboxPage(MailCheck.OK, headers)
            override suspend fun body(account: MailAccount, code: String, header: InboxHeader) =
                MailBody(MailCheck.OK, mailBody)
            override suspend fun send(message: MailSubmission, code: String): Delivery = error("no send")
        })
        return ConnectorChat(accounts, this, { true }) { _, _ -> error("no direct calendar") }.apply {
            clock = { now }
            localZone = { zone }
            captureAllowed = { true }
            readSlots = busyProvider
        }
    }

    private suspend fun ConnectorChat.idle() = withTimeout(5000) { while (busy) delay(5) }
    private suspend fun ConnectorChat.say(input: String) {
        assertTrue(input, accept(input, HomeMailRequest.nim(input)))
        idle()
    }

    @Test fun slotParserHandlesDatesDurationsAndRejectsUnsafeInputs() {
        val tmr = requireNotNull(SlotParser.parseExplicit("明天下午半小时"))
        assertEquals(1, tmr.dayOffset)
        assertEquals(DayPart.AFTERNOON, tmr.part)
        assertEquals(30, tmr.durationMinutes)
        assertEquals("明天下午 · 半小时", tmr.summary())
        val resolved = requireNotNull(tmr.resolve(now, zone))
        assertEquals(at(today.plusDays(1), 12), resolved.start)
        assertEquals(at(today.plusDays(1), 18), resolved.end)
        assertEquals("半小时", resolved.durationLabel())

        assertEquals(60, SlotParser.parseExplicit("后天上午一小时")?.durationMinutes)
        assertEquals(30, SlotParser.parseExplicit("今天晚上30分钟")?.durationMinutes)
        assertEquals(45, SlotParser.parseExplicit("下周一上午45分钟")?.durationMinutes)
        assertEquals(90, SlotParser.parseExplicit("12月30日下午90分钟")?.durationMinutes)
        assertEquals(30, SlotParser.parseExplicit("半个小时")?.durationMinutes)
        assertEquals(15, SlotParser.parseExplicit("一刻钟")?.durationMinutes)
        assertEquals(120, SlotParser.parseExplicit("两小时")?.durationMinutes)

        // Reject timezone cues, invalid durations, ranges and past weekdays without 下周.
        assertNull(SlotParser.parseExplicit("北京时间明天下午半小时"))
        assertNull(SlotParser.parseExplicit("明天下午0分钟"))
        assertNull(SlotParser.parseExplicit("明天下午5小时"))
        assertNull(SlotParser.parseExplicit("明天下午两点到四点"))
        assertNull(SlotParser.parseExplicit("明天下午500分钟"))
        val tuesday = at(today.plusDays(1), 9, 0)
        assertNull(SlotParser.parseExplicit("周一上午半小时")?.resolve(tuesday, zone))
        assertNotNull(SlotParser.parseExplicit("下周一上午半小时")?.resolve(tuesday, zone))

        // ReDoS sanity check on very long input.
        assertNull(SlotParser.parseExplicit("明天".repeat(80)))

        // Switch commands
        assertEquals(SlotSwitch.Cancel, SlotParser.parseSwitchCommand("取消后续"))
        assertEquals(SlotSwitch.NextInWindow, SlotParser.parseSwitchCommand("换时间"))
        assertTrue(SlotParser.parseSwitchCommand("换成后天上午一小时") is SlotSwitch.ChangeWindow)
    }

    @Test fun chainedCaptureCommandSeparatesMailIndexItemIndexAndWindow() {
        val cmd = requireNotNull(CaptureCommand.parse("把第二封里的待办列出来，再给第一项找明天下午半小时"))
        assertTrue(cmd.fromMail)
        assertFalse(cmd.unclear)
        assertEquals(CaptureKind.CHECKLIST, cmd.kind)
        assertEquals(1, cmd.index(-1, 2))
        val follow = requireNotNull(cmd.followUpSlot)
        assertEquals(0, follow.itemIndex)
        assertEquals(1, follow.spec.dayOffset)
        assertEquals(DayPart.AFTERNOON, follow.spec.part)
        assertEquals(30, follow.spec.durationMinutes)
        assertEquals(NimPlan.Capture, NimRegistry.direct("把第二封里的待办列出来，再给第一项找明天下午半小时"))
        assertNull(AgentIntent.modelText("把第二封里的待办列出来，再给第一项找明天下午半小时", null))
        assertFalse(AgentIntent.shareable("把第二封里的待办列出来，再给第一项找明天下午半小时"))

        val second = requireNotNull(CaptureCommand.parse("把第一封邮件里的待办整理成清单，然后给第二条安排后天上午一小时"))
        assertEquals(0, second.index(-1, 2))
        assertEquals(1, second.followUpSlot?.itemIndex)
        assertEquals(2, second.followUpSlot?.spec?.dayOffset)
        assertEquals(DayPart.MORNING, second.followUpSlot?.spec?.part)
        assertEquals(60, second.followUpSlot?.spec?.durationMinutes)

        // Dangerous step 2 stays local and unclear — never sent to model.
        val mixed = requireNotNull(CaptureCommand.parse("把第二封里的待办列出来，再发给张三"))
        assertTrue(mixed.unclear)
        assertNull(mixed.followUpSlot)
        assertNull(AgentIntent.modelText("把第二封里的待办列出来，再发给张三", null))

        // Connector command recognition for date/duration todo slot searches.
        assertEquals(
            NimConnectorCommands.ConnectorCommand.ProactiveCheck,
            NimConnectorCommands.parse("给待办找明天下午半小时的空档")
        )
        assertEquals(
            NimConnectorCommands.ConnectorCommand.ProactiveCheck,
            NimConnectorCommands.parse("帮待办找后天上午一小时的空档")
        )
    }

    @Test fun gapsInWindowAndFirstSlotSupportThirtyMinuteDurationAndStepExclusion() {
        val tomorrow = today.plusDays(1)
        val query = requireNotNull(SlotParser.parseExplicit("明天下午半小时")?.resolve(now, zone))
        // Busy except 13:00-13:35 (35 min gap: fits 30m, does not fit 60m).
        val busy = listOf(
            BusySlot(at(tomorrow, 12, 0), at(tomorrow, 13, 0)),
            BusySlot(at(tomorrow, 13, 35), at(tomorrow, 18, 0))
        )
        val gaps30 = NimFollowups.gapsInWindow(now, query.start, query.end, 30, busy)
        assertEquals(1, gaps30.size)
        val gaps60 = NimFollowups.gapsInWindow(now, query.start, query.end, 60, busy)
        assertTrue(gaps60.isEmpty())

        val first = requireNotNull(NimFollowups.firstSlot(now, query, busy))
        assertEquals(at(tomorrow, 13, 0), first.startAt)
        assertEquals(at(tomorrow, 13, 30), first.endAt)
        assertNull(NimFollowups.firstSlot(now, query, busy, excludeStarts = setOf(first.startAt)))

        val step = AppStep(NimTool.CALENDAR, "", "核对文案", first.startAt, durationMinutes = 30)
        assertTrue(step.valid())
        val args = ToolWorkflow(steps = listOf(step), reservation = "slot-check").calendarArguments()
        assertArrayEquals(arrayOf("核对文案", first.startAt.toString(), first.endAt.toString()), args)
    }

    @Test fun chainedLifecycleSupportsSwitchChangeWindowConflictRetryCancelAndSkip() = runBlocking {
        val tomorrow = today.plusDays(1)
        val dayAfter = today.plusDays(2)
        var calendarReads = 0
        var busyList: List<BusySlot> = listOf(BusySlot(at(tomorrow, 12, 0), at(tomorrow, 13, 0)))

        val c = chat { _, _ ->
            calendarReads++
            busyList
        }
        c.say("查信")
        c.say("把第二封里的待办列出来，再给第一项找明天下午半小时")
        val review = requireNotNull(c.capture)
        val follow = requireNotNull(review.followUpSlot)
        assertEquals(listOf("核对文案，保留链接", "确认排期"), review.initial.lines)

        // Step 1 + Step 2: checklist saved once, then 13:00-13:30 proposed.
        var savedCount = 0
        c.saveCapture(review, review.initial, followUp = follow) {
            savedCount++
            CaptureCommit.Saved(CaptureReceipt.Checklist)
        }
        c.idle()
        assertEquals(1, savedCount)
        assertEquals(1, calendarReads)
        val plan1 = requireNotNull(c.pendingSlot)
        assertEquals(0, plan1.itemIndex)
        assertEquals("核对文案，保留链接", plan1.itemTitle)
        assertEquals(at(tomorrow, 13, 0), plan1.slot?.startAt)
        assertEquals(at(tomorrow, 13, 30), plan1.slot?.endAt)

        // "换时间" steps to 13:30-14:00.
        c.say("换时间")
        val plan2 = requireNotNull(c.pendingSlot)
        assertEquals(at(tomorrow, 13, 30), plan2.slot?.startAt)
        assertEquals(at(tomorrow, 14, 0), plan2.slot?.endAt)

        // Inject conflict before opening calendar -> blocked, shows 重新找空档.
        busyList = listOf(
            BusySlot(at(tomorrow, 12, 0), at(tomorrow, 13, 0)),
            BusySlot(at(tomorrow, 13, 30), at(tomorrow, 14, 0))
        )
        var launched = false
        c.openSlotCalendarDraft { launched = true; true }
        c.idle()
        assertFalse(launched)
        assertTrue(requireNotNull(c.pendingSlot).conflict)

        // "换时间" finds 14:00-14:30.
        c.nextSlotForPlan()
        c.idle()
        val plan3 = requireNotNull(c.pendingSlot)
        assertFalse(plan3.conflict)
        assertEquals(at(tomorrow, 14, 0), plan3.slot?.startAt)
        assertEquals(at(tomorrow, 14, 30), plan3.slot?.endAt)

        // "换成后天上午一小时" updates window & duration to 60 min.
        busyList = emptyList()
        c.say("换成后天上午一小时")
        val plan4 = requireNotNull(c.pendingSlot)
        assertEquals(60, plan4.query?.durationMinutes)
        assertEquals(at(dayAfter, 8, 0), plan4.slot?.startAt)
        assertEquals(at(dayAfter, 9, 0), plan4.slot?.endAt)

        // "取消后续" drops pendingSlot without erasing checklist receipt.
        c.say("取消后续")
        assertNull(c.pendingSlot)
        assertEquals(CaptureReceipt.Checklist, c.captureReceipt)

        // Step 1 with followUp = null skips calendar read completely.
        val readsBeforeSkip = calendarReads
        c.say("把第二封里的待办列出来，再给第一项找明天下午半小时")
        val review2 = requireNotNull(c.capture)
        c.saveCapture(review2, review2.initial, followUp = null) {
            CaptureCommit.Saved(CaptureReceipt.Checklist)
        }
        c.idle()
        assertEquals(readsBeforeSkip, calendarReads)
        assertNull(c.pendingSlot)

        // Backgrounding clears pendingSlot.
        c.say("把第二封里的待办列出来，再给第一项找明天下午半小时")
        val review3 = requireNotNull(c.capture)
        c.saveCapture(review3, review3.initial, followUp = review3.followUpSlot) {
            CaptureCommit.Saved(CaptureReceipt.Checklist)
        }
        c.idle()
        assertNotNull(c.pendingSlot)
        c.stopForBackground()
        assertNull(c.pendingSlot)
    }
}
