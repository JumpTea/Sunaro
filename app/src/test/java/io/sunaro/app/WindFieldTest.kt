// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.ui.home.WindField
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindFieldTest {
    @Test
    fun seededMotionLoopsWithoutAJump() {
        for (lively in listOf(true, false)) {
            val field = WindField(1000, lively)
            field.update(0f, 0f, 0.6f, 0.4f, 1f)
            val start = field.points.copyOf()
            field.update(0.5f, 0f, 0.6f, 0.4f, 1f)
            assertFalse(start.contentEquals(field.points))
            field.update(1f, 0f, 0.6f, 0.4f, 1f)
            assertArrayEquals(start, field.points, 0.00001f)
        }
    }

    @Test
    fun tailCatchesUpWhenTheWindStops() {
        val field = WindField(600, true)
        field.update(0.1f, 1f, 0f, 0f, 1f)
        val still = field.points.copyOf()
        field.update(0.1f, 1f, 0f, 0f, 1f, trail = 0.6f)
        assertTrue(field.points[0] < still[0])
        field.update(0.1f, 1f, 0f, 0f, 1f)
        assertArrayEquals(still, field.points, 0f)
    }

    @Test
    fun focusPullsParticlesInAndTheTwoSpiritsDiffer() {
        val a = WindField(1200, true)
        val b = WindField(1200, false)
        a.update(0.3f, 0f, 1f, -1f, 1f)
        b.update(0.3f, 0f, 1f, -1f, 1f)
        assertFalse(a.points.contentEquals(b.points))
        val radius = a.points.sumOf { (it * it).toDouble() }
        a.update(0.3f, 1f, 1f, -1f, 0.85f)
        assertTrue(a.points.all { it.isFinite() })
        assertTrue(a.points.sumOf { (it * it).toDouble() } < radius)
    }
}
