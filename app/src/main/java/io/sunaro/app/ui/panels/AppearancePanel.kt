// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.appearance.SilhouetteRim
import io.sunaro.app.appearance.ThemePreset
import io.sunaro.app.core.brain.Mood
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.hexColor

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppearancePanel(
    vm: SunaroViewModel,
    onDismiss: () -> Unit
) {
    val config by vm.appearance.collectAsStateWithLifecycle()
    val activePreset by vm.activePreset.collectAsStateWithLifecycle()
    val currentMood by vm.mood.collectAsStateWithLifecycle()
    val visuals = LocalSunaroVisuals.current
    val presets = vm.allPresets()

    SunaroSheet(
        title = stringResource(R.string.panel_appearance_title),
        onDismiss = onDismiss
    ) {
        SectionTitle(stringResource(R.string.section_presets))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            presets.forEach { preset ->
                PresetCard(
                    preset = preset,
                    selected = preset.id == config.activePresetId,
                    onSelect = { vm.selectPreset(preset.id) }
                )
            }
        }

        SectionTitle(stringResource(R.string.section_mood))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Mood.entries.forEach { mood ->
                val selected = mood == currentMood
                val tint = visuals.moodColor(mood)
                val shape = visuals.shapes.capsule
                Row(
                    modifier = Modifier
                        .clip(shape)
                        .background(
                            if (selected) tint.copy(alpha = 0.22f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                        )
                        .border(
                            width = 1.dp,
                            color = if (selected) tint else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                            shape = shape
                        )
                        .clickable { vm.setMood(mood) }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ColorSwatch(color = tint)
                    Text(
                        text = mood.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        SectionTitle(stringResource(R.string.section_ceremony))
        ToggleRow(
            label = stringResource(R.string.toggle_splash),
            checked = config.splash.enabled,
            onCheckedChange = { enabled ->
                vm.updateAppearance { it.copy(splash = it.splash.copy(enabled = enabled)) }
            }
        )
        ToggleRow(
            label = stringResource(R.string.toggle_rim),
            checked = config.splash.rim == SilhouetteRim.BLUE_VIOLET_RIM,
            onCheckedChange = { enabled ->
                val rim = if (enabled) SilhouetteRim.BLUE_VIOLET_RIM else SilhouetteRim.PURE_BLACK
                vm.updateAppearance { it.copy(splash = it.splash.copy(rim = rim)) }
            }
        )
        ToggleRow(
            label = stringResource(R.string.toggle_intro),
            checked = config.intro.enabled,
            onCheckedChange = { enabled ->
                vm.updateAppearance { it.copy(intro = it.intro.copy(enabled = enabled)) }
            }
        )

        SectionTitle(stringResource(R.string.section_microfx))
        ToggleRow(
            label = stringResource(R.string.toggle_scanlines),
            checked = config.microFx.scanlines,
            onCheckedChange = { v -> vm.updateAppearance { it.copy(microFx = it.microFx.copy(scanlines = v)) } }
        )
        ToggleRow(
            label = stringResource(R.string.toggle_chromatic),
            checked = config.microFx.chromaticEdge,
            onCheckedChange = { v -> vm.updateAppearance { it.copy(microFx = it.microFx.copy(chromaticEdge = v)) } }
        )
        ToggleRow(
            label = stringResource(R.string.toggle_breathing),
            checked = config.microFx.breathingGlow,
            onCheckedChange = { v -> vm.updateAppearance { it.copy(microFx = it.microFx.copy(breathingGlow = v)) } }
        )
        ToggleRow(
            label = stringResource(R.string.toggle_morph),
            checked = config.microFx.morphLoader,
            onCheckedChange = { v -> vm.updateAppearance { it.copy(microFx = it.microFx.copy(morphLoader = v)) } }
        )

        AppearanceCustomizeSection(
            config = config,
            preset = activePreset,
            vm = vm
        )
    }
}

@Composable
private fun PresetCard(
    preset: ThemePreset,
    selected: Boolean,
    onSelect: () -> Unit
) {
    val visuals = LocalSunaroVisuals.current
    val shape = visuals.shapes.card
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            )
            .border(width = if (selected) 1.5.dp else 1.dp, color = borderColor, shape = shape)
            .clickable(onClick = onSelect)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = preset.name,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            val badge = when {
                preset.dynamicColor -> stringResource(R.string.badge_dynamic)
                preset.official -> stringResource(R.string.badge_official)
                else -> stringResource(R.string.badge_custom)
            }
            Text(
                text = badge,
                style = MaterialTheme.typography.labelSmall,
                color = visuals.muted
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ColorSwatch(hexColor(preset.palette.background))
            ColorSwatch(hexColor(preset.palette.primary))
            ColorSwatch(hexColor(preset.palette.accent))
            ColorSwatch(hexColor(preset.edgeA))
        }
    }
}
