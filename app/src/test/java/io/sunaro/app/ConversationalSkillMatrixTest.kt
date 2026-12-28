// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.AgentIntent
import io.sunaro.app.core.brain.AgentTool
import io.sunaro.app.core.connectors.NimConnectorCommands
import io.sunaro.app.core.connectors.NimConnectorCommands.ConnectorCommand
import io.sunaro.app.core.connectors.NimHome
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.notebook.NoteCommand
import io.sunaro.app.core.notebook.NoteContinuity
import io.sunaro.app.core.world.*
import io.sunaro.app.ui.letters.ConnectorChat
import io.sunaro.app.ui.shell.HomeDrafts
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ConversationalSkillMatrixTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = Instant.parse("2026-06-08T02:00:00Z").toEpochMilli()
    private fun phone(text: String) = PhoneAction.parse(text, now, zone)
    private fun plan(text: String, selected: Int = -1, count: Int = 0, editing: Boolean = false) =
        NimRegistry.default.resolve(NimInput(text, HomeMailRequest.nim(text), selected, count, editing, zone))

    private fun CoroutineScope.chat() = ConnectorChat(MailAccounts(object : MailVault {
        override fun load() = VaultSnapshot(emptyList())
        override fun write(id: String, value: MailCredential?) = error("No writes during routing")
    }), this, { false }) { _, _ -> null }

    @Test fun mapsKeepTheDestinationAndProximityQualifier() {
        val cases = listOf(
            "导航北京南站" to "北京南站", "用高德导航去北京南站" to "北京南站",
            "高德导航到天安门" to "天安门", "百度导航去机场" to "机场",
            "腾讯地图导航到西站" to "西站", "请帮我导航到西湖吧！" to "西湖",
            "用百度地图搜索 西湖 & 附近餐厅" to "西湖 & 附近餐厅", "带我去机场" to "机场",
            "去北京南站怎么走？" to "北京南站", "怎么去故宫啊" to "故宫",
            "查一下去图书馆的路线" to "图书馆", "查公园路线" to "公园",
            "天坛怎么走呢？" to "天坛", "天安门在哪" to "天安门", "西站在哪里？" to "西站",
            "附近咖啡店" to "附近咖啡店", "附近的加油站" to "附近的加油站",
            "附近有什么超市" to "附近有什么超市", "找附近最近的医院" to "附近最近的医院",
            "查附近地铁站" to "附近地铁站", "周围有什么书店？" to "周围有什么书店",
            "周边的餐厅" to "周边的餐厅", "搜一下附近的药店" to "附近的药店",
            "地图上海博物馆" to "上海博物馆", "附近的酒吧" to "附近的酒吧", "去网吧怎么走" to "网吧",
            "navigate to Central Park" to "Central Park", "Directions to JFK" to "JFK",
            "route to King's Cross" to "King's Cross", "Open Maps for Seattle" to "Seattle",
            "search map for Tokyo Station" to "Tokyo Station", "map search 北京" to "北京",
            "find nearby coffee" to "nearby coffee", "nearby restaurants" to "nearby restaurants",
            "Please navigate to Terminal 3" to "Terminal 3", "地图搜索：A" to "A",
            "地图搜索 " + "a".repeat(80) to "a".repeat(80)
        )
        for ((text, expected) in cases) {
            assertEquals(text, expected, (phone(text) as? PhoneAction.Map)?.place)
            val routed = (plan(text) as? NimPlan.External)?.action
            assertEquals(text, expected, (routed as? PhoneAction.Map)?.place)
        }
    }

    @Test fun mapsRejectEmptyCancelledUntrustedAndNonPlaceQuestions() {
        for (text in listOf(
            "", "  ", "地图", "地图搜索", "地图搜索： ？", "打开地图搜索。", "导航", "导航到", "附近", "去哪",
            "查路线", "去怎么走", "怎么去", "周边有什么", "附近最近的", "找附近", "不用导航", "别查地图",
            "请不要导航到车站", "取消导航北京南站", "导航到哪？", "地图搜 .?!", "地图搜索---", "地图搜 😀",
            "我在哪", "你在哪里", "它在哪", "这里怎么走", "哪里在哪", "刚才在哪", "今天在哪",
            "邮件在哪", "文件在哪里", "我的笔记在哪里", "这段代码在哪", "问题在哪里", "怎么去掉水印",
            "导航栏在哪里", "怎么去除污渍", "回复第一封，说机场怎么走", "解释这句话：去西湖怎么走",
            "本地搜索 北京南站怎么走", "本机搜索 天安门在哪里", "回第一封说机场怎么走", "正文改成机场怎么走",
            "人生怎么走", "下一步怎么走", "流程在哪",
            "navigate to", "map search", "find nearby", "nearby", "open maps for", "don't navigate to Paris",
            "http://evil.com", "地图搜索 http://evil.com", "导航去//evil.com", "地图搜索 geo:0,0?q=abc",
            "navigate to intent:abc", "地图查找 javascript:alert(1)", "map search tel:123", "附近file:/tmp",
            "导航北京\u0000南站", "\n导航北京", "导航\u202e南站", "地图搜索 " + "x".repeat(81),
            "导航到 test@example.org", "地图搜索 仅留在本地", "地图搜索 验证码 123456"
        )) assertNull(text, phone(text))
    }

    @Test fun timersRequireExplicitUnitsAndWholeSecondsWithinOneDay() {
        for ((text, seconds) in listOf(
            "定个5分钟倒计时" to 300, "帮我设一个10分钟计时器" to 600, "五分钟后倒计时" to 300,
            "设定倒计时一刻钟" to 900, "计时1小时30分钟" to 5400, "倒计时0.5分钟" to 30,
            "set a 5 minute timer" to 300, "timer 10 min" to 600, "Start a timer for 30 seconds" to 30,
            "timer 1.5 hours" to 5400, "please set a 5-minute timer" to 300, "Timer 24h" to 86400
        )) assertEquals(text, seconds, (phone(text) as? PhoneAction.Timer)?.seconds)
        for (bad in listOf("定个五分钟", "倒计时十分钟吗？", "计时二十十秒", "倒计时86401秒", "timer", "timer 2",
            "set a 0 second timer", "timer -10 min", "timer 0.5 sec", "timer 25 hours", "timer 5 min then call",
            "timer " + "9".repeat(300) + "h", "cancel timer 5 min", "how to set a 5 minute timer"))
            assertNull(bad, phone(bad))
    }

    @Test fun dialAndSmsOnlyProduceValidatedDrafts() {
        for (text in listOf("给10086打电话", "拨号10086", "call 10086", "Dial 10086")) {
            val step = (phone(text) as PhoneAction.Draft).step
            assertEquals(NimTool.PHONE, step.tool)
            assertEquals("10086", step.target)
            assertTrue(step.valid() && step.text.isEmpty())
        }
        for ((text, body) in listOf("发短信给10086，说你好！" to "你好！", "sms 10086: Hi." to "Hi.",
            "Text 10086 hello there" to "hello there", "send an SMS to 10086: Yes, thanks!" to "Yes, thanks!")) {
            val step = (phone(text) as PhoneAction.Draft).step
            assertEquals(NimTool.SMS, step.tool)
            assertEquals("10086", step.target)
            assertEquals(body, step.text)
            assertTrue(step.valid())
        }
        for (bad in listOf("拨号 *#06#", "打12", "call +1234567890123456", "dial 123;456", "call tel:10086",
            "call Alice", "send SMS to Alice: hello", "text 10086", "sms +123;456 hi", "sms 10086: OTP 123456",
            "短信给10086 密码是123", "text 10086: " + "x".repeat(501), "text 123\nHello", "sms 123::")) assertNull(bad, phone(bad))
    }

    @Test fun eventsRequireOneExplicitFutureClockAndATitle() {
        for (text in listOf("帮我添加一个日程 明天下午三点半 项目会", "新建日历事件 明天15:30 项目会",
            "安排明天下午三点三十分项目会", "安排一个明天下午三点半的项目会", "add event tomorrow at 3:30 pm: 项目会",
            "Create a calendar event tomorrow 15:30 项目会", "schedule meeting for tomorrow at 3:30pm 项目会")) {
            val step = (phone(text) as? PhoneAction.Draft)?.step
            assertEquals(text, NimTool.CALENDAR, step?.tool)
            assertEquals(text, "项目会", step?.text)
            assertEquals(text, Instant.parse("2026-06-09T07:30:00Z").toEpochMilli(), step?.start)
            assertTrue(requireNotNull(step).valid())
        }
        for (bad in listOf("安排今天上午八点早餐", "安排明天三点开会", "添加日程 明天上午12点见面",
            "新建日程 明天15:30", "安排明天下午三点一刻", "添加日程 明天下午三点二十分",
            "安排明天下午三点到五点讨论", "add event tomorrow at 3 lunch",
            "add event today 09:00 review", "add event tomorrow at 15pm meeting", "add event tomorrow at 2pm or 3pm meeting",
            "add event tomorrow at 3pm PST Team call", "create event tomorrow at 25:00 lunch",
            "add event tomorrow 12:01 " + "x".repeat(81)))
            assertNull(bad, phone(bad))
    }

    @Test fun classifierDecorationAppliesOnlyToSingleAllowedTokens() {
        for (output in listOf("CHAT.", "`CHAT`", "chat", " Chat。 ", "```CHAT```", "```\nchat.\n```")) {
            assertEquals(output, AgentIntent(AgentTool.CHAT), AgentIntent.parse(output, "hello", true))
        }
        assertEquals("👍", AgentIntent.parse("CHAT 👍", "好", false)?.argument)
        assertEquals("邮箱地址是什么？", AgentIntent.parse("WRITE\n邮箱地址是什么？", "写信", false)?.question)
        for (output in listOf("CHAT..", "`CHAT", "`CHAT` SEND", "```\nCHAT\nSEND\n```", "CHAT\nWRITE",
            "SEND", "PHONE 10086", "CHAT 👍 SEND", "REPLY -1", "READ 0", "READ 101", "READ 2.", "READ +1", "READ 01",
            "READ 99999999999999999", "READ 1\nCHAT", "`READ 1`", "SEARCH invented", "CALENDAR 99",
            "WRITE test@example.org", "WRITE\n确认发送到邮箱？", "WRITE\n邮箱密码？", "CHAT\u0000SEND",
            "CHAT\u202e", "CHAT\uFFFD", "CHAT" + "x".repeat(160), "```" + " ".repeat(155) + "CHAT```"))
            assertNull(output, AgentIntent.parse(output, "hello", false))
        assertNull(AgentIntent.parse("`day`", "", true))
        assertNull(AgentIntent.parse("CHAT 👍", "", true))
        assertNull(AgentIntent.parse("control.", "", false))
        assertNull(AgentIntent.parse("CHAT\t", "", false))
    }

    @Test fun classifierFailureCannotUpgradePrivateOrRedactedTextToChat() {
        val original = "  hello world  "
        assertEquals(AgentTool.CHAT, AgentIntent.chatFallback(original, AgentIntent.modelText(original, null), null)?.tool)
        assertNull(AgentIntent.chatFallback("hi", null, null))
        assertNull(AgentIntent.chatFallback("查邮件", "查邮件", HomeMailRequest.nim("查邮件")))
        assertNull(AgentIntent.chatFallback("写邮件 foo@", "写邮件 foo@", HomeMailRequest.nim("写邮件 foo@")))
        for (text in listOf("给 test@example.org 捎句话", "name＠example.org", "OTP 123456", "验证码 654321",
            "pass" + "word: example", "支付码 123456", "4111 1111 1111 1111", "仅留在本地 hi", "save note: personal",
            "a".repeat(601))) {
            val safe = AgentIntent.modelText(text, null)
            assertTrue(safe == null || '@' !in safe && safe != text)
            assertNull(AgentIntent.chatFallback(text, safe, null))
            assertNull(AgentIntent.chatFallback(text, text, null))
        }
    }

    @Test fun aClearedEditorAndAnArrivalDoNotOwnThePendingSend() = runTest {
        val drafts = HomeDrafts { "main" }
        val editor = drafts.Editor("main")
        editor.edit(" hello world ")
        val original = editor.text
        var inFlight = ""
        assertTrue(editor.submit(original) { inFlight = it; true })
        assertEquals("", editor.text)
        editor.edit("next question")
        assertEquals(AgentTool.CHAT, AgentIntent.chatFallback(original, inFlight, null)?.tool)
        assertEquals("next question", editor.text)
        val chat = chat()
        val stamp = chat.at
        val safe = requireNotNull(chat.modelInput(inFlight, null))
        chat.arrivals(setOf("notice"))
        assertNotEquals(stamp, chat.at)
        assertEquals(AgentTool.CHAT, chat.afterInference(inFlight, safe, null, null, true, stamp, null)?.tool)
        assertNull(chat.afterInference(inFlight, safe, null, null, false, stamp, null))
        assertNull(chat.afterInference(inFlight, safe, null, AgentIntent(AgentTool.REPLY, "1"), true, stamp, null))
        assertNull(chat.afterInference("这封邮件", "这封邮件", null, null, true, stamp, null))
        assertNull(chat.afterInference(inFlight, safe, null, null, true, stamp, MailDraft("", "", "")))
    }

    @Test fun nonMailCommandsHaveTheSameLocalRouteOnBothScreens() {
        fun skill(text: String) = NimLocalSkill.parse(text, emptyList(), DiscoveryState())
        for (text in listOf("记笔记：原文", "Save note: 原文", "please save a note: 原文")) {
            val capture = requireNotNull(CaptureCommand.parse(text))
            assertEquals(CaptureOrigin.DIRECT, capture.origin)
            assertEquals("原文", capture.content)
            assertSame(NimPlan.Capture, plan(text))
            assertNull(AgentIntent.modelText(text, null))
        }
        assertNull(CaptureCommand.parse("don't save note: text"))
        assertNotNull(CaptureCommand.parse("save note: OTP 123456")?.inputProblem)
        assertEquals(NoteCommand.Search("旅行"), NoteContinuity.parseCommand("查找笔记：旅行"))
        assertEquals(NoteCommand.ExtractTodos("旅行"), (skill("笔记旅行里的待办") as NimLocalSkill.Note).command)
        assertEquals(NoteCommand.Append("旅行", "带伞"), (skill("追加到笔记《旅行》：带伞") as NimLocalSkill.Note).command)
        assertEquals(NimMemoryCommand.EXPLAIN, NimMemoryCommand.parse("你记得什么？"))
        assertEquals(NimMemoryCommand.MANAGE, (skill("管理记忆") as NimLocalSkill.Memory).command)
        assertEquals(NimMemoryCommand.REVOKE_SHARING, (skill("撤销记忆共享") as NimLocalSkill.Memory).command)
        assertSame(RoutineCommand.OpenPanel, NimRoutines.parse("管理例行任务"))
        assertTrue((skill("试跑出门准备") as NimLocalSkill.Routine).command is RoutineCommand.DryRun)
        assertSame(ContinuityCommand.ProjectUpdates, ProjectContinuity.parse("查看项目进展"))
        assertSame(ContinuityCommand.ReconcileSync, (skill("核对跨设备进度") as NimLocalSkill.Project).command)
        assertSame(NimHome.Manage, (skill("管理智能家居") as NimLocalSkill.Home).command)
        assertSame(NimHome.ListDevices, NimHome.parse("查看家居设备", emptyList()))
        assertSame(ConnectorCommand.ExtractForm, (skill("预览表单") as NimLocalSkill.Connector).command)
        assertSame(ConnectorCommand.WorkflowStatus, NimConnectorCommands.parse("workflow status"))
        for (text in listOf("主动跟进", "还有哪些事要跟进？", "follow ups", "My follow-ups", "What should I follow up on?",
            "show follow-ups", "Please show me my follow ups.", "Check my follow-ups")) {
            assertTrue(text, NimConnectorCommands.isTaskQuery(text))
            assertSame(ConnectorCommand.ProactiveCheck, (skill(text) as NimLocalSkill.Connector).command)
        }
        for (text in listOf("你好", "别管理记忆", "不要试跑出门准备", "别看项目进展", "what are follow-ups?", "不要主动跟进"))
            assertNull(text, skill(text))
        assertEquals(TaskKind.CHECKLIST, NimLocalSkill.errand("出差清单", false) { "证件" }?.kind)
        assertEquals(TaskKind.REMINDER, NimLocalSkill.errand("五分钟后提醒我喝水", true) { "" }?.kind)
        assertNull(NimLocalSkill.errand("不要提醒我喝水", true) { "" })
    }

    @Test fun deviceControlsStillRequireAnExactSafeReviewTarget() {
        val fan = PhysicalNode("fan.office", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SWITCH, "书房风扇",
            mapOf("state" to "off"), connection = 18L)
        val nodes = listOf(fan)
        val suggestion = requireNotNull(localDevicePlan("打开书房风扇", nodes))
        val skill = NimLocalSkill.parse("打开书房风扇", nodes, DiscoveryState()) as NimLocalSkill.Home
        val request = (skill.command as NimHome.Device).request
        assertEquals(suggestion.action, request.action)
        assertEquals(18L, request.connection)
        assertNull(localDevicePlan("打开风扇", nodes))
        assertNull(localDevicePlan("别打开书房风扇", nodes))
        assertNull(localDevicePlan("打开门锁", listOf(fan.copy(name = "门锁"))))
        assertNull(localDevicePlan("打开书房风扇", listOf(fan.copy(state = mapOf("state" to "offline")))))
        assertTrue(NimLocalSkill.parse("打开书房风扇", nodes + fan.copy(id = "fan.two"), DiscoveryState())
            is NimLocalSkill.HomeIssue)
    }

    @Test fun registryCoversBriefsMailCalendarPhotosSearchAndAgendaBeforeClassification() = runTest {
        val chat = chat()
        for (text in listOf("今日简报", "早间简报", "晨报", "daily brief", "Morning Briefing", "Show me my daily brief.")) {
            assertSame(text, NimPlan.Brief, NimRegistry.direct(text))
            assertSame(text, NimPlan.Brief, plan(text))
            assertNull(text, chat.modelInput(text, null))
        }
        assertSame(NimPlan.Document, plan("选择文件"))
        assertSame(NimPlan.ConnectMail, plan("连接邮箱"))
        assertSame(NimPlan.Meeting, plan("把这封邮件加入日历"))
        assertSame(NimPlan.Photo, plan("选择照片"))
        assertSame(NimPlan.Agenda, plan("还有什么没做？"))
        assertSame(NimPlan.Devices, plan("查看家居设备"))
        assertEquals("会议", (plan("本地搜索 会议") as NimPlan.Search).query)
        assertEquals("车站怎么走", (plan("本地搜索 车站怎么走") as NimPlan.Search).query)
        assertEquals("机场在哪里", (plan("本机搜索 机场在哪里") as NimPlan.Search).query)
        assertEquals("明天有空档吗", (plan("本地搜索 明天有空档吗") as NimPlan.Search).query)
        assertTrue(plan("正文改成机场怎么走", editing = true) is NimPlan.Edit)
        assertTrue((plan("明天下午有哪些空档？") as NimPlan.Read).window!!.gapMinutes > 0)
        assertNotNull((plan("明天下午三点有空吗？") as NimPlan.Read).window)
        assertNotNull((plan("写邮件") as NimPlan.Mail).request.compose)
        assertEquals(MailPeriod.TODAY, (plan("今天有哪些邮件？") as NimPlan.Mail).request.period)
        assertTrue(plan("写邮件 内容是车站怎么走") is NimPlan.Mail)
        assertSame(NimPlan.Restore, plan("继续写邮件"))
        assertSame(NimPlan.Clarify, plan("下一封", 1, 2))
        assertEquals(1, (plan("下一封", 0, 2) as NimPlan.Read).follow?.index)
        assertTrue(plan("主题改成会议", editing = true) is NimPlan.Edit)
        assertTrue(plan("再简短些", editing = true) is NimPlan.Rewrite)
        assertTrue(plan("以后邮件简短些") is NimPlan.Preference)
        assertSame(NimPlan.Confirm, plan("确认发送"))
        for (text in listOf("查看邮件", "写邮件", "确认发送", "选择照片", "明天下午三点有空吗？", "本地搜索 会议"))
            assertNull(text, chat.modelInput(text, HomeMailRequest.nim(text)))
        assertNull(plan("讲个故事"))
        assertEquals("讲个故事", chat.modelInput("讲个故事", null))
        assertTrue(LetterWriting.requested("给我写几句问候"))
        assertFalse(LetterWriting.safe("给我写几句问候，仅留在本地"))
    }

    @Test fun handoffsAreClaimedOnceAndReceiptsNeverCarryDetails() = runTest {
        for (text in listOf("导航北京南站", "timer 10 min", "call 10086", "text 10086 hi", "add event tomorrow 15:00 Meeting")) {
            val chat = chat()
            assertNull(chat.modelInput(text, null))
            assertTrue(chat.accept(text, null))
            val handoff = chat.appLaunch as NimPlan.External
            assertFalse(handoff.readOnlyDuringPause())
            assertTrue(chat.claimLaunch(handoff))
            assertFalse(chat.claimLaunch(handoff))
            chat.armExternalHandoff(handoff.action, now)
            chat.stopForBackground(now + 1)
            val receipt = requireNotNull(chat.resumeFromBackground(now + 2))
            assertFalse(receipt.text().contains(handoff.action.detail))
            assertFalse(chat.active)
            assertNull(chat.appLaunch)
            assertNull(chat.resumeFromBackground(now + 180_000))
        }
        val paused = chat()
        paused.bindPause(2, true) { false }
        assertTrue(paused.blockedByPause("导航北京南站", null))
        assertTrue(paused.accept("导航北京南站", null))
        assertNull(paused.appLaunch)
        for (invalid in listOf("\n导航北京南站", "导航北京南站\t", " ".repeat(600) + "call 10086")) {
            val chat = chat()
            assertTrue(chat.accept(invalid, null))
            assertNull(chat.appLaunch)
            assertTrue(chat.message.contains("未打开应用"))
        }
        val model = chat()
        assertFalse(model.accept("导航北京南站", null, AgentIntent(AgentTool.CHAT)))
        assertNull(model.appLaunch)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun receiptDefersNoticesOnlyUntilItsOwnExpiry() = runTest {
        val chat = chat()
        chat.clock = { now + testScheduler.currentTime }
        val action = requireNotNull(phone("导航北京南站"))
        chat.armExternalHandoff(action)
        chat.stopForBackground()
        val first = requireNotNull(chat.resumeFromBackground())
        chat.arrivals(setOf("notice"))
        assertSame(first, chat.handoffReceipt)
        assertFalse(chat.active)
        kotlinx.coroutines.delay(10)
        chat.armExternalHandoff(action)
        chat.stopForBackground()
        val newer = requireNotNull(chat.resumeFromBackground())
        chat.expireReceipt(first)
        assertSame(newer, chat.handoffReceipt)
        chat.expireReceipt(newer)
        assertNull(chat.handoffReceipt)
        chat.arrivals(setOf("notice"))
        assertTrue(chat.active)
    }
}
