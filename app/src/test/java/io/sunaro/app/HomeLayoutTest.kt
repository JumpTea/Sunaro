// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import androidx.compose.ui.unit.Density
import io.sunaro.app.ui.home.GreetingArrangement
import io.sunaro.app.ui.home.GreetingLayout
import org.junit.Assert.*
import org.junit.Test

class HomeLayoutTest {
    @Test fun slidingNoticeUsesFreeSpaceBeforeMovingTheGreetingAndNeverCoversActions() {
        val density = Density(1f)
        fun positions(height: Int, notice: Int): IntArray = IntArray(3).also {
            with(GreetingArrangement) { density.arrange(height, intArrayOf(notice, 94, 168), it) }
        }
        for (notice in 4..78) {
            assertArrayEquals(positions(540, 4), positions(540, notice))
            val (top, title, cards) = positions(340, notice)
            assertEquals(0, top)
            assertTrue(title >= notice && title + 94 <= cards)
            assertEquals(172, cards)
        }
    }

    @Test fun pairedActionsReduceInsetsOnSmallPhonesAndAtLargeFontScales() {
        assertTrue(GreetingLayout.roomForCardPadding(320f, 1.3f))
        assertTrue(GreetingLayout.roomForCardPadding(393f, 1f))
        assertFalse(GreetingLayout.roomForCardPadding(280f, 1.3f))
        assertFalse(GreetingLayout.roomForCardPadding(320f, 2f))
        assertFalse(GreetingLayout.roomForCardPadding(325f, 1.45f))
        assertTrue(GreetingLayout.roomForCardPadding(600f, 2f))
    }

    @Test fun haloShrinksForTypingAndStaysBoundedInWideWindows() {
        val full = GreetingLayout.haloDp(630f, keyboard = false, compact = false)
        val typing = GreetingLayout.haloDp(320f, keyboard = true, compact = true)
        assertTrue(typing in 60f..96f && typing < full)
        assertEquals(182f, GreetingLayout.haloDp(1100f, false, false), 0f)
    }

    @Test fun narrowHomeKeepsCompanionAndActionHintsWithoutOversizingTheHalo() {
        val narrow = GreetingLayout.forSpace(320f, 442f, 1.3f)
        assertEquals(GreetingLayout.BALANCED, narrow)
        assertTrue(narrow.avatar)
        assertTrue(narrow.fullHint)
        assertEquals(GreetingLayout.EXPANDED, GreetingLayout.forSpace(412f, 610f, 1f))
    }

    @Test fun keyboardAndLargeFontsGiveSpaceToActionsBeforeDecoration() {
        val medium = GreetingLayout.forSpace(320f, 275f, 1.3f)
        assertFalse(medium.avatar)
        assertTrue(medium.fullHint)
        assertEquals(GreetingLayout.ACTIONS, GreetingLayout.forSpace(320f, 180f, 1.3f))
        assertEquals(GreetingLayout.ACTIONS, GreetingLayout.forSpace(320f, 275f, 2f))
        for (width in listOf(320f, 360f, 600f)) {
            for (height in 100..600 step 10) {
                val regular = GreetingLayout.forSpace(width, height.toFloat(), 1f)
                val larger = GreetingLayout.forSpace(width, height.toFloat(), 1.3f)
                assertTrue(regular.ordinal >= larger.ordinal)
            }
        }
    }
}
