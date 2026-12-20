// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.actuator

import kotlinx.serialization.Serializable

/**
 * Capability privilege tier.
 * L1 uses standard public Android APIs with zero root/ADB requirements.
 * L2 is an opt-in bridge slot (e.g. future Shizuku extension), hidden by default.
 */
@Serializable
enum class CapabilityTier {
    L1_STANDARD,
    L2_BRIDGE
}

/**
 * Declarative command executed by [ActuatorHub].
 */
@Serializable
data class ActionCommand(
    val target: String,
    val verb: String,
    val args: Map<String, String> = emptyMap()
)

sealed interface ActuatorResult {
    data class Done(val message: String) : ActuatorResult
    data class NeedsPermission(val settingsAction: String) : ActuatorResult
    data class Unavailable(val reason: String) : ActuatorResult
    data class Failed(val error: String) : ActuatorResult
}

interface Actuator {
    val id: String
    val tier: CapabilityTier
    val title: String
    fun available(): Boolean
    suspend fun execute(command: ActionCommand): ActuatorResult
}

data class ActuatorInfo(
    val id: String,
    val tier: CapabilityTier,
    val title: String,
    val available: Boolean
)
