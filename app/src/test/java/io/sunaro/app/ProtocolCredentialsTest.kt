// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.world.*
import io.sunaro.app.plugins.world.HomeAssistantAdapter
import io.sunaro.app.plugins.world.MqttAdapter
import io.sunaro.app.plugins.world.WebhookAdapter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class ProtocolCredentialsTest {
    private val vault = mutableMapOf<String, String>()
    private val store = JsonStore(Files.createTempDirectory("protocol").toFile())
    private val repo = WorldConfigRepository(store)

    private fun stage(slot: String, value: String): Boolean {
        vault[slot] = value
        return true
    }

    private fun remove(slot: String): Boolean {
        vault.remove(slot)
        return true
    }

    private fun hook(path: String) = WebhookConfig(true, listOf(WebhookNodeSpec("primary", "Scene", path)))

    @Test fun homeHttpBlocksFollowUpsAndChangesDuringConnectionSetup() {
        var current = true
        val sending = HomeAttempt { current }
        val connecting = HomeAttempt { current }
        assertTrue(sending.claim())
        assertFalse(sending.claim())
        current = false
        assertFalse(connecting.claim())
        current = true
        assertFalse(connecting.claim())
    }

    @Test fun anOldSceneCannotTriggerAnotherEndpointWithTheSameNameAndId() = runBlocking {
        val adapter = WebhookAdapter(repo) { error("old commands must not read the replacement token") }
        val first = hook("https://example.org/scene")
        assertEquals(ProtocolSave.SAVED, repo.saveHook(repo.current().webhook, first, "sample", ::stage, ::remove))
        val before = adapter.discover().single()
        val request = WorldAction(before.id, "on", before.dispatchParams())
        val draft = SunaroActionDraft(kind = "node", nodeId = before.id, adapterId = before.adapterId, verb = "on")
        val original = requireNotNull(describeAction(draft, listOf(before)))
        assertTrue(request.matchesConnection(repo.current().webhook.connection))
        assertEquals(mapOf("nodeId" to "primary"), request.publicParams())
        assertEquals(ProtocolSave.SAVED, repo.saveHook(repo.current().webhook,
            hook("https://example.org/other"), "updated", ::stage, ::remove))
        val next = requireNotNull(describeAction(draft, adapter.discover()))
        assertEquals(original.label, next.label)
        assertNotEquals(original.connection, next.connection)
        assertTrue(adapter.perform(request) is ActuatorResult.Unavailable)
    }

    @Test fun changingMqttTopicInvalidatesQueuedCommandsEvenWhenTheBrokerIsTheSame() = runBlocking {
        val adapter = MqttAdapter(repo) { error("old commands must not reach the broker") }
        val first = MqttConfig(true, "example.org", 8883, true, "guest")
        assertEquals(ProtocolSave.SAVED, repo.saveMqtt(repo.current().mqtt, first, "sample", ::stage, ::remove))
        val node = adapter.discover().single()
        val old = WorldAction(node.id, "on", node.dispatchParams())
        val saved = repo.current().mqtt
        assertTrue(old.matchesConnection(saved.connection))
        assertEquals(ProtocolSave.SAVED, repo.saveMqtt(saved, saved.copy(topicPrefix = "other"), "", ::stage, ::remove))
        assertEquals("sample", vault[repo.current().mqtt.slot])
        assertFalse(old.matchesConnection(adapter.discover().single().connection))
        assertTrue(adapter.perform(old) is ActuatorResult.Unavailable)
        assertTrue(adapter.perform(WorldAction(node.id, "on")) is ActuatorResult.Unavailable)
    }

    @Test fun homeAssistantOnlyInvokesSupportedServicesOnOneEntity() {
        assertEquals("turn_on", HomeAssistantAdapter.serviceFor("light.living", "on"))
        assertEquals("turn_off", HomeAssistantAdapter.serviceFor("switch.office", "off"))
        assertEquals("turn_on", HomeAssistantAdapter.serviceFor("scene.evening", "on"))
        listOf("all", "light.one,light.two", "light.*", "light.", "sensor.room", "homeassistant.all").forEach {
            assertNull(HomeAssistantAdapter.serviceFor(it, "on"))
        }
        assertNull(HomeAssistantAdapter.serviceFor("scene.evening", "off"))
        assertNull(HomeAssistantAdapter.serviceFor("light.living", "restart"))
    }

    @Test fun changingTheSameHostsHookPathDetachesAuthorization() {
        val initial = repo.current().webhook
        val next = hook("https://example.org/scene")
        assertEquals(ProtocolSave.SAVED, repo.saveHook(initial, next, "example", ::stage, ::remove))
        val saved = repo.current().webhook
        assertEquals("example", vault[saved.slot])
        assertEquals(ProtocolSave.SAVED, repo.saveHook(saved, next, "", ::stage, ::remove))
        assertEquals("example", vault[saved.slot])
        assertEquals(ProtocolSave.SAVED,
            repo.saveHook(saved, hook("https://example.org/other"), "", ::stage, ::remove))
        assertTrue(vault.isEmpty())
        assertEquals(false, WorldConfigRepository(store).current().webhook.authenticated)
    }

    @Test fun rejectInvalidOrPlaintextEndpointsAndCredentials() {
        assertEquals("https://example.org/", secureHook("example.org").toString())
        listOf("http://example.org", "https://" + "a" + ":" + "b@example.org/", "example.org/#unshared").forEach {
            assertNull(secureHook(it))
        }
        assertFalse(validHookToken("line\r\nbreak"))
        val input = MqttConfig(true, "example.org", username = "guest")
        assertEquals(ProtocolSave.NEED_TLS, repo.saveMqtt(repo.current().mqtt, input, "sample", ::stage, ::remove))
        assertTrue(vault.isEmpty())
    }

    @Test fun aFailedReplacementDoesNotBindTheOldPasswordToANewBroker() {
        val start = repo.current().mqtt
        val input = MqttConfig(true, "one.example.org", 8883, true, "guest")
        assertEquals(ProtocolSave.SAVED, repo.saveMqtt(start, input, "sample", ::stage, ::remove))
        val first = repo.current().mqtt
        val other = first.copy(host = "two.example.org")
        assertEquals(ProtocolSave.FAILED, repo.saveMqtt(first, other, "new", { _, _ -> false }, ::remove))
        assertEquals(first, WorldConfigRepository(store).current().mqtt)
        assertEquals("sample", vault[first.slot])
        assertEquals(ProtocolSave.SAVED, repo.saveMqtt(first, other, "", ::stage, ::remove))
        assertEquals(ProtocolSave.FAILED, repo.saveMqtt(first, input, "old", ::stage, ::remove))
        assertTrue(vault.isEmpty())
        assertEquals(false, repo.current().mqtt.authenticated)
    }
}
