// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.actuator.ActionCommand
import io.sunaro.app.core.actuator.Actuator
import io.sunaro.app.core.actuator.ActuatorHub
import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.actuator.CalendarAlarmActuator
import io.sunaro.app.core.actuator.CapabilityTier
import io.sunaro.app.core.actuator.L2Bridge
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.evolution.Feedback
import io.sunaro.app.core.evolution.HabitLogStore
import io.sunaro.app.core.evolution.RuleBook
import io.sunaro.app.core.evolution.TunePolarity
import io.sunaro.app.core.reflex.CompareOp
import io.sunaro.app.core.reflex.ReflexEngine
import io.sunaro.app.core.reflex.ReflexRule
import io.sunaro.app.core.reflex.RuleCondition
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.world.WorldHub
import io.sunaro.app.plugins.sensor.EnvironmentSensorPlugin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ReflexAndTunerTest {

    @Test
    fun compareOp_evaluatesAllOperators() {
        assertTrue(CompareOp.LT.test(15.0, 20.0))
        assertFalse(CompareOp.LT.test(20.0, 20.0))
        assertTrue(CompareOp.LE.test(20.0, 20.0))
        assertTrue(CompareOp.GT.test(42.0, 40.0))
        assertTrue(CompareOp.GE.test(40.0, 40.0))
        assertTrue(CompareOp.EQ.test(10.0, 10.0))
    }

    @Test
    fun adaptiveTuner_respectsPolarityAndManualOverrides() {
        val dir = Files.createTempDirectory("sunaro_tuner_test").toFile()
        try {
            val store = JsonStore(dir)
            val bus = SignalBus()
            val tuner = AdaptiveTuner(store, bus)

            tuner.declare("low_batt", default = 20.0, min = 5.0, max = 40.0, step = 5.0, polarity = TunePolarity.LOWER_IS_STRICTER)
            tuner.feedback("low_batt", Feedback.REJECT_TOO_EAGER)
            assertEquals(15.0, tuner.value("low_batt", 20.0), 0.001)

            tuner.declare("high_temp", default = 40.0, min = 35.0, max = 50.0, step = 2.0, polarity = TunePolarity.HIGHER_IS_STRICTER)
            tuner.recordReflexFire("r1", listOf("l1.comfort"), "high_temp")
            val override = tuner.observeUserManualAction("l1.comfort", "user_disabled")
            assertNotNull(override)
            assertEquals(42.0, tuner.value("high_temp", 40.0), 0.001)

            val before = tuner.importance("com.chat")
            tuner.notifyFeedback("com.chat", opened = true)
            assertTrue(tuner.importance("com.chat") > before)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sensorLuxDelta_and_timerDurationFormatting_behaveAsExpected() {
        assertTrue(EnvironmentSensorPlugin.isSignificantLuxDelta(10.0, Double.NaN))
        assertTrue(EnvironmentSensorPlugin.isSignificantLuxDelta(15.0, 10.0))
        assertFalse(EnvironmentSensorPlugin.isSignificantLuxDelta(105.0, 100.0))
        assertTrue(EnvironmentSensorPlugin.isSignificantLuxDelta(120.0, 100.0))
        assertFalse(EnvironmentSensorPlugin.isSignificantLuxDelta(6.0, 5.0))

        assertEquals("45 秒", CalendarAlarmActuator.formatDurationZh(45))
        assertEquals("5 分钟", CalendarAlarmActuator.formatDurationZh(300))
        assertEquals("2 分 5 秒", CalendarAlarmActuator.formatDurationZh(125))
    }

    @Test
    fun reflexEngine_firesTagOnlyNfcRuleRepeatedlyRespectingCooldown() = runBlocking {
        val dir = Files.createTempDirectory("sunaro_reflex_nfc_test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = JsonStore(dir)
            val bus = SignalBus()
            val book = RuleBook(store)
            book.seedIfEmpty(
                listOf(
                    ReflexRule(
                        id = "nfc.desk",
                        title = "桌面贴纸",
                        topic = Topics.WORLD_NFC_TAG,
                        condition = RuleCondition(
                            key = "",
                            op = CompareOp.EQ,
                            threshold = 1.0,
                            requireTag = mapOf("tagId" to "desk")
                        ),
                        actions = listOf(ActionCommand(target = "test.counter", verb = "hit")),
                        cooldownMs = 1000L
                    )
                )
            )
            var hits = 0
            val counterActuator = object : Actuator {
                override val id = "test.counter"
                override val tier = CapabilityTier.L1_STANDARD
                override val title = "Counter"
                override fun available() = true
                override suspend fun execute(command: ActionCommand): ActuatorResult {
                    hits++
                    return ActuatorResult.Done("hit $hits")
                }
            }
            val dummyL2 = object : L2Bridge {
                override val id = "l2.dummy"
                override val enabled = false
                override fun probe() = false
                override fun hasPermission() = false
                override fun requestPermission() = false
                override fun statusSummary() = "off"
                override suspend fun execute(command: ActionCommand) = ActuatorResult.Unavailable("off")
            }
            val hub = ActuatorHub(bus, WorldHub(), dummyL2, { false }, listOf(counterActuator))
            val tuner = AdaptiveTuner(store, bus)
            val engine = ReflexEngine(bus, book, tuner, hub)
            engine.start(scope)
            delay(150L)

            bus.emit(Signal(topic = Topics.WORLD_NFC_TAG, tags = mapOf("tagId" to "desk"), at = 10_000L))
            delay(80L)
            assertEquals(1, hits)

            // Within cooldown -> suppressed
            bus.emit(Signal(topic = Topics.WORLD_NFC_TAG, tags = mapOf("tagId" to "desk"), at = 10_500L))
            delay(80L)
            assertEquals(1, hits)

            // Past cooldown -> fires again (non-latching discrete event)
            bus.emit(Signal(topic = Topics.WORLD_NFC_TAG, tags = mapOf("tagId" to "desk"), at = 12_000L))
            delay(80L)
            assertEquals(2, hits)

            engine.stop()
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun habitLogStore_recordsBluetoothAudioRouteSignals() = runBlocking {
        val dir = Files.createTempDirectory("sunaro_habit_bt_test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = JsonStore(dir)
            val bus = SignalBus()
            val habit = HabitLogStore(store, bus)
            habit.start(scope)
            delay(150L)

            bus.emit(
                Signal(
                    topic = Topics.HW_AUDIO_ROUTE,
                    values = mapOf("connected" to 1.0),
                    tags = mapOf("kind" to "bt_audio", "device" to "AirPods")
                )
            )
            delay(80L)
            bus.emit(
                Signal(
                    topic = Topics.HW_AUDIO_ROUTE,
                    values = mapOf("connected" to 0.0),
                    tags = mapOf("kind" to "bt_audio", "device" to "AirPods")
                )
            )
            delay(80L)

            val summaries = habit.state.value.entries.map { it.summary }
            assertTrue(summaries.contains("连接蓝牙音频"))
            assertTrue(summaries.contains("切回外放音频"))
            habit.stop()
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun adaptiveTuner_boundsPackageImportanceMap() {
        val dir = Files.createTempDirectory("sunaro_tuner_bound_test").toFile()
        try {
            val tuner = AdaptiveTuner(JsonStore(dir), SignalBus())
            repeat(230) { idx ->
                tuner.notifyFeedback("com.app.$idx", opened = true)
            }
            assertTrue(tuner.state.value.pkgImportance.size <= 200)
        } finally {
            dir.deleteRecursively()
        }
    }
}
