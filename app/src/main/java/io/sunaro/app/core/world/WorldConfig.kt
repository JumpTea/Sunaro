// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.world

import io.sunaro.app.core.actuator.isRetiredControl
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.store.SecretStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.util.concurrent.atomic.AtomicLong

// Pending actions live in memory. Never persist their generation or change config value equality.
private val protocolConnections = AtomicLong()

@Serializable
data class HomeAssistantConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    internal val alternateSlot: Boolean = false,
    @kotlinx.serialization.Transient internal val connection: Long = 0L
) {
    internal val slot get() = if (alternateSlot) SecretStore.KEY_HA_TOKEN + "_alt" else SecretStore.KEY_HA_TOKEN
}

@Serializable
data class MqttNodeSpec(
    val id: String,
    val name: String,
    val kind: NodeKind = NodeKind.SWITCH,
    val commandTopic: String = ""
)

@Serializable
data class MqttConfig(
    val enabled: Boolean = false,
    val host: String = "",
    val port: Int = 1883,
    val useTls: Boolean = false,
    val username: String = "",
    val topicPrefix: String = "sunaro",
    val nodes: List<MqttNodeSpec> = listOf(
        MqttNodeSpec(id = "desk_lamp", name = "书桌氛围灯", kind = NodeKind.LIGHT)
    ),
    internal val alternateSlot: Boolean = false,
    internal val authenticated: Boolean? = null
) {
    @kotlinx.serialization.Transient internal val connection: Long = protocolConnections.incrementAndGet()
}

@Serializable
data class WebhookNodeSpec(
    val id: String,
    val name: String,
    val url: String,
    val kind: NodeKind = NodeKind.SCENE,
    val method: String = "POST"
)

@Serializable
data class WebhookConfig(
    val enabled: Boolean = false,
    val endpoints: List<WebhookNodeSpec> = emptyList(),
    internal val alternateSlot: Boolean = false,
    internal val authenticated: Boolean? = null
) {
    @kotlinx.serialization.Transient internal val connection: Long = protocolConnections.incrementAndGet()
}

@Serializable
data class BleConfig(
    val enabled: Boolean = false,
    val serviceUuid: String = DEFAULT_BLE_SERVICE_UUID,
    val charUuid: String = DEFAULT_BLE_CHAR_UUID
) {
    companion object {
        const val DEFAULT_BLE_SERVICE_UUID = "0000ffe0-0000-1000-8000-00805f9b34fb"
        const val DEFAULT_BLE_CHAR_UUID = "0000ffe1-0000-1000-8000-00805f9b34fb"
    }
}

@Serializable
data class NfcTagBinding(
    val tagId: String,
    val label: String,
    val target: String = "",
    val verb: String = ""
)

@Serializable
data class NfcConfig(
    val enabled: Boolean = true,
    val lastScannedTag: String = "",
    val bindings: List<NfcTagBinding> = emptyList()
)

@Serializable
data class WorldConfig(
    val homeAssistant: HomeAssistantConfig = HomeAssistantConfig(),
    val mqtt: MqttConfig = MqttConfig(),
    val webhook: WebhookConfig = WebhookConfig(),
    val ble: BleConfig = BleConfig(),
    val nfc: NfcConfig = NfcConfig(),
    val defaultLamp: DefaultLamp? = null
)

private fun WorldConfig.migrated(): WorldConfig {
    val bindings = nfc.bindings.map { binding ->
        if (binding.target.isRetiredControl()) binding.copy(target = "", verb = "")
        else binding
    }
    return if (bindings == nfc.bindings) this else copy(nfc = nfc.copy(bindings = bindings))
}

class WorldConfigRepository(private val store: JsonStore) {
    private val lock = Any()
    private val _config = MutableStateFlow(
        store.readOrDefault(STORE_NAME, WorldConfig.serializer()) { WorldConfig() }.let { saved ->
            saved.migrated().also { if (it !== saved) store.write(STORE_NAME, WorldConfig.serializer(), it) }
        }
    )
    val config: StateFlow<WorldConfig> = _config.asStateFlow()

    fun current(): WorldConfig = _config.value

    /** Check after reading the token so a concurrent save cannot mix two configurations. */
    internal fun stillCurrent(snapshot: HomeAssistantConfig): Boolean = synchronized(lock) {
        _config.value.homeAssistant === snapshot
    }

    /** Stage replacements separately. Only the atomic config write switches the active slot. */
    internal fun saveHomeAssistant(
        enabled: Boolean, address: String, stage: ((String) -> Boolean)?,
        discard: (String) -> Unit = {},
        expected: HomeAssistantConfig? = null
    ): Boolean = synchronized(lock) {
        val previous = _config.value
        val old = previous.homeAssistant
        if (expected != null && old !== expected) return@synchronized false
        val changed = address.trimEnd('/') != old.baseUrl.trimEnd('/')
        if (enabled && changed && stage == null) return@synchronized false
        val home = HomeAssistantConfig(
            enabled, if (changed && stage == null) old.baseUrl else address,
            if (stage != null) !old.alternateSlot else old.alternateSlot, old.connection + 1)
        val next = previous.copy(homeAssistant = home, defaultLamp = null)
        if (stage != null && !stage(home.slot)) return@synchronized false
        if (!store.write(STORE_NAME, WorldConfig.serializer(), next)) {
            if (stage != null) discard(home.slot)
            return@synchronized false
        }
        _config.value = next
        if (stage != null) runCatching { discard(old.slot) }
        true
    }

    internal fun disconnectHome(expected: HomeAssistantConfig, remove: (String) -> Boolean): Boolean = synchronized(lock) {
        val old = _config.value
        if (old.homeAssistant !== expected) return@synchronized false
        val next = old.copy(
            homeAssistant = HomeAssistantConfig(
                alternateSlot = !expected.alternateSlot,
                connection = expected.connection + 1
            ),
            defaultLamp = null
        )
        if (!store.write(STORE_NAME, WorldConfig.serializer(), next)) return@synchronized false
        _config.value = next
        val first = remove(expected.slot)
        val other = remove(expected.copy(alternateSlot = !expected.alternateSlot).slot)
        first && other
    }

    internal fun saveDefaultLamp(node: PhysicalNode?, nodes: List<PhysicalNode>): Boolean = synchronized(lock) {
        val old = _config.value
        val picked = node?.let { DefaultLamp(it.id, it.name) }
        if (picked != null && picked.resolve(nodes, old.homeAssistant) != node) return@synchronized false
        if (old.defaultLamp == picked) return@synchronized true
        val next = old.copy(defaultLamp = picked)
        val saved = store.write(STORE_NAME, WorldConfig.serializer(), next)
        // A failed removal must still block further use in this process.
        if (saved || picked == null) _config.value = next
        saved
    }

    internal fun saveMqtt(
        expected: MqttConfig, input: MqttConfig, password: String,
        stage: (String, String) -> Boolean, remove: (String) -> Boolean
    ): ProtocolSave = synchronized(lock) {
        val current = _config.value
        if (current.mqtt !== expected) return ProtocolSave.FAILED
        val change = password.isNotEmpty() || !input.sameServer(expected)
        val next = input.copy(
            alternateSlot = expected.alternateSlot xor change,
            authenticated = if (change) password.isNotEmpty() else expected.authenticated
        )
        if (next.enabled || password.isNotEmpty()) {
            val status = next.checkConnection(next.authenticated == true)
            if (status != ProtocolSave.SAVED) return status
        }
        commitProtocol(current.copy(mqtt = next), expected.slot, next.slot, password, stage, remove)
    }

    internal fun saveHook(
        expected: WebhookConfig, input: WebhookConfig, token: String,
        stage: (String, String) -> Boolean, remove: (String) -> Boolean
    ): ProtocolSave = synchronized(lock) {
        val current = _config.value
        if (!validHookToken(token)) return ProtocolSave.INVALID
        if (current.webhook !== expected) return ProtocolSave.FAILED
        val endpoint = input.endpoints.singleOrNull()
        if ((input.enabled || token.isNotEmpty() || input.endpoints != expected.endpoints) &&
            (endpoint == null || secureHook(endpoint.url) == null)) return ProtocolSave.NEED_TLS
        val change = token.isNotEmpty() || (input.endpoints != expected.endpoints && !input.sameEndpoint(expected))
        val next = input.copy(
            alternateSlot = expected.alternateSlot xor change,
            authenticated = if (change) token.isNotEmpty() else expected.authenticated
        )
        commitProtocol(current.copy(webhook = next), expected.slot, next.slot, token, stage, remove)
    }

    private fun commitProtocol(
        next: WorldConfig, oldSlot: String, slot: String, value: String,
        stage: (String, String) -> Boolean, remove: (String) -> Boolean
    ): ProtocolSave {
        val change = oldSlot != slot
        if (change && !(if (value.isEmpty()) remove(slot) else stage(slot, value))) return ProtocolSave.FAILED
        if (!store.write(STORE_NAME, WorldConfig.serializer(), next)) {
            if (change) remove(slot)
            return ProtocolSave.FAILED
        }
        _config.value = next
        if (change) remove(oldSlot)
        return ProtocolSave.SAVED
    }

    fun update(transform: (WorldConfig) -> WorldConfig) = synchronized(lock) {
        val previous = _config.value
        val next = transform(previous).migrated()
        require(next.homeAssistant == previous.homeAssistant)
        require(next.defaultLamp == previous.defaultLamp)
        require(next.mqtt == previous.mqtt && next.webhook == previous.webhook)
        store.write(STORE_NAME, WorldConfig.serializer(), next).also { if (it) _config.value = next }
    }

    companion object {
        private const val STORE_NAME = "world_config"
    }
}
