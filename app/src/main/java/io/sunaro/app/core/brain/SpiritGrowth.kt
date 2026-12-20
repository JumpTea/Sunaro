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
    val growth: Float get() = (ln(1.0 + turns) / ln(101.0)).toFloat().coerceIn(0f, 1f)
    val tilt: Float get() = ((bright - gentle).toFloat() / (turns + 4f)).coerceIn(-1f, 1f)

    fun next(mood: Mood) = copy(
        turns = turns + 1,
        bright = bright + if (mood == Mood.CURIOUS || mood == Mood.PLAYFUL) 1 else 0,
        gentle = gentle + if (mood == Mood.WARM || mood == Mood.CONCERNED) 1 else 0
    )
}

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
