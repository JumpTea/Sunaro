// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.bus

import kotlinx.serialization.Serializable

/**
 * Immutable telemetry or domain event routed through [SignalBus].
 */
@Serializable
data class Signal(
    val topic: String,
    val values: Map<String, Double> = emptyMap(),
    val tags: Map<String, String> = emptyMap(),
    val at: Long = System.currentTimeMillis()
)

object Topics {
    const val HW_BATTERY = "hw.battery"
    const val HW_SENSOR = "hw.sensor"
    const val HW_AUDIO_ROUTE = "hw.audio_route"
    const val INFO_NOTIFICATION = "info.notification"
    const val INFO_TRANSCRIPT = "info.transcript"
    const val WORLD_NFC_TAG = "world.nfc"
    const val REFLEX_FIRED = "reflex.fired"
    const val REFLEX_NOTICE = "reflex.notice"
    const val EVO_FEEDBACK = "evo.feedback"
    const val EVO_OVERRIDE = "evo.override"
    const val BRAIN_MOOD = "brain.mood"
    const val AGENT_SUGGEST = "agent.suggest"
    const val ACT_RESULT = "act.result"
    const val MEMORY_DREAM = "memory.dream"
}
