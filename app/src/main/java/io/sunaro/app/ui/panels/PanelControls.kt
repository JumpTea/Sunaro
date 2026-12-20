// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.ui.components.cardSurface
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .82f),
        modifier = modifier.semantics { heading() }.padding(top = SunaroSpace.md, bottom = SunaroSpace.xs, start = SunaroSpace.xs)
    )
}

@Composable
fun SettingsGroupCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .cardSurface(SunaroRadius.Lg)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content
    )
}

@Composable
fun HairlineDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier.fillMaxWidth(),
        thickness = 0.5.dp,
        color = LocalSunaroVisuals.current.materials.hairline
    )
}

@Composable
fun ToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null
) {
    val visuals = LocalSunaroVisuals.current
    val tap = rememberActionHaptic()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(SunaroRadius.Sm)
            .toggleable(value = checked, role = Role.Switch) { newValue ->
                tap()
                onCheckedChange(newValue)
            }
            .heightIn(min = 48.dp)
            .padding(vertical = SunaroSpace.sm),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.76f)
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = MaterialTheme.colorScheme.primary,
                uncheckedThumbColor = visuals.muted,
                uncheckedTrackColor = visuals.materials.chrome,
                uncheckedBorderColor = visuals.materials.hairline
            )
        )
    }
}

@Composable
fun ColorSwatch(
    color: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(14.dp)
            .clip(CircleShape)
            .background(color)
            .border(0.5.dp, LocalSunaroVisuals.current.materials.hairline, CircleShape)
    )
}

@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
    enabled: Boolean = true,
    haptic: Boolean = false
) {
    val visuals = LocalSunaroVisuals.current
    val tap = rememberActionHaptic()
    val m = visuals.materials
    val interaction = remember { MutableInteractionSource() }
    val bg = when {
        !enabled -> m.chrome.copy(alpha = m.chrome.alpha * 0.55f)
        emphasized -> m.ink
        else -> m.chrome
    }
    val borderColor = when {
        emphasized && enabled -> Color.Transparent
        !enabled -> m.hairline.copy(alpha = m.hairline.alpha * 0.6f)
        else -> m.hairline
    }
    val textColor = when {
        !enabled -> visuals.muted.copy(alpha = 0.52f)
        emphasized -> m.onInk
        else -> MaterialTheme.colorScheme.onSurface
    }

    Box(
        modifier = modifier
            .pressScale(interaction, pressedScale = 0.96f)
            .clip(SunaroRadius.Pill)
            .background(bg)
            .border(width = 0.5.dp, color = borderColor, shape = SunaroRadius.Pill)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button
            ) {
                if (haptic) tap()
                onClick()
            }
            .heightIn(min = 48.dp)
            .padding(horizontal = SunaroSpace.md, vertical = SunaroSpace.sm),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = textColor,
            maxLines = 2,
            textAlign = TextAlign.Center,
            overflow = TextOverflow.Ellipsis
        )
    }
}
