// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.appearance

import kotlinx.serialization.Serializable

@Serializable
enum class GlowPosition {
    AUTO,
    TOP,
    BOTTOM;

    fun atBottom(isDark: Boolean, ambient: AmbientStyle): Boolean = when (this) {
        AUTO -> isDark || ambient == AmbientStyle.AURORA
        TOP -> false
        BOTTOM -> true
    }
}

@Serializable
enum class BackgroundKind {
    AMBIENT,
    SOLID,
    LOCAL_IMAGE,
    LOCAL_ANIMATED,
    LOCAL_ANIMATED_RESERVED
}

@Serializable
data class BackgroundConfig(
    val kind: BackgroundKind = BackgroundKind.AMBIENT,
    val imageUri: String? = null,
    val dim: Float = 0.42f
)

@Serializable
data class MicroFxConfig(
    val scanlines: Boolean = false,
    val chromaticEdge: Boolean = false,
    val breathingGlow: Boolean = true,
    val morphLoader: Boolean = true,
    val intensity: Float = 0.85f,
    val glowIntensity: Float = 1.0f,
    val glowSpeed: Float = 1.0f,
    val glowPosition: GlowPosition = GlowPosition.AUTO
)

@Serializable
data class PaletteOverride(
    val primary: String? = null,
    val accent: String? = null,
    val background: String? = null
)

@Serializable
data class AppearanceConfig(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val onboardingCompleted: Boolean = false,
    val activePresetId: String = OfficialPresets.ID_INK,
    val customPresets: List<ThemePreset> = emptyList(),
    val paletteOverride: PaletteOverride = PaletteOverride(),
    val background: BackgroundConfig = BackgroundConfig(),
    val microFx: MicroFxConfig = MicroFxConfig(),
    val avatarPickerDiscovered: Boolean = false,
    val playMeetOnLaunch: Boolean = true,
    val meetHintShown: Boolean = false,
    // Saturates at two. The second launcher visit is the only one eligible for the home tip.
    val meetLaunchCount: Int = 0
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 8
    }
}

@Serializable
data class AppearancePackage(
    val schema: Int = AppearanceConfig.CURRENT_SCHEMA_VERSION,
    val presets: List<ThemePreset> = emptyList(),
    val config: AppearanceConfig? = null
)
