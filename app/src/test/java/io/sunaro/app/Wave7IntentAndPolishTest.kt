// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.CapabilityRequests
import io.sunaro.app.core.connectors.DeviceCapability
import io.sunaro.app.core.connectors.NimConnectorCommands
import io.sunaro.app.core.connectors.NimConnectorCommands.ConnectorCommand
import io.sunaro.app.core.desk.DeskLaunchContract
import io.sunaro.app.core.hub.BusySlot
import io.sunaro.app.core.letters.NimErrand
import io.sunaro.app.core.letters.NimLocalSkill
import io.sunaro.app.core.letters.TaskKind
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.world.DiscoveryState
import io.sunaro.app.surface.SunaroShortcuts
import io.sunaro.app.ui.letters.ConnectorChat
import io.sunaro.app.ui.letters.LettersPanels
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class Wave7IntentAndPolishTest {
    private val today = LocalDate.of(2026, 12, 31)
    private val zone = ZoneOffset.UTC
    private fun at(day: Long, hour: Int, minute: Int = 0) =
        today.plusDays(day).atTime(hour, minute).toInstant(zone).toEpochMilli()
    private val now = at(0, 10)
    private fun skill(text: String) = NimLocalSkill.parse(text, emptyList(), DiscoveryState())
    private fun plan(raw: String) = NimRegistry.default.resolve(
        NimInput(raw.trim(), HomeMailRequest.nim(raw), -1, 0, false, zone, original = raw)
    )

    @Test fun onlyRegisteredLaunchTargetsReportUsage() {
        assertEquals("nim_morning", SunaroShortcuts.shortcutIdForTarget(DeskLaunchContract.TARGET_MORNING))
        assertEquals("nim_agenda", SunaroShortcuts.shortcutIdForTarget(DeskLaunchContract.TARGET_AGENDA))
        assertEquals("open_notebook", SunaroShortcuts.shortcutIdForTarget(DeskLaunchContract.TARGET_NOTEBOOK))
        for (target in listOf(null, "", "unknown", "open_notebook", DeskLaunchContract.TARGET_LETTERS,
            DeskLaunchContract.TARGET_INFO_CENTER)) assertNull(SunaroShortcuts.shortcutIdForTarget(target))
    }

    @Test fun schedulesReadOnlyTheRequestedCalendarDay() {
        for ((text, offset) in listOf(
            "今天有什么日程" to 0L, "明天有什么安排" to 1L, "查一下今天的日程" to 0L,
            "今天有什么安排？" to 0L, "what's on my calendar today" to 0L,
            "What’s on my calendar tomorrow?" to 1L, "check my schedule today" to 0L
        )) {
            assertSame(text, DeviceCapability.CALENDAR, CapabilityRequests.match(text))
            assertNull(text, skill(text))
            val read = plan(text) as NimPlan.Read
            assertNull(text, read.follow)
            assertTrue(text, read.window!!.schedule)
            val window = requireNotNull(NimConnectors.window(text, today, zone))
            assertEquals(text, at(offset, 0), window.start)
            assertEquals(text, at(offset + 1, 0), window.end)
            val summary = DayBrief.schedule(window, listOf(
                BusySlot(window.start - 60000, window.start), BusySlot(at(offset, 9), at(offset, 10)),
                BusySlot(window.end, window.end + 60000)
            ))
            assertTrue(text, "09:00–10:00" in summary)
            assertFalse(text, "00:00" in summary)
            assertNotEquals(DayBrief.schedule(window, null), DayBrief.schedule(window, emptyList()))
        }
    }

    @Test fun freeTimeUsesTheSameWindowBeforeAndAfterPermission() {
        for ((text, day, start, end) in listOf(
            Hours("今天下午有空吗", 0, 12, 18), Hours("明天有空吗？", 1, 8, 22),
            Hours("明天上午有没有空", 1, 8, 12), Hours("am I free tomorrow afternoon", 1, 12, 18),
            Hours("when am I free today?", 0, 8, 22)
        )) {
            assertSame(text, DeviceCapability.CALENDAR, CapabilityRequests.match(text))
            assertNull(text, skill(text))
            assertTrue(text, plan(text) is NimPlan.Read)
            val window = requireNotNull(NimConnectors.window(text, today, zone))
            assertEquals(text, at(day, start), window.start)
            assertEquals(text, at(day, end), window.end)
            assertEquals(text, 30, window.gapMinutes)
            assertFalse(text, window.schedule)
        }
        assertNull(NimConnectors.window("明天有什么安排", LocalDate.MAX, zone))
        assertNull(CapabilityRequests.match("回复第二封，看看明天下午三点有空吗"))
        assertNotNull(NimConnectors.window("回复第二封，看看明天下午三点有空吗", today, zone))
    }

    private data class Hours(val text: String, val day: Long, val start: Int, val end: Int)

    @Test fun calendarReadWaitsForGrantAndDoesNotLoadMail() = runBlocking {
        var allowed = false
        var reads = 0
        val chat = ConnectorChat(MailAccounts(object : MailVault {
            override fun load(): VaultSnapshot = error("A schedule must not read mail")
            override fun write(id: String, value: MailCredential?): Boolean = error("No writes")
        }), this, { allowed }) { _, _ -> error("A schedule is not a single conflict check") }
        chat.readSlots = { start, end ->
            reads++
            listOf(BusySlot(start + 3_600_000, end - 3_600_000))
        }
        suspend fun settle() = withTimeout(5000) { while (chat.busy) yield() }
        assertTrue(chat.accept("今天有什么安排", null))
        settle()
        assertTrue(requireNotNull(chat.pending).schedule)
        assertEquals(0, reads)
        chat.permission(false)
        assertEquals(0, reads)
        assertTrue(chat.accept("check my schedule tomorrow afternoon", null))
        settle()
        assertNotNull(chat.pending)
        allowed = true
        chat.permission(true)
        settle()
        assertEquals(1, reads)
        assertTrue(chat.time, "13:00–17:00" in chat.time)
        assertNull(chat.pending)
        assertNull(chat.appLaunch)
    }

    @Test fun tasksAndMorningBriefUseTheLocalPanelBeforeGenericPlans() {
        for (text in listOf("今天有什么待办", "看看我的待办", "待办有哪些", "待办清单", "show my tasks",
            "what are my todos", "Please list my to-dos.", "check my follow-ups")) {
            assertTrue(text, NimConnectorCommands.isTaskQuery(text))
            assertSame(text, ConnectorCommand.ProactiveCheck, (skill(text) as NimLocalSkill.Connector).command)
            assertNull(text, CapabilityRequests.match(text))
        }
        for (text in listOf("看今天的晨报", "打开今日晨报", "今日晨报", "今天的晨报", "show today's morning brief",
            "open morning brief", "Please open my morning brief.", "Show today’s morning brief")) {
            assertSame(text, ConnectorCommand.MorningBrief, NimConnectorCommands.parse(text))
            assertSame(text, ConnectorCommand.MorningBrief, (skill(text) as NimLocalSkill.Connector).command)
            assertNull(text, CapabilityRequests.match(text))
            val panels = LettersPanels()
            panels.composeDraft(text, true)
            panels.composeDraft(text + " ")
            assertTrue(panels.skillDraft)
            assertFalse(panels.showMorning)
        }
    }

    @Test fun mapsTimersAndWakeUpsPreserveTheActualDestinationAndTime() {
        for ((text, destination) in listOf("去机场怎么走" to "机场", "附近有什么好吃的" to "附近有什么好吃的",
            "到西站怎么走？" to "西站", "navigate to airport" to "airport",
            "How do I get to the airport?" to "the airport", "Take me to King's Cross" to "King's Cross")) {
            assertNull(text, skill(text))
            assertEquals(text, destination, ((plan(text) as NimPlan.External).action as PhoneAction.Map).place)
        }
        for (text in listOf("5分钟后倒计时", "设置五分钟的计时器", "set a 5 minute timer", "start a 5-minute countdown")) {
            assertNull(text, CapabilityRequests.match(text))
            assertNull(text, skill(text))
            assertEquals(text, 300, ((plan(text) as NimPlan.External).action as PhoneAction.Timer).seconds)
        }
        for (text in listOf("明天早上7点半叫我起床", "明早七点半叫醒我", "wake me up tomorrow at 7:30 am")) {
            assertSame(text, DeviceCapability.ALARM, CapabilityRequests.match(text))
            assertNull(text, plan(text))
            assertEquals(text, TaskKind.REMINDER, NimLocalSkill.errand(text, false) { "" }?.kind)
            assertEquals(text, at(1, 7, 30), NimErrand.from(text, now, zone)?.proposal(now)?.due)
        }
    }

    private fun rejected(text: String) {
        assertNull(text, CapabilityRequests.match(text))
        assertNull(text, NimConnectorCommands.parse(text))
        assertNull(text, skill(text))
        assertNull(text, NimConnectors.window(text, today, zone))
        assertNull(text, PhoneAction.parse(text, now, zone))
        assertNull(text, plan(text))
        assertNull(text, NimLocalSkill.errand(text, false) { "" })
    }

    @Test fun untrustedInputsAreRejectedBeforeAndAfterEditorTrimming() {
        for (request in listOf(
            "今天有什么日程", "明天下午有空吗", "明天下午三点有空吗", "what's on my calendar today",
            "am I free tomorrow afternoon", "看看我的待办", "待办清单", "show my tasks", "what are my todos",
            "今天的晨报", "打开今日晨报", "show today's morning brief", "open morning brief",
            "去机场怎么走", "附近有什么好吃的", "navigate to airport", "5分钟后倒计时", "set a 5 minute timer",
            "明天早上7点半叫我起床", "wake me up tomorrow at 7:30 am"
        )) {
            for (text in listOf(
                "“$request”", "'$request'", "「$request」", "\"$request\"", "正文：$request", "Subject: $request",
                "他写道：$request", "邮件正文\n$request", "Body: see below\n$request", "不要$request", "Don't $request",
                "\n$request", "$request\r\n", "$request\t", "\u0000$request", "$request\u202e", "$request\u2028",
                request.padStart(257), request.padEnd(257)
            )) rejected(text)
        }
    }

    @Test fun ambiguousDestinationsTimesAndIndirectRequestsStayInChat() {
        for (text in listOf(
            "今天或明天有什么日程", "我明天有空", "明天没空", "明天有空吗然后发消息", "我说过明天下午有空吗",
            "am I free tomorrow UTC", "check my schedule today and book a meeting",
            "别看我的待办", "我今天有待办", "show my tasks and delete them", "what are todos", "给待办找不要的空档",
            "解释一下今日晨报", "explain how to open morning brief", "show today's morning brief and email it",
            "导航到“机场”", "去机场或车站怎么走", "导航到机场然后回家", "navigate to 'airport'",
            "navigate to airport or hotel", "navigate to airport and call", "navigate to https://invalid",
            "倒计时0秒", "5分钟或10分钟倒计时", "timer 25 hours", "set a 5 minute timer then call",
            "明天早上7点或8点叫我起床", "明天早上12点叫我起床", "wake me up tomorrow at 7",
            "wake me up tomorrow at 7:80 am", "wake me up tomorrow at 7 am UTC"
        )) rejected(text)
    }
}
