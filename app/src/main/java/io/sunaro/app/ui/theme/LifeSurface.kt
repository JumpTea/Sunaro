// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/** Two diffuse pools of light. The brushes are rebuilt only on a size or theme change. */
@Composable
internal fun Modifier.dawnLight(): Modifier {
    val v = LocalSunaroVisuals.current
    val strength = v.microFx.intensity.coerceIn(0f, 1f)
    if (!v.microFx.breathingGlow || strength == 0f) return this
    val warm = v.aurora.firstOrNull() ?: v.edgeA
    val cool = v.aurora.getOrNull(1) ?: v.edgeB
    return drawWithCache {
        val radius = size.minDimension.coerceAtLeast(1f)
        val sunrise = Brush.radialGradient(
            listOf(warm.copy(alpha = strength * if (v.isDark) .21f else .62f), warm.copy(alpha = 0f)),
            Offset(size.width * .28f, size.height * .23f), radius * .74f
        )
        val sky = Brush.radialGradient(
            listOf(cool.copy(alpha = strength * if (v.isDark) .18f else .56f), cool.copy(alpha = 0f)),
            Offset(size.width * .89f, size.height * .35f), radius * .67f
        )
        onDrawBehind {
            drawRect(sunrise)
            drawRect(sky)
        }
    }
}

@Composable
internal fun LifeGlyph(icon: ImageVector, modifier: Modifier = Modifier) {
    val v = LocalSunaroVisuals.current
    val color = when (icon) {
        SunaroIcons.Note -> MaterialTheme.colorScheme.secondary
        SunaroIcons.Bell -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }
    val foreground = readableLensColor(color, v.materials.ink, MaterialTheme.colorScheme.surfaceVariant)
    val light = lerp(color, Color.White, .27f).copy(alpha = if (v.isDark) .24f else .16f)
    Box(
        modifier.size(36.dp).background(Brush.verticalGradient(listOf(light, color.copy(alpha = .09f))), SunaroRadius.Sm),
        contentAlignment = Alignment.Center
    ) {
        SunaroIcon(icon, null, tint = foreground)
    }
}
