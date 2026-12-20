// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.sunaro.app.appearance.AmbientStyle
import io.sunaro.app.appearance.ColorMath
import io.sunaro.app.appearance.MicroFxConfig
import io.sunaro.app.core.brain.Mood
import io.sunaro.app.core.brain.WindSpirit
import io.sunaro.app.appearance.SpiritStyle
import io.sunaro.app.appearance.SpiritLook
import io.sunaro.app.appearance.SpiritMotion

@Immutable
data class SunaroShapes(
    val capsule: RoundedCornerShape,
    val card: RoundedCornerShape,
    val input: RoundedCornerShape
)

/**
 * Shared material tokens derived from the active palette. Every surface in the app should
 * pick from these instead of ad-hoc `surfaceVariant.copy(alpha = …)` values, so that light
 * and dark feel like one product.
 */
@Immutable
data class SunaroMaterials(
    /** Quiet circular icon-button fill (6% ink on dark, 4.5% on light). */
    val chrome: Color,
    /** Floating composer / glass capsule fill. */
    val glass: Color,
    /** 0.5dp optical hairline used to separate layers. */
    val hairline: Color,
    /** Top specular highlight on glass (dark mode only, transparent on light). */
    val specular: Color,
    /** Soft drop shadow for floating elements (light mode only). */
    val shadow: Color,
    /** User message bubble fill. */
    val userBubble: Color,
    /** Raised card / sheet fill. */
    val card: Color,
    /** Neutral primary action (ink): near-white on dark, near-black on light. */
    val ink: Color,
    /** Content color on top of [ink]. */
    val onInk: Color
)

@Immutable
data class SunaroVisuals(
    val isDark: Boolean,
    val aurora: List<Color>,
    val edgeA: Color,
    val edgeB: Color,
    val telemetry: Color,
    val muted: Color,
    val comfortTint: Color,
    val moodTints: Map<Mood, Color>,
    val shapes: SunaroShapes,
    val blur: Dp,
    val glow: Float,
    val microFx: MicroFxConfig,
    val ambient: AmbientStyle = AmbientStyle.SOFT_ORB,
    val growth: io.sunaro.app.core.brain.SpiritGrowth = io.sunaro.app.core.brain.SpiritGrowth(),
    val ring: io.sunaro.app.core.brain.Ring? = io.sunaro.app.core.brain.Ring.CORONA,
    val spirit: io.sunaro.app.core.brain.WindSpirit = io.sunaro.app.core.brain.WindSpirit.SOLANO,
    val persona: io.sunaro.app.core.brain.HomePersona = io.sunaro.app.core.brain.HomePersona.SOLANO,
    val companionName: String = io.sunaro.app.core.brain.CompanionName.DEFAULT,
    val spiritStyles: Map<WindSpirit, SpiritStyle> = emptyMap(),
    val portraits: Map<io.sunaro.app.core.brain.HomePersona, android.graphics.Bitmap> = emptyMap(),
    val materials: SunaroMaterials
) {
    fun lookOf(who: WindSpirit = spirit) = spiritStyles[who]?.look ?: SpiritLook.INK
    val personalized get() = persona != io.sunaro.app.core.brain.HomePersona.SOLANO || persona in portraits
    val hasParticles get() = !personalized && ring == null
    val nativeMode get() = persona == io.sunaro.app.core.brain.HomePersona.NATIVE
    val formName get() = if (personalized) companionName else ring?.displayName ?: spirit.displayName
    val spiritMotion get() = if (hasParticles && microFx.breathingGlow)
        spiritStyles[spirit]?.motion ?: SpiritMotion.HOVER else SpiritMotion.HOVER

    fun moodColor(mood: Mood): Color = moodTints[mood] ?: edgeA
}

/** Corner radius scale. Use these instead of literal dp values. */
object SunaroRadius {
    val xs: Dp = 8.dp
    val sm: Dp = 12.dp
    val md: Dp = 16.dp
    val lg: Dp = 22.dp
    val xl: Dp = 28.dp
    val pill: Dp = 999.dp

    val Xs = RoundedCornerShape(xs)
    val Sm = RoundedCornerShape(sm)
    val Md = RoundedCornerShape(md)
    val Lg = RoundedCornerShape(lg)
    val Xl = RoundedCornerShape(xl)
    val Pill = RoundedCornerShape(50)
}

/** 4dp spacing grid. */
object SunaroSpace {
    val xxs: Dp = 2.dp
    val xs: Dp = 4.dp
    val sm: Dp = 8.dp
    val md: Dp = 12.dp
    val lg: Dp = 16.dp
    val xl: Dp = 20.dp
    val xxl: Dp = 24.dp
    val xxxl: Dp = 32.dp

    /** Standard horizontal page gutter. */
    val gutter: Dp = 20.dp
}

object SunaroMotion {
    /** Material 3 emphasized easing — fast out, long settle (Apple-like "ease out"). */
    val Emphasized: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val EmphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val EmphasizedAccelerate: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
    val Standard: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    const val FAST = 150
    const val MEDIUM = 280
    const val SLOW = 450

    fun <T> fast(): TweenSpec<T> = tween(FAST, easing = Standard)
    fun <T> medium(): TweenSpec<T> = tween(MEDIUM, easing = Emphasized)
    fun <T> slow(): TweenSpec<T> = tween(SLOW, easing = Emphasized)
    fun <T> enter(): TweenSpec<T> = tween(MEDIUM, easing = EmphasizedDecelerate)
    fun <T> exit(): TweenSpec<T> = tween(FAST + 50, easing = EmphasizedAccelerate)

    /** Layout & position changes. */
    fun <T> expressiveSpring() = spring<T>(
        dampingRatio = 0.8f,
        stiffness = Spring.StiffnessMediumLow
    )

    /** Press feedback — quick and slightly springy. */
    fun <T> tactileSpring() = spring<T>(
        dampingRatio = 0.7f,
        stiffness = Spring.StiffnessMedium
    )

    /** Large surfaces (sheets, overlays) — no bounce. */
    fun <T> gentleSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessLow
    )
}

fun hexColor(hex: String, fallback: Long = 0xFF000000L): Color {
    return Color(ColorMath.parseHex(hex, fallback))
}

val LocalSunaroVisuals = staticCompositionLocalOf<SunaroVisuals> {
    error("LocalSunaroVisuals must be provided by SunaroTheme")
}
