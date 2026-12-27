// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.appearance

private fun Float.sanitizedIn(min: Float, max: Float, fallback: Float): Float =
    if (isFinite()) coerceIn(min, max) else fallback

/** A theme carries styling, never local documents, launch preferences, or onboarding state. */
internal fun AppearanceConfig.forSharing() = AppearanceConfig(
    activePresetId = activePresetId,
    playMeetOnLaunch = false,
    paletteOverride = paletteOverride,
    background = BackgroundConfig(dim = if (background.dim.isFinite()) background.dim else 0.42f),
    microFx = microFx.validated()
)

internal fun MicroFxConfig.validated() = copy(
    intensity = intensity.sanitizedIn(0.2f, 1.5f, 0.85f),
    glowIntensity = glowIntensity.sanitizedIn(0.25f, 1.6f, 1.0f),
    glowSpeed = glowSpeed.sanitizedIn(0.4f, 2f, 1.0f)
)
