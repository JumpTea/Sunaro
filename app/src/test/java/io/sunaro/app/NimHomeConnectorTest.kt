// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.actuator.ActionCommand
import io.sunaro.app.core.actuator.ActuatorHub
import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.actuator.ComfortChannel
import io.sunaro.app.core.actuator.L2Bridge
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.connectors.ConnectorAuthState
import io.sunaro.app.core.connectors.ConnectorScopes
import io.sunaro.app.core.connectors.NimConnectorHub
import io.sunaro.app.core.connectors.NimHome
import io.sunaro.app.core.connectors.OAuthAppTile
import io.sunaro.app.core.connectors.oauth.ConnectorCatalog
import io.sunaro.app.core.connectors.oauth.ConnectorSetupState
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.evolution.HabitLogStore
import io.sunaro.app.core.mail.MailAccount
import io.sunaro.app.core.mail.MailCheck
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.world.DiscoveryIssue
import io.sunaro.app.core.world.DiscoveryState
import io.sunaro.app.core.world.NodeKind
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.UnifiedControlDispatcher
import io.sunaro.app.core.world.WorldAction
import io.sunaro.app.core.world.WorldAdapter
import io.sunaro.app.core.world.WorldHub
import io.sunaro.app.core.world.WorldProtocol
import io.sunaro.app.core.world.reportedDeviceResult
import io.sunaro.app.core.world.reportedLightResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class NimHomeConnectorTest {

    private class FakeHomeAdapter(
        var devices: List<PhysicalNode>,
        val onPerform: (WorldAction) -> ActuatorResult = { ActuatorResult.Done("ok") }
    ) : WorldAdapter {
        override val id = "ha"
        override val protocol = WorldProtocol.HOME_ASSISTANT
        val calls = mutableListOf<WorldAction>()
        override suspend fun discover(): List<PhysicalNode> = devices
        override suspend fun perform(action: WorldAction): ActuatorResult {
            calls += action
            return onPerform(action)
        }
    }

    private fun newDispatcher(hub: WorldHub): UnifiedControlDispatcher {
        val dir = Files.createTempDirectory("nim_home_conn_test").toFile()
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
        val comfort = ComfortChannel()
        val actuators = ActuatorHub(bus, hub, l2, isL2Enabled = { false }, initialActuators = emptyList())
        val tuner = AdaptiveTuner(store, bus)
        val habitLog = HabitLogStore(store, bus)
        return UnifiedControlDispatcher(hub, actuators, comfort, tuner, habitLog)
    }

    private fun account(
        incoming: MailCheck = MailCheck.OK,
        outgoing: MailCheck = MailCheck.OK,
        paused: Boolean = false
    ) = MailAccount(
        id = "acc-1",
        address = "user@example.com",
        incoming = incoming,
        outgoing = outgoing,
        checkedAt = 1_800_000_000_000L,
        paused = paused
    )

    @Test
    fun describeDevicesIncludesStateProtocolIdDuplicatesAndSanitizes() {
        val nodes = listOf(
            PhysicalNode("light.left", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.LIGHT, "台灯", mapOf("state" to "on")),
            PhysicalNode("light.right", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.LIGHT, " 台灯 ", mapOf("state" to "off")),
            PhysicalNode("light.bed", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.LIGHT, "卧室灯", mapOf("state" to "unavailable")),
            PhysicalNode("sensor.temp", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SENSOR, "客厅\u202e温度", emptyMap())
        )
        val lines = NimHome.describeDevices(nodes)
        assertEquals(4, lines.size)
        assertTrue(lines[0].contains("已开启") && lines[0].contains("Home Assistant") && lines[0].contains("light.left") && lines[0].contains("同名设备"))
        assertTrue(lines[1].contains("已关闭") && lines[1].contains("light.right") && lines[1].contains("同名设备"))
        assertTrue(lines[2].contains("离线不可用") && lines[2].contains("light.bed"))
        assertTrue(lines[3].contains("只读") && !lines[3].contains('\u202e'))
    }

    @Test
    fun missingLightsNoticePreservesEmptyCopyAndExplainsOfflineOrDiscoveryFailures() {
        assertEquals(
            "没找到可用的灯。可以在「应用 → 智能家居」连接或刷新设备。",
            NimHome.missingLightsNotice("开灯", emptyList())
        )
        val offline = PhysicalNode(
            "light.bedroom", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.LIGHT, "卧室灯",
            mapOf("state" to "unavailable")
        )
        val notice = NimHome.missingLightsNotice("打开卧室灯", listOf(offline))
        assertTrue(notice.contains("离线"))
        assertTrue(notice.contains("light.bedroom"))

        val authFail = NimHome.missingLightsNotice(
            "开灯",
            emptyList(),
            DiscoveryState(failures = mapOf(WorldProtocol.HOME_ASSISTANT to DiscoveryIssue.TOKEN))
        )
        assertTrue(authFail.contains("重新连接 Home Assistant"))
    }

    @Test
    fun issueNoticeHandlesDuplicatesOfflineSensorsAndPreservesSafetyGuards() {
        val h1 = PhysicalNode("switch.h1", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SWITCH, "加湿器", mapOf("state" to "off"))
        val h2 = h1.copy(id = "switch.h2", state = mapOf("state" to "on"))
        val scene1 = PhysicalNode("scene.read1", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SCENE, "阅读场景")
        val scene2 = scene1.copy(id = "scene.read2")
        val offlineFan = PhysicalNode("switch.fan", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SWITCH, "书房风扇", mapOf("state" to "unavailable"))
        val sensor = PhysicalNode("sensor.temp", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SENSOR, "客厅温度", mapOf("state" to "23.5"))
        val lock = PhysicalNode("lock.front", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SWITCH, "门锁", mapOf("state" to "off"))

        val all = listOf(h1, h2, scene1, scene2, offlineFan, sensor, lock)
        // NimHome.parse must remain null for duplicates, offline, sensors, and locks.
        assertNull(NimHome.parse("打开加湿器", all))
        assertNull(NimHome.parse("启动阅读场景", all))
        assertNull(NimHome.parse("打开书房风扇", all))
        assertNull(NimHome.parse("打开客厅温度", all))
        assertNull(NimHome.parse("打开门锁", all))

        val dupSwitch = requireNotNull(NimHome.issueNotice("打开加湿器", all))
        assertTrue(dupSwitch.contains("发现多台同名设备") && dupSwitch.contains("switch.h1") && dupSwitch.contains("switch.h2"))

        val dupScene = requireNotNull(NimHome.issueNotice("启动阅读场景", all))
        assertTrue(dupScene.contains("发现多台同名设备") && dupScene.contains("scene.read1") && dupScene.contains("scene.read2"))

        val offlineMsg = requireNotNull(NimHome.issueNotice("打开书房风扇", all))
        assertTrue(offlineMsg.contains("离线不可用") && offlineMsg.contains("switch.fan"))

        val sensorMsg = requireNotNull(NimHome.issueNotice("打开客厅温度", all))
        assertTrue(sensorMsg.contains("只读传感器"))

        // Questions, refusals, and access-control devices must return null.
        assertNull(NimHome.issueNotice("不要打开加湿器", all))
        assertNull(NimHome.issueNotice("加湿器开着吗？", all))
        assertNull(NimHome.issueNotice("打开门锁", all))
    }

    @Test
    fun deviceAndLightExecutionResultsVerifyStateAndSanitizeFailures() = runBlocking {
        val fan = PhysicalNode("switch.study_fan", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SWITCH, "书房风扇", mapOf("state" to "off"), connection = 3L)
        val scene = PhysicalNode("scene.reading", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SCENE, "阅读场景", connection = 3L)
        val light = PhysicalNode("light.desk", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.LIGHT, "台灯", mapOf("state" to "off"), connection = 3L)

        // 1. Confirmed switch ON
        val confirming = FakeHomeAdapter(listOf(fan))
        confirming.devices = listOf(fan)
        val confirmHub = WorldHub(listOf(confirming))
        val confirmDisp = newDispatcher(confirmHub)
        confirmHub.refreshNodes()
        val req1 = (NimHome.parse("打开书房风扇", confirmHub.nodes.value) as NimHome.Device).request
        confirming.devices = listOf(fan.copy(state = mapOf("state" to "on")))
        val okMsg = confirmDisp.confirm(req1)
        assertTrue(okMsg.contains("设备报告已开启"))

        // 2. Unconfirmed / still off / offline / missing
        assertTrue(fan.reportedDeviceResult("on", listOf(fan)).contains("尚未确认设备状态"))
        assertTrue(fan.reportedDeviceResult("on", listOf(fan.copy(state = mapOf("state" to "unavailable")))).contains("离线不可用"))
        assertTrue(fan.reportedDeviceResult("on", emptyList()).contains("未找到该设备"))
        assertTrue(light.reportedLightResult("on", listOf(light.copy(state = mapOf("state" to "unavailable")))).contains("离线不可用"))
        assertTrue(light.reportedLightResult("on", emptyList()).contains("未找到设备"))
        assertTrue(scene.reportedDeviceResult("on", listOf(scene)).contains("场景请求已发出"))

        // 3. Adapter Failed & Unavailable messages are sanitized and explicit
        val failing = FakeHomeAdapter(listOf(fan)) { ActuatorResult.Failed("timeout\u202e") }
        val failHub = WorldHub(listOf(failing))
        val failDisp = newDispatcher(failHub)
        failHub.refreshNodes()
        val failReq = (NimHome.parse("打开书房风扇", failHub.nodes.value) as NimHome.Device).request
        val failMsg = failDisp.confirm(failReq)
        assertTrue(failMsg.contains("失败：") && failMsg.contains("未确认变更") && !failMsg.contains('\u202e'))

        val unavail = FakeHomeAdapter(listOf(fan)) { ActuatorResult.Unavailable("offline") }
        val unavailHub = WorldHub(listOf(unavail))
        val unavailDisp = newDispatcher(unavailHub)
        unavailHub.refreshNodes()
        val unavailReq = (NimHome.parse("打开书房风扇", unavailHub.nodes.value) as NimHome.Device).request
        val unavailMsg = unavailDisp.confirm(unavailReq)
        assertTrue(unavailMsg.contains("暂不可用：") && unavailMsg.contains("未执行"))
    }

    @Test
    fun connectorScopesDescribeMailCalendarSmartHomeAndOAuthClearly() {
        // Mail
        assertEquals(ConnectorAuthState.DISCONNECTED, ConnectorScopes.mailScope(emptyList()).authState)
        assertEquals(ConnectorAuthState.NEEDS_REAUTH, ConnectorScopes.mailScope(emptyList(), unavailable = 1).authState)
        assertEquals(ConnectorAuthState.NEEDS_REAUTH, ConnectorScopes.mailScope(emptyList(), failed = true).authState)
        assertEquals(ConnectorAuthState.PAUSED, ConnectorScopes.mailScope(listOf(account(paused = true))).authState)
        assertEquals(ConnectorAuthState.CONNECTED, ConnectorScopes.mailScope(listOf(account())).authState)
        val reauthMail = ConnectorScopes.mailScope(listOf(account(outgoing = MailCheck.REJECTED)))
        assertEquals(ConnectorAuthState.NEEDS_REAUTH, reauthMail.authState)
        assertNotNull(reauthMail.reauthHint)
        assertEquals(ConnectorAuthState.LIMITED, ConnectorScopes.mailScope(listOf(account(incoming = MailCheck.NETWORK))).authState)

        assertTrue(ConnectorScopes.mailAccountScopeLabel(account(paused = true)).contains("已暂停"))
        assertTrue(ConnectorScopes.mailAccountScopeLabel(account()).contains("可读收件箱"))
        assertTrue(ConnectorScopes.mailAccountScopeLabel(account(outgoing = MailCheck.REJECTED)).contains("发信需重新授权"))
        assertTrue(ConnectorScopes.mailAccountScopeLabel(account(incoming = MailCheck.REJECTED)).contains("收信需重新授权"))

        // Calendar
        val calOk = ConnectorScopes.calendarScope(true)
        assertEquals(ConnectorAuthState.CONNECTED, calOk.authState)
        assertEquals("只读已授权", calOk.statusLabel)
        val calDenied = ConnectorScopes.calendarScope(false)
        assertEquals(ConnectorAuthState.NEEDS_REAUTH, calDenied.authState)
        assertNotNull(calDenied.reauthHint)

        // Smart home
        assertEquals(ConnectorAuthState.DISCONNECTED, ConnectorScopes.smartHomeScope(false, emptyList(), DiscoveryState()).authState)
        val okNode = PhysicalNode("light.a", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.LIGHT, "客厅灯", mapOf("state" to "on"))
        assertEquals(ConnectorAuthState.CONNECTED, ConnectorScopes.smartHomeScope(true, listOf(okNode), DiscoveryState()).authState)
        val offNode = okNode.copy(id = "light.b", name = "卧室灯", state = mapOf("state" to "unavailable"))
        val partial = ConnectorScopes.smartHomeScope(true, listOf(okNode, offNode), DiscoveryState())
        assertEquals(ConnectorAuthState.LIMITED, partial.authState)
        assertEquals("部分离线", partial.statusLabel)
        val dupNode = okNode.copy(id = "light.c")
        assertEquals("有同名设备", ConnectorScopes.smartHomeScope(true, listOf(okNode, dupNode), DiscoveryState()).statusLabel)
        assertEquals(
            ConnectorAuthState.NEEDS_REAUTH,
            ConnectorScopes.smartHomeScope(true, listOf(okNode), DiscoveryState(failures = mapOf(WorldProtocol.HOME_ASSISTANT to DiscoveryIssue.TOKEN))).authState
        )
        assertEquals(
            ConnectorAuthState.OFFLINE,
            ConnectorScopes.smartHomeScope(true, listOf(okNode), DiscoveryState(failures = mapOf(WorldProtocol.HOME_ASSISTANT to DiscoveryIssue.CONNECTION))).authState
        )

        // OAuth + hub default flag
        val baseTile = OAuthAppTile(
            id = ConnectorCatalog.WECHAT_OPEN,
            displayName = "微信开放平台",
            provider = "Tencent",
            summary = "summary",
            setupState = ConnectorSetupState.NEEDS_CONFIGURATION,
            connected = false,
            statusLabel = "待配置",
            statusDetail = "detail",
            readOnlyCount = 1,
            approvalCount = 0,
            consoleUrl = "https://example.org",
            documentationUrl = "https://example.org/docs",
            setupNotes = emptyList()
        )
        assertFalse(baseTile.needsReauth)
        assertTrue(ConnectorScopes.oauthScope(baseTile).writeScope.contains("不含写入权限"))

        val expired = baseTile.copy(approvalCount = 2, needsReauth = true, statusLabel = "授权已过期")
        val expiredScope = ConnectorScopes.oauthScope(expired)
        assertEquals(ConnectorAuthState.NEEDS_REAUTH, expiredScope.authState)
        assertEquals("需重新授权", expiredScope.statusLabel)
        assertNotNull(expiredScope.reauthHint)

        val hub = NimConnectorHub()
        try {
            assertTrue(hub.overview.value.oauthApps.none { it.needsReauth })
        } finally {
            hub.close()
        }
    }
}
