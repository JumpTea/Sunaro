// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.actuator

import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.world.WorldAction
import io.sunaro.app.core.world.WorldHub
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

internal fun String.isRetiredControl() = trim().equals("l1.comfort", ignoreCase = true)

class ActuatorHub(
    private val bus: SignalBus,
    private val worldHub: WorldHub,
    val l2Bridge: L2Bridge,
    private val isL2Enabled: () -> Boolean,
    initialActuators: List<Actuator> = emptyList()
) {
    private val actuators = ConcurrentHashMap<String, Actuator>()

    init {
        initialActuators.filterNot { it.id.isRetiredControl() }.forEach { actuators[it.id] = it }
    }

    fun register(actuator: Actuator) {
        require(actuator.id.isNotBlank()) { "执行器 id 不能为空" }
        if (!actuator.id.isRetiredControl()) actuators[actuator.id] = actuator
    }

    fun get(id: String): Actuator? = actuators[id]

    fun list(includeL2: Boolean = false): List<ActuatorInfo> {
        val infos = actuators.values
            .filter { includeL2 || it.tier == CapabilityTier.L1_STANDARD }
            .map { actuator ->
                val available = try {
                    actuator.available()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    false
                }
                ActuatorInfo(actuator.id, actuator.tier, actuator.title, available)
            }
            .toMutableList()
        if (includeL2 && infos.none { it.id == l2Bridge.id }) {
            val l2Available = try {
                l2Bridge.enabled && l2Bridge.hasPermission()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                false
            }
            infos += ActuatorInfo(
                id = l2Bridge.id,
                tier = CapabilityTier.L2_BRIDGE,
                title = "Shizuku 进阶系统桥接",
                available = l2Available
            )
        }
        return infos.sortedBy { it.id }
    }

    suspend fun dispatch(command: ActionCommand): ActuatorResult {
        val result = try {
            when {
                command.target.startsWith("world:") -> {
                    val adapterId = command.target.removePrefix("world:")
                    val nodeId = command.args["nodeId"].orEmpty()
                    try {
                        worldHub.dispatch(
                            adapterId = adapterId,
                            action = WorldAction(nodeId = nodeId, verb = command.verb, params = command.args)
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        ActuatorResult.Failed(t.message ?: "物理设备执行失败")
                    }
                }
                command.target.startsWith("l2.") -> {
                    val enabled = try {
                        isL2Enabled()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        false
                    }
                    if (!enabled) {
                        ActuatorResult.Unavailable("L2 扩展桥接当前处于关闭状态")
                    } else {
                        try {
                            l2Bridge.execute(command)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            ActuatorResult.Failed(t.message ?: "L2 扩展执行异常")
                        }
                    }
                }
                else -> {
                    val actuator = actuators[command.target]
                    if (actuator == null) {
                        ActuatorResult.Unavailable("未找到执行器: ${command.target}")
                    } else {
                        try {
                            actuator.execute(command)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            ActuatorResult.Failed(t.message ?: "执行器异常")
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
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
