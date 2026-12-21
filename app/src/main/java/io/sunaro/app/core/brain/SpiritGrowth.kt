// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlin.math.ln

/** Local aggregate of completed replies. No text, timestamps or user identifiers. */
@Serializable
data class SpiritTrace(val turns: Long = 0, val bright: Long = 0, val gentle: Long = 0) {
    val stage: Int get() = when {
        turns >= 100 -> 3
        turns >= 25 -> 2
        turns >= 5 -> 1
        else -> 0
    }
    val growth: Float get() {
        if (turns <= 0L) return 0f
        val raw = (ln(1.0 + turns.toDouble()) / ln(101.0)).toFloat()
        return if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f
    }
    val tilt: Float get() {
        if (turns <= 0L) return 0f
        val denominator = turns.toDouble() + 4.0
        if (denominator <= 0.0 || !denominator.isFinite()) return 0f
        val raw = ((bright.toDouble() - gentle.toDouble()) / denominator).toFloat()
        return if (raw.isFinite()) raw.coerceIn(-1f, 1f) else 0f
    }

    fun next(mood: Mood) = copy(
        turns = if (turns == Long.MAX_VALUE) Long.MAX_VALUE else turns + 1L,
        bright = saturatingIncrement(bright, if (mood == Mood.CURIOUS || mood == Mood.PLAYFUL) 1L else 0L),
        gentle = saturatingIncrement(gentle, if (mood == Mood.WARM || mood == Mood.CONCERNED) 1L else 0L)
    )
}

private fun saturatingIncrement(value: Long, delta: Long): Long =
    if (delta > 0L && value > Long.MAX_VALUE - delta) Long.MAX_VALUE else value + delta

@Serializable
data class SpiritGrowth(val solano: SpiritTrace = SpiritTrace(), val refolo: SpiritTrace = SpiritTrace()) {
    operator fun get(spirit: WindSpirit) = when (spirit) {
        WindSpirit.SOLANO -> solano
        WindSpirit.REFOLO -> refolo
    }
}

class SpiritHistory(private val store: JsonStore) {
    private val key = "wind_spirits"
    private val state = MutableStateFlow(store.readOrDefault(key, SpiritGrowth.serializer()) { SpiritGrowth() })
    val growth = state.asStateFlow()

    @Synchronized
    fun record(spirit: WindSpirit, mood: Mood) {
        val old = state.value
        val next = when (spirit) {
            WindSpirit.SOLANO -> old.copy(solano = old.solano.next(mood))
            WindSpirit.REFOLO -> old.copy(refolo = old.refolo.next(mood))
        }
        if (store.write(key, SpiritGrowth.serializer(), next)) state.value = next
    }
}
