// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.voice.VoiceCloudClient
import io.sunaro.app.core.voice.VoiceLiveController
import io.sunaro.app.core.world.NodeKind
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.WorldAction
import io.sunaro.app.core.world.WorldAdapter
import io.sunaro.app.core.world.WorldHub
import io.sunaro.app.core.world.WorldProtocol
import io.sunaro.app.plugins.world.MqttAdapter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceAndMqttTest {

    @Test
    fun voiceCloudClient_validatesAndPatchesStreamedWavHeader() {
        assertFalse(VoiceCloudClient.isValidWavHeader(ByteArray(10)))
        assertFalse(VoiceCloudClient.isValidWavHeader("NOT_A_WAV_FILE_PADDING_TO_OVER_44_BYTES_LONG".toByteArray()))

        val wav = ByteArray(60)
        "RIFF".toByteArray().copyInto(wav, 0)
        "WAVE".toByteArray().copyInto(wav, 8)
        "fmt ".toByteArray().copyInto(wav, 12)
        "data".toByteArray().copyInto(wav, 36)
        for (i in 4..7) wav[i] = 0xFF.toByte()
        for (i in 40..43) wav[i] = 0xFF.toByte()

        assertTrue(VoiceCloudClient.isValidWavHeader(wav))
        val patched = VoiceCloudClient.patchStreamedWavHeader(wav)
        // RIFF size = 60 - 8 = 52 (0x34 little-endian)
        assertEquals(52, patched[4].toInt() and 0xFF)
        // data chunk size = 60 - 44 = 16 (0x10 little-endian)
        assertEquals(16, patched[40].toInt() and 0xFF)
    }

    @Test
    fun mqttAdapter_encodesConnectAndPublishPackets() {
        val connect = MqttAdapter.encodeConnectPacket("sunaro-1", "alice", "secret")
        assertEquals(0x10.toByte(), connect[0])
        val connectStr = String(connect, Charsets.UTF_8)
        assertTrue(connectStr.contains("MQTT"))
        assertTrue(connectStr.contains("sunaro-1"))
        assertTrue(connectStr.contains("alice"))
        assertTrue(connectStr.contains("secret"))

        val payload = "{\"verb\":\"on\"}".toByteArray()
        val publish = MqttAdapter.encodePublishPacket("sunaro/lamp/set", payload)
        assertEquals(0x30.toByte(), publish[0])
        val publishStr = String(publish, Charsets.UTF_8)
        assertTrue(publishStr.contains("sunaro/lamp/set"))
        assertTrue(publishStr.contains("{\"verb\":\"on\"}"))
    }

    @Test
    fun mqttAdapter_validatesTopicsAndEncodesUtf8ChinesePayload() {
        assertEquals("sunaro/lamp1/set", MqttAdapter.resolvePublishTopic("sunaro/", "lamp/1#+\n ", null))
        assertEquals("home/living/light", MqttAdapter.resolvePublishTopic("sunaro", "x", " home/living/light "))
        assertEquals(null, MqttAdapter.resolvePublishTopic("sunaro", "x", "home/+/set"))
        assertEquals(null, MqttAdapter.resolvePublishTopic("sunaro/#", "x", null))

        val cnPayload = "{\"msg\":\"打开客厅灯\"}".toByteArray(Charsets.UTF_8)
        val packet = MqttAdapter.encodePublishPacket("sunaro/客厅/set", cnPayload)
        val decoded = String(packet, Charsets.UTF_8)
        assertTrue(decoded.contains("sunaro/客厅/set"))
        assertTrue(decoded.contains("打开客厅灯"))
    }

    @Test
    fun worldHub_refreshNodesIsolatesFailingAdapter() = runBlocking {
        val healthy = object : WorldAdapter {
            override val id = "healthy"
            override val protocol = WorldProtocol.WEBHOOK
            override suspend fun discover() = listOf(
                PhysicalNode("n1", id, protocol, NodeKind.SCENE, "晚安场景")
            )
            override suspend fun perform(action: WorldAction) = ActuatorResult.Done("ok")
        }
        val failing = object : WorldAdapter {
            override val id = "failing"
            override val protocol = WorldProtocol.MQTT
            override suspend fun discover(): List<PhysicalNode> = throw IllegalStateException("offline")
            override suspend fun perform(action: WorldAction) = ActuatorResult.Failed("offline")
        }
        val hub = WorldHub(listOf(healthy, failing))
        val nodes = hub.refreshNodes()
        assertEquals(1, nodes.size)
        assertEquals("晚安场景", nodes.first().name)
    }

    @Test
    fun voiceLiveController_cleanForTtsStripsTagsAndPreservesLinkLabels() {
        val raw = "请[查看文档](https://example.com/guide) <mood:warm> <world_action>{\"kind\":\"dnd\"}</world_action> ```kotlin\nval x = 1\n```"
        val cleaned = VoiceLiveController.cleanForTts(raw)
        assertEquals("请查看文档", cleaned)
    }
}
