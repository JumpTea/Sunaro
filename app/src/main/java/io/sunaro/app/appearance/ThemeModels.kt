// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.appearance

import kotlinx.serialization.Serializable

@Serializable
enum class ThemeMode {
    DARK,
    LIGHT,
    SYSTEM
}

@Serializable
data class ThemePalette(
    val background: String,
    val surface: String,
    val surfaceVariant: String,
    val primary: String,
    val secondary: String,
    val accent: String,
    val onBackground: String,
    val onSurface: String,
    val muted: String,
    val outline: String,
    val telemetry: String,
    val error: String,
    val comfortTint: String
)

@Serializable
data class ShapeSpec(
    val capsuleDp: Int = 24,
    val cardDp: Int = 20,
    val inputDp: Int = 28
)

/**
 * How the Home ambient light is rendered.
 * - [SOFT_ORB]: a single low-saturation glow that breathes behind the composer (Dusk / Daylight).
 * - [AURORA]: the original multi-plume chromatic tide (Holo Rain, Midnight Amber...).
 */
@Serializable
enum class AmbientStyle {
    SOFT_ORB,
    AURORA
}

/**
 * Optional light-mode counterpart of a preset. When the preset runs in [ThemeMode.SYSTEM]
 * and the system is in light mode, these values replace the base (dark) ones.
 */
@Serializable
data class ThemeVariant(
    val palette: ThemePalette,
    val aurora: List<String>,
    val edgeA: String,
    val edgeB: String,
    val moodTints: Map<String, String>,
    val glow: Float = 0.6f
)

@Serializable
data class ThemePreset(
    val id: String,
    val name: String,
    val official: Boolean = false,
    val mode: ThemeMode = ThemeMode.DARK,
    val dynamicColor: Boolean = false,
    val palette: ThemePalette,
    val aurora: List<String>,
    val edgeA: String,
    val edgeB: String,
    val moodTints: Map<String, String>,
    val shape: ShapeSpec = ShapeSpec(),
    val blurDp: Int = 18,
    val glow: Float = 0.85f,
    val ambient: AmbientStyle = AmbientStyle.AURORA,
    val light: ThemeVariant? = null
)
