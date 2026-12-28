// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.actuator.ActuatorHub
import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.actuator.ComfortChannel
import io.sunaro.app.core.actuator.DisabledL2Bridge
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.connectors.NimHome
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.evolution.HabitLogStore
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.NimPlan
import io.sunaro.app.core.mail.localResult
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.world.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SmartHomeContinuityEdgeTest {
    @get:Rule val folder = TemporaryFolder()

    private val fan = PhysicalNode("switch.study", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SWITCH,
        "书房风扇", mapOf("state" to "off"))
    private val lamp = fan.copy(id = "light.desk", kind = NodeKind.LIGHT, name = "台灯")
    private val scene = fan.copy(id = "scene.read", kind = NodeKind.SCENE, name = "阅读场景", state = emptyMap())
    private val unsafe = "\u0000\n\r\u202e\u2067\u2028\u2029\uDB40\uDC01\uD800"

    private fun assertSafe(text: String) {
        assertEquals(text.sanitizeForDisplay(), text)
        assertFalse(text.hasUnsafeTextChars())
    }

    @Test fun politeCommandsPreserveTheTargetAndRequireConfirmation() {
        val nodes = listOf(fan, lamp, scene)
        for ((input, verb) in listOf(
            "请帮我把\u3000书房风扇  打开！" to "on",
            "  麻烦打开  书房风扇。  " to "on",
            "能不能帮我把「书房风扇」关掉" to "off",
            "“帮我把  书房风扇\u3000关闭！！”" to "off",
            "\"请  帮我，打开一下  书房风扇.\"" to "on"
        )) {
            assertEquals(input, fan to verb, localDeviceCommand(input, nodes))
            val preview = (NimHome.parse(input, nodes) as NimHome.Device).request
            assertEquals(fan.id, preview.action.nodeId)
            assertEquals(verb, preview.action.verb)
        }
        val light = NimHome.parse("请\u3000帮我  把  台灯  打开！", nodes) as NimHome.Lights
        assertEquals(listOf(lamp), light.request.options)
        assertEquals(scene.id, (NimHome.parse("麻烦，启动「阅读场景」！", nodes) as NimHome.Device).request.action.nodeId)
        for (input in listOf("请不要打开书房风扇", "能不能打开书房风扇", "能不能帮我打开书房风扇？",
            "麻烦关闭书房风扇吗", "打开书房风扇，关闭台灯", "把“打开台灯”记下来", "关闭阅读场景",
            "\n打开书房风扇", "打开书房风扇\u2029", "打开书房\uD800风扇")) {
            assertNull(input, NimHome.parse(input, nodes))
        }
        assertNull(NimHome.parse("麻烦打开门锁", listOf(fan.copy(name = "门锁"))))
        val restricted = listOf(fan.copy(name = "Side\u3000door"))
        assertNull(NimHome.parse("打开 Side door", restricted))
        assertNull(NimHome.issueNotice("打开 Side door", restricted))
        assertEquals(NimHome.Manage, NimHome.parse("麻烦，连接智能家居！", nodes))
        assertEquals(NimHome.ListDevices, NimHome.parse("请帮我查看智能家居设备。", nodes))
    }

    @Test fun compatibilityFormsMatchAndBlockDuplicatesWithoutRewritingDispatchIds() {
        val ascii = fan.copy(name = "风扇 A1")
        val wide = fan.copy(name = "风扇　Ａ１", adapterId = "mqtt", protocol = WorldProtocol.MQTT, id = "fan_Ａ１")
        val offer = (NimHome.parse("麻烦打开风扇 a1！", listOf(wide)) as NimHome.Device).request
        assertEquals(wide.id, offer.action.nodeId)
        assertEquals(ascii.id, localDevicePlan("请打开风扇 Ａ１", listOf(ascii))?.action?.nodeId)
        val both = listOf(ascii, wide)
        for (node in both) {
            assertTrue(node.hasDuplicateNameIn(both))
            assertFalse(node.eligibleLocalDevice(both))
            assertNull(NimHome.parse("打开${node.name}", both))
        }
        assertTrue(NimHome.describeDevices(both).all { "同名设备" in it })
        val notice = requireNotNull(NimHome.issueNotice("打开风扇 Ａ1", both))
        assertTrue(ascii.id in notice && wide.id in notice)
        for (restricted in listOf(fan.copy(name = "ＬＯＣＫ"), wide.copy(id = "fan_ＧＡＴＥ"), wide.copy(name = "ＧＲＯＵＰ"))) {
            assertFalse(restricted.eligibleLocalDevice(listOf(restricted)))
            assertNull(NimHome.parse("打开${restricted.name}", listOf(restricted)))
        }
    }

    @Test fun sensorsAndOfflineDevicesExplainWhyNothingWasSent() {
        val sensor = fan.copy(id = "sensor.temp", kind = NodeKind.SENSOR, name = "室温",
            state = mapOf("state" to "23.5$unsafe"))
        assertNull(NimHome.parse("打开室温", listOf(sensor)))
        assertNull(sensor.quickVerb())
        val refusal = requireNotNull(NimHome.issueNotice("请帮我把室温打开！", listOf(sensor)))
        assertTrue("只读传感器" in refusal && "不支持开关控制" in refusal)
        assertSafe(refusal)
        for (state in listOf("unavailable", "unknown", " OFFLINE ")) {
            val gone = fan.copy(state = mapOf("state" to state))
            assertNull(gone.quickVerb())
            assertNull(NimHome.parse("打开书房风扇", listOf(gone)))
            val notice = requireNotNull(NimHome.issueNotice("请帮我打开书房风扇。", listOf(gone)))
            assertTrue("未执行" in notice && "switch.study" in notice)
            assertTrue(if (state == "unknown") "状态未知" in notice else "离线不可用" in notice)
        }
        val offline = listOf(lamp.copy(state = mapOf("state" to "unavailable")))
        assertEquals(NimHome.Missing, NimHome.parse("打开台灯", offline))
        val missing = NimHome.missingLightsNotice("打开台灯", offline)
        assertTrue("离线" in missing && "未执行" in missing && lamp.id in missing)
    }

    @Test fun duplicateScenesRemainNonExecutableAndShowDistinctRoomsAndIds() {
        val duplicateScenes = listOf(
            scene.copy(state = mapOf("room" to "书房")),
            scene.copy(id = "scene.bed", name = "\u3000阅读场景 ", state = mapOf("area" to "卧室$unsafe"))
        )
        assertNull(NimHome.parse("启动阅读场景", duplicateScenes))
        val notice = requireNotNull(NimHome.issueNotice("启动阅读场景", duplicateScenes))
        for (detail in listOf("同名设备", "书房", "卧室", "scene.read", "scene.bed", "未自动执行")) {
            assertTrue(detail, detail in notice)
        }
        assertSafe(notice)
        val fans = listOf(fan.copy(name = "Fan  A"), fan.copy(name = "fan\u3000A", id = "switch.bed"))
        assertTrue(fans.first().hasDuplicateNameIn(fans))
        assertNull(NimHome.parse("麻烦打开 Fan A", fans))
        assertTrue(NimHome.describeDevices(fans).all { "同名设备" in it })
        val lights = listOf(lamp.copy(name = "书桌 A"), lamp.copy(id = "light.b", name = "书桌\u3000A"))
        val confirmation = (NimHome.parse("请帮我打开「书桌  A」！", lights) as NimHome.Lights).request
        assertEquals(lights, confirmation.options)
        assertFalse(confirmation.allowDefault)
        assertNull(NimHome.parse("打开灯", listOf(lamp, fan.copy(name = "灯", kind = NodeKind.SENSOR))))
    }

    @Test fun deviceListSanitizesEachEntryAndKeepsOnlyItsOwnLineBreaks() {
        val nodes = listOf(
            scene.copy(name = "阅读$unsafe", id = "scene.$unsafe"),
            fan.copy(name = "风扇🌙", state = mapOf("state" to "a".repeat(23) + "🌙", "room" to "书房$unsafe"))
        )
        val result = NimPlan.Devices.localResult(Mailbox()) { NimHome.describeDevices(nodes) }
        assertTrue(result.startsWith("上次发现 · 非实时状态"))
        assertEquals(3, result.lines().size)
        result.lines().forEach(::assertSafe)
        assertTrue("阅读?" in result && "scene.?" in result && "风扇🌙" in result)
        val empty = NimPlan.Devices.localResult(Mailbox()) { emptyList() }
        assertTrue("智能家居" in empty && "连接" in empty)
    }

    @Test fun powerReportsSanitizeConfirmedOfflineStaleAndFallbackResults() {
        for (node in listOf(lamp, fan)) {
            val original = node.copy(name = "台$unsafe🌙")
            for (state in listOf("on", "off", "unknown", "unavailable", null)) {
                val devices = listOfNotNull(state?.let { original.copy(state = mapOf("state" to it)) })
                val report = if (node == lamp) original.reportedLightResult("toggle", devices)
                    else original.reportedDeviceResult("on", devices)
                assertSafe(report)
                assertTrue(report.startsWith("台?????????🌙"))
                assertTrue(if (state == "on") "设备报告已开启" in report else "尚未确认" in report)
            }
        }
        val on = fan.copy(state = mapOf("state" to "on"))
        for (stale in listOf(on.copy(connection = 1), on.copy(kind = NodeKind.SENSOR),
            on.copy(name = "不同设备"), on.copy(protocol = WorldProtocol.MQTT))) {
            assertTrue("尚未确认" in fan.reportedDeviceResult("on", listOf(stale)))
        }
        assertTrue("尚未确认" in fan.reportedDeviceResult("on", listOf(on, on.copy(connection = 1))))
        assertSafe(scene.copy(name = "阅读$unsafe").reportedDeviceResult("on", emptyList()))
        val mqtt = fan.copy(protocol = WorldProtocol.MQTT, name = "风扇$unsafe")
        val fallback = mqtt.reportedDeviceResult("on", emptyList(), "待核对$unsafe")
        assertTrue("待核对?" in fallback)
        assertSafe(fallback)
    }

    private fun dispatcher(hub: WorldHub): UnifiedControlDispatcher {
        val bus = SignalBus()
        val store = JsonStore(folder.root)
        return UnifiedControlDispatcher(hub, ActuatorHub(bus, hub, DisabledL2Bridge, { false }),
            ComfortChannel(), AdaptiveTuner(store, bus), HabitLogStore(store, bus))
    }

    @Test fun lampShortcutsRecheckNormalizedDuplicatesAndKeepUniqueLiteralActions() = runBlocking {
        val config = WorldConfigRepository(JsonStore(folder.root))
        assertTrue(config.saveHomeAssistant(true, "https://fixture.invalid", { true }))
        val one = lamp.copy(name = "台灯 A1", connection = config.current().homeAssistant.connection)
        val other = one.copy(id = "light.bed", name = "台灯　Ａ１")
        val adapter = object : WorldAdapter {
            override val id = one.adapterId
            override val protocol = one.protocol
            var devices = listOf(one)
            val calls = mutableListOf<WorldAction>()
            override suspend fun discover() = devices
            override suspend fun perform(action: WorldAction): ActuatorResult {
                calls += action
                return ActuatorResult.Done("ok")
            }
        }
        val hub = WorldHub(listOf(adapter), config)
        val controls = dispatcher(hub)
        hub.refreshNodes()
        assertTrue(hub.chooseDefault(one))
        adapter.devices = listOf(one, other)
        controls.tryLocalLight("开灯")
        assertNull(config.current().defaultLamp)
        assertFalse(hub.chooseDefault(one))
        assertNull(exampleLamp(adapter.devices))
        for (text in listOf("打开台灯 A1", "打开台灯　Ａ１")) {
            assertEquals(adapter.devices, controls.tryLocalLight(text)?.confirmation?.options)
        }
        adapter.devices = listOf(one, other.copy(state = mapOf("state" to " OFFLINE ")))
        hub.refreshNodes()
        assertEquals(listOf(one), controls.tryLocalLight("打开台灯 A1")?.confirmation?.options)
        adapter.devices = listOf(one)
        hub.refreshNodes()
        assertEquals(listOf(one), controls.tryLocalLight("打开台灯 Ａ１")?.confirmation?.options)
        assertTrue(adapter.calls.isEmpty())
        val review = requireNotNull(controls.tryLocalLight("打开台灯 A1")?.confirmation)
        assertTrue(adapter.calls.isEmpty())
        controls.confirmLamp(review, one)
        assertEquals(one.id, adapter.calls.single().nodeId)
        assertEquals("on", adapter.calls.single().verb)
    }

    @Test fun dispatcherFormatResultSanitizesDeviceLabelsAndAdapterMessages() = runBlocking {
        val light = lamp.copy(adapterId = "mqtt", protocol = WorldProtocol.MQTT, name = "书灯$unsafe")
        val adapter = object : WorldAdapter {
            override val id = light.adapterId
            override val protocol = light.protocol
            var result: ActuatorResult = ActuatorResult.Done("已发送$unsafe")
            override suspend fun discover() = listOf(light)
            override suspend fun perform(action: WorldAction) = result
        }
        val hub = WorldHub(listOf(adapter))
        hub.refreshNodes()
        val dispatcher = dispatcher(hub)
        for ((response, expected) in listOf(
            adapter.result to "已发送?", ActuatorResult.Failed("失败$unsafe") to "未确认变更",
            ActuatorResult.Unavailable("断线$unsafe") to "未执行", ActuatorResult.NeedsPermission(unsafe) to "权限"
        )) {
            adapter.result = response
            val result = dispatcher.confirmLamp(LightConfirmation(listOf(light), LampOperation.ON), light)
            assertTrue("书灯?" in result && expected in result)
            assertSafe(result)
        }
    }

    private val first = Evidence("基线", "初始数据", "https://zh.wikipedia.org/?curid=41", revision = 3)
    private val second = Evidence("复核", "第二组数据", "https://zh.wikipedia.org/?curid=42", revision = 6)
    private val project = AgentTaskState("材料对比", TaskKind.DRAFT, 1L, phase = TaskPhase.REVIEW,
        evidence = listOf(first, second, Evidence("第三组", "补充材料")))

    @Test fun reportComparisonIgnoresCosmeticCitationsButNotClaimsOrNewSources() {
        val initial = "结论 [S1] [S2]"
        val same = project.copy(versions = listOf(initial, "  结论\u3000[S2]，[S1] [S2]\n"),
            versionSourceCounts = listOf(3, 3))
        assertNull(ProjectContinuity.meaningfulChangeFor(same))
        for (versions in listOf(
            listOf(initial, "结论 [S1] [S3]"),
            listOf(initial, "修正结论 [S1] [S2]"),
            listOf("甲[S1] 乙[S2]", "甲[S2] 乙[S1]")
        )) {
            assertNotNull(ProjectContinuity.meaningfulChangeFor(same.copy(versions = versions)))
        }
        val added = same.copy(versionSourceCounts = listOf(2, 3))
        assertNotNull(ProjectContinuity.meaningfulChangeFor(added))
        val duplicate = added.copy(evidence = listOf(first, second, first.copy(title = " 基线\n")))
        assertNull(ProjectContinuity.meaningfulChangeFor(duplicate))
        val progressed = added.transition(2L, TaskPhase.QUEUED, TaskEvent.PROGRESS)
        assertNotNull(ProjectContinuity.meaningfulChangeFor(progressed))
    }

    @Test fun incompleteCitationsCreateAReviewNoticeEvenWithoutAnExplicitQuestion() {
        val original = project.copy(phase = TaskPhase.RUNNING, evidence = listOf(first, second))
        val draft = ProjectPlan.decode("REVIEW\n结论 [S1]", original)
        val waiting = original.transition(2L, original.resultState(draft), TaskEvent.QUESTION)
            .copy(output = draft.text).withProgress(original, draft)
        assertEquals(TaskPhase.WAITING, waiting.phase)
        assertTrue(waiting.plan.question.isBlank())
        val notice = ProjectContinuity.evaluate(Mailbox(tasks = listOf(waiting))).meaningfulChanges.single()
        assertEquals("引用不完整，等待核对", notice.changeSummary)
        assertEquals(listOf(first.title, second.title), notice.sources)
        for (quiet in listOf(waiting.copy(output = "  "), waiting.copy(output = "结论 [S1] [S2]"),
            waiting.copy(timeline = emptyList()), waiting.copy(reviewed = true))) {
            assertNull(ProjectContinuity.meaningfulChangeFor(quiet))
        }
    }

    @Test fun sourceWatchComparesAllReadRevisionsIndependentlyOfCitationOrder() {
        val read = second.copy(title = "复核 新版", revision = 7)
        val previous = linkedMapOf(2 to read, 1 to first)
        val watch = SourceWatch(2, 1, 0, 0L, 10L, previous = previous,
            changed = read.copy(title = " 复核\u3000 新版\n"))
        val done = project.copy(phase = TaskPhase.DONE, reviewed = true, watch = watch)
        assertNull(ProjectContinuity.meaningfulChangeFor(done))
        val reordered = done.copy(watch = watch.copy(previous = previous.toSortedMap(), citation = 1))
        assertNull(ProjectContinuity.meaningfulChangeFor(reordered))
        assertEquals(ProjectContinuity.sourceLabels(done), ProjectContinuity.sourceLabels(reordered))
        val changed = watch.copy(changed = read.copy(revision = 8))
        val fresh = done.copy(watch = changed)
        val digest = ProjectContinuity.evaluate(Mailbox(tasks = listOf(fresh)))
        val item = digest.meaningfulChanges.single()
        assertTrue("引用来源有新版本更新" in item.changeSummary)
        assertEquals("复核 新版", item.sources.first())
        assertEquals(1, item.sources.count { it == "复核 新版" })
        assertNull(ProjectContinuity.meaningfulChangeFor(fresh.copy(watch = changed.copy(seen = true))))
        assertNull(ProjectContinuity.meaningfulChangeFor(fresh.copy(handled = true)))
    }

    @Test fun interruptionAndResumeKeepCleanSourceLabelsAndLastUsableSteps() {
        val plan = ProjectPlan(produced = listOf("初稿", "核对\n 数据", "\u202e"),
            remaining = listOf("  ", "补充\u3000结论"))
        val task = project.copy(steps = 1, reservedSteps = 1, plan = plan, evidence = listOf(
            first.copy(title = " 数据\n 来源 "), first.copy(title = "数据  来源"),
            second.copy(title = "\u202e")
        )).interrupted(3L)
        val item = ProjectContinuity.evaluate(Mailbox(tasks = listOf(task))).meaningfulChanges.single()
        assertTrue("中断" in item.changeSummary && "续跑" in item.changeSummary)
        assertEquals(listOf("数据 来源", second.url), item.sources)
        assertEquals("上次进度：第 1/3 步 · 已完成「核对 数据」 · 待继续「补充 结论」", item.lastProgress)
        val resumed = task.transition(4L, TaskPhase.QUEUED, TaskEvent.RESUMED)
        assertEquals(item.sources, ProjectContinuity.sourceLabels(resumed))
        assertEquals(item.lastProgress, ProjectContinuity.lastProgressSummary(resumed))
        assertNull(ProjectContinuity.meaningfulChangeFor(resumed))
        val spent = task.copy(reservedSteps = task.maxSteps)
        assertFalse("续跑" in requireNotNull(ProjectContinuity.meaningfulChangeFor(spent)))
    }

    @Test fun digestOmitsSeenEmptyAndUnchangedRecordsButKeepsActualRemovals() {
        val quiet = listOf(
            project.copy(id = "seen", reviewed = true),
            project.copy(id = "done", phase = TaskPhase.DONE),
            project.copy(id = "blank", phase = TaskPhase.WAITING, plan = ProjectPlan(question = " \u202e\n")),
            project.copy(id = "handled", phase = TaskPhase.INTERRUPTED, handled = true)
        )
        val monitor = PageMonitor("https://example.org/a", "旧记录", "hash", 3L, change = "价格 10",
            summary = MonitorSummary(before = " 价格\u3000 10 "))
        val monitors = listOf(monitor, monitor.copy(generation = "seen", change = "降价").acknowledged(),
            monitor.copy(generation = "blank", change = "\u202e\n "), monitor.copy(generation = "failed", failed = true, change = "旧变化"))
        val box = Mailbox(tasks = quiet).withMonitors(monitors)
        val digest = ProjectContinuity.evaluate(box)
        assertFalse(digest.hasMeaningfulChange)
        assertEquals(quiet.size, digest.unchangedProjectCount)
        assertEquals(monitors.size, digest.unchangedMonitorCount)
        val removal = monitor.copy(generation = "removed", keyword = "新跟踪", change = "−")
        val text = ProjectContinuity.formatChangeDigest(box.withMonitors(monitors + removal))
        assertTrue("跟踪内容已移除" in text && "上次记录：价格 10" in text)
        assertFalse("旧记录" in text || project.goal in text)
    }
}
