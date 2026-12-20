// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.ActivityEntry
import io.sunaro.app.core.letters.Letter
import io.sunaro.app.core.letters.TaskEvent
import io.sunaro.app.core.letters.ThoughtStage
import io.sunaro.app.ui.letters.activityKeys
import io.sunaro.app.ui.letters.follows
import org.junit.Assert.*
import org.junit.Test

class NimActivityNavigationTest {
    @Test fun simultaneousEventsHaveDistinctRowsAndNewerArrivalsKeepOldRowsAnchored() {
        val first = ActivityEntry(100L, "a", "draft", event = TaskEvent.STARTED)
        val second = first.copy(event = TaskEvent.PROGRESS)
        val thought = first.copy(event = null, stage = ThoughtStage.WAITING)
        val rows = listOf(thought, second, second, first)
        val original = activityKeys(rows)
        assertEquals(rows.size, original.toSet().size)
        assertEquals(original, activityKeys(listOf(second) + rows).drop(1))
        assertEquals(original, activityKeys(rows.map { it.copy(title = "new title") }))
        assertEquals(original.first(), activityKeys(listOf(thought.copy(stage = ThoughtStage.RESOLVED))).single())
    }

    @Test fun followUpGroupsDoNotCrossProjectsOrUnrelatedThreads() {
        val first = Letter("part 1", 10L, proactive = true, thread = "a")
        val next = first.copy(text = "part 2", time = 11L)
        assertTrue(next.follows(first))
        assertFalse(next.follows(null))
        assertFalse(next.follows(first.copy(projectRef = "project")))
        assertFalse(next.copy(projectRef = "project").follows(first))
        assertFalse(next.follows(first.copy(taskId = "task")))
        assertFalse(next.copy(taskId = "task").follows(first))
        assertFalse(next.copy(thread = "b").follows(first))
        assertFalse(next.copy(time = 300010L).follows(first))
        assertFalse(next.copy(time = 9L).follows(first))
    }
}
