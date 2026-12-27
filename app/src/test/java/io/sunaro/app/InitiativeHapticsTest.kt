// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.ui.onboarding.HeldStop
import io.sunaro.app.ui.onboarding.InitiativeDrag
import io.sunaro.app.ui.onboarding.initiativeAngle
import io.sunaro.app.ui.onboarding.initiativePattern
import io.sunaro.app.ui.onboarding.initiativeStop
import org.junit.Assert.*
import org.junit.Test

class InitiativeHapticsTest {
    @Test fun onlyTheThreeStopsVibrateWithQuietGapsBetweenThem() {
        for (rtl in listOf(false, true)) for (inset in listOf(4f, 18f)) {
            fun stop(x: Float) = initiativeStop(x, 300f, inset, 14f, rtl)
            assertEquals(if (rtl) 2 else 0, stop(inset))
            assertEquals(if (rtl) 0 else 2, stop(300f - inset))
            assertEquals(1, stop(150f))
            for (x in listOf(-1f, 50f, 100f, 135f, 165f, 225f, 270f - inset, 301f, Float.NaN)) {
                assertNull("x=$x inset=$inset rtl=$rtl", stop(x))
            }
        }
        assertNull(initiativeStop(0f, 0f, 0f, 14f, false))
    }

    @Test fun dragKeepsTheMotorOnAtEachVisibleStopIncludingFingerDriftAndOvershoot() {
        val drag = InitiativeDrag(18f, 24f, 336f, 18f, 8f, false)
        val events = mutableListOf<Int?>()
        val held = HeldStop({ events.add(it) }, { events.add(null) })
        for ((x, stop) in listOf(18 to 0, 54 to 0, 63 to 0, 94 to null, 132 to 1, 168 to 1,
                214 to 1, 240 to null, 286 to 2, 335 to 2, 369 to 2, 305 to 2)) {
            val position = requireNotNull(drag.sample(x.toFloat(), if (x < 94) 24f else 92f))
            assertEquals("at $x", stop, position.stop)
            if (stop == null) assertEquals(position.raw, position.star, 0f)
            else assertEquals(stop / 2f, position.star, 0f)
            repeat(30) { held.update(position.stop) }
        }
        held.update(null)
        assertEquals(listOf(0, null, 1, null, 2, null), events)
    }

    @Test fun scrollRejectsTheHoldAndMirroredDragHasTheSameDetents() {
        val drag = InitiativeDrag(145f, 21f, 300f, 18f, 8f, false)
        assertNull(drag.sample(146f, 31f))
        val rtl = InitiativeDrag(150f, 20f, 300f, 18f, 8f, true)
        assertEquals(1, rtl.sample(150f, 20f)?.stop)
        assertNull(rtl.sample(90f, 20f)?.stop)
        assertEquals(2, rtl.sample(-15f, 40f)?.stop)
        assertEquals(0, rtl.sample(310f, 70f)?.stop)
    }

    @Test fun afterDriftAndOvershootTheReleasedLevelMatchesTheLastPreview() {
        for (rtl in listOf(false, true)) {
            val drag = InitiativeDrag(48f, 44f, 732f, 35f, 16f, rtl)
            val levels = listOf(48f, 48f, 366f, 680f, 734f, 366f, 366f).mapIndexed { i, x ->
                val pos = requireNotNull(drag.sample(x, if (i == 0) 44f else 60f))
                assertEquals(pos.stop, pos.level)
                pos.level
            }
            assertEquals(if (rtl) listOf(2, 2, 1, 0, 0, 1, 1) else listOf(0, 0, 1, 2, 2, 1, 1), levels)
            assertTrue(drag.horizontal)
        }
    }

    @Test fun releasingInAQuietGapSelectsTheNearestLevelWithoutStartingTheMotor() {
        for ((x, nearest) in listOf(70f to 0, 100f to 1, 200f to 1, 230f to 2)) {
            val drag = InitiativeDrag(x, 24f, 300f, 18f, 8f, false)
            val pos = requireNotNull(drag.sample(x, 24f))
            assertNull(pos.stop)
            assertEquals(nearest, pos.level)
        }
    }

    @Test fun theMarkTurnsTwiceThenThreeTimesAndGainsSpeedContinuously() {
        assertEquals(0f, initiativeAngle(0f), 0f)
        assertEquals(720f, initiativeAngle(.5f), 0f)
        assertEquals(1800f, initiativeAngle(1f), 0f)
        val steps = (0..100).map { initiativeAngle(it / 100f) }.zipWithNext { a, b -> b - a }
        assertTrue(steps.zipWithNext().all { (a, b) -> b > a && a > 0 })
    }

    @Test fun holdDoesNotRetriggerAndReleasingInTheGapDoesNotCancelOtherEffects() {
        val events = mutableListOf<String>()
        val hold = HeldStop({ events += "start $it" }, { events += "stop" })
        for (stop in listOf(null, 0, 0, null, null, 1, 1, 2, 2, null, null)) hold.update(stop)
        assertEquals(listOf("start 0", "stop", "start 1", "stop", "start 2", "stop"), events)
    }

    @Test fun threeIncreasingLevelsWithContinuousMaximumAndBinaryMotorFallback() {
        for (variable in listOf(true, false)) {
            val strengths = (0..2).map { level ->
                val pulse = initiativePattern(level, variable)
                assertTrue(pulse.durations.all { it > 0 })
                assertTrue(pulse.repeat in pulse.amplitudes.indices)
                assertEquals(pulse.durations.size, pulse.amplitudes.size)
                assertTrue(pulse.amplitudes.all { it in 0..255 })
                if (variable) assertTrue(pulse.amplitudes.all { it > 0 })
                else assertTrue(pulse.amplitudes.all { it == 0 || it == 255 })
                if (level == 2) assertTrue(pulse.amplitudes.all { it == 255 })
                pulse.durations.zip(pulse.amplitudes).sumOf { (time, amplitude) -> time * amplitude } /
                    pulse.durations.sum().toDouble()
            }
            assertTrue(strengths[0] > 0 && strengths[0] < strengths[1] && strengths[1] < strengths[2])
            assertEquals(255.0, strengths.last(), 0.0)
            val held = (0..2).map { level ->
                val p = initiativePattern(level, variable)
                p.durations.zip(p.amplitudes).drop(p.repeat).sumOf { (ms, a) -> ms * a } /
                    p.durations.drop(p.repeat).sum().toDouble()
            }
            assertTrue(held[1] >= held[0] * 2 && held[2] >= held[1] * 1.8)
        }
    }
}
