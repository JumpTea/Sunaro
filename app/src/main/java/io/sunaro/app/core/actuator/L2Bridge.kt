// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.actuator

/**
 * Opt-in L2 privileged control bridge contract (e.g., Shizuku integration).
 * Hidden and disabled by default so regular users never face ADB or root barriers.
 */
interface L2Bridge {
    val id: String
    val enabled: Boolean
    fun probe(): Boolean
    fun hasPermission(): Boolean = false
    fun requestPermission(): Boolean = false
    fun statusSummary(): String = "未启用"
    suspend fun execute(command: ActionCommand): ActuatorResult
}

object DisabledL2Bridge : L2Bridge {
    override val id: String = "l2.bridge"
    override val enabled: Boolean = false
    override fun probe(): Boolean = false

    override suspend fun execute(command: ActionCommand): ActuatorResult {
        return ActuatorResult.Unavailable("扩展桥接未启用")
    }
}
