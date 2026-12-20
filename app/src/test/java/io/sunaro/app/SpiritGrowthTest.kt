// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.Mood
import io.sunaro.app.core.brain.SpiritHistory
import io.sunaro.app.core.brain.SpiritTrace
import io.sunaro.app.core.brain.WindSpirit
import io.sunaro.app.core.store.JsonStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class SpiritGrowthTest {
    @Test
    fun thresholdsAndToneStayBounded() {
        var trace = SpiritTrace()
        repeat(130) { count ->
            assertEquals(listOf(5, 25, 100).count { count >= it }, trace.stage)
            assertTrue(trace.growth in 0f..1f)
            trace = trace.next(Mood.CURIOUS)
        }
        assertEquals(1f, trace.growth, 0.0001f)
        assertTrue(trace.tilt > 0f)
        assertTrue(SpiritTrace().next(Mood.WARM).tilt < 0f)
    }

    @Test
    fun historiesPersistSeparately() {
        val dir = Files.createTempDirectory("wind_spirits").toFile()
        try {
            val store = JsonStore(dir)
            val history = SpiritHistory(store)
            repeat(5) { history.record(WindSpirit.REFOLO, Mood.PLAYFUL) }
            history.record(WindSpirit.SOLANO, Mood.CONCERNED)
            val restored = SpiritHistory(store).growth.value
            assertEquals(SpiritTrace(5, 5, 0), restored[WindSpirit.REFOLO])
            assertEquals(SpiritTrace(1, 0, 1), restored[WindSpirit.SOLANO])
        } finally {
            dir.deleteRecursively()
        }
    }
}
