// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.RefoloVisits
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.ui.home.flightPosition
import java.nio.file.Files
import kotlin.random.Random
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RefoloVisitsTest {
    @Test
    fun onlyOneVisitPerCooldownAcrossRestarts() = runBlocking {
        val dir = Files.createTempDirectory("refolo").toFile()
        try {
            val store = JsonStore(dir)
            val visits = RefoloVisits(store)
            val random = Random(26)
            val delays = List(500) { visits.idleDelay(random) }.filterNotNull()
            assertTrue(delays.size in 60..140)
            assertTrue(delays.all { it in 6000L..12000L })
            val now = 1_800_000_000_000L
            val results = List(5) { async { visits.claim(now) } }.awaitAll()
            assertEquals(1, results.count { it })
            val restored = RefoloVisits(store)
            assertTrue(!restored.claim(now + 172_799_999L))
            assertTrue(restored.claim(now + 172_800_000L))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun approachesFromEitherSideAndCirclesTwiceBeforeLeaving() {
        for (side in listOf(-1f, 1f)) {
            fun position(t: Float) = flightPosition(t, 160f, 64f, side)
            assertTrue(position(0.09f).x * side < position(0f).x * side)
            for (i in 0..4) {
                val point = position(0.34f + 0.125f * i)
                assertEquals(if (i % 2 == 0) 64f * side else -64f * side, point.x, 0.01f)
                assertEquals(0f, point.y, 0.01f)
            }
            for (i in 0..1000) {
                val point = position(i / 1000f)
                assertTrue(point.y in -50f..50f && point.x in -160.01f..160.01f)
            }
            assertEquals(160f * side, position(1f).x, 0.01f)
        }
    }
}
