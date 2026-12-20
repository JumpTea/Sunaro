// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.vision.*
import org.junit.Assert.*
import org.junit.Test

class SceneSequenceTest {
    @Test fun retainsOnlyFiveDistinctRecentStepsForProcessQuestions() {
        val steps = SceneSequence()
        repeat(6) { steps.add(it * 2000L, "动作 $it") }
        steps.add(13000, "动作 5")
        val summary = steps.forQuestion("刚才我做了什么？")
        assertFalse(summary.contains("动作 0"))
        assertTrue(summary.indexOf("+2000ms 动作 1") in 0 until summary.indexOf("+10000ms 动作 5"))
        assertEquals("", steps.forQuestion("这个是什么？"))
        assertEquals("", steps.forQuestion("不要复盘过程，只看现在"))
        steps.clear()
        assertFalse(steps.forQuestion("下一步呢").contains("动作 5"))
    }

    private fun frame(vararg centers: Int) = IntArray(RegionTracker.WIDTH * RegionTracker.HEIGHT).apply {
        for (cx in centers) for (dx in -2..2) for (dy in -3..3)
            this[(64 + dy) * RegionTracker.WIDTH + cx + dx] = 0x11ccff
    }

    @Test fun followsMovementSurvivesBriefOcclusionAndStopsWhenLost() {
        val tracker = RegionTracker()
        val point = FocusPoint(.5f, .5f)
        assertNull(tracker.acquire(frame(), point))
        assertEquals(point, tracker.acquire(frame(36), point))
        assertTrue(tracker.follow(frame(41))!!.x > point.x)
        assertNull(tracker.follow(frame()))
        assertTrue(tracker.follow(frame(43))!!.x > point.x)
        repeat(3) { assertNull(tracker.follow(frame())) }
        assertFalse(tracker.active)
        assertNull(tracker.follow(frame(43)))
    }

    @Test fun autoRejectsTiesAndRequiresTwoSamplesThenStopsAfterLoss() {
        val focus = LiveFocus()
        for (i in 0..2) focus.sample(i * 400L) { frame(24, 48) }
        assertNull(focus.state.value.point)
        focus.sample(1200) { frame(36) }
        assertNull(focus.state.value.point)
        focus.sample(1600) { frame(36) }
        assertNotNull(focus.state.value.point)
        focus.reminders(true)
        repeat(3) { focus.sample(1800L + it * 200) { frame() } }
        assertEquals(FocusEvent.LOST, focus.state.value.event)
        focus.sample(2800) { error("must not silently follow someone else") }
        focus.clear()
        assertFalse(focus.state.value.reminders)
    }

    @Test fun correctionAndMovementRequirePersistence() {
        val focus = LiveFocus()
        focus.select(FocusPoint(.5f, .5f))
        focus.reminders(true)
        listOf(36, 42, 49, 49, 49).forEachIndexed { i, x -> focus.sample(i * 200L) { frame(x) } }
        assertEquals(FocusEvent.RIGHT, focus.state.value.event)
        assertEquals(800L, focus.state.value.alert)
        assertFalse(focus.state.value.automatic)
        focus.select(null)
        focus.sample(4000) { error("disabled") }
    }

    @Test fun identicalNearbyCandidatesDoNotStealFocus() {
        val tracker = RegionTracker()
        tracker.acquire(frame(36), FocusPoint(.5f, .5f))
        assertNull(tracker.follow(frame(30, 42)))
        tracker.reset()
        assertNull(tracker.follow(frame(30)))
    }
}
