// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.appearance

private fun List<String>.officialCaptions() =
    this == OfficialSplashCaptions.CLASSIC_EN || this == OfficialSplashCaptions.COMPANION_ZH

private fun Float.sanitizedIn(min: Float, max: Float, fallback: Float): Float =
    if (isFinite()) coerceIn(min, max) else fallback

/** A theme carries styling, never local documents, edited captions, or onboarding state. */
internal fun AppearanceConfig.forSharing() = AppearanceConfig(
    activePresetId = activePresetId,
    paletteOverride = paletteOverride,
    splash = splash.copy(
        customAssetUri = null,
        customAudioUri = null,
        lines = splash.lines.takeIf { it.officialCaptions() } ?: OfficialSplashCaptions.CLASSIC_EN,
        soundVolume = splash.soundVolume.sanitizedIn(0f, 1f, 0.36f),
        durationMs = splash.durationMs.coerceIn(1_800L, 9_000L)
    ),
    intro = intro.copy(
        labels = IntroLabels(),
        holdMs = intro.holdMs.coerceIn(0L, 60_000L)
    ),
    background = BackgroundConfig(dim = if (background.dim.isFinite()) background.dim else 0.42f),
    microFx = microFx.validated()
)

/** Older exports may contain local paths. Never open these or overwrite the recipient's choices. */
internal fun SplashConfig.withLocalAssets(local: SplashConfig) = copy(
    customAssetUri = local.customAssetUri,
    customAudioUri = local.customAudioUri,
    soundEnabled = if (local.customAudioUri == null) soundEnabled else local.soundEnabled,
    soundVolume = if (local.customAudioUri == null) soundVolume.sanitizedIn(0f, 1f, 0.36f) else local.soundVolume,
    lines = if (local.lines.officialCaptions() && lines.officialCaptions()) lines else local.lines,
    silhouetteHex = silhouetteHex.takeIf { ColorMath.isValidHex(it) } ?: local.silhouetteHex,
    durationMs = durationMs.coerceIn(1_800L, 9_000L)
)

internal fun MicroFxConfig.validated() = copy(
    intensity = intensity.sanitizedIn(0.2f, 1.5f, 0.85f),
    glowIntensity = glowIntensity.sanitizedIn(0.25f, 1.6f, 1.0f),
    glowSpeed = glowSpeed.sanitizedIn(0.4f, 2f, 1.0f)
)
