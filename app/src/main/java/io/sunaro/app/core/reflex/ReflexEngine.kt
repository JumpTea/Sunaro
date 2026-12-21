// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.reflex

import io.sunaro.app.core.actuator.ActuatorHub
import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.evolution.RuleBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure local 0-Token spinal reflex engine.
 * Edge-triggered (false -> true transition) with per-rule cooldown and adaptive thresholds.
 */
class ReflexEngine(
    private val bus: SignalBus,
    private val ruleBook: RuleBook,
    private val tuner: AdaptiveTuner,
    private val actuators: ActuatorHub
) {
    private val lastConditionState = ConcurrentHashMap<ReflexRule, Boolean>()
    private val lastFiredAt = ConcurrentHashMap<ReflexRule, Long>()

    private val _fireCount = MutableStateFlow(0)
    val fireCount: StateFlow<Int> = _fireCount.asStateFlow()

    private var job: Job? = null

    internal var onDeviceSignal: ((Signal) -> Unit)? = null

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            bus.stream().collect { signal ->
                try {
                    if (signal.topic == Topics.REFLEX_FIRED ||
                        signal.topic == Topics.REFLEX_NOTICE ||
                        signal.topic == Topics.ACT_RESULT
                    ) {
                        return@collect
                    }
                    if (signal.topic == Topics.HW_SENSOR || signal.topic == Topics.HW_BATTERY ||
                        signal.topic == Topics.HW_AUDIO_ROUTE) onDeviceSignal?.invoke(signal)
                    evaluate(signal)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // A single malformed signal or failing rule must not terminate the reflex loop.
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        lastConditionState.clear()
        lastFiredAt.clear()
    }

    private suspend fun evaluate(signal: Signal) {
        val now = signal.at
        val isDiscreteEvent = signal.topic == Topics.WORLD_NFC_TAG
        val rules = ruleBook.activeRules()
        for (rule in rules) {
            if (rule.topic != signal.topic) continue
            val matched = matches(rule.condition, signal)
            if (isDiscreteEvent) {
                if (!matched) continue
            } else {
                val wasMatched = lastConditionState.put(rule, matched) ?: false
                if (!matched || wasMatched) continue
            }

            val prevFire = lastFiredAt[rule]
            if (prevFire != null && !cooldownReady(now, prevFire, rule.cooldownMs)) continue
            if (rule.actions.any { tuner.manuallyControlled(it.target) }) continue

            if (fire(rule)) {
                lastFiredAt[rule] = now
            }
        }
    }

    private fun cooldownReady(now: Long, prev: Long, cooldownMs: Long): Boolean {
        val cooldown = cooldownMs.coerceAtLeast(0L)
        if (now <= prev) return now == prev && cooldown == 0L
        val elapsed = now - prev
        // A negative difference here means signed overflow: the true elapsed time exceeds Long.MAX_VALUE.
        return if (elapsed < 0L) true else elapsed >= cooldown
    }

    private fun matches(condition: RuleCondition, signal: Signal): Boolean {
        for ((tagKey, expected) in condition.requireTag) {
            if (signal.tags[tagKey] != expected) return false
        }
        if (condition.key.isBlank()) {
            return condition.requireTag.isNotEmpty()
        }
        val actual = signal.values[condition.key] ?: return false
        val threshold = tuner.value(condition.tunedParam, condition.threshold)
        return condition.op.test(actual, threshold)
    }

    private suspend fun fire(rule: ReflexRule): Boolean {
        val completed = mutableMapOf<String, MutableSet<String>>()
        val version = ruleBook.state.value.version
        fun current() = ruleBook.state.value.let { it.version == version && rule in it.rules }
        for (action in rule.actions) {
            currentCoroutineContext().ensureActive()
            if (!current() || rule.actions.any { tuner.manuallyControlled(it.target) }) break
            val enrichedArgs = buildMap {
                putAll(action.args)
                put("ruleId", rule.id)
                remove("param")
                rule.condition.tunedParam?.let { put("param", it) }
            }
            if (actuators.dispatch(action.copy(args = enrichedArgs)) is ActuatorResult.Done) {
                val verbs = completed.getOrPut(action.target) { mutableSetOf() }
                val verb = action.verb.lowercase()
                when (action.target) {
                    "l1.comfort" -> when (verb) {
                        "reset" -> verbs.clear()
                        "warm", "dim" -> if ((action.args["level"]?.toFloatOrNull() ?: 0.1f) > 0f)
                            verbs.add(verb) else verbs.remove(verb)
                    }
                    "l1.dnd" -> if (verb in setOf("off", "restore")) verbs.clear() else verbs.add(verb)
                }
            }
        }
        currentCoroutineContext().ensureActive()
        if (completed.isEmpty()) return false
        tuner.recordReflexFire(
            ruleId = rule.id,
            targets = completed.keys.toList(),
            paramKey = rule.condition.tunedParam,
            verbs = completed,
            stillActive = ::current
        )
        _fireCount.value = _fireCount.value + 1
        val tags = buildMap {
            put("ruleId", rule.id)
            put("title", rule.title)
            rule.condition.tunedParam?.let { put("param", it) }
        }
        bus.emit(Signal(topic = Topics.REFLEX_FIRED, tags = tags))
        return true
    }
}
