// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.actuator

import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.world.WorldAction
import io.sunaro.app.core.world.WorldHub
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

class ActuatorHub(
    private val bus: SignalBus,
    private val worldHub: WorldHub,
    val l2Bridge: L2Bridge,
    private val isL2Enabled: () -> Boolean,
    initialActuators: List<Actuator> = emptyList()
) {
    private val actuators = ConcurrentHashMap<String, Actuator>()

    init {
        initialActuators.forEach { actuators[it.id] = it }
    }

    fun register(actuator: Actuator) {
        actuators[actuator.id] = actuator
    }

    fun get(id: String): Actuator? = actuators[id]

    fun list(includeL2: Boolean = false): List<ActuatorInfo> {
        val base = actuators.values
            .filter { includeL2 || it.tier == CapabilityTier.L1_STANDARD }
            .map { ActuatorInfo(it.id, it.tier, it.title, it.available()) }
            .sortedBy { it.id }
        return if (includeL2) {
            base + ActuatorInfo(
                id = l2Bridge.id,
                tier = CapabilityTier.L2_BRIDGE,
                title = "Shizuku 进阶系统桥接",
                available = l2Bridge.enabled && l2Bridge.hasPermission()
            )
        } else {
            base
        }
    }

    suspend fun dispatch(command: ActionCommand): ActuatorResult {
        val result = when {
            command.target.startsWith("world:") -> {
                val adapterId = command.target.removePrefix("world:")
                val nodeId = command.args["nodeId"].orEmpty()
                worldHub.dispatch(
                    adapterId = adapterId,
                    action = WorldAction(nodeId = nodeId, verb = command.verb, params = command.args)
                )
            }
            command.target.startsWith("l2.") -> {
                if (!isL2Enabled()) {
                    ActuatorResult.Unavailable("L2 扩展桥接当前处于关闭状态")
                } else {
                    l2Bridge.execute(command)
                }
            }
            else -> {
                val actuator = actuators[command.target]
                if (actuator == null) {
                    ActuatorResult.Unavailable("未找到执行器: ${command.target}")
                } else {
                    runCatching { actuator.execute(command) }
                        .getOrElse {
                            if (it is CancellationException) throw it
                            ActuatorResult.Failed(it.message ?: "执行器异常")
                        }
                }
            }
        }
        publishResult(command, result)
        return result
    }

    private suspend fun publishResult(command: ActionCommand, result: ActuatorResult) {
        val status = when (result) {
            is ActuatorResult.Done -> "done"
            is ActuatorResult.NeedsPermission -> "needs_permission"
            is ActuatorResult.Unavailable -> "unavailable"
            is ActuatorResult.Failed -> "failed"
        }
        val detail = when (result) {
            is ActuatorResult.Done -> result.message
            is ActuatorResult.NeedsPermission -> result.settingsAction
            is ActuatorResult.Unavailable -> result.reason
            is ActuatorResult.Failed -> result.error
        }
        bus.emit(
            Signal(
                topic = Topics.ACT_RESULT,
                tags = mapOf(
                    "target" to command.target,
                    "verb" to command.verb,
                    "status" to status,
                    "detail" to detail
                )
            )
        )
    }
}
