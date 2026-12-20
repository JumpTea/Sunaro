// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.ui.theme.hexColor
import io.sunaro.app.ui.theme.readableLensColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LensContrastTest {
    @Test fun foregroundsReadOnDaylightAndDuskWithoutChangingTheDuskAccent() {
        val presets = OfficialPresets.duskDaylight
        for (palette in listOf(presets.palette, requireNotNull(presets.light).palette)) {
            val variant = hexColor(palette.surfaceVariant)
            val ink = hexColor(palette.onSurface)
            for (raw in listOf(hexColor(palette.primary), hexColor(palette.muted), variant, Color.Transparent)) {
                val result = readableLensColor(raw, ink, variant)
                assertEquals(1f, result.alpha, 0f)
                for (background in listOf(hexColor(palette.background), hexColor(palette.surface), variant)) {
                    val a = background.luminance() + .05f
                    val b = result.luminance() + .05f
                    assertTrue(maxOf(a, b) / minOf(a, b) >= 4.5f)
                }
            }
        }
        val dusk = presets.palette
        val primary = hexColor(dusk.primary)
        assertEquals(primary, readableLensColor(primary, hexColor(dusk.onSurface), hexColor(dusk.surfaceVariant)))
    }
}
