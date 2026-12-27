// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.appearance.GlowPosition
import io.sunaro.app.core.brain.Mood
import io.sunaro.app.ui.panels.AppearanceCustomizeSection
import io.sunaro.app.ui.panels.ColorSwatch
import io.sunaro.app.ui.panels.HairlineDivider
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SectionTitle
import io.sunaro.app.ui.panels.SettingsGroupCard
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun ThemeSettings(vm: SunaroViewModel, onOpenThemeGallery: () -> Unit) {
    val config by vm.appearance.collectAsStateWithLifecycle()
    val current = vm.allPresets().firstOrNull { it.id == config.activePresetId }
    SettingsGroupCard {
        current?.let { PresetOptionRow(preset = it, selected = true, onSelect = onOpenThemeGallery) }
        HairlineDivider()
        PillButton(
            text = stringResource(R.string.action_open_theme_gallery),
            onClick = onOpenThemeGallery,
            modifier = Modifier.fillMaxWidth()
        )
    }
    SettingsGroupCard {
        ToggleRow(
            label = stringResource(R.string.toggle_meet_opening),
            subtitle = stringResource(R.string.toggle_meet_opening_note),
            checked = config.playMeetOnLaunch,
            onCheckedChange = { enabled -> vm.updateAppearance { it.copy(playMeetOnLaunch = enabled) } }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EffectSettings(vm: SunaroViewModel) {
    val config by vm.appearance.collectAsStateWithLifecycle()
    val currentMood by vm.mood.collectAsStateWithLifecycle()
    val visuals = LocalSunaroVisuals.current
    SectionTitle(stringResource(R.string.section_breathing_aurora))
    SettingsGroupCard {
        ToggleRow(
            label = stringResource(R.string.toggle_breathing),
            subtitle = stringResource(R.string.toggle_breathing_subtitle),
            checked = config.microFx.breathingGlow,
            onCheckedChange = { v ->
                vm.updateAppearance { it.copy(microFx = it.microFx.copy(breathingGlow = v)) }
            }
        )
        HairlineDivider()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.label_glow_position),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.50f))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                GlowPosition.entries.forEach { position ->
                    val label = when (position) {
                        GlowPosition.AUTO -> R.string.glow_pos_auto
                        GlowPosition.TOP -> R.string.glow_pos_top
                        GlowPosition.BOTTOM -> R.string.glow_pos_bottom
                    }
                    SegmentTabButton(
                        label = stringResource(label),
                        selected = config.microFx.glowPosition == position,
                        onClick = {
                            vm.updateAppearance { it.copy(microFx = it.microFx.copy(glowPosition = position)) }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        HairlineDivider()
        LabeledSlider(
            label = stringResource(R.string.label_glow_intensity),
            valueText = "${(config.microFx.glowIntensity * 100f).roundToInt()}%",
            value = config.microFx.glowIntensity,
            valueRange = 0.25f..1.6f,
            onValueChange = { intensity ->
                vm.updateAppearance { it.copy(microFx = it.microFx.copy(glowIntensity = intensity)) }
            }
        )
        HairlineDivider()
        val speedLabel = when {
            config.microFx.glowSpeed < 0.75f -> stringResource(R.string.speed_calm)
            config.microFx.glowSpeed > 1.35f -> stringResource(R.string.speed_lively)
            else -> stringResource(R.string.speed_balanced)
        }
        LabeledSlider(
            label = stringResource(R.string.label_glow_speed),
            valueText = "$speedLabel · ${String.format(Locale.US, "%.1fx", config.microFx.glowSpeed)}",
            value = config.microFx.glowSpeed,
            valueRange = 0.4f..2.0f,
            onValueChange = { speed ->
                vm.updateAppearance { it.copy(microFx = it.microFx.copy(glowSpeed = speed)) }
            }
        )
    }

    SectionTitle(stringResource(R.string.section_mood))
    SettingsGroupCard {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Mood.entries.forEach { mood ->
                val selected = mood == currentMood
                val tint = visuals.moodColor(mood)
                val shape = RoundedCornerShape(12.dp)
                Row(
                    modifier = Modifier
                        .clip(shape)
                        .background(
                            if (selected) tint.copy(alpha = 0.20f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f)
                        )
                        .border(
                            width = 0.75.dp,
                            color = if (selected) tint.copy(alpha = 0.75f) else Color.Transparent,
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
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.5.sp),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }

    SectionTitle(stringResource(R.string.section_microfx))
    SettingsGroupCard {
        ToggleRow(
            label = stringResource(R.string.toggle_chromatic),
            subtitle = stringResource(R.string.toggle_chromatic_subtitle),
            checked = config.microFx.chromaticEdge,
            onCheckedChange = { v -> vm.updateAppearance { it.copy(microFx = it.microFx.copy(chromaticEdge = v)) } }
        )
        HairlineDivider()
        ToggleRow(
            label = stringResource(R.string.toggle_scanlines),
            subtitle = stringResource(R.string.toggle_scanlines_subtitle),
            checked = config.microFx.scanlines,
            onCheckedChange = { v -> vm.updateAppearance { it.copy(microFx = it.microFx.copy(scanlines = v)) } }
        )
        HairlineDivider()
        ToggleRow(
            label = stringResource(R.string.toggle_morph),
            subtitle = stringResource(R.string.toggle_morph_subtitle),
            checked = config.microFx.morphLoader,
            onCheckedChange = { v -> vm.updateAppearance { it.copy(microFx = it.microFx.copy(morphLoader = v)) } }
        )
        HairlineDivider()
        LabeledSlider(
            label = stringResource(R.string.label_microfx_intensity),
            valueText = "${(config.microFx.intensity * 100f).roundToInt()}%",
            value = config.microFx.intensity,
            valueRange = 0.2f..1.5f,
            onValueChange = { intensity ->
                vm.updateAppearance { it.copy(microFx = it.microFx.copy(intensity = intensity)) }
            }
        )
    }
}

@Composable
internal fun WallpaperSettings(vm: SunaroViewModel) {
    val config by vm.appearance.collectAsStateWithLifecycle()
    val activePreset by vm.activePreset.collectAsStateWithLifecycle()
    SettingsGroupCard {
        AppearanceCustomizeSection(config = config, preset = activePreset, vm = vm)
    }
}
