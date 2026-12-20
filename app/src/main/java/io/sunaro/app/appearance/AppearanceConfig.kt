// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.appearance

import io.sunaro.app.core.brain.WindSpirit
import io.sunaro.app.core.brain.Ring
import kotlinx.serialization.Serializable

@Serializable
enum class SplashStyle {
    MEET,
    CORONA,
    ORBS,
    SILHOUETTE_NEON,
    MINIMAL_FADE
}

@Serializable
enum class SilhouetteRim {
    PURE_BLACK,
    BLUE_VIOLET_RIM
}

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
data class SplashConfig(
    val enabled: Boolean = true,
    val style: SplashStyle = SplashStyle.MEET,
    val lines: List<String> = OfficialSplashCaptions.CLASSIC_EN,
    val silhouetteHex: String = "#000000",
    val rim: SilhouetteRim = SilhouetteRim.PURE_BLACK,
    val customAssetUri: String? = null,
    val soundEnabled: Boolean = true,
    val soundVolume: Float = 0.36f,
    val customAudioUri: String? = null,
    val durationMs: Long = 5200L,
    val tapToSkip: Boolean = true
) {
    // The short animation keeps the saved soundtrack and captions for the long styles.
    val showCorona: Boolean get() = style == SplashStyle.CORONA && customAssetUri.isNullOrBlank()
    val showOrbs: Boolean get() = style == SplashStyle.ORBS && customAssetUri.isNullOrBlank()
    val showMeet: Boolean get() = style == SplashStyle.MEET && customAssetUri.isNullOrBlank()
}

object OfficialSplashCaptions {
    val CLASSIC_EN: List<String> = listOf("You look lonely.", "I can fix that.")
    val COMPANION_ZH: List<String> = listOf("夜还很长。", "我在这里，陪你。")
}

@Serializable
enum class IntroPanelStyle {
    HOLO_CALIBRATION
}

@Serializable
data class IntroLabels(
    val brand: String = "Sunaro",
    val status: String = "EMANATOR DETECTED",
    val action: String = "[CONNECT]",
    val sequence: List<String> = listOf(
        "SYNC",
        "RESONANCE",
        "WARMTH",
        "LATENCY",
        "EMPATHY"
    )
)

@Serializable
data class IntroPanelConfig(
    val enabled: Boolean = true,
    val style: IntroPanelStyle = IntroPanelStyle.HOLO_CALIBRATION,
    val holdMs: Long = 1600L,
    val labels: IntroLabels = IntroLabels()
)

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
enum class SpiritLook { INK, COLOR, HALO }

@Serializable
enum class SpiritMotion { HOVER, EDGE, ROAM }

@Serializable
data class SpiritStyle(
    val look: SpiritLook = SpiritLook.INK,
    val motion: SpiritMotion = SpiritMotion.HOVER
)

@Serializable
data class AppearanceConfig(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val onboardingCompleted: Boolean = false,
    val activePresetId: String = OfficialPresets.ID_DUSK_DAYLIGHT,
    val customPresets: List<ThemePreset> = emptyList(),
    val paletteOverride: PaletteOverride = PaletteOverride(),
    val splash: SplashConfig = SplashConfig(),
    val intro: IntroPanelConfig = IntroPanelConfig(),
    val background: BackgroundConfig = BackgroundConfig(),
    val microFx: MicroFxConfig = MicroFxConfig(),
    val avatarPickerDiscovered: Boolean = false,
    val ring: Ring? = Ring.CORONA,
    val spirit: WindSpirit = WindSpirit.SOLANO,
    val spiritStyles: Map<WindSpirit, SpiritStyle> = emptyMap()
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 7
    }
}

@Serializable
data class AppearancePackage(
    val schema: Int = AppearanceConfig.CURRENT_SCHEMA_VERSION,
    val presets: List<ThemePreset> = emptyList(),
    val config: AppearanceConfig? = null
)
