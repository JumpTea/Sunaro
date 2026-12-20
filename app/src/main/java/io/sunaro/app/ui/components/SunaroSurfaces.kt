// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.LocalSunaroVisuals

/**
 * Floating glass material: tinted fill + 0.5dp hairline + top specular edge (dark)
 * or a soft warm drop shadow (light). The single recipe for every floating capsule.
 */
fun Modifier.glassSurface(shape: Shape, elevation: Dp = 18.dp): Modifier = composed {
    val m = LocalSunaroVisuals.current.materials
    val isDark = LocalSunaroVisuals.current.isDark
    val withShadow = if (!isDark && elevation > 0.dp) {
        Modifier.shadow(
            elevation = elevation,
            shape = shape,
            ambientColor = m.shadow,
            spotColor = m.shadow
        )
    } else {
        Modifier
    }
    this
        .then(withShadow)
        .clip(shape)
        .background(m.glass)
        .border(
            width = 0.5.dp,
            brush = Brush.verticalGradient(
                listOf(
                    if (isDark) m.specular else m.hairline,
                    m.hairline
                )
            ),
            shape = shape
        )
}

/** Quiet raised card used in sheets, settings and lists. */
fun Modifier.cardSurface(shape: Shape): Modifier = composed {
    val m = LocalSunaroVisuals.current.materials
    this
        .clip(shape)
        .background(m.card)
        .border(0.5.dp, m.hairline, shape)
}

/** 36dp circular chrome button (header actions, sheet close …). */
@Composable
fun ChromeIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    iconSize: Dp = 20.dp,
    tint: Color = androidx.compose.material3.MaterialTheme.colorScheme.onBackground,
    container: Color = LocalSunaroVisuals.current.materials.chrome,
    badge: Boolean = false,
    enabled: Boolean = true
) {
    val interaction = remember { MutableInteractionSource() }
    val effectiveContainer = if (enabled) container else container.copy(alpha = container.alpha * 0.55f)
    val effectiveTint = if (enabled) tint else tint.copy(alpha = 0.34f)
    Box(
        modifier = modifier
            .size(size)
            .let { if (enabled) it.pressScale(interaction, pressedScale = 0.9f) else it }
            .clip(CircleShape)
            .background(effectiveContainer)
            .semantics(mergeDescendants = true) {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                }
            }
            .let {
                if (enabled) {
                    it.clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClick = onClick
                    )
                } else {
                    it
                }
            },
        contentAlignment = Alignment.Center
    ) {
        SunaroIcon(icon = icon, contentDescription = null, tint = effectiveTint, size = iconSize)
        if (badge) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = size * 0.2f, end = size * 0.2f)
                    .size(8.dp)
                    .border(1.5.dp, androidx.compose.material3.MaterialTheme.colorScheme.background, CircleShape)
                    .clip(CircleShape)
                    .background(androidx.compose.material3.MaterialTheme.colorScheme.primary)
            )
        }
    }
}
