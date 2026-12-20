// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

/** A static tint and rim for floating controls. No backdrop capture or per-frame blur. */
@Composable
internal fun Modifier.lensSurface(shape: Shape): Modifier {
    val v = LocalSunaroVisuals.current
    val m = v.materials
    val strength = v.microFx.intensity.coerceIn(0f, 1f)
    if (strength == 0f) {
        return clip(shape).background(m.card).border(1.dp, m.hairline, shape)
    }
    val fill = remember(m.glass, v.edgeA, v.edgeB, v.isDark, strength) {
        // Keep the center dense enough to separate the text from wallpaper.
        val base = m.glass.copy(alpha = 1f - strength * if (v.isDark) .21f else .19f)
        val reflection = strength * if (v.isDark) .075f else .035f
        Brush.linearGradient(
            listOf(v.edgeA.copy(alpha = reflection).compositeOver(base), base,
                v.edgeB.copy(alpha = reflection).compositeOver(base))
        )
    }
    val rim = remember(m, v.isDark, v.edgeA, v.edgeB, strength) {
        val top = if (v.isDark) m.specular.copy(alpha = .3f * strength)
            else Color.White.copy(alpha = strength)
        Brush.linearGradient(
            0f to top,
            .32f to lerp(m.hairline, v.edgeB, .10f * strength),
            .58f to m.hairline,
            .83f to lerp(m.hairline, v.edgeA, .09f * strength),
            1f to lerp(m.hairline, top, .42f)
        )
    }
    return shadow(12.dp * strength, shape, clip = false, ambientColor = m.shadow, spotColor = m.shadow)
        .clip(shape)
        .background(fill)
        .border(.75.dp, rim, shape)
}

/** Adjust only foreground roles. The user's theme, mood and companion colors stay intact. */
internal fun readableLensColor(source: Color, ink: Color, surface: Color): Color {
    val base = surface.luminance() + .05f
    fun contrast(c: Color): Float {
        val light = c.luminance() + .05f
        return maxOf(light, base) / minOf(light, base)
    }
    val opaque = source.copy(alpha = 1f)
    if (contrast(opaque) >= 4.8f) return opaque
    val target = if (contrast(ink) >= 4.8f) ink else if (base > .23f) Color.Black else Color.White
    var lo = 0f
    var hi = 1f
    repeat(7) {
        val mid = (lo + hi) / 2
        if (contrast(lerp(opaque, target, mid)) >= 4.8f) hi = mid else lo = mid
    }
    return lerp(opaque, target, hi)
}

@Composable
private fun lensForeground(source: Color): Color {
    val scheme = MaterialTheme.colorScheme
    val surface = scheme.surfaceVariant
    val ink = scheme.onSurface
    return remember(source, ink, surface) { readableLensColor(source, ink, surface) }
}

@Composable
internal fun lensAccent(): Color = lensForeground(MaterialTheme.colorScheme.primary)

@Composable
internal fun lensSecondary(): Color = lensForeground(MaterialTheme.colorScheme.onSurfaceVariant)
