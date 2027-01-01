// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.appearance.ThemeMode
import io.sunaro.app.appearance.ThemePalette
import io.sunaro.app.appearance.ThemePreset
import io.sunaro.app.core.brain.Mood

/**
 * One type scale for the whole app. Sans only (system font: Roboto / Google Sans / Noto CJK),
 * slightly tightened tracking on large sizes, generous line height for CJK body copy.
 * No monospace — telemetry-style labels read as "terminal", not as a companion.
 */
private val Base = TextStyle(
    fontFamily = FontFamily.Default,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None
    )
)

private val SunaroTypography = Typography(
    displaySmall = Base.copy(fontWeight = FontWeight.SemiBold, fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-0.6).sp),
    headlineLarge = Base.copy(fontWeight = FontWeight.SemiBold, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.5).sp),
    headlineMedium = Base.copy(fontWeight = FontWeight.SemiBold, fontSize = 26.sp, lineHeight = 32.sp, letterSpacing = (-0.4).sp),
    headlineSmall = Base.copy(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.3).sp),
    titleLarge = Base.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-0.2).sp),
    titleMedium = Base.copy(fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp, letterSpacing = (-0.1).sp),
    titleSmall = Base.copy(fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 20.sp),
    bodyLarge = Base.copy(fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 25.sp),
    bodyMedium = Base.copy(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = Base.copy(fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = Base.copy(fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 18.sp),
    labelMedium = Base.copy(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.1.sp),
    labelSmall = Base.copy(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.2.sp)
)

private val SunaroMaterialShapes = Shapes(
    extraSmall = RoundedCornerShape(SunaroRadius.xs),
    small = RoundedCornerShape(SunaroRadius.sm),
    medium = RoundedCornerShape(SunaroRadius.md),
    large = RoundedCornerShape(SunaroRadius.lg),
    extraLarge = RoundedCornerShape(SunaroRadius.xl)
)

private data class Resolved(
    val palette: ThemePalette,
    val aurora: List<String>,
    val edgeA: String,
    val edgeB: String,
    val moodTints: Map<String, String>,
    val glow: Float
)

private fun resolveVariant(preset: ThemePreset, isDark: Boolean): Resolved {
    val light = preset.light
    return if (!isDark && light != null) {
        Resolved(light.palette, light.aurora, light.edgeA, light.edgeB, light.moodTints, light.glow)
    } else {
        Resolved(preset.palette, preset.aurora, preset.edgeA, preset.edgeB, preset.moodTints, preset.glow)
    }
}

private fun contentOn(color: Color): Color =
    if (color.luminance() > 0.45f) Color(0xFF141317) else Color(0xFFF7F5F2)

/** Fills every M3 role (containers included) from a Sunaro palette, so stock components never fall back to baseline purple. */
private fun schemeFrom(p: ThemePalette, isDark: Boolean): ColorScheme {
    val bg = hexColor(p.background)
    val surface = hexColor(p.surface)
    val surfaceVariant = hexColor(p.surfaceVariant)
    val primary = hexColor(p.primary)
    val secondary = hexColor(p.secondary)
    val tertiary = hexColor(p.accent)
    val onBg = hexColor(p.onBackground)
    val onSurface = hexColor(p.onSurface)
    val muted = hexColor(p.muted)
    val outline = hexColor(p.outline)
    val error = hexColor(p.error)
    fun tone(f: Float) = lerp(bg, onBg, f)
    fun container(c: Color) = lerp(surface, c, if (isDark) 0.24f else 0.16f)
    val base = if (isDark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = primary,
        onPrimary = contentOn(primary),
        primaryContainer = container(primary),
        onPrimaryContainer = onSurface,
        secondary = secondary,
        onSecondary = contentOn(secondary),
        secondaryContainer = container(secondary),
        onSecondaryContainer = onSurface,
        tertiary = tertiary,
        onTertiary = contentOn(tertiary),
        tertiaryContainer = container(tertiary),
        onTertiaryContainer = onSurface,
        background = bg,
        onBackground = onBg,
        surface = surface,
        onSurface = onSurface,
        surfaceVariant = surfaceVariant,
        onSurfaceVariant = muted,
        surfaceTint = Color.Transparent,
        inverseSurface = onBg,
        inverseOnSurface = bg,
        inversePrimary = primary,
        outline = outline,
        outlineVariant = lerp(outline, bg, 0.4f),
        error = error,
        onError = contentOn(error),
        errorContainer = container(error),
        onErrorContainer = onSurface,
        scrim = Color.Black,
        surfaceBright = if (isDark) tone(0.12f) else surface,
        surfaceDim = if (isDark) bg else tone(0.06f),
        surfaceContainerLowest = if (isDark) tone(0.01f) else surface,
        surfaceContainerLow = if (isDark) tone(0.04f) else tone(0.02f),
        surfaceContainer = if (isDark) surface else tone(0.04f),
        surfaceContainerHigh = if (isDark) tone(0.09f) else tone(0.06f),
        surfaceContainerHighest = if (isDark) surfaceVariant else surfaceVariant
    )
}

private fun materialsFrom(scheme: ColorScheme, isDark: Boolean): SunaroMaterials {
    val ink = if (isDark) lerp(scheme.onBackground, Color.White, 0.3f) else lerp(scheme.onBackground, Color.Black, 0.2f)
    return if (isDark) {
        SunaroMaterials(
            chrome = Color.White.copy(alpha = 0.06f),
            glass = lerp(scheme.surface, scheme.surfaceVariant, 0.55f).copy(alpha = 0.62f),
            hairline = Color.White.copy(alpha = 0.07f),
            specular = Color.White.copy(alpha = 0.14f),
            shadow = Color.Black.copy(alpha = 0.35f),
            userBubble = scheme.surfaceVariant,
            card = lerp(scheme.background, scheme.surfaceVariant, 0.55f),
            ink = ink,
            onInk = scheme.background
        )
    } else {
        SunaroMaterials(
            chrome = Color.Black.copy(alpha = 0.045f),
            glass = Color.White.copy(alpha = 0.94f),
            hairline = Color.Black.copy(alpha = 0.07f),
            specular = Color.Transparent,
            shadow = Color(0xFF3C2814).copy(alpha = 0.16f),
            userBubble = scheme.surfaceVariant,
            card = Color.White,
            ink = ink,
            onInk = Color.White
        )
    }
}

internal fun sunaroColorScheme(
    context: android.content.Context,
    preset: ThemePreset,
    config: AppearanceConfig,
    isDark: Boolean
): ColorScheme {
    val v = resolveVariant(preset, isDark)
    val p = if (!isDark && preset.light != null) {
        // Accent overrides follow the user into the light variant; background overrides stay dark-only.
        val ov = config.paletteOverride
        v.palette.copy(
            primary = ov.primary ?: v.palette.primary,
            accent = ov.accent ?: v.palette.accent
        )
    } else {
        v.palette
    }
    val useDynamic = preset.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    return if (useDynamic) {
        val base = if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        val ov = config.paletteOverride
        base.copy(
            primary = ov.primary?.let { hexColor(it) } ?: base.primary,
            tertiary = ov.accent?.let { hexColor(it) } ?: base.tertiary,
            background = ov.background?.let { hexColor(it) } ?: base.background,
            surfaceTint = Color.Transparent
        )
    } else {
        schemeFrom(p, isDark)
    }
}

@Composable
fun SunaroTheme(
    preset: ThemePreset,
    config: AppearanceConfig,
    onSystemBars: (isDark: Boolean) -> Unit,
    forceDarkSystemBars: Boolean = false,
    chatLabel: String = "",
    defaultAi: io.sunaro.app.core.brain.ModelIdentity = io.sunaro.app.core.brain.ModelIdentity(),
    persona: io.sunaro.app.core.brain.HomePersona = io.sunaro.app.core.brain.HomePersona.DEFAULT,
    hapticsEnabled: Boolean = false,
    portraits: Map<io.sunaro.app.core.brain.HomePersona, android.graphics.Bitmap> = emptyMap(),
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val isDark = when (preset.mode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> systemDark
    }
    val effectiveDarkBars = isDark || forceDarkSystemBars

    LaunchedEffect(effectiveDarkBars) {
        onSystemBars(effectiveDarkBars)
    }

    val context = LocalContext.current
    val v = resolveVariant(preset, isDark)
    val p = v.palette
    val useDynamic = preset.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val colorScheme = sunaroColorScheme(context, preset, config, isDark)

    val moodTints = Mood.entries.associateWith { mood ->
        val baseHex = v.moodTints[mood.key] ?: config.paletteOverride.accent ?: p.accent
        val presetTint = hexColor(baseHex)
        if (useDynamic) {
            val anchor = if (mood == Mood.WARM || mood == Mood.PLAYFUL) {
                colorScheme.tertiary
            } else {
                colorScheme.primary
            }
            lerp(presetTint, anchor, 0.45f)
        } else {
            presetTint
        }
    }

    val visuals = SunaroVisuals(
        isDark = isDark,
        aurora = if (useDynamic) {
            listOf(colorScheme.primary, colorScheme.secondary, colorScheme.tertiary)
        } else {
            v.aurora.map { hexColor(it) }.ifEmpty { listOf(colorScheme.primary, colorScheme.tertiary) }
        },
        edgeA = if (useDynamic) colorScheme.primary else hexColor(v.edgeA),
        edgeB = if (useDynamic) colorScheme.tertiary else hexColor(v.edgeB),
        telemetry = if (useDynamic) colorScheme.primary else hexColor(p.telemetry),
        muted = if (useDynamic) colorScheme.onSurfaceVariant else hexColor(p.muted),
        comfortTint = if (useDynamic) colorScheme.secondary else hexColor(p.comfortTint),
        moodTints = moodTints,
        shapes = SunaroShapes(
            capsule = RoundedCornerShape(preset.shape.capsuleDp.coerceAtMost(999).dp),
            card = RoundedCornerShape(preset.shape.cardDp.dp),
            input = RoundedCornerShape(preset.shape.inputDp.dp)
        ),
        blur = preset.blurDp.dp,
        glow = v.glow,
        microFx = config.microFx,
        persona = persona,
        portraits = portraits,
        chatLabel = chatLabel.ifBlank { "AI" },
        defaultAi = defaultAi,
        warmInk = preset.id == io.sunaro.app.appearance.OfficialPresets.ID_INK,
        ambient = preset.ambient,
        materials = materialsFrom(colorScheme, isDark)
    )

    CompositionLocalProvider(
        LocalSunaroVisuals provides visuals,
        LocalActionHaptics provides (if (hapticsEnabled) androidx.compose.runtime.remember { ActionHapticGate() } else null),
        LocalContentColor provides colorScheme.onBackground
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = SunaroTypography,
            shapes = SunaroMaterialShapes,
            content = content
        )
    }
}
