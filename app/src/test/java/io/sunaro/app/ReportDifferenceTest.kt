// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.ReportDifference
import org.junit.Assert.*
import org.junit.Test

class ReportDifferenceTest {
    @Test fun separatesEditsAcrossAnUnchangedSentence() {
        val diff = ReportDifference.compare(
            "标题\n练十分钟。先热身。周三复盘。\n结尾",
            "标题\n练五分钟。先热身。周六复盘。\n结尾"
        )
        assertEquals(listOf("十", "三"), diff.removed)
        assertEquals(listOf("五", "六"), diff.added)
        assertFalse(diff.grouped)
    }

    @Test fun insertionDeletionAndUnchangedDrafts() {
        val old = "甲。丙。"
        val next = "甲。乙。丙。"
        assertEquals(ReportDifference(emptyList(), listOf("乙。")), ReportDifference.compare(old, next))
        assertEquals(ReportDifference(listOf("乙。"), emptyList()), ReportDifference.compare(next, old))
        assertEquals(ReportDifference(emptyList(), emptyList()), ReportDifference.compare(next, next))
        assertEquals(listOf("\n"), ReportDifference.compare("甲", "甲\n").added)
    }

    @Test fun keepsCitationsAndSurrogatePairsIntact() {
        val diff = ReportDifference.compare("来源[S1]。沿用。😀", "来源[S2]。沿用。😄")
        assertEquals(listOf("[S1]", "😀"), diff.removed)
        assertEquals(listOf("[S2]", "😄"), diff.added)
    }

    @Test fun manySentencesFallBackToOneBoundedPassage() {
        val old = "起。".repeat(150)
        val next = "终。".repeat(150)
        val diff = ReportDifference.compare(old, next)
        assertTrue(diff.grouped)
        assertEquals(listOf(old.dropLast(1)), diff.removed)
        assertEquals(listOf(next.dropLast(1)), diff.added)
    }
}
