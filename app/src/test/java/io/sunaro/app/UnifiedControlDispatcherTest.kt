// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.actuator.ActionCommand
import io.sunaro.app.core.actuator.ActuatorHub
import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.actuator.ComfortChannel
import io.sunaro.app.core.actuator.L2Bridge
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.connectors.NimHome
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.evolution.HabitLogStore
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.world.UnifiedControlDispatcher
import io.sunaro.app.core.world.*
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionTitleGenerator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class UnifiedControlDispatcherTest {

    private fun newDispatcher(world: WorldHub = WorldHub()): Pair<UnifiedControlDispatcher, ComfortChannel> {
        val dir = Files.createTempDirectory("sunaro_ctrl_test").toFile()
        dir.deleteOnExit()
        val store = JsonStore(dir)
        val bus = SignalBus()
        val l2 = object : L2Bridge {
            override val id: String = "noop"
            override val enabled: Boolean = false
            override fun probe(): Boolean = false
            override suspend fun execute(command: ActionCommand): ActuatorResult =
                ActuatorResult.Unavailable("noop")
        }
        val actuators = ActuatorHub(bus, world, l2, isL2Enabled = { false }, initialActuators = emptyList())
        val comfort = ComfortChannel()
        val tuner = AdaptiveTuner(store, bus)
        val habitLog = HabitLogStore(store, bus)
        return UnifiedControlDispatcher(world, actuators, comfort, tuner, habitLog) { "resource-$it" } to comfort
    }

    private class TestLights : WorldAdapter {
        override val id = "ha"
        override val protocol = WorldProtocol.HOME_ASSISTANT
        val lamp = PhysicalNode("light.living", id, protocol, NodeKind.LIGHT, "客厅灯", mapOf("state" to "off"))
        var devices = listOf(lamp)
        val calls = mutableListOf<WorldAction>()
        var changeState = true

        var disconnected = false
        override suspend fun discover(): List<PhysicalNode> {
            if (disconnected) throw java.io.IOException("offline")
            return devices
        }
        override suspend fun perform(action: WorldAction): ActuatorResult {
            calls += action
            if (changeState) devices = devices.map {
                if (it.id == action.nodeId) it.copy(state = mapOf("state" to action.verb)) else it
            }
            return ActuatorResult.Done("accepted")
        }
    }

    private val tag = """<world_action>{"kind":"node","nodeId":"light.living","verb":"on"}</world_action>"""

    @Test fun nimKeepsHomeCommandsLocalAndWaitsForASingleFreshTap() = runBlocking {
        val adapter = TestLights()
        val hub = WorldHub(listOf(adapter))
        val dispatcher = newDispatcher(hub).first
        assertEquals(NimHome.Missing, NimHome.parse("开灯", emptyList()))
        assertEquals(NimHome.Manage, NimHome.parse("管理智能家居", emptyList()))
        assertEquals(NimHome.ListDevices, NimHome.parse("查看家居设备", emptyList()))
        val nodes = hub.refreshNodes()
        for (text in listOf("不要开灯", "客厅灯开了吗？", "告诉我怎么打开客厅灯", "把“开灯”写进笔记")) {
            assertEquals(text, null, NimHome.parse(text, nodes))
        }
        val choice = (NimHome.parse("打开客厅灯", nodes) as NimHome.Lights).request
        val lamp = choice.options.single()
        assertTrue(adapter.calls.isEmpty())
        dispatcher.confirmLamp(choice, lamp)
        assertEquals("on", adapter.calls.single().verb)
        assertTrue(dispatcher.confirmLamp(choice, lamp).contains("过期"))
        assertEquals(1, adapter.calls.size)
        val off = (NimHome.parse("关灯", hub.nodes.value) as NimHome.Lights).request
        val before = off.options.single()
        adapter.devices = listOf(before.copy(connection = before.connection + 1))
        hub.refreshNodes()
        assertTrue(dispatcher.confirmLamp(off, before).contains("变化"))
        assertEquals(1, adapter.calls.size)
    }

    @Test fun nimRequiresAnExactSelectionAndRejectsChangedOrRepeatedActions() = runBlocking {
        val adapter = TestLights()
        val one = adapter.lamp
        val two = one.copy(id = "light.other")
        val fan = one.copy(id = "fan.study", kind = NodeKind.SWITCH, name = "书房风扇")
        adapter.devices = listOf(one, two, fan)
        val hub = WorldHub(listOf(adapter))
        val dispatcher = newDispatcher(hub).first
        val nodes = hub.refreshNodes()
        val lights = (NimHome.parse("打开客厅灯", nodes) as NimHome.Lights).request
        assertEquals(2, lights.options.size)
        assertTrue(dispatcher.confirmLamp(lights, fan).contains("变化"))
        assertTrue(adapter.calls.isEmpty())
        val command = (NimHome.parse("打开书房风扇", nodes) as NimHome.Device).request
        assertTrue(adapter.calls.isEmpty())
        dispatcher.confirm(command)
        assertEquals("fan.study", adapter.calls.single().nodeId)
        assertTrue(dispatcher.confirm(command).contains("过期"))
        assertEquals(1, adapter.calls.size)
        val scene = one.copy(id = "scene.read", kind = NodeKind.SCENE, name = "阅读场景")
        assertTrue(NimHome.parse("启动阅读场景", listOf(scene)) is NimHome.Device)
        assertEquals(null, NimHome.parse("启动阅读场景", listOf(scene, scene.copy(id = "scene.duplicate"))))
        assertEquals(null, NimHome.parse("打开门锁", listOf(fan.copy(name = "门锁"))))
    }

    @Test fun confirmationWindowExpiresAndNeverReopens() {
        var nanos = 0L
        val request = ConfirmationWindow { nanos }
        nanos = ConfirmationWindow.LIFETIME_MS * 1_000_000L
        assertTrue(!request.claim())
        nanos = 0
        assertTrue(!request.claim())
        val live = ConfirmationWindow { nanos }
        nanos += 1
        assertTrue(live.claim())
        assertTrue(!live.claim())
        val stale = ConfirmationWindow { nanos }
        nanos = 0
        assertTrue(!stale.claim())
    }

    @Test fun localFanNeedsConfirmationAndRechecksTheTarget() = runBlocking {
        val adapter = TestLights()
        val fan = adapter.lamp.copy(id = "fan.study", kind = NodeKind.SWITCH, name = "书房风扇")
        adapter.devices = listOf(fan)
        val hub = WorldHub(listOf(adapter))
        val dispatcher = newDispatcher(hub).first
        hub.refreshNodes()
        assertTrue(dispatcher.hasLocalPlan("打开书房风扇"))
        val first = requireNotNull(dispatcher.tryLocal("打开书房风扇")?.suggestion)
        assertTrue(adapter.calls.isEmpty())
        adapter.devices = listOf(fan, fan.copy(id = "fan.other"))
        hub.refreshNodes()
        assertTrue(dispatcher.confirm(first).contains("变化"))
        assertTrue(adapter.calls.isEmpty())
        adapter.devices = listOf(fan)
        hub.refreshNodes()
        val second = requireNotNull(dispatcher.tryLocal("打开书房风扇")?.suggestion)
        dispatcher.confirm(second)
        assertEquals("fan.study", adapter.calls.single().nodeId)
    }

    @Test fun defaultLightIsExplicitRevocableAndLimitedToSingularRequests() = runBlocking {
        val dir = Files.createTempDirectory("sunaro_default_test").toFile()
        try {
            val config = WorldConfigRepository(JsonStore(dir))
            assertTrue(config.saveHomeAssistant(true, "https://fixture.invalid", { true }))
            val adapter = TestLights()
            val light = adapter.lamp.copy(connection = config.current().homeAssistant.connection)
            adapter.devices = listOf(light)
            val world = WorldHub(listOf(adapter), config)
            val dispatcher = newDispatcher(world).first
            world.refreshNodes()
            val picker = dispatcher.tryLocal("开灯")?.confirmation
            assertTrue(picker?.allowDefault == true)
            assertTrue(adapter.calls.isEmpty())
            assertTrue(world.chooseDefault(light))
            assertEquals(DefaultLamp(light.id, light.name), WorldConfigRepository(JsonStore(dir)).current().defaultLamp)
            val turnOn = requireNotNull(dispatcher.tryLocal("请帮我开灯！")?.confirmation)
            assertTrue(adapter.calls.isEmpty())
            dispatcher.confirmLamp(turnOn, light)
            assertEquals(listOf("on"), adapter.calls.map { it.verb })
            assertNotNull(dispatcher.tryLocal("开所有灯")?.confirmation)
            assertNotNull(dispatcher.tryLocal("关灯光")?.confirmation)
            dispatcher.tryLocal("不要关灯")
            dispatcher.tryLocal("要关灯吗")
            dispatcher.tryLocalLight("关灯") { false }
            assertEquals(1, adapter.calls.size)
            val turnOff = requireNotNull(dispatcher.tryLocal("关灯")?.confirmation)
            assertEquals(1, adapter.calls.size)
            dispatcher.confirmLamp(turnOff, turnOff.options.single())
            assertEquals(listOf("on", "off"), adapter.calls.map { it.verb })
            assertTrue(world.chooseDefault(null))
            assertNotNull(dispatcher.tryLocal("开灯")?.confirmation)
            assertEquals(2, adapter.calls.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun unavailableChangedOrAmbiguousDefaultNeverExecutes() = runBlocking {
        val dir = Files.createTempDirectory("sunaro_connection_test").toFile()
        try {
            val config = WorldConfigRepository(JsonStore(dir))
            assertTrue(config.saveHomeAssistant(true, "https://fixture.invalid", { true }))
            val adapter = TestLights()
            val light = adapter.lamp.copy(connection = config.current().homeAssistant.connection)
            val world = WorldHub(listOf(adapter), config)
            val dispatcher = newDispatcher(world).first
            for (changed in listOf(
                listOf(light.copy(name = "客厅吊灯")),
                listOf(light, light.copy(id = "light.second")),
                listOf(light.copy(state = mapOf("state" to "unavailable"))),
                listOf(light.copy(state = mapOf("state" to "off", "group" to "true"))),
                listOf(light.copy(connection = 99))
            )) {
                adapter.devices = listOf(light)
                world.refreshNodes()
                assertTrue(world.chooseDefault(light))
                adapter.devices = changed
                dispatcher.tryLocal("开灯")
                assertTrue(adapter.calls.isEmpty())
                assertTrue(config.current().defaultLamp == null)
            }
            adapter.devices = listOf(light)
            world.refreshNodes()
            assertTrue(world.chooseDefault(light))
            adapter.disconnected = true
            dispatcher.tryLocal("开灯")
            assertTrue(adapter.calls.isEmpty())
            val original = config.current().homeAssistant
            assertTrue(config.saveHomeAssistant(true, original.baseUrl, { true }))
            assertTrue(config.current().defaultLamp == null)
            assertTrue(!config.disconnectHome(original) { true })
            val deleted = mutableSetOf<String>()
            assertTrue(config.disconnectHome(config.current().homeAssistant, deleted::add))
            assertEquals(2, deleted.size)
            assertTrue(!WorldConfigRepository(JsonStore(dir)).current().homeAssistant.enabled)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun localDemonstrationIsNotAnActionAndDiscoveryOnlyOffersSecureAddresses() = runBlocking {
        val result = newDispatcher().first.tryLocal("开灯")
        assertTrue(result?.confirmation?.demo == true)
        assertEquals(emptyList<PhysicalNode>(), result?.confirmation?.options)
        val found = homeOffers(mapOf(
            "internal_url" to "http://home.invalid:8123".encodeToByteArray(),
            "base_url" to "https://home.invalid/path/".encodeToByteArray(),
            "external_url" to "https://home.invalid/path".encodeToByteArray()
        ))
        assertEquals(listOf("https://home.invalid/path"), found.addresses)
        assertTrue(found.plain)
        assertEquals("https://home.invalid:8123", secureHomeAddress("HOME.invalid:8123"))
        for (unsafe in listOf("https://home.invalid/?secret", "http://home.invalid", "https://home.invalid/#fragment",
            "home.invalid/ space", "ftp://home.invalid")) {
            assertTrue(secureHomeAddress(unsafe) == null)
        }
    }

    @Test fun changedConnectionRejectsIdenticalLampAndSwitchAndCannotConfirmAnOldResult() = runBlocking {
        val adapter = TestLights()
        val hub = WorldHub(listOf(adapter))
        val toggle = adapter.lamp.copy(id = "switch.table", kind = NodeKind.SWITCH)
        adapter.devices = listOf(adapter.lamp, toggle)
        val before = hub.refreshNodes()
        val choice = LampSelection(HomeTemplate(1, "test", LampOperation.ON), adapter.lamp)
        val request = describeAction(SunaroActionDraft(kind = "node", verb = "on",
            nodeId = toggle.id, adapterId = toggle.adapterId), before)!!
        hub.invalidateHomeAssistant()
        assertTrue(hub.nodes.value.isEmpty())
        adapter.devices = before.map { it.copy(connection = 1) }
        val after = hub.refreshNodes()
        assertEquals(null, choice.consume(choice.template, after, false))
        assertTrue(adapter.lamp.reportedLightResult("off", after).contains("尚未确认"))
        val dispatcher = newDispatcher(hub).first
        assertTrue(dispatcher.confirm(request).contains("变化"))
        dispatcher.tryLocal("打开客厅灯") { false }
        assertTrue(adapter.calls.isEmpty())
        // A switch and a lamp share this name. The new connection must still require selection.
        assertNotNull(dispatcher.tryLocal("打开客厅灯")?.confirmation)
        assertTrue(adapter.calls.isEmpty())
        adapter.devices = after.filter { it.kind == NodeKind.LIGHT }
        hub.refreshNodes()
        val review = requireNotNull(dispatcher.tryLocal("打开客厅灯")?.confirmation)
        assertTrue(adapter.calls.isEmpty())
        dispatcher.confirmLamp(review, review.options.single())
        assertEquals("1", adapter.calls.single().params[HOME_CONNECTION])
    }

    @Test fun resavingTheSameEndpointAlsoInvalidatesOldTokenSnapshots() {
        val config = WorldConfigRepository(JsonStore(Files.createTempDirectory("fake_home").toFile()))
        assertTrue(config.saveHomeAssistant(true, "https://fixture.invalid", { true }))
        val first = config.current().homeAssistant
        assertTrue(config.stillCurrent(first))
        assertTrue(config.saveHomeAssistant(true, first.baseUrl, { true }))
        assertTrue(!config.stillCurrent(first))
        assertTrue(config.current().homeAssistant.connection > first.connection)
    }

    @Test fun failedConnectionSwitchRetainsTheOriginalAddressAndSlotAcrossRestart() {
        val store = JsonStore(Files.createTempDirectory("fake_switch").toFile())
        val config = WorldConfigRepository(store)
        val other = "https://other.invalid"
        assertTrue(config.saveHomeAssistant(true, "https://first.invalid", { true }))
        val old = config.current().homeAssistant
        assertTrue(!config.saveHomeAssistant(true, other, null))
        assertTrue(!config.saveHomeAssistant(true, other, { false }))
        assertTrue(config.stillCurrent(old))
        val block = store.fileFor("world_config").resolveSibling("world_config.json.tmp")
        assertTrue(block.mkdir())
        var discarded: String? = null
        assertTrue(!config.saveHomeAssistant(true, other, { it != old.slot }, { discarded = it }))
        assertTrue(discarded != null && discarded != old.slot)
        val restored = WorldConfigRepository(store)
        assertEquals(old.baseUrl, restored.current().homeAssistant.baseUrl)
        assertEquals(old.slot, restored.current().homeAssistant.slot)
        assertTrue(restored.saveHomeAssistant(false, other, null))
        assertTrue(!restored.current().homeAssistant.enabled)
        assertEquals(old.baseUrl, restored.current().homeAssistant.baseUrl)
        assertTrue(restored.saveHomeAssistant(true, old.baseUrl, null))
        assertTrue(restored.saveHomeAssistant(true, other, { it != old.slot }))
        assertEquals(other, restored.current().homeAssistant.baseUrl)
        assertTrue(old.slot != restored.current().homeAssistant.slot)
    }

    @Test fun dndIsALocalSettingButRefusalsAndQuestionsRemainNonCommands() = runBlocking {
        val dispatcher = newDispatcher().first
        for (text in listOf("开启勿扰", "打开勿扰模式", "请帮我开启勿扰模式！", "关闭勿扰", "请关闭勿扰模式")) {
            assertTrue(text, dispatcher.hasLocalPlan(text))
            // The fixture has no actuators. It must report local unavailability, never cloud completion.
            val review = requireNotNull(dispatcher.tryLocal(text)?.suggestion)
            assertTrue(text, dispatcher.confirm(review).contains("勿扰模式"))
            assertTrue(dispatcher.confirm(review).contains("过期"))
        }
        val suggestion = """<world_action>{"kind":"dnd","verb":"priority"}</world_action>"""
        for (text in listOf("请勿开启勿扰", "不要关闭勿扰", "开启勿扰模式吗？", "如何关闭勿扰模式", "勿开灯")) {
            assertTrue(text, !dispatcher.hasLocalPlan(text))
            assertEquals(null, dispatcher.tryLocal(text))
            assertEquals(null, dispatcher.processModelReply(text, suggestion).suggestion)
        }
    }

    @Test fun emptyAndOfflineLightCommandsStayLocalWithoutCapturingOtherMessages() = runBlocking {
        val lights = TestLights()
        lights.devices = emptyList()
        val hub = WorldHub(listOf(lights))
        hub.refreshNodes()
        val dispatcher = newDispatcher(hub).first
        for (text in listOf("开灯", "请把床头灯关掉", "帮我打开客厅灯")) {
            assertTrue(dispatcher.hasLocalPlan(text))
            assertEquals("resource-${R.string.house_no_lights}", dispatcher.tryLocal(text)?.cleanedText)
        }
        for (text in listOf("关于一盏灯", "开会时可以打开客厅灯", "打开网页搜索台灯", "开夜车该用什么灯", "打开音乐")) {
            assertEquals(null, dispatcher.tryLocal(text))
        }
        lights.disconnected = true
        hub.refreshNodes()
        assertEquals(hub.discovery.value.homeAssistantMessage(), dispatcher.tryLocal("开灯")?.cleanedText)
        lights.disconnected = false
        lights.devices = listOf(lights.lamp)
        hub.refreshNodes()
        assertEquals("resource-${R.string.house_not_found}", dispatcher.tryLocal("开书房灯")?.cleanedText)
        assertTrue(lights.calls.isEmpty())
    }

    @Test fun questionsAndRefusalsWithoutPunctuationCannotOfferLampActions() = runBlocking {
        val lights = TestLights()
        val hub = WorldHub(listOf(lights))
        hub.refreshNodes()
        val dispatcher = newDispatcher(hub).first
        for (text in listOf("如何关闭客厅灯", "可以开灯了没", "能不能帮我开灯", "不准开灯", "我没有让你开灯", "不开灯")) {
            val result = dispatcher.processReply(text, tag)
            assertEquals(text, null, result.confirmation)
            assertEquals(text, null, result.suggestion)
        }
        assertTrue(lights.calls.isEmpty())
    }

    @Test fun duplicateWithOneOfflineStillRequiresChoiceAndCannotSeedDirectExample() = runBlocking {
        val lights = TestLights()
        val gone = lights.lamp.copy(id = "light.other", state = mapOf("state" to "unavailable"))
        lights.devices = listOf(lights.lamp, gone)
        val hub = WorldHub(listOf(lights))
        hub.refreshNodes()
        val request = newDispatcher(hub).first.tryLocal("打开客厅灯")?.confirmation
        assertEquals(listOf(lights.lamp), request?.options)
        assertEquals(null, exampleLamp(lights.devices))
        val paddedDuplicate = listOf(lights.lamp, gone.copy(name = " 客厅灯 "))
        assertEquals(false, planLights("打开客厅灯", paddedDuplicate)?.direct)
        assertEquals(null, exampleLamp(paddedDuplicate))
        assertEquals(null, exampleLamp(listOf(lights.lamp.copy(name = "灯"))))
        assertEquals(lights.lamp, exampleLamp(listOf(lights.lamp)))
        assertEquals(LampOperation.ON, lights.lamp.lampAction())
        assertEquals(LampOperation.OFF, lights.lamp.copy(state = mapOf("state" to "on")).lampAction())
        assertEquals(null, gone.lampAction())
        assertTrue(lights.calls.isEmpty())
    }

    @Test fun conversationalLightNamesAndGenericRequestsAreDistinct() {
        val lamp = TestLights().lamp
        val nodes = listOf(lamp)
        for (text in listOf("帮我打开一下客厅灯", "请把客厅灯打开", "开客厅灯")) {
            val plan = planLights(text, nodes)!!
            assertTrue(plan.direct)
            assertEquals(LampOperation.ON, plan.operation)
        }
        assertEquals(LampOperation.OFF, planLights("把客厅灯关掉", nodes)?.operation)
        assertEquals(false, planLights("关掉所有灯", nodes)?.direct)
        assertEquals(false, planLights("打开客厅灯", nodes + lamp.copy(kind = NodeKind.SWITCH))?.direct)
        assertEquals(null, planLights("客厅灯开着吗", nodes))
        assertEquals(null, planLights("先不要开客厅灯", nodes))
    }

    @Test fun lightCommandsNeedUniqueTargetsAndExplicitIntention() = runBlocking {
        val adapter = TestLights()
        val hub = WorldHub(listOf(adapter))
        hub.refreshNodes()
        val dispatcher = newDispatcher(hub).first
        for (text in listOf("不要打开客厅灯", "打开客厅灯了吗？", "如何关闭客厅灯？", "别开灯")) {
            assertEquals(null, dispatcher.processReply(text, tag).confirmation)
        }
        assertNotNull(dispatcher.processReply("有点暗", tag).confirmation)
        assertNotNull(dispatcher.processReply("开灯", "").confirmation)
        assertTrue(adapter.calls.isEmpty())
        val result = dispatcher.processReply("请帮我打开客厅灯！", tag + tag)
        val on = requireNotNull(result.confirmation)
        assertTrue(adapter.calls.isEmpty())
        assertTrue(dispatcher.confirmLamp(on, on.options.single()).contains("设备报告已开启"))
        assertEquals(listOf("on"), adapter.calls.map { it.verb })
        adapter.changeState = false
        val off = requireNotNull(dispatcher.processReply("关掉客厅灯", "").confirmation)
        assertEquals(1, adapter.calls.size)
        assertTrue(dispatcher.confirmLamp(off, off.options.single()).contains("尚未确认"))
        assertEquals(listOf("on", "off"), adapter.calls.map { it.verb })
        adapter.devices = listOf(adapter.lamp, adapter.lamp.copy(id = "light.other"))
        hub.refreshNodes()
        val request = dispatcher.processReply("打开客厅灯", tag).confirmation!!
        assertEquals(2, request.options.size)
        for (state in listOf("unavailable", "unknown")) {
            adapter.devices = listOf(adapter.lamp.copy(state = mapOf("state" to state)))
            hub.refreshNodes()
            assertTrue(dispatcher.processReply("打开客厅灯", tag).cleanedText.contains("不可用"))
        }
        assertEquals(2, adapter.calls.size)
    }

    @Test fun retryingHistoricalLocalRequestsNeverExecutesOrForwardsThem() = runBlocking {
        val adapter = TestLights()
        val hub = WorldHub(listOf(adapter))
        hub.refreshNodes()
        val folder = Files.createTempDirectory("local_retry").toFile()
        try {
            val store = JsonStore(folder)
            val sessions = SessionRepository(store)
            val session = sessions.ensureActiveSession(io.sunaro.app.core.session.SessionScope.MAIN)
            val old = listOf(
                "打开客厅灯" to R.string.retry_local_command,
                "开启勿扰" to R.string.retry_local_command,
                "摘录分析：请开灯" to R.string.retry_local_brief,
                "查看邮件" to R.string.retry_local_mail,
                "明天八点提醒我带上书" to R.string.retry_local_nim,
                "还有什么没做" to R.string.retry_local_nim,
                "面试要带什么" to R.string.retry_local_nim
            )
            val lines = old.flatMap { (prompt, _) ->
                listOf(ChatLine(role = ChatRole.USER, text = prompt),
                    ChatLine(role = ChatRole.ASSISTANT, text = "offline",
                        tags = mapOf("error" to "true", "retryPrompt" to prompt)))
            }
            assertTrue(sessions.saveLines(session.id, session.scope, lines))
            val calls = mutableListOf<BrainRequest>()
            val model = object : BrainProvider {
                override val mode = BrainMode.CLOUD
                override fun isReady() = true
                override fun stream(request: BrainRequest) = kotlinx.coroutines.flow.flowOf(
                    BrainChunk.Token("answer"), BrainChunk.Done
                ).also { calls.add(request) }
            }
            val router = BrainRouter(model, MimicBrain())
            val engine = ConversationEngine(router, SignalBus(), MemoryStore(store), sessions,
                SessionTitleGenerator(router, sessions), this, controlDispatcher = newDispatcher(hub).first)
            old.forEachIndexed { index, (prompt, notice) ->
                val id = lines[2 * index + 1].id
                assertEquals(null, engine.retryLastTurn(id, prompt, "wrong-session"))
                assertEquals(notice, engine.retryLastTurn(id, prompt, session.id))
            }
            assertTrue(calls.isEmpty())
            assertTrue(adapter.calls.isEmpty())
            assertEquals(lines, engine.lines.value)
            assertEquals(lines, sessions.loadLines(session.id))
            assertEquals("", engine.liveContext(session.id, "new"))
            assertEquals("answer", engine.sendAndAwaitReply("new"))
            assertEquals(listOf("new"), calls.first().turns.filter { it.role == ChatRole.USER }.map { it.content })
            coroutineContext[kotlinx.coroutines.Job]!!.children.toList().forEach { it.join() }
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun localLightBypassesModelAndConfirmationIsSingleUse() = runBlocking {
        val adapter = TestLights()
        val hub = WorldHub(listOf(adapter))
        hub.refreshNodes()
        val store = JsonStore(Files.createTempDirectory("local_light").toFile())
        val sessions = SessionRepository(store)
        val router = BrainRouter(cloud = MimicBrain(), mimic = MimicBrain())
        val dispatcher = newDispatcher(hub).first
        val engine = ConversationEngine(router, SignalBus(), MemoryStore(store), sessions,
            SessionTitleGenerator(router, sessions), this, controlDispatcher = dispatcher)
        engine.sendAndAwaitReply("开灯")
        val first = engine.lightConfirmation.value!!
        engine.invalidateHomeConfirmations()
        assertTrue(!engine.dismissLightRequest(first))
        engine.sendAndAwaitReply("开灯")
        val replacement = engine.lightConfirmation.value!!
        assertTrue(engine.dismissLightRequest(replacement))
        assertTrue(!engine.dismissLightRequest(replacement))
        engine.sendAndAwaitReply("开灯")
        val superseded = engine.lightConfirmation.value!!
        engine.sendAndAwaitReply("关灯")
        assertTrue(!engine.dismissLightRequest(superseded))
        val second = engine.lightConfirmation.value!!
        assertEquals(LampOperation.OFF, second.operation)
        engine.newSession()
        assertTrue(!engine.dismissLightRequest(second))
        assertTrue(adapter.calls.isEmpty())
        engine.sendAndAwaitReply("打开客厅灯")
        val review = requireNotNull(engine.lightConfirmation.value)
        assertTrue(adapter.calls.isEmpty())
        assertTrue(engine.dismissLightRequest(review))
        assertTrue(dispatcher.confirmLamp(review, review.options.single()).contains("设备报告"))
        dispatcher.confirmLamp(review, review.options.single())
        assertEquals(1, adapter.calls.size)
    }

    @Test fun modelSuggestionRequiresFreshSingleConfirmation() = runBlocking {
        val (dispatcher, comfort) = newDispatcher()
        val store = JsonStore(Files.createTempDirectory("control_confirmation").toFile())
        val sessions = SessionRepository(store)
        val model = object : BrainProvider {
            override val mode = BrainMode.CLOUD
            override fun isReady() = true
            override fun stream(request: BrainRequest) = kotlinx.coroutines.flow.flowOf(
                BrainChunk.Token(if ("CONTROL" in request.turns.first().content) "CONTROL"
                    else """<world_action>{"kind":"comfort","verb":"off"}</world_action>"""),
                BrainChunk.Done
            )
        }
        val router = BrainRouter(model, MimicBrain())
        val engine = ConversationEngine(router, SignalBus(), MemoryStore(store), sessions,
            SessionTitleGenerator(router, sessions), this, controlDispatcher = dispatcher)
        engine.sendAndAwaitReply("开启护眼")
        assertEquals(0f, comfort.state.value.warmth, 0.01f)
        assertNotNull(engine.resolveSuggestion(requireNotNull(engine.suggestion.value), true))
        engine.sendAndAwaitReply("有点暗")
        val old = engine.suggestion.value!!
        engine.newSession()
        assertEquals(null, engine.resolveSuggestion(old, true))
        engine.sendAndAwaitReply("有点暗")
        val pending = engine.suggestion.value!!
        assertTrue(comfort.state.value.warmth > 0f)
        assertNotNull(engine.resolveSuggestion(pending, true))
        assertEquals(0f, comfort.state.value.warmth, 0.01f)
        assertEquals(null, engine.resolveSuggestion(pending, true))
    }

    @Test fun failedRefreshClearsStaleLightsWithoutReplayingActions() = runBlocking {
        val adapter = TestLights()
        val hub = WorldHub(listOf(adapter))
        val dispatcher = newDispatcher(hub).first
        assertEquals(1, hub.refreshNodes().size)
        adapter.disconnected = true
        assertTrue(hub.refreshNodes().isEmpty())
        assertTrue(hub.discovery.value.failures.containsKey(WorldProtocol.HOME_ASSISTANT))
        dispatcher.tryLocalLight("打开客厅灯")
        adapter.disconnected = false
        adapter.devices = emptyList()
        assertTrue(hub.refreshNodes().isEmpty())
        assertTrue(hub.discovery.value.failures.isEmpty())
        adapter.devices = listOf(adapter.lamp)
        assertEquals(1, hub.refreshNodes().size)
        assertTrue(adapter.calls.isEmpty())
    }

    @Test fun outdatedRefreshCannotReplaceNewResultOrItsStatus() = runBlocking {
        val lights = TestLights()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val slow = object : WorldAdapter by lights {
            override suspend fun discover(): List<PhysicalNode> {
                started.complete(Unit)
                finish.await()
                throw DiscoveryFailure(DiscoveryIssue.ACCESS)
            }
        }
        val world = WorldHub(listOf(slow))
        val old = async { world.refreshNodes() }
        started.await()
        assertTrue(world.discovery.value.loading)
        world.register(lights)
        world.refreshNodes()
        finish.complete(Unit)
        assertTrue(old.await().isEmpty())
        assertEquals(lights.devices, world.nodes.value)
        assertEquals(null, world.discovery.value.homeAssistantMessage())
        world.register(slow)
        world.refreshNodes()
        assertTrue(world.nodes.value.isEmpty())
        assertEquals(DiscoveryIssue.ACCESS, world.discovery.value.failures[lights.protocol])
        assertTrue(world.discovery.value.homeAssistantMessage()!!.contains("令牌"))
    }

    @Test
    fun localIntentOwnsParametersAndModelCannotOperatePhone() = runBlocking {
        val (dispatcher, comfort) = newDispatcher()
        val suggestion = """<world_action>{"kind":"comfort","verb":"off"}</world_action>"""
        val enable = requireNotNull(dispatcher.processReply("请帮我开启护眼", suggestion).suggestion)
        assertEquals(0f, comfort.state.value.warmth, 0.01f)
        dispatcher.confirm(enable)
        assertEquals(0.36f, comfort.state.value.warmth, 0.01f)
        for (text in listOf("你好", "不要关闭护眼", "怎么关闭护眼", "他说关闭护眼", "关闭护眼和勿扰")) {
            dispatcher.processReply(text, suggestion)
            dispatcher.processReply(text, "好的")
            assertEquals(0.36f, comfort.state.value.warmth, 0.01f)
        }
        val disable = requireNotNull(dispatcher.processReply("关闭护眼", "").suggestion)
        assertEquals(0.36f, comfort.state.value.warmth, 0.01f)
        dispatcher.confirm(disable)
        assertEquals(0f, comfort.state.value.warmth, 0.01f)
    }

    @Test
    fun comfortActuator_clampsOutOfRangeDimAndWarmthInBothStateAndMessage() = runBlocking {
        val channel = ComfortChannel()
        val actuator = io.sunaro.app.core.actuator.ComfortActuator(channel)
        val dimRes = actuator.execute(io.sunaro.app.core.actuator.ActionCommand(target = "l1.comfort", verb = "dim", args = mapOf("level" to "1.5")))
        assertTrue(dimRes is io.sunaro.app.core.actuator.ActuatorResult.Done)
        assertTrue((dimRes as io.sunaro.app.core.actuator.ActuatorResult.Done).message.contains("70%"))
        assertEquals(0.7f, channel.state.value.dim, 0.001f)

        val warmRes = actuator.execute(io.sunaro.app.core.actuator.ActionCommand(target = "l1.comfort", verb = "warm", args = mapOf("level" to "1.2")))
        assertTrue(warmRes is io.sunaro.app.core.actuator.ActuatorResult.Done)
        assertTrue((warmRes as io.sunaro.app.core.actuator.ActuatorResult.Done).message.contains("60%"))
        assertEquals(0.6f, channel.state.value.warmth, 0.001f)
    }
}
