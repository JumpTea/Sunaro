// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.world.*
import org.junit.Assert.*
import org.junit.Test

class HomeTemplateTest {
    private val lamp = PhysicalNode("light.room", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.LIGHT, "客厅灯")

    @Test fun fileRoundTripPreservesOnlyTemplateFieldsAndQuotedUnicodeNames() {
        for (action in LampOperation.entries) {
            val item = HomeTemplate(1, "回家: \"暖光\" [🌤] \\ ", action)
            val json = item.export()
            assertEquals(item, HomeTemplate.read(json.byteInputStream()))
            assertEquals(item, HomeTemplate.parse(json.padEnd(512)))
            assertNull(HomeTemplate.parse(json.padEnd(513)))
            assertFalse(json.contains(lamp.id))
            assertEquals(json, HomeTemplate.parse(json)!!.export())
        }
    }

    @Test fun strictTemplateRejectsRepeatedFieldsWrongTypesAndInvalidNames() {
        val valid = HomeTemplate(1, "晚安", LampOperation.OFF).export()
        for (raw in listOf(
            valid.replace("{", """{"operation":"ON","""),
            valid.replace("{", """{"\u0074itle":"重复","""),
            valid.replace("1", "\"1\""),
            valid.replace("1", "1.0"),
            valid.replace("\"晚安\"", "123"),
            valid.replace("\"OFF\"", "false"),
            valid.replace("晚安", "\\uD83D"),
            valid.replace("晚安", "晚\\u202E安"),
            valid.replace("晚安", "晚\\n安"),
            valid.replace("晚安", " ".repeat(8)),
            valid.replace("晚安", "灯".repeat(25)),
            valid.replace("晚安", "灯" + String(Character.toChars(0xE0001))),
            valid.replace("{", """{"script":[],"""),
            valid.replace("{", """{"entity_id":"light.room",""")
        )) assertNull(raw, HomeTemplate.parse(raw))
    }

    @Test fun invalidUtf8AndOversizedStreamsStopAtTheReadLimit() {
        assertNull(HomeTemplate.read(byteArrayOf(0xc3.toByte(), 0x28).inputStream()))
        val input = ByteArray(4096).inputStream()
        assertNull(HomeTemplate.read(input))
        assertEquals(4096 - 2049, input.available())
    }

    @Test fun executionRequiresFreshSingleUseChoice() {
        val item = HomeTemplate(1, "晚安", LampOperation.OFF)
        val nodes = listOf(lamp)
        val selection = LampSelection(item, lamp)
        assertEquals(lamp to "off", selection.consume(item, nodes, refreshing = false))
        assertNull(selection.consume(item, nodes, false))
        val cancelled = LampSelection(item, lamp)
        cancelled.cancel()
        assertNull(cancelled.consume(item, nodes, false))
        assertNull(LampSelection(item, lamp).consume(item, nodes, true))
        assertNull(LampSelection(item, lamp).consume(item.copy(title = "回家"), nodes, false))
        assertNull(LampSelection(item, lamp).consume(item.copy(operation = LampOperation.ON), nodes, false))
        assertNull(LampSelection(item, lamp).consume(item, nodes + lamp, false))
        for (stale in listOf(lamp.copy(name = "另一个房间"), lamp.copy(adapterId = "other"),
            lamp.copy(state = mapOf("state" to "unavailable")), lamp.copy(kind = NodeKind.SENSOR))) {
            val old = LampSelection(item, lamp)
            assertNull(old.consume(item, listOf(stale), false))
            assertNull(old.consume(item, nodes, false))
        }
        val other = lamp.copy(protocol = WorldProtocol.MQTT)
        assertNull(LampSelection(item, other).consume(item, listOf(other), false))
    }

    @Test fun explicitAndUnambiguousCommandsOnly() {
        assertEquals(lamp to "on", localDeviceCommand("请帮我打开客厅灯！", listOf(lamp)))
        assertNull(localDeviceCommand("不要打开客厅灯", listOf(lamp)))
        assertNull(localDeviceCommand("客厅灯开着吗", listOf(lamp)))
        assertNull(localDeviceCommand("关闭客厅灯", listOf(lamp, lamp.copy(id = "other"))))
        assertNull(lamp.copy(kind = NodeKind.SENSOR).quickVerb())
        assertEquals("on", lamp.copy(kind = NodeKind.SCENE).quickVerb())
    }

    @Test fun templatesCannotSupplyTargetsOrUnknownCommands() {
        val item = HomeTemplate(1, "晚安", LampOperation.OFF)
        assertEquals(item, HomeTemplate.parse(item.export()))
        assertNull(HomeTemplate.parse(item.export().replace("OFF", "OTHER")))
        assertNull(HomeTemplate.parse(item.export().replace("1", "2")))
        assertNull(HomeTemplate.parse(item.export().replace("{", """{"node":"light.room",""")))
        assertNull(HomeTemplate.parse(" ".repeat(513) + item.export()))
        assertFalse(lamp.copy(state = mapOf("state" to "unavailable")).isAvailableLamp())
    }
}
