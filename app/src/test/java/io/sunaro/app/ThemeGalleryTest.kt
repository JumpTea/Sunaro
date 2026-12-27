// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.appearance.ThemeMode
import io.sunaro.app.ui.onboarding.ThemeChoice
import io.sunaro.app.ui.onboarding.initialThemeIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeGalleryTest {
    private val pair = OfficialPresets.duskDaylight

    @Test
    fun initialSelectionPrefersSavedPresetIncludingAnImport() {
        val custom = OfficialPresets.minimalLight.copy(id = "local.light")
        val items = OfficialPresets.all + custom
        items.forEachIndexed { index, preset ->
            assertEquals(index, initialThemeIndex(items, preset.id))
        }
        val fallback = initialThemeIndex(items, "missing")
        assertSame(OfficialPresets.ink, items[fallback])
        assertEquals(0, initialThemeIndex(listOf(custom), "missing"))
    }

    @Test
    fun firstPreviewMatchesSystemAndLabelsTheActualResult() {
        val day = ThemeChoice(pair, systemDark = false, previewDark = null)
        val night = ThemeChoice(pair, systemDark = true, previewDark = null)
        assertTrue(day.paired)
        assertFalse(day.dark)
        assertEquals(ThemeMode.LIGHT, day.sample.mode)
        assertEquals(R.string.apply_system_day, day.systemLabel)
        assertTrue(night.paired)
        assertTrue(night.dark)
        assertEquals(ThemeMode.DARK, night.sample.mode)
        assertEquals(R.string.apply_system_dusk, night.systemLabel)
    }

    @Test
    fun tryingTheOppositeAppearanceLeavesTheSystemChoiceIntact() {
        val day = ThemeChoice(pair, systemDark = false, previewDark = true)
        val night = ThemeChoice(pair, systemDark = true, previewDark = false)
        assertEquals(ThemeMode.DARK, day.sample.mode)
        assertEquals(R.string.apply_system_day, day.systemLabel)
        assertEquals(ThemeMode.LIGHT, night.sample.mode)
        assertEquals(R.string.apply_system_dusk, night.systemLabel)
        assertSame(pair, day.original)
        assertSame(pair, night.original)
        assertEquals(ThemeMode.SYSTEM, pair.mode)
    }

    @Test
    fun previewOverrideDoesNotLeakIntoAnotherPreset() {
        val items = OfficialPresets.all + pair.copy(id = "local.pair")
        for (preset in items.filterNot { it.id == pair.id || it.id == OfficialPresets.ID_INK }) {
            for (dark in listOf(false, true)) {
                val choice = ThemeChoice(preset, systemDark = dark, previewDark = !dark)
                assertFalse(choice.paired)
                assertSame(preset, choice.sample)
                assertSame(preset, choice.original)
            }
        }
    }
}
