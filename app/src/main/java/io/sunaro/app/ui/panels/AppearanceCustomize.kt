// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.panels

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.sunaro.app.R
import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.appearance.BackgroundKind
import io.sunaro.app.appearance.ColorMath
import io.sunaro.app.appearance.PaletteOverride
import io.sunaro.app.appearance.ThemePreset
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.hexColor

@Composable
fun AppearanceCustomizeSection(
    config: AppearanceConfig,
    preset: ThemePreset,
    vm: SunaroViewModel
) {
    val context = LocalContext.current
    val visuals = LocalSunaroVisuals.current

    var primaryHue by remember(preset.id, config.paletteOverride.primary) {
        mutableFloatStateOf(ColorMath.hueOf(config.paletteOverride.primary ?: preset.palette.primary))
    }
    var accentHue by remember(preset.id, config.paletteOverride.accent) {
        mutableFloatStateOf(ColorMath.hueOf(config.paletteOverride.accent ?: preset.palette.accent))
    }
    var bgHue by remember(preset.id, config.paletteOverride.background) {
        mutableFloatStateOf(ColorMath.hueOf(config.paletteOverride.background ?: preset.palette.background))
    }

    val pickImageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            vm.updateAppearance { cur ->
                cur.copy(
                    background = cur.background.copy(
                        kind = BackgroundKind.LOCAL_IMAGE,
                        imageUri = uri.toString()
                    )
                )
            }
        }
    }

    val pickAnimatedLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            vm.updateAppearance { cur ->
                cur.copy(
                    background = cur.background.copy(
                        kind = BackgroundKind.LOCAL_ANIMATED,
                        imageUri = uri.toString()
                    )
                )
            }
            vm.showBanner(context.getString(R.string.msg_animated_bg_saved))
        }
    }

    val hasCustomWallpaper = config.background.kind == BackgroundKind.LOCAL_IMAGE ||
        config.background.kind == BackgroundKind.LOCAL_ANIMATED ||
        config.background.kind == BackgroundKind.LOCAL_ANIMATED_RESERVED

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.section_customize))

        Text(
            text = stringResource(R.string.label_primary_hue),
            style = MaterialTheme.typography.bodyMedium
        )
        Slider(
            value = primaryHue,
            onValueChange = { hue ->
                primaryHue = hue
                val hex = ColorMath.withHue(preset.palette.primary, hue)
                vm.updateAppearance { it.copy(paletteOverride = it.paletteOverride.copy(primary = hex)) }
            },
            valueRange = 0f..360f
        )

        Text(
            text = stringResource(R.string.label_accent_hue),
            style = MaterialTheme.typography.bodyMedium
        )
        Slider(
            value = accentHue,
            onValueChange = { hue ->
                accentHue = hue
                val hex = ColorMath.withHue(preset.palette.accent, hue)
                vm.updateAppearance { it.copy(paletteOverride = it.paletteOverride.copy(accent = hex)) }
            },
            valueRange = 0f..360f
        )

        Text(
            text = stringResource(R.string.label_bg_override),
            style = MaterialTheme.typography.bodyMedium
        )
        val bgSwatches = listOf(
            stringResource(R.string.bg_swatch_oled) to "#000000",
            stringResource(R.string.bg_swatch_obsidian) to "#0B0E18",
            stringResource(R.string.bg_swatch_dusk) to "#0C1322",
            stringResource(R.string.bg_swatch_umber) to "#14100C",
            stringResource(R.string.bg_swatch_paper) to "#F7F8FC"
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            bgSwatches.forEach { (label, hex) ->
                val selected = config.paletteOverride.background?.equals(hex, ignoreCase = true) == true
                val chipShape = RoundedCornerShape(10.dp)
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(chipShape)
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        )
                        .border(
                            width = 0.75.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                            shape = chipShape
                        )
                        .clickable {
                            vm.updateAppearance { it.copy(paletteOverride = it.paletteOverride.copy(background = hex)) }
                        }
                        .padding(horizontal = 4.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ColorSwatch(color = hexColor(hex))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                }
            }
        }
        Slider(
            value = bgHue,
            onValueChange = { hue ->
                bgHue = hue
                val sat = if (visuals.isDark) 0.38f else 0.07f
                val bri = if (visuals.isDark) 0.10f else 0.97f
                val hex = ColorMath.hsvToHex(hue, sat, bri)
                vm.updateAppearance { it.copy(paletteOverride = it.paletteOverride.copy(background = hex)) }
            },
            valueRange = 0f..360f
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PillButton(
                text = stringResource(R.string.action_reset_colors),
                onClick = {
                    vm.updateAppearance { it.copy(paletteOverride = PaletteOverride()) }
                },
                modifier = Modifier.weight(1f)
            )
            if (hasCustomWallpaper) {
                PillButton(
                    text = stringResource(R.string.action_clear_bg),
                    onClick = {
                        vm.updateAppearance {
                            it.copy(background = it.background.copy(kind = BackgroundKind.AMBIENT, imageUri = null))
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PillButton(
                text = stringResource(R.string.action_pick_bg),
                onClick = { pickImageLauncher.launch(arrayOf("image/*")) },
                modifier = Modifier.weight(1f)
            )
            PillButton(
                text = stringResource(R.string.action_pick_animated_bg),
                onClick = {
                    pickAnimatedLauncher.launch(
                        arrayOf("image/gif", "image/webp", "video/mp4", "video/webm", "video/*")
                    )
                },
                modifier = Modifier.weight(1f)
            )
        }

        if (hasCustomWallpaper) {
            Text(
                text = stringResource(R.string.label_bg_dim),
                style = MaterialTheme.typography.bodyMedium
            )
            val safeDim = config.background.dim.takeIf { it.isFinite() }
                ?.coerceIn(0.05f, 0.82f) ?: 0.05f
            Slider(
                value = safeDim,
                onValueChange = { dimVal ->
                    vm.updateAppearance {
                        it.copy(background = it.background.copy(dim = dimVal))
                    }
                },
                valueRange = 0.05f..0.82f
            )
        }

        ThemePackageControls(vm)
    }
}
