// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.appearance.ThemeMode
import io.sunaro.app.appearance.ThemePreset
import io.sunaro.app.ui.panels.ColorSwatch
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.hexColor
import io.sunaro.app.ui.theme.rememberActionHaptic

@Composable
internal fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    val visuals = LocalSunaroVisuals.current
    val safeValue = value.takeIf { it.isFinite() }
        ?.coerceIn(valueRange.start, valueRange.endInclusive) ?: valueRange.start
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .82f)
            )
        }
        Slider(
            modifier = Modifier.semantics {
                contentDescription = label
                stateDescription = valueText
            },
            value = safeValue,
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = visuals.materials.chrome
            )
        )
    }
}

@Composable
internal fun SegmentTabButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val visuals = LocalSunaroVisuals.current
    val m = visuals.materials
    val tap = rememberActionHaptic()
    Box(
        modifier = modifier
            .then(
                if (selected && !visuals.isDark) {
                    Modifier.shadow(2.dp, SunaroRadius.Sm, ambientColor = m.shadow, spotColor = m.shadow)
                } else {
                    Modifier
                }
            )
            .clip(SunaroRadius.Sm)
            .background(when {
                !selected -> Color.Transparent
                visuals.isDark -> MaterialTheme.colorScheme.onSurface.copy(alpha = .13f)
                else -> m.card
            })
            .selectable(selected = selected, role = Role.Tab) {
                if (!selected) tap()
                onClick()
            }
            .heightIn(min = 48.dp)
            .padding(vertical = SunaroSpace.sm),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            ),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (selected) 1f else 0.7f)
        )
    }
}

@Composable
internal fun presetModeLabel(preset: ThemePreset): String = stringResource(when (preset.mode) {
    ThemeMode.DARK -> R.string.theme_dark_only
    ThemeMode.LIGHT -> R.string.theme_light_only
    ThemeMode.SYSTEM -> R.string.badge_dynamic
})

@Composable
internal fun PresetOptionRow(
    preset: ThemePreset,
    selected: Boolean,
    onSelect: () -> Unit
) {
    val visuals = LocalSunaroVisuals.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SunaroRadius.Sm)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 48.dp)
            .padding(vertical = SunaroSpace.sm),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = preset.name,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                ),
                color = MaterialTheme.colorScheme.onSurface
            )
            val badge = when {
                preset.id == OfficialPresets.ID_DUSK_DAYLIGHT -> when {
                    !selected -> stringResource(R.string.theme_system_pair)
                    visuals.isDark -> stringResource(R.string.theme_current_dusk)
                    else -> stringResource(R.string.theme_current_day)
                }
                else -> presetModeLabel(preset)
            }
            Text(
                text = badge,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f)
            )

        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ColorSwatch(hexColor(preset.palette.background))
            preset.light?.let { lightVar ->
                ColorSwatch(hexColor(lightVar.palette.background))
            }
            ColorSwatch(hexColor(preset.palette.primary))
            ColorSwatch(hexColor(preset.palette.accent))
            if (selected) {
                SunaroIcon(
                    icon = SunaroIcons.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    size = 16.dp
                )
            }
        }
    }
}

@Composable
internal fun CaptionOptionChip(
    title: String,
    preview: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val visuals = LocalSunaroVisuals.current
    val tap = rememberActionHaptic()
    Column(
        modifier = modifier
            .clip(SunaroRadius.Sm)
            .background(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                else visuals.materials.chrome
            )
            .border(
                width = 0.75.dp,
                color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.65f) else visuals.materials.hairline,
                shape = SunaroRadius.Sm
            )
            .selectable(selected, role = Role.RadioButton) {
                if (!selected) tap()
                onClick()
            }
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            ),
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = preview,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .74f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
