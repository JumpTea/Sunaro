// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.world

import io.sunaro.app.core.actuator.ActuatorResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Standardized contract for physical-world & smart-home integrations
 * (Home Assistant REST/WS, MQTT, Webhook, BLE, NFC).
 */
interface WorldAdapter {
    val id: String
    val protocol: WorldProtocol
    suspend fun discover(): List<PhysicalNode>
    suspend fun perform(action: WorldAction): ActuatorResult
}

enum class DiscoveryIssue {
    ADDRESS, TRANSPORT, TOKEN, ACCESS, SERVER, RESPONSE, CONNECTION
}

class DiscoveryFailure(val issue: DiscoveryIssue) : Exception()

data class DiscoveryState(
    val loading: Boolean = false,
    val failures: Map<WorldProtocol, DiscoveryIssue> = emptyMap()
)

class WorldHub(
    initialAdapters: List<WorldAdapter> = emptyList(),
    private val config: WorldConfigRepository? = null
) {

    private val discoveryLock = Any()
    private var refreshId = 0L
    private val _discovery = MutableStateFlow(DiscoveryState())
    val discovery = _discovery.asStateFlow()
    private val adapters = ConcurrentHashMap<String, WorldAdapter>()
    private val _nodes = MutableStateFlow<List<PhysicalNode>>(emptyList())
    val nodes: StateFlow<List<PhysicalNode>> = _nodes.asStateFlow()

    init {
        initialAdapters.forEach { adapters[it.id] = it }
    }

    fun register(adapter: WorldAdapter) {
        adapters[adapter.id] = adapter
    }

    fun adapters(): List<WorldAdapter> = adapters.values.sortedBy { it.id }

    internal val defaultLamp get() = config?.current()?.defaultLamp
    internal val homeEnabled get() = config?.current()?.homeAssistant?.enabled == true

    internal suspend fun chooseDefault(node: PhysicalNode?): Boolean = withContext(Dispatchers.IO) {
        synchronized(discoveryLock) {
            if (node != null && _discovery.value.loading) return@synchronized false
            config?.saveDefaultLamp(node, _nodes.value) == true
        }
    }

    internal fun currentDefault(expected: DefaultLamp, fresh: List<PhysicalNode>): PhysicalNode? =
        synchronized(discoveryLock) {
            val current = config?.current() ?: return@synchronized null
            if (_discovery.value.loading || fresh != _nodes.value || current.defaultLamp !== expected)
                return@synchronized null
            expected.resolve(fresh, current.homeAssistant)
        }

    internal fun invalidateHomeAssistant() = synchronized(discoveryLock) {
        refreshId++
        _nodes.value = _nodes.value.filterNot { it.protocol == WorldProtocol.HOME_ASSISTANT }
        _discovery.value = DiscoveryState(loading = true)
    }

    suspend fun refreshNodes(): List<PhysicalNode> {
        val generation = synchronized(discoveryLock) {
            _discovery.value = DiscoveryState(loading = true)
            ++refreshId
        }
        try {
            val failures = ConcurrentHashMap<WorldProtocol, DiscoveryIssue>()
            val discovered = coroutineScope {
                adapters().map { adapter ->
                    async {
                        try {
                            adapter.discover()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failures[adapter.protocol] = (e as? DiscoveryFailure)?.issue ?: DiscoveryIssue.CONNECTION
                            emptyList()
                        }
                    }
                }.awaitAll().flatten()
            }
            return withContext(Dispatchers.IO) { synchronized(discoveryLock) {
                // A slower response for a previous configuration must not overwrite the new one.
                if (generation == refreshId) {
                    val cfg = config?.current()
                    if (cfg?.defaultLamp != null && WorldProtocol.HOME_ASSISTANT !in failures.keys &&
                        cfg.defaultLamp.resolve(discovered, cfg.homeAssistant) == null) {
                        config?.saveDefaultLamp(null, discovered)
                    }
                    _nodes.value = discovered
                    _discovery.value = DiscoveryState(failures = failures.toMap())
                    discovered
                } else {
                    // A superseded refresh cannot confirm an action from cached or unrelated state.
                    emptyList()
                }
            } }
        } finally {
            synchronized(discoveryLock) {
                if (generation == refreshId && _discovery.value.loading) _discovery.value = DiscoveryState()
            }
        }
    }

    suspend fun dispatch(adapterId: String, action: WorldAction): ActuatorResult {
        val adapter = adapters[adapterId]
            ?: return ActuatorResult.Unavailable("未接入物理世界适配器: ${adapterId.sanitizeForDisplay()}")
        return try {
            adapter.perform(action)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            ActuatorResult.Failed(t.message ?: "物理设备执行失败")
        }
    }
}

fun DiscoveryState.homeAssistantMessage(): String? {
    if (loading) return "正在查找设备…"
    return when (failures[WorldProtocol.HOME_ASSISTANT]) {
        DiscoveryIssue.ADDRESS -> "请检查 Home Assistant 服务地址和端口。"
        DiscoveryIssue.TRANSPORT -> "当前系统不允许明文连接，请使用 HTTPS 服务地址。"
        DiscoveryIssue.TOKEN -> "请重新连接 Home Assistant。"
        DiscoveryIssue.ACCESS -> "请重新登录，或检查令牌和设备权限。"
        DiscoveryIssue.SERVER -> "Home Assistant 服务暂时异常，请稍后刷新。"
        DiscoveryIssue.RESPONSE -> "没有收到设备列表，请检查服务地址是否指向 Home Assistant。"
        DiscoveryIssue.CONNECTION -> "连接失败，请检查网络、服务地址和 HTTPS 证书。"
        null -> null
    }
}
