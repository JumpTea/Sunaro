// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.sunaro.app.appearance.SplashStyle
import io.sunaro.app.appearance.AmbientStyle
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.splash.SplashScene
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.appearance.OfficialSplashCaptions
import io.sunaro.app.appearance.SilhouetteRim
import io.sunaro.app.ui.panels.HairlineDivider
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SectionTitle
import io.sunaro.app.ui.panels.SettingsGroupCard
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.shell.SunaroViewModel
import kotlin.math.roundToInt

@Composable
internal fun SplashCeremonySection(
    config: AppearanceConfig,
    vm: SunaroViewModel
) {
    val context = LocalContext.current
    var preview by remember { mutableStateOf(false) }
    if (preview) {
        Dialog(
            onDismissRequest = { preview = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        ) {
            SplashScene(config.splash.copy(tapToSkip = true), config.intro.labels.brand) { preview = false }
        }
    }
    var customLine1 by remember(config.splash.lines) {
        mutableStateOf(config.splash.lines.getOrElse(0) { "" })
    }
    var customLine2 by remember(config.splash.lines) {
        mutableStateOf(config.splash.lines.getOrElse(1) { "" })
    }

    val pickVisualLauncher = rememberLauncherForActivityResult(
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
                cur.copy(splash = cur.splash.copy(customAssetUri = uri.toString(), enabled = true))
            }
            vm.showBanner(context.getString(R.string.msg_custom_splash_asset_saved))
        }
    }

    val pickAudioLauncher = rememberLauncherForActivityResult(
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
                cur.copy(splash = cur.splash.copy(customAudioUri = uri.toString(), soundEnabled = true))
            }
            vm.showBanner(context.getString(R.string.msg_custom_audio_saved))
        }
    }

    SectionTitle(stringResource(R.string.section_ceremony))
    SettingsGroupCard {
        ToggleRow(
            label = stringResource(R.string.toggle_splash),
            subtitle = stringResource(
                when {
                    config.splash.showCorona -> R.string.splash_corona_description
                    config.splash.showMeet -> R.string.splash_meet_description
                    config.splash.showOrbs -> R.string.splash_orbs_description
                    else -> R.string.toggle_splash_subtitle
                }
            ),
            checked = config.splash.enabled,
            onCheckedChange = { enabled ->
                vm.updateAppearance { it.copy(splash = it.splash.copy(enabled = enabled)) }
            }
        )
        if (config.splash.enabled) {
            if (config.splash.customAssetUri.isNullOrBlank()) {
                SplashStyle.entries.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { style ->
                            val label = when (style) {
                                SplashStyle.CORONA -> R.string.splash_corona
                                SplashStyle.MEET -> R.string.splash_meet
                                SplashStyle.ORBS -> R.string.splash_orbs
                                SplashStyle.SILHOUETTE_NEON -> R.string.splash_classic
                                SplashStyle.MINIMAL_FADE -> R.string.splash_minimal
                            }
                            SegmentTabButton(
                                label = stringResource(label),
                                selected = config.splash.style == style,
                                onClick = { vm.updateAppearance { it.copy(splash = it.splash.copy(style = style)) } },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
            PillButton(
                text = stringResource(R.string.splash_preview),
                onClick = { preview = true },
                modifier = Modifier.fillMaxWidth()
            )
            if (config.splash.style == SplashStyle.SILHOUETTE_NEON && config.splash.customAssetUri.isNullOrBlank()) {
                HairlineDivider()
                ToggleRow(
                    label = stringResource(R.string.toggle_rim),
                    subtitle = stringResource(R.string.toggle_rim_subtitle),
                    checked = config.splash.rim == SilhouetteRim.BLUE_VIOLET_RIM,
                    onCheckedChange = { enabled ->
                        val rim = if (enabled) SilhouetteRim.BLUE_VIOLET_RIM else SilhouetteRim.PURE_BLACK
                        vm.updateAppearance { it.copy(splash = it.splash.copy(rim = rim)) }
                    }
                )
            }
            HairlineDivider()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.label_splash_visual),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PillButton(
                        text = stringResource(R.string.action_pick_splash_asset),
                        onClick = { pickVisualLauncher.launch(arrayOf("image/*")) },
                        modifier = Modifier.weight(1f)
                    )
                    if (!config.splash.customAssetUri.isNullOrBlank()) {
                        PillButton(
                            text = stringResource(R.string.action_reset_splash_asset),
                            onClick = {
                                vm.updateAppearance { it.copy(splash = it.splash.copy(customAssetUri = null)) }
                                vm.showBanner(context.getString(R.string.msg_custom_splash_asset_reset))
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            if (!config.splash.showMeet && !config.splash.showCorona && !config.splash.showOrbs) {
                HairlineDivider()
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.label_splash_caption_preset),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CaptionOptionChip(
                            title = stringResource(R.string.caption_preset_en_title),
                            preview = OfficialSplashCaptions.CLASSIC_EN.first(),
                            selected = config.splash.lines == OfficialSplashCaptions.CLASSIC_EN,
                            onClick = {
                                vm.updateAppearance { it.copy(splash = it.splash.copy(lines = OfficialSplashCaptions.CLASSIC_EN)) }
                            },
                            modifier = Modifier.weight(1f)
                        )
                        CaptionOptionChip(
                            title = stringResource(R.string.caption_preset_zh_title),
                            preview = OfficialSplashCaptions.COMPANION_ZH.first(),
                            selected = config.splash.lines == OfficialSplashCaptions.COMPANION_ZH,
                            onClick = {
                                vm.updateAppearance { it.copy(splash = it.splash.copy(lines = OfficialSplashCaptions.COMPANION_ZH)) }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = customLine1,
                        onValueChange = { customLine1 = it },
                        placeholder = { Text(stringResource(R.string.hint_splash_line_1)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = customLine2,
                        onValueChange = { customLine2 = it },
                        placeholder = { Text(stringResource(R.string.hint_splash_line_2)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    PillButton(
                        text = stringResource(R.string.action_apply_custom_captions),
                        onClick = {
                            val updatedLines = listOf(customLine1.trim(), customLine2.trim())
                                .filter { it.isNotBlank() }
                                .ifEmpty { OfficialSplashCaptions.CLASSIC_EN }
                            vm.updateAppearance { it.copy(splash = it.splash.copy(lines = updatedLines)) }
                            vm.showBanner(context.getString(R.string.msg_custom_captions_saved))
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                HairlineDivider()
                ToggleRow(
                    label = stringResource(R.string.toggle_splash_sound),
                    subtitle = stringResource(R.string.toggle_splash_sound_subtitle),
                    checked = config.splash.soundEnabled,
                    onCheckedChange = { enabled ->
                        vm.updateAppearance { it.copy(splash = it.splash.copy(soundEnabled = enabled)) }
                    }
                )
                if (config.splash.soundEnabled) {
                    val safeVolume = config.splash.soundVolume.takeIf { it.isFinite() }
                        ?.coerceIn(0f, 1f) ?: 0f
                    LabeledSlider(
                        label = stringResource(R.string.label_splash_volume),
                        valueText = "${(safeVolume * 100f).roundToInt()}%",
                        value = safeVolume,
                        valueRange = 0.05f..1.0f,
                        onValueChange = { vol ->
                            vm.updateAppearance { it.copy(splash = it.splash.copy(soundVolume = vol)) }
                        }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PillButton(
                            text = stringResource(R.string.action_pick_startup_audio),
                            onClick = { pickAudioLauncher.launch(arrayOf("audio/*")) },
                            modifier = Modifier.weight(1f)
                        )
                        if (!config.splash.customAudioUri.isNullOrBlank()) {
                            PillButton(
                                text = stringResource(R.string.action_reset_startup_audio),
                                onClick = {
                                    vm.updateAppearance { it.copy(splash = it.splash.copy(customAudioUri = null)) }
                                    vm.showBanner(context.getString(R.string.msg_custom_audio_reset))
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
        if (LocalSunaroVisuals.current.ambient == AmbientStyle.AURORA) {
            HairlineDivider()
            ToggleRow(
                label = stringResource(R.string.toggle_intro),
                subtitle = stringResource(R.string.toggle_intro_subtitle),
                checked = config.intro.enabled,
                onCheckedChange = { enabled ->
                    vm.updateAppearance { it.copy(intro = it.intro.copy(enabled = enabled)) }
                }
            )
        }
    }
}
