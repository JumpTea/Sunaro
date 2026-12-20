// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.withIntelligence
import io.sunaro.app.core.actuator.CalendarAlarmActuator
import io.sunaro.app.core.brain.AgentIntent
import io.sunaro.app.core.hub.BusySlot
import io.sunaro.app.core.letters.NimTool
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.voice.*
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class NimPhoneActionsTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = Instant.parse("2026-06-08T02:00:00Z").toEpochMilli()
    private fun parse(text: String) = PhoneAction.parse(text, now, zone)

    @Test fun timerConvertsUnitsAndRejectsOverflow() {
        assertEquals(900, (parse("倒计时 15 分钟") as PhoneAction.Timer).seconds)
        assertEquals(120, (parse("帮我设一个两分钟的计时器") as PhoneAction.Timer).seconds)
        assertEquals(8, (parse("计时八秒") as PhoneAction.Timer).seconds)
        listOf("倒计时0秒", "设置25小时的计时器", "倒计时999999999秒", "不要倒计时十分钟", "怎么倒计时十分钟？",
            "计时10分钟然后打电话", "取消倒计时").forEach { assertNull(it, parse(it)) }
    }

    @Test fun literalDestinationForHandoffs() {
        val place = parse("地图搜索 西湖 & 附近餐厅") as PhoneAction.Map
        assertEquals("西湖 & 附近餐厅", place.place)
        val sms = (parse("请帮我给10086发短信，说查话费") as PhoneAction.Draft).step
        assertEquals("10086", sms.target)
        assertEquals("查话费", sms.text)
        assertEquals(NimTool.SMS, sms.tool)
        assertTrue(sms.valid())
        assertEquals(NimTool.PHONE, (parse("拨号 10086") as PhoneAction.Draft).step.tool)
        for (bad in listOf("地图搜索 https://example.org", "拨号 *#06#", "帮我拨号 123;456", "别拨号10086",
            "发短信给 10086 验证码 123456", "发短信给 他 你好", "给10086，写首诗", "打开地图搜索"))
            assertNull(bad, parse(bad))
    }

    @Test fun eventMustBeSingleAndFuture() {
        val step = (parse("添加日程 明天下午三点半项目会") as PhoneAction.Draft).step
        assertEquals(NimTool.CALENDAR, step.tool)
        assertEquals("项目会", step.text)
        assertEquals(Instant.parse("2026-06-09T07:30:00Z").toEpochMilli(), step.start)
        assertTrue(step.valid())
        for (bad in listOf("添加日程 今天九点开会", "安排明天26:00吃饭", "添加到日历 明天三点到五点开会",
            "安排明天上午9点或下午三点开会", "安排明天三点", "安排明天12:60开会", "安排明天晚上12点开会"))
            assertNull(bad, parse(bad))
    }

    @Test fun bareMapCommandsNeverBacktrackToAQuery() {
        for (text in listOf(
            "地图搜索", "地图搜索 ", "地图搜索   ", "地图搜索。", "地图查找", "地图查找 ", "地图查找。",
            "地图搜", "地图搜 ", "地图搜。", "打开地图搜索", "打开地图搜", "打开地图查找",
            "地图", "地图 ", "地图搜索？"
        )) assertNull(text, parse(text))
    }

    @Test fun naturalMapRequestsPreserveQuery() {
        assertEquals("药店", (parse("查一下地图 药店") as PhoneAction.Map).place)
        assertEquals("药店", (parse("地图查一下 药店") as PhoneAction.Map).place)
        assertEquals("咖啡馆", (parse("帮我在地图上找咖啡馆") as PhoneAction.Map).place)
        assertEquals("药店", (parse("打开高德地图搜 药店") as PhoneAction.Map).place)
        assertEquals("附近的药店", (parse("麻烦帮我搜一下附近的药店") as PhoneAction.Map).place)
        assertEquals("西湖", (parse("导航到西湖") as PhoneAction.Map).place)
        assertEquals("公司怎么走", (parse("导航去公司怎么走") as PhoneAction.Map).place)
        assertEquals("车站", (parse("带我去 车站") as PhoneAction.Map).place)
        assertEquals("取消订单的餐厅", (parse("地图搜索 取消订单的餐厅") as PhoneAction.Map).place)
        assertEquals("西湖", (parse("地图搜索：西湖。") as PhoneAction.Map).place)
        for (bad in listOf("地图搜索 https://example.org", "不要打开地图 西湖", "取消地图搜索 西湖", "地图搜索 ://x"))
            assertNull(bad, parse(bad))
    }

    @Test fun bareClockEventsAreRejectedInsteadOfBecomingEarlyMorning() {
        for (bad in listOf(
            "添加日程 明天三点项目会", "添加日程 明天三点", "安排明天三点开会",
            "添加日程 明天十二点项目会", "添加日程 明天下午12点项目会",
            "添加日程 明天下午十二点项目会", "添加日程 明天上午12点开会", "添加日程 明天晚上12点开会"
        )) assertNull(bad, parse(bad))
        val noon = (parse("新建日程 后天中午十二点午餐") as PhoneAction.Draft).step
        assertEquals(Instant.parse("2026-06-10T04:00:00Z").toEpochMilli(), noon.start)
        assertEquals("午餐", noon.text)
        assertEquals("开会", (parse("安排明天下午三点开会") as PhoneAction.Draft).step.text)
    }

    @Test fun eventTitlesKeepWordsAndPunctuation() {
        val titles = listOf(
            "添加日程 明天下午三点讨论取消订阅" to "讨论取消订阅",
            "添加日程 明天下午三点取消订单" to "取消订单",
            "添加日程 明天下午三点不用来了" to "不用来了",
            "安排明天下午三点讨论取消订阅然后通知？" to "讨论取消订阅然后通知？",
            "添加日程 明天下午三点讨论下午茶" to "讨论下午茶"
        )
        for ((text, title) in titles) {
            val step = (parse(text) as? PhoneAction.Draft)?.step
            assertNotNull(text, step)
            assertEquals(text, NimTool.CALENDAR, step?.tool)
            assertEquals(text, title, step?.text)
        }
        for (bad in listOf("添加到日历 明天下午三点到五点开会", "安排明天上午9点或下午三点开会"))
            assertNull(bad, parse(bad))
    }

    @Test fun multiCharacterAndCompoundDurations() {
        val cases = listOf(
            "倒计时十分钟" to 600, "倒计时十五分钟" to 900, "倒计时三十分钟" to 1800,
            "倒计时二十五分钟" to 1500, "倒计时半小时" to 1800, "倒计时半个小时" to 1800,
            "倒计时一刻钟" to 900, "倒计时一个半小时" to 5400, "倒计时1.5小时" to 5400,
            "倒计时1小时30分钟" to 5400, "倒计时十分钟吧" to 600, "倒计时十分钟谢谢" to 600,
            "设置十分钟倒计时" to 600
        )
        for ((text, seconds) in cases) {
            assertEquals(text, seconds, (parse(text) as? PhoneAction.Timer)?.seconds)
        }
        for (bad in listOf("开十分钟", "倒计时", "设定十分钟", "倒计时十分钟吗？", "倒计时1.5.2小时"))
            assertNull(bad, parse(bad))
    }

    @Test fun smsNaturalPhrasesPreserveBody() {
        val cases = listOf(
            "请帮我给10086发短信，说查话费" to ("10086" to "查话费"),
            "给10086发短信，说查话费" to ("10086" to "查话费"),
            "给10086发个短信说查话费" to ("10086" to "查话费"),
            "发个短信给10086说查话费" to ("10086" to "查话费"),
            "发短信给10086说查话费" to ("10086" to "查话费"),
            "发条短信给10086 内容：查话费" to ("10086" to "查话费"),
            "发短信给10086 你好" to ("10086" to "你好"),
            "发短信 10086 你好" to ("10086" to "你好"),
            "短信给10086，你好" to ("10086" to "你好")
        )
        for ((text, expected) in cases) {
            val step = (parse(text) as? PhoneAction.Draft)?.step
            assertNotNull(text, step)
            assertEquals(text, NimTool.SMS, step?.tool)
            assertEquals(text, expected.first, step?.target)
            assertEquals(text, expected.second, step?.text)
            assertTrue(text, step?.valid() == true)
        }
        assertEquals("你好吗？", (parse("发短信给10086，你好吗？") as PhoneAction.Draft).step.text)
        assertEquals("明天不用来了", (parse("发短信给10086，明天不用来了") as PhoneAction.Draft).step.text)
        assertEquals("取消订单", (parse("发短信给10086，取消订单") as PhoneAction.Draft).step.text)
        assertEquals("先问一下然后再说", (parse("发短信给10086，先问一下然后再说") as PhoneAction.Draft).step.text)
        for (bad in listOf(
            "发短信给张三，你好", "发短信给10086", "发短信给10086，", "发短信给123;456，你好",
            "发短信给 他 你好", "给10086，写首诗", "发短信给10086，验证码123456", "发短信给10086说"
        )) assertNull(bad, parse(bad))
    }

    @Test fun dialNaturalPhrasesOnlyOpenDialer() {
        val cases = listOf(
            "拨号 10086" to "10086", "打电话给10086" to "10086",
            "拨打 +12025550100" to "+12025550100", "帮我打10086" to "10086",
            "给10086打电话" to "10086", "拨10086" to "10086",
            "呼叫10086" to "10086", "打个电话给10086" to "10086"
        )
        for ((text, number) in cases) {
            val step = (parse(text) as? PhoneAction.Draft)?.step
            assertNotNull(text, step)
            assertEquals(text, NimTool.PHONE, step?.tool)
            assertEquals(text, number, step?.target)
            assertEquals(text, "", step?.text)
            assertTrue(text, step?.valid() == true)
        }
        for (bad in listOf(
            "拨号", "拨号 ", "打电话给张三", "拨号 *#06#", "帮我拨号 123;456",
            "别拨号10086", "给123;456打电话"
        )) assertNull(bad, parse(bad))
    }

    @Test fun handoffCopyNeverClaimsCompletion() {
        val forbidden = Regex("""已发送|已保存|已加入|已拨出|已开启|已设置|已搜索到|已完成""")
        val results = listOf(
            (parse("地图搜索 西湖") as PhoneAction.Map).result,
            (parse("倒计时十五分钟") as PhoneAction.Timer).result,
            (parse("添加日程 明天下午三点开会") as PhoneAction.Draft).result,
            (parse("拨号 10086") as PhoneAction.Draft).result,
            (parse("发短信给10086，你好") as PhoneAction.Draft).result,
            CalendarAlarmActuator.timerDoneMessage(300),
            CalendarAlarmActuator.alarmDoneMessage(7, 30),
            CalendarAlarmActuator.calendarDoneMessage("项目会")
        )
        for (text in results) assertFalse(text, forbidden.containsMatchIn(text))
        assertTrue("已交给时钟应用" in CalendarAlarmActuator.timerDoneMessage(300))
        assertTrue("尚未确认开始" in CalendarAlarmActuator.timerDoneMessage(300))
        assertFalse("已为你开启" in CalendarAlarmActuator.timerDoneMessage(300))
        assertTrue("尚未保存" in CalendarAlarmActuator.alarmDoneMessage(7, 30))
        assertTrue("尚未保存" in CalendarAlarmActuator.calendarDoneMessage("项目会"))
    }

    @Test fun summariesPreservePartialAndUnavailableStates() {
        val hour = 3600000L
        assertEquals("日历暂时读不到", DayBrief.calendar(now, zone, null))
        assertTrue("没有" in DayBrief.calendar(now, zone, listOf(BusySlot(now-hour, now))))
        assertEquals("日历 · 现在–11:00、13:00–14:00、23:00–24:00", DayBrief.calendar(now, zone, listOf(
            BusySlot(now+3*hour, now+4*hour), BusySlot(now-hour, now+hour), BusySlot(now+13*hour, now+16*hour),
            BusySlot(now+14*hour, now+15*hour))))
    }

    @Test fun autoConnectBindsOnlyTheCurrentNimModelAndRespectsAnOptOut() {
        val settings = CoreSettings()
        val regular = settings.letters.connectedTo("first", 10)
        assertTrue(regular.enabled)
        assertFalse(regular.watchesHome || regular.reflects)
        assertSame(regular, regular.connectedTo("second", 20))
        val off = regular.offline().copy(useConnectedModel = false)
        assertSame(off, off.connectedTo("second", 30))
        val active = off.withInitiative(2).connectedTo("second", 40)
        assertTrue(active.reflects && active.uncapped)
        assertEquals(40L, active.cloudSince)
    }

    @Test fun onlyLocalActionsMayOpenAnotherApp() {
        assertEquals(NimPlan.Brief, NimRegistry.direct("今天有什么要处理？"))
        assertEquals(NimPlan.Meeting, NimRegistry.direct("把这封邮件加入日历"))
        assertNull(NimRegistry.direct("别把这封邮件加入日历"))
        assertEquals(NimPlan.ConnectMail, NimRegistry.direct("连接邮箱"))
        assertEquals(NimPlan.Document, NimRegistry.direct("选择文件"))
        assertEquals(NimPlan.Brief, AgentIntent.parse("DAY", "帮我看看要忙什么", false)?.plan(0, -1))
        assertNull(AgentIntent.parse("DAY", "hi", true))
        assertNull(AgentIntent.parse("DOCUMENT /path", "打开文件", false))
        assertNull(AgentIntent.parse("PHONE 123456", "你好", false))
    }

    @Test fun levelThreeEnablesFastInterruptibleAndUncappedUse() {
        val max = CoreSettings().withIntelligence(2)
        assertTrue(max.letters.uncapped && max.letters.checksMail && max.letters.notify)
        assertTrue(max.letters.withinBudget(100))
        assertTrue(max.voice.quickReply && max.voice.fullDuplex && max.streamReply)
        assertFalse(max.withIntelligence(1).letters.uncapped)
        assertFalse(max.withIntelligence(0).voice.fullDuplex)
    }

    @Test fun cloudChoiceHonorsManualServicesAndExplicitOptOut() {
        val auto = VoiceConfig()
        assertTrue(auto.routed(true).accountVoice)
        assertFalse(auto.copy(preferAccount = false).routed(true).accountVoice)
        assertEquals(VoiceVendor.OPENAI_COMPAT, auto.routed(false, true).asrVendor)
        val local = auto.copy(asrVendor = VoiceVendor.SYSTEM_NATIVE)
        val custom = auto.copy(asrEndpoint = "https://speech.example.org", boundVoiceKeys = true)
        assertSame(local, local.routed(true, true))
        assertSame(custom, custom.routed(true, true))
    }
}
