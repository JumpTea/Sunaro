// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.reflex

import io.sunaro.app.core.actuator.ActionCommand
import io.sunaro.app.core.bus.SafeDoubleSerializer
import kotlinx.serialization.Serializable
import kotlin.math.abs

@Serializable
enum class CompareOp {
    GT,
    LT,
    GE,
    LE,
    EQ;

    fun test(actual: Double, threshold: Double): Boolean = when (this) {
        GT -> actual > threshold
        LT -> actual < threshold
        GE -> actual >= threshold
        LE -> actual <= threshold
        EQ -> !actual.isNaN() && !threshold.isNaN() &&
            (actual == threshold || abs(actual - threshold) < 1e-6)
    }
}

@Serializable
data class RuleCondition(
    val key: String,
    val op: CompareOp,
    @Serializable(with = SafeDoubleSerializer::class)
    val threshold: Double,
    val tunedParam: String? = null,
    val requireTag: Map<String, String> = emptyMap()
)

@Serializable
enum class RuleState {
    ACTIVE,
    DORMANT
}

@Serializable
enum class RuleOrigin {
    FACTORY,
    USER,
    EMERGED
}

@Serializable
data class ReflexRule(
    val id: String,
    val title: String,
    val topic: String,
    val condition: RuleCondition,
    val actions: List<ActionCommand>,
    val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    val state: RuleState = RuleState.ACTIVE,
    val origin: RuleOrigin = RuleOrigin.FACTORY
) {
    companion object {
        const val DEFAULT_COOLDOWN_MS: Long = 10 * 60 * 1000L
    }
}
