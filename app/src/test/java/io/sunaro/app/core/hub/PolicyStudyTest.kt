// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import org.junit.Assert.*
import org.junit.Test

class PolicyStudyTest {
    private val training = listOf(3, 5, 6, 8, 10, 11)
    private val selection = listOf(1, 7, 9, 18)
    private val audit = listOf(4, 6, 8, 14)

    private fun Study.label(values: List<Int>, cutoff: Int = 6) = values.fold(this) { study, value ->
        requireNotNull(study.observe(Label(value, value < cutoff)))
    }

    @Test fun improvesSearchThenUsesApprovedMethodOnFreshRound() {
        val first = Study(Decision.READING)
        val ready = first.label(training + selection)
        assertNull(ready.review())
        assertNull(ready.decide(1, true))
        val proposed = ready.label(audit)
        assertEquals(Policy(6, Search.FULL_RANGE), proposed.review()?.proposed)
        assertEquals(2, proposed.review()?.before?.total)
        assertEquals(0, proposed.review()?.after?.total)
        assertEquals(first.current, proposed.current)
        assertNull(proposed.observe(Label(4, true)))
        assertNull(proposed.decide(2, true))
        val enabled = proposed.decide(1, true)!!
        assertEquals(Policy(6, Search.FULL_RANGE), enabled.current)
        assertEquals(first.current, enabled.previous)
        assertTrue(enabled.labels.isEmpty())
        assertNull(enabled.undo(1))
        val next = enabled.label(listOf(4, 8, 9, 10, 11, 12) + listOf(4, 8, 10, 15), 10)
        assertEquals(Policy(10, Search.FULL_RANGE), next.candidates()!!.first)
        val second = next.label(listOf(2, 6, 9, 13), 10)
        assertEquals(enabled.current, second.current)
        assertTrue(second.review()!!.passed)
        val updated = second.decide(2, true)!!
        assertEquals(Policy(10, Search.FULL_RANGE), updated.current)
        assertEquals(enabled.current, updated.undo(3)!!.current)
        assertFalse(updated.labels.isNotEmpty())
        assertNull(updated.decide(2, true))
        assertEquals(first.current, next.undo(2)!!.current)
        assertNull(next.undo(2)!!.previous)
        assertEquals(first.current, proposed.decide(1, false)!!.current)
        assertTrue(proposed.decide(1, false)!!.labels.isEmpty())
    }

    @Test fun auditIsUnseenAndBadRoundCannotBeReusedOrCherryPicked() {
        val ready = Study(Decision.READING).label(training + selection)
        val expected = ready.candidates()
        val drifted = ready.label(audit.take(3), 12)
        assertEquals(expected, drifted.candidates())
        val failed = drifted.label(audit.takeLast(1), 12)
        assertTrue(failed.lastFailed)
        assertTrue(failed.labels.isEmpty())
        assertEquals(2L, failed.round)
        assertNull(failed.decide(1, true))
        assertEquals(Policy(12), failed.current)
    }

    @Test fun rejectsAllNegativeAuditEvenWhenAccuracyWouldImprove() {
        val failed = Study(Decision.READING).label(training + selection + listOf(7, 8, 9, 10))
        assertTrue(failed.lastFailed)
        assertFalse(Errors(0, 1).beats(Errors(3, 0)))
        assertNull(failed.observe(Label(-1, false)))
        assertNull(failed.observe(Label(31, true)))
        assertFalse(failed.copy(current = Policy(3)).valid())
    }

    @Test fun priorityLearnsHigherIsStrongerAndKeepsMethodWhenTied() {
        val start = Study(Decision.PRIORITY)
        val data = listOf(3, 4, 5, 6, 7, 9) + listOf(4, 5, 6, 9) + listOf(1, 4, 5, 7)
        val trial = data.fold(start) { s, value -> s.observe(Label(value, value >= 5))!! }
        assertEquals(Policy(5), trial.review()!!.proposed)
        assertEquals(1, trial.review()!!.before.missed)
        assertNull(trial.undo(trial.round))
        val approved = trial.decide(trial.round, true)!!
        assertEquals(Policy(5), approved.current)
        assertEquals(start.current, approved.undo(approved.round)!!.current)
    }
}
