// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.world.*
import org.junit.Assert.*
import org.junit.Test

class LocalDevicePlanTest {
    private val fan = PhysicalNode(
        "fan.office", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SWITCH, "书房风扇",
        mapOf("state" to "off"), connection = 18L
    )
    private val scene = fan.copy(id = "scene.reading", kind = NodeKind.SCENE, name = "阅读场景")

    @Test fun exactCommandsOnlyProduceReviewableCandidatesBoundToTheSelectedConnection() {
        val nodes = listOf(fan, scene)
        val offer = requireNotNull(localDevicePlan("请 帮我打开书房风扇！", nodes))
        assertEquals("node", offer.action.kind)
        assertEquals("on", offer.action.verb)
        assertEquals(fan.adapterId, offer.action.adapterId)
        assertEquals(fan.id, offer.action.nodeId)
        assertTrue(offer.label.contains(fan.id) && offer.label.contains(fan.name))
        assertEquals(fan.connection, offer.connection)
        assertEquals("off", localDevicePlan("把书房风扇关掉", nodes)?.action?.verb)
        assertEquals("on", localDevicePlan("启动阅读场景", nodes)?.action?.verb)
        assertNull(localDevicePlan("关闭阅读场景", nodes))
        assertNotEquals(offer.connection, localDevicePlan("打开书房风扇", listOf(fan.copy(connection = 19)))?.connection)
    }

    @Test fun lightsQuestionsPartialNamesAndInstructionsWithAdditionalActionsNeverBecomeSwitchCommands() {
        val lamp = fan.copy(kind = NodeKind.LIGHT, id = "light.living", name = "客厅灯")
        val nodes = listOf(lamp, fan, scene)
        assertTrue(planLights("打开客厅灯", nodes)?.direct == true)
        listOf("开灯", "打开客厅灯", "打开风扇", "打开书房风扇吗", "打开书房风扇？", "不要关闭书房风扇",
            "如果打开书房风扇", "开启书房风扇再启动阅读场景", "切换书房风扇", "请问可以关闭书房风扇吗")
            .forEach { assertNull(it, localDevicePlan(it, nodes)) }
    }

    @Test fun identityAndAvailabilityAreRecheckedEvenWhenAnotherDeviceIsOffline() {
        val duplicate = fan.copy(id = "fan.office2", name = " 书房风扇 ", state = mapOf("state" to "unavailable"))
        for (nodes in listOf(listOf(fan, duplicate), listOf(fan, fan.copy(name = "其他房间")),
            listOf(fan, fan.copy(adapterId = "mqtt", protocol = WorldProtocol.MQTT)))) {
            assertNull(localDevicePlan("打开书房风扇", nodes))
            assertFalse(fan.eligibleLocalDevice(nodes))
        }
        for (state in listOf("unknown", "unavailable", "", "offline")) {
            val offline = fan.copy(state = mapOf("state" to state))
            assertNull(localDevicePlan("打开书房风扇", listOf(offline)))
        }
        val group = fan.copy(state = fan.state + ("group" to "true"))
        assertFalse(group.eligibleLocalDevice(listOf(group)))
    }

    @Test fun rejectUnsafeDomainsAmbiguousGroupsAndAccessControlsEvenWhenNamedLikeSwitches() {
        val unsafe = listOf(
            fan.copy(id = "lock.front"), fan.copy(id = "switch.garage_door"), fan.copy(name = "门锁"),
            fan.copy(name = "全屋风扇"), fan.copy(name = "书房\u202e风扇"),
            fan.copy(kind = NodeKind.SENSOR), fan.copy(kind = NodeKind.CLIMATE),
            scene.copy(id = "script.office"), scene.copy(name = "打开大门"),
            scene.copy(id = "scene.disable_alarm")
        )
        unsafe.forEach { assertNull(it.id, localDevicePlan("打开" + it.name, listOf(it))) }
    }

    @Test fun onlyKnownSwitchAndSceneAdaptersCanOfferAConfirmation() {
        val mqtt = fan.copy(protocol = WorldProtocol.MQTT, adapterId = "mqtt", id = "desk", state = emptyMap())
        val hook = scene.copy(protocol = WorldProtocol.WEBHOOK, adapterId = "webhook", id = "primary", state = emptyMap())
        val nodes = listOf(mqtt, hook)
        assertEquals("mqtt", localDevicePlan("关闭书房风扇", nodes)?.action?.adapterId)
        assertEquals("webhook", localDevicePlan("启动阅读场景", nodes)?.action?.adapterId)
        assertNull(localDevicePlan("关闭阅读场景", nodes))
        assertNull(localDevicePlan("打开书房风扇", listOf(mqtt.copy(protocol = WorldProtocol.BLE))))
    }
}
