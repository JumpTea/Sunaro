// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.actuator.*
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.*
import io.sunaro.app.core.reflex.ReflexEngine
import io.sunaro.app.core.reflex.*
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.world.WorldHub
import kotlinx.coroutines.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ComfortReplayTest {
    @get:Rule val temp = TemporaryFolder()
    private enum class Mode { FIXED, ADAPTIVE, DISABLED }
    private data class Counts(val resets: Int, val unwanted: Int, val missed: Int, val helpful: Int)

    private suspend fun replay(mode: Mode, preferenceChanges: Boolean = false, adjustAtHalf: Boolean = false): Counts {
        val store = JsonStore(temp.newFolder())
        val bus = SignalBus()
        val book = RuleBook(store)
        val rule = ReflexRule(
            id = "fixture.threshold", title = "Simulated comfort", topic = "fixture.light",
            condition = RuleCondition(key = "lux", op = CompareOp.LT, threshold = 12.0, tunedParam = "fixture.lux"),
            actions = listOf(ActionCommand("l1.comfort", "warm"), ActionCommand("l1.comfort", "dim")),
            state = RuleState.ACTIVE, origin = RuleOrigin.FACTORY
        )
        book.seedIfEmpty(listOf(if (mode == Mode.DISABLED) rule.copy(state = RuleState.DORMANT) else rule))
        val key = requireNotNull(rule.condition.tunedParam)
        var now = 0L
        val tuner = AdaptiveTuner(store, bus) { now }
        tuner.declare(key, 12.0, 2.0, 50.0, 2.0, TunePolarity.LOWER_IS_STRICTER)
        val commands = mutableListOf<String>()
        val comfort = object : Actuator {
            override val id = "l1.comfort"
            override val tier = CapabilityTier.L1_STANDARD
            override val title = "Simulated comfort"
            override fun available() = true
            override suspend fun execute(command: ActionCommand): ActuatorResult {
                commands += command.verb
                return ActuatorResult.Done("ok")
            }
        }
        val hub = ActuatorHub(bus, WorldHub(), DisabledL2Bridge, { false }, listOf(comfort))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = ReflexEngine(bus, book, tuner, hub)
        var resets = 0
        var unwanted = 0
        var missed = 0
        var helpful = 0
        val levels = listOf(11, 4, 9, 1, 6, 7, 2, 8, 10, 16)
        suspend fun light(lux: Int) {
            bus.emit(Signal(topic = "fixture.light", values = mapOf("lux" to lux.toDouble()), at = now))
        }
        engine.start(scope)
        try {
            repeat(100) { i ->
                // Each opportunity begins in bright light, beyond the previous cooldown.
                now += rule.cooldownMs + 1
                light(100)
                if (adjustAtHalf && i == 50) {
                    repeat(2) { check(tuner.feedback(key, Feedback.REJECT_TOO_LATE)) }
                }
                val level = levels[i % levels.size]
                val wanted = level < if (preferenceChanges && i >= 50) 12 else 8
                commands.clear()
                light(level)
                light(level)
                if (commands.isNotEmpty()) {
                    assertEquals(listOf("warm", "dim"), commands)
                    if (wanted) helpful++ else {
                        unwanted++
                        resets++
                        if (mode == Mode.ADAPTIVE) {
                            assertNotNull(tuner.observeUserManualAction("l1.comfort", "ui_comfort_reset"))
                        }
                    }
                } else if (wanted) missed++
            }
            return Counts(resets, unwanted, missed, helpful)
        } finally {
            engine.stop()
            scope.cancel()
        }
    }

    @Test fun fewerCorrectionsMustStillPreserveUsefulActions() = runBlocking {
        assertEquals(Counts(40, 40, 0, 50), replay(Mode.FIXED))
        assertEquals(Counts(2, 2, 0, 50), replay(Mode.ADAPTIVE))
        assertEquals(Counts(0, 0, 50, 0), replay(Mode.DISABLED))
    }

    @Test fun absenceOfRejectionsDoesNotProvePreferencesStayedTheSame() = runBlocking {
        assertEquals(Counts(20, 20, 0, 70), replay(Mode.FIXED, preferenceChanges = true))
        assertEquals(Counts(2, 2, 20, 50), replay(Mode.ADAPTIVE, preferenceChanges = true))
        assertEquals(Counts(2, 2, 0, 70), replay(Mode.ADAPTIVE, preferenceChanges = true, adjustAtHalf = true))
    }

    @Test fun manualChoiceWinsOverOldFeedbackAndSurvivesRestart() {
        val dir = temp.newFolder()
        val store = JsonStore(dir)
        val key = "fixture.lux"
        val tuner = AdaptiveTuner(store, SignalBus())
        tuner.declare(key, 12.0, 2.0, 50.0, 2.0, TunePolarity.LOWER_IS_STRICTER)
        fun saved() = AdaptiveTuner(store, SignalBus()).value(key, -1.0)
        tuner.recordReflexFire("dark", listOf("l1.comfort"), key)
        check(tuner.feedback(key, Feedback.REJECT_TOO_LATE))
        assertEquals(null, tuner.observeUserManualAction("l1.comfort", "ui_comfort_reset"))
        assertEquals(14.0, saved(), 0.0)
        repeat(2) { check(tuner.feedback(key, Feedback.REJECT_TOO_EAGER)) }
        assertEquals(10.0, saved(), 0.0)
        val blocked = dir.resolve("adaptive_tuner.json.tmp")
        check(blocked.mkdir())
        blocked.resolve("occupied").writeText("test")
        check(!tuner.resetParam(key))
        check(!tuner.feedback(key, Feedback.REJECT_TOO_LATE))
        assertEquals(10.0, tuner.value(key, -1.0), 0.0)
        assertEquals(10.0, saved(), 0.0)
        check(blocked.deleteRecursively())
        tuner.recordReflexFire("dark", listOf("l1.comfort"), key)
        check(tuner.resetParam(key))
        assertEquals(null, tuner.observeUserManualAction("l1.comfort", "ui_comfort_reset"))
        assertEquals(12.0, saved(), 0.0)
    }
}
