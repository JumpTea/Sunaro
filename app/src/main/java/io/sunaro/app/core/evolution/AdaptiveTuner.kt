// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.evolution

import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

@Serializable
enum class TunePolarity {
    HIGHER_IS_STRICTER,
    LOWER_IS_STRICTER
}

@Serializable
data class TunedParam(
    val key: String,
    val value: Double,
    val min: Double,
    val max: Double,
    val step: Double,
    val samples: Int = 0,
    val defaultValue: Double = 0.0,
    val polarity: TunePolarity = TunePolarity.HIGHER_IS_STRICTER
)

enum class Feedback {
    ACCEPT,
    REJECT_TOO_EAGER,
    REJECT_TOO_LATE
}

@Serializable
data class OverrideEvent(
    val ruleId: String,
    val target: String,
    val paramKey: String? = null,
    val userAction: String,
    val at: Long = System.currentTimeMillis()
)

@Serializable
data class TunerState(
    val params: Map<String, TunedParam> = emptyMap(),
    val pkgImportance: Map<String, Double> = emptyMap(),
    val overrides: List<OverrideEvent> = emptyList(),
    val automaticAdjustment: Boolean = true
)

private data class RecentReflexFire(
    val ruleId: String,
    val target: String,
    val paramKey: String?,
    val firedAt: Long,
    val verbs: Set<String>,
    val stillActive: () -> Boolean
)

/**
 * Layer 1 of the self-evolution engine: implicit parameter & importance weight adaptation
 * driven by user overrides and click feedback.
 */
class AdaptiveTuner(
    private val store: JsonStore,
    private val bus: SignalBus,
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private val lock = Any()
    private val recentFires = mutableMapOf<String, RecentReflexFire>()
    private val manualAt = mutableMapOf<String, Long>()

    private val _state = MutableStateFlow(
        sanitizeState(store.readOrDefault(STORE_NAME, TunerState.serializer()) { TunerState() })
    )
    val state: StateFlow<TunerState> = _state.asStateFlow()

    fun declare(
        key: String,
        default: Double,
        min: Double,
        max: Double,
        step: Double,
        polarity: TunePolarity = TunePolarity.HIGHER_IS_STRICTER
    ) {
        val (safeMin, safeMax) = finiteRange(min, max)
        val safeDefault = safeClamp(default, safeMin, safeMax, safeMin)
        val safeStep = if (step.isFinite() && step > 0.0) step else DEFAULT_STEP
        synchronized(lock) {
            val existing = _state.value.params[key]
            val param = if (existing != null) {
                val safeExisting = sanitizeParam(existing)
                existing.copy(
                    value = safeClamp(safeExisting.value, safeMin, safeMax, safeDefault),
                    min = safeMin,
                    max = safeMax,
                    step = safeStep,
                    samples = safeExisting.samples,
                    defaultValue = safeDefault,
                    polarity = polarity
                )
            } else {
                TunedParam(
                    key = key,
                    value = safeDefault,
                    min = safeMin,
                    max = safeMax,
                    step = safeStep,
                    samples = 0,
                    defaultValue = safeDefault,
                    polarity = polarity
                )
            }
            _state.update { it.copy(params = it.params + (key to param)) }
            persist()
        }
    }

    fun value(key: String?, fallback: Double): Double {
        if (key.isNullOrBlank()) return fallback
        return _state.value.params[key]?.value ?: fallback
    }

    fun feedback(key: String, feedback: Feedback): Boolean {
        val updated = synchronized(lock) {
            val change = adjustedParam(key, feedback) ?: return false
            if (!saveChoice(key, change)) return false
            change
        }
        bus.tryEmit(
            Signal(
                topic = Topics.EVO_FEEDBACK,
                values = mapOf("value" to updated.value, "samples" to updated.samples.toDouble()),
                tags = mapOf("param" to key, "feedback" to feedback.name)
            )
        )
        return true
    }

    private fun adjustedParam(key: String, feedback: Feedback): TunedParam? {
        val existing = _state.value.params[key] ?: return null
        val safeParam = sanitizeParam(existing)
        val sign = if (safeParam.polarity == TunePolarity.HIGHER_IS_STRICTER) 1.0 else -1.0
        val delta = when (feedback) {
            Feedback.ACCEPT -> 0.0
            Feedback.REJECT_TOO_EAGER -> safeParam.step * sign
            Feedback.REJECT_TOO_LATE -> -safeParam.step * sign
        }
        val raw = safeParam.value + delta
        val value = when {
            raw.isNaN() -> safeParam.value
            raw > safeParam.max -> safeParam.max
            raw < safeParam.min -> safeParam.min
            else -> raw
        }
        val samples = if (safeParam.samples == Int.MAX_VALUE) Int.MAX_VALUE else safeParam.samples + 1
        return safeParam.copy(value = value, samples = samples)
    }

    private fun saveChoice(key: String, updated: TunedParam): Boolean {
        val next = _state.value.copy(params = _state.value.params + (key to updated))
        if (!store.write(STORE_NAME, TunerState.serializer(), next)) return false
        // A correction to an earlier automatic action must not override this explicit choice.
        recentFires.entries.removeAll { it.value.paramKey == key }
        _state.value = next
        return true
    }

    fun resetParam(key: String): Boolean = synchronized(lock) {
        val existing = _state.value.params[key] ?: return false
        val restored = existing.defaultValue.takeIf { it in existing.min..existing.max } ?: existing.value
        val updated = existing.copy(value = restored, samples = 0)
        saveChoice(key, updated)
    }

    fun setAutomaticAdjustment(enabled: Boolean): Boolean = synchronized(lock) {
        if (enabled == _state.value.automaticAdjustment) return true
        val next = _state.value.copy(automaticAdjustment = enabled)
        if (!store.write(STORE_NAME, TunerState.serializer(), next)) return false
        recentFires.clear()
        _state.value = next
        true
    }

    internal fun manuallyControlled(target: String): Boolean = synchronized(lock) {
        val at = manualAt[target] ?: return false
        withinWindow(elapsedMs(), at)
    }

    fun recordReflexFire(
        ruleId: String, targets: List<String>, paramKey: String?,
        verbs: Map<String, Set<String>> = emptyMap(), stillActive: () -> Boolean = { true }
    ): Unit = synchronized(lock) {
        if (!_state.value.automaticAdjustment) return
        val now = elapsedMs()
        targets.forEach { target ->
            if (target != "l1.comfort" && target != "l1.dnd") return@forEach
            recentFires.remove(target)
            val applied = verbs[target]
            if (applied != null && (applied.isEmpty() || manuallyControlled(target))) return@forEach
            recentFires[target] = RecentReflexFire(
                ruleId = ruleId,
                target = target,
                paramKey = paramKey,
                firedAt = now,
                verbs = applied.orEmpty(),
                stillActive = stillActive
            )
        }
    }

    fun observeUserManualAction(target: String, userAction: String): OverrideEvent? {
        // A second tap or another adjustment alone does not establish a reversal.
        val reversed = when (userAction) {
            "user_disabled" -> true
            "chat_comfort_off", "ui_comfort_zero", "ui_comfort_reset",
            "ui_dim_zero", "ui_warm_zero" -> target == "l1.comfort"
            "chat_dnd_off", "chat_dnd_restore", "ui_dnd_off", "ui_dnd_restore" -> target == "l1.dnd"
            else -> false
        }
        val (event, updatedParam) = synchronized(lock) {
            if (!reversed && !when (target) {
                    "l1.comfort" -> userAction in setOf("ui_comfort_increase", "ui_comfort_adjust", "chat_comfort_on")
                    "l1.dnd" -> userAction.startsWith("ui_dnd_") || userAction.startsWith("chat_dnd_")
                    "l1.volume" -> userAction.startsWith("ui_volume_") || userAction.startsWith("chat_volume_")
                    else -> false
                }) return null
            val elapsed = elapsedMs()
            manualAt[target] = elapsed
            if (manualAt.size > MAX_MANUAL_TARGETS) {
                manualAt.entries.minByOrNull { it.value }?.let { manualAt.remove(it.key) }
            }
            if (userAction == "ui_comfort_adjust") return null
            val fire = recentFires.remove(target) ?: return null
            if (!reversed || !_state.value.automaticAdjustment || !fire.stillActive() ||
                !withinWindow(elapsed, fire.firedAt)) return null
            if (userAction == "ui_dim_zero" && "dim" !in fire.verbs ||
                userAction == "ui_warm_zero" && "warm" !in fire.verbs) return null
            val now = System.currentTimeMillis()
            val ev = OverrideEvent(
                ruleId = fire.ruleId,
                target = target,
                paramKey = fire.paramKey,
                userAction = userAction,
                at = now
            )
            val current = _state.value
            val param = fire.paramKey?.takeIf { it.isNotBlank() }?.let { key ->
                adjustedParam(key, Feedback.REJECT_TOO_EAGER)
            }
            val next = current.copy(
                overrides = (current.overrides + ev).takeLast(MAX_OVERRIDES),
                params = if (param == null) current.params else current.params + (param.key to param)
            )
            if (!store.write(STORE_NAME, TunerState.serializer(), next)) return null
            _state.value = next
            ev to param
        }
        bus.tryEmit(
            Signal(
                topic = Topics.EVO_OVERRIDE,
                tags = mapOf(
                    "ruleId" to event.ruleId,
                    "target" to target,
                    "userAction" to userAction
                )
            )
        )
        if (updatedParam != null && !event.paramKey.isNullOrBlank()) {
            bus.tryEmit(
                Signal(
                    topic = Topics.EVO_FEEDBACK,
                    values = mapOf("value" to updatedParam.value, "samples" to updatedParam.samples.toDouble()),
                    tags = mapOf("param" to event.paramKey, "feedback" to Feedback.REJECT_TOO_EAGER.name)
                )
            )
        }
        return event
    }

    fun importance(pkg: String): Double {
        return _state.value.pkgImportance[pkg] ?: DEFAULT_IMPORTANCE
    }

    fun notifyFeedback(pkg: String, opened: Boolean): Boolean = synchronized(lock) {
        if (pkg.isBlank()) return false
        // An explicit reversal takes effect on the first tap, even after repeated feedback.
        val rawPrevious = importance(pkg)
        val previous = if (rawPrevious.isFinite()) rawPrevious.coerceIn(0.05, 1.0) else DEFAULT_IMPORTANCE
        val current = if (opened) maxOf(previous, DEFAULT_IMPORTANCE) else minOf(previous, DEFAULT_IMPORTANCE)
        val target = if (opened) 1.0 else 0.15
        val computed = current * (1.0 - EMA_ALPHA) + target * EMA_ALPHA
        val next = if (computed.isFinite()) computed.coerceIn(0.05, 1.0) else DEFAULT_IMPORTANCE
        val previousWeights = _state.value.pkgImportance - pkg
        val kept = if (previousWeights.size < MAX_PKG_ENTRIES) previousWeights else {
            previousWeights.entries.sortedByDescending { kotlin.math.abs(it.value - DEFAULT_IMPORTANCE) }
                .take(MAX_PKG_ENTRIES - 1).associate { it.key to it.value }
        }
        saveWeights(kept + (pkg to next))
    }

    fun resetNotificationPriority(pkg: String): Boolean = synchronized(lock) {
        pkg !in _state.value.pkgImportance || saveWeights(_state.value.pkgImportance - pkg)
    }

    private fun saveWeights(weights: Map<String, Double>): Boolean {
        val next = _state.value.copy(pkgImportance = weights)
        if (!store.write(STORE_NAME, TunerState.serializer(), next)) return false
        _state.value = next
        return true
    }

    private fun persist() {
        store.write(STORE_NAME, TunerState.serializer(), _state.value)
    }

    private fun sanitizeState(state: TunerState): TunerState {
        val cleanWeights = state.pkgImportance.entries
            .filter { it.value.isFinite() }
            .map { it.key to it.value.coerceIn(0.05, 1.0) }
            .let { list ->
                val trimmed = if (list.size <= MAX_PKG_ENTRIES) list else
                    list.sortedByDescending { kotlin.math.abs(it.second - DEFAULT_IMPORTANCE) }
                        .take(MAX_PKG_ENTRIES)
                trimmed.toMap()
            }
        return state.copy(
            params = state.params.mapValues { sanitizeParam(it.value) },
            pkgImportance = cleanWeights,
            overrides = state.overrides.takeLast(MAX_OVERRIDES)
        )
    }

    private fun sanitizeParam(param: TunedParam): TunedParam {
        val (lo, hi) = finiteRange(param.min, param.max)
        val defaultSeed = param.defaultValue.takeIf { it.isFinite() }
            ?: param.value.takeIf { it.isFinite() }
            ?: lo
        val safeDefault = defaultSeed.coerceIn(lo, hi)
        val cleanValue = safeClamp(param.value, lo, hi, safeDefault)
        val safeStep = if (param.step.isFinite() && param.step > 0.0) param.step else DEFAULT_STEP
        val safeSamples = param.samples.coerceAtLeast(0)
        if (param.value == cleanValue && param.min == lo && param.max == hi &&
            param.step == safeStep && param.defaultValue == safeDefault && param.samples == safeSamples
        ) return param
        return param.copy(
            value = cleanValue,
            min = lo,
            max = hi,
            step = safeStep,
            samples = safeSamples,
            defaultValue = safeDefault
        )
    }

    companion object {
        private const val STORE_NAME = "adaptive_tuner"
        private const val DEFAULT_IMPORTANCE = 0.5
        private const val DEFAULT_STEP = 0.1
        private const val EMA_ALPHA = 0.25
        private const val OVERRIDE_WINDOW_MS = 60_000L
        private const val MAX_OVERRIDES = 40
        private const val MAX_PKG_ENTRIES = 200
        private const val MAX_MANUAL_TARGETS = 200

        private fun finiteRange(min: Double, max: Double): Pair<Double, Double> {
            val a = min.takeIf { it.isFinite() }
            val b = max.takeIf { it.isFinite() }
            return when {
                a != null && b != null -> if (a <= b) a to b else b to a
                a != null -> a to a
                b != null -> b to b
                else -> 0.0 to 1.0
            }
        }

        private fun safeClamp(value: Double, lo: Double, hi: Double, fallback: Double): Double {
            val seed = if (value.isFinite()) value else fallback
            return if (seed.isFinite()) seed.coerceIn(lo, hi) else lo
        }

        private fun withinWindow(now: Long, since: Long): Boolean {
            if (now < since) return false
            val elapsed = now - since
            return elapsed in 0L..OVERRIDE_WINDOW_MS
        }
    }
}
