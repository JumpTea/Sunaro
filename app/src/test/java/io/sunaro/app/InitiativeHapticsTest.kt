// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.ui.onboarding.HeldStop
import io.sunaro.app.ui.onboarding.initiativePattern
import io.sunaro.app.ui.onboarding.initiativeStop
import org.junit.Assert.*
import org.junit.Test

class InitiativeHapticsTest {
    @Test fun onlyTheThreeStopsVibrateEvenThoughTheSliderSnapsInBetween() {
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
        }
    }
}
