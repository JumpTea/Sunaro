// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.appearance.AmbientStyle
import io.sunaro.app.appearance.BackgroundConfig
import io.sunaro.app.appearance.BackgroundKind
import io.sunaro.app.core.brain.Mood
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun AmbientBackground(
    background: BackgroundConfig,
    mood: Mood,
    modifier: Modifier = Modifier
) {
    val baseColor = MaterialTheme.colorScheme.background

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(baseColor)
    ) {
        when (background.kind) {
            BackgroundKind.SOLID -> Unit
            BackgroundKind.LOCAL_IMAGE -> {
                val uri = background.imageUri
                if (!uri.isNullOrBlank()) {
                    LocalImageBackground(uriString = uri, dim = background.dim)
                } else {
                    ActiveAmbientLight(mood = mood)
                }
            }
            BackgroundKind.LOCAL_ANIMATED, BackgroundKind.LOCAL_ANIMATED_RESERVED -> {
                val uri = background.imageUri
                if (!uri.isNullOrBlank()) {
                    LocalAnimatedBackground(uriString = uri, dim = background.dim)
                } else {
                    ActiveAmbientLight(mood = mood)
                }
            }
            BackgroundKind.AMBIENT -> {
                ActiveAmbientLight(mood = mood)
            }
        }
    }
}

@Composable
private fun ActiveAmbientLight(mood: Mood) {
    val style = LocalSunaroVisuals.current
    when (style.ambient) {
        AmbientStyle.SOFT_ORB -> SoftOrbGlow(mood = mood)
        AmbientStyle.AURORA -> GeminiBreathingAurora(mood = mood)
    }
    if (!style.nativeMode && style.hasParticles && style.microFx.breathingGlow) {
        ParticleSpirit(Modifier.fillMaxSize(), style.spirit, mood, ambient = true)
    }
}

/**
 * Dusk / Daylight signature light:
 * - Dark (Dusk): one low-saturation warm-peach orb breathing gently behind the composer,
 *   paired with a quiet lavender counterbalance, tinting subtly with Sunaro's mood.
 * - Light (Daylight): a paper-soft morning sunbeam wash at the top edge.
 */
@Composable
internal fun SoftOrbGlow(mood: Mood) {
    val visuals = LocalSunaroVisuals.current
    val fx = visuals.microFx
    val primaryGlow = visuals.aurora.getOrElse(0) { MaterialTheme.colorScheme.primary }
    val secondaryGlow = visuals.aurora.getOrElse(1) { visuals.edgeA }
    val orbCore by animateColorAsState(
        targetValue = if (mood == Mood.CALM) primaryGlow else lerp(primaryGlow, visuals.moodColor(mood), 0.87f),
        animationSpec = tween(durationMillis = 1100),
        label = "soft_orb_mood"
    )

    val speed = fx.glowSpeed.coerceIn(0.4f, 2.0f)
    val driftMs = (11000f / speed).toInt().coerceIn(4000, 24000)
    val breatheMs = (5400f / speed).toInt().coerceIn(2200, 12000)
    val speedBucket = (speed * 10f).toInt()
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val animate = fx.breathingGlow && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)

    key(speedBucket, animate) {
        val (phaseState, breatheState) = rememberAmbientAnimStates(
            animate = animate,
            driftMs = driftMs,
            breatheMs = breatheMs,
            idleBreathe = 0.94f,
            minBreathe = 0.88f,
            labelPrefix = "soft_orb"
        )

        val userIntensity = fx.glowIntensity.coerceIn(0.2f, 1.6f)

        if (!visuals.isDark) {
            // Daylight (A): fresh warm-peach sunrise wash at top or bottom edge
            val isBottom = fx.glowPosition.atBottom(visuals.isDark, visuals.ambient)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val phase = phaseState.value
                val pulse = if (fx.breathingGlow) breatheState.value else 0.94f
                val alpha = (0.56f * userIntensity * pulse).coerceIn(0.20f, 0.72f)
                val w = size.width
                val h = size.height
                val cx = w * (0.50f + 0.03f * sin(phase))
                val cy = if (isBottom) h else 0f
                val rx = w * (0.90f + 0.03f * pulse)
                val ry = h * (0.40f + 0.02f * pulse)
                scale(scaleX = 1f, scaleY = ry / rx, pivot = Offset(cx, cy)) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.0f to orbCore.copy(alpha = alpha),
                            0.45f to orbCore.copy(alpha = alpha * 0.45f),
                            0.72f to Color.Transparent,
                            1.0f to Color.Transparent,
                            center = Offset(cx, cy),
                            radius = rx
                        ),
                        radius = rx,
                        center = Offset(cx, cy)
                    )
                }
            }
        } else {
            // Dusk (B): luminous warm peach (0.44) + lavender (0.30) elliptical glow behind composer
            val isBottom = fx.glowPosition.atBottom(visuals.isDark, visuals.ambient)

            Canvas(modifier = Modifier.fillMaxSize()) {
                val phase = phaseState.value
                val pulse = if (fx.breathingGlow) breatheState.value else 0.94f
                val primaryAlpha = (0.46f * userIntensity * pulse).coerceIn(0.20f, 0.65f)
                val secondaryAlpha = (0.32f * userIntensity * pulse).coerceIn(0.12f, 0.48f)
                val w = size.width
                val h = size.height

                // 1. Warm peach primary orb at (50%, 104%) — 72% w × 34% h
                val p1x = w * (0.50f + 0.04f * cos(phase))
                val p1y = if (isBottom) h * 1.04f else -h * 0.04f
                val r1x = w * (0.72f + 0.03f * pulse)
                val r1y = h * (0.34f + 0.02f * pulse)
                scale(scaleX = 1f, scaleY = r1y / r1x, pivot = Offset(p1x, p1y)) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.0f to orbCore.copy(alpha = primaryAlpha),
                            0.42f to orbCore.copy(alpha = primaryAlpha * 0.42f),
                            0.74f to Color.Transparent,
                            1.0f to Color.Transparent,
                            center = Offset(p1x, p1y),
                            radius = r1x
                        ),
                        radius = r1x,
                        center = Offset(p1x, p1y)
                    )
                }

                // 2. Soft lavender counterbalance at (20%, 100%) — 62% w × 30% h
                val p2x = w * (0.20f - 0.03f * sin(phase))
                val p2y = if (isBottom) h * 1.00f else 0f
                val r2x = w * 0.62f
                val r2y = h * 0.30f
                scale(scaleX = 1f, scaleY = r2y / r2x, pivot = Offset(p2x, p2y)) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.0f to secondaryGlow.copy(alpha = secondaryAlpha),
                            0.42f to secondaryGlow.copy(alpha = secondaryAlpha * 0.38f),
                            0.72f to Color.Transparent,
                            1.0f to Color.Transparent,
                            center = Offset(p2x, p2y),
                            radius = r2x
                        ),
                        radius = r2x,
                        center = Offset(p2x, p2y)
                    )
                }
            }
        }
    }
}

/**
 * Original multi-color luminous breathing aurora (kept for Holo Rain, Midnight Amber, etc.).
 */
@Composable
private fun GeminiBreathingAurora(mood: Mood) {
    val visuals = LocalSunaroVisuals.current
    val fx = visuals.microFx
    val aurora = visuals.aurora
    val c0 = aurora.getOrElse(0) { MaterialTheme.colorScheme.primary }
    val c1 by animateColorAsState(
        targetValue = visuals.moodColor(mood),
        animationSpec = tween(durationMillis = 900),
        label = "aurora_mood_tint"
    )
    val c2 = aurora.getOrElse(1) { visuals.edgeA }
    val c3 = aurora.lastOrNull() ?: visuals.edgeB
    val warmAccent = visuals.comfortTint

    val speed = fx.glowSpeed.coerceIn(0.4f, 2.0f)
    val driftMs = (7600f / speed).toInt().coerceIn(2400, 18000)
    val breatheMs = (3600f / speed).toInt().coerceIn(1200, 9000)

    val speedBucket = (speed * 10f).toInt()
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val animate = fx.breathingGlow && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)

    key(speedBucket, animate) {
        val (phaseState, breatheState) = rememberAmbientAnimStates(
            animate = animate,
            driftMs = driftMs,
            breatheMs = breatheMs,
            idleBreathe = 0.8f,
            minBreathe = 0.62f,
            labelPrefix = "aurora"
        )

        val userIntensity = fx.glowIntensity.coerceIn(0.2f, 1.6f)
        val darkScale = if (visuals.isDark) 1.0f else 0.72f
        val isBottom = fx.glowPosition.atBottom(visuals.isDark, visuals.ambient)

        Canvas(modifier = Modifier.fillMaxSize()) {
            val phase = phaseState.value
            val breathe = breatheState.value
            val baseStrength = if (fx.breathingGlow) {
                (0.46f * visuals.glow * userIntensity * breathe * darkScale).coerceIn(0.08f, 0.82f)
            } else {
                (0.24f * visuals.glow * userIntensity * darkScale).coerceIn(0.05f, 0.45f)
            }
            val w = size.width
            val h = size.height
            val anchorY = if (isBottom) h * 0.96f else h * 0.04f
            val dir = if (isBottom) -1f else 1f

            val tideHeight = h * (0.34f + 0.06f * breathe)
            val tideTop = if (isBottom) h - tideHeight else 0f
            val tideColors = if (isBottom) {
                listOf(
                    Color.Transparent,
                    c0.copy(alpha = baseStrength * 0.24f),
                    c2.copy(alpha = baseStrength * 0.48f),
                    c1.copy(alpha = baseStrength * 0.68f)
                )
            } else {
                listOf(
                    c1.copy(alpha = baseStrength * 0.68f),
                    c2.copy(alpha = baseStrength * 0.48f),
                    c0.copy(alpha = baseStrength * 0.24f),
                    Color.Transparent
                )
            }
            drawRect(
                brush = Brush.verticalGradient(
                    colors = tideColors,
                    startY = tideTop,
                    endY = tideTop + tideHeight
                ),
                topLeft = Offset(0f, tideTop),
                size = Size(w, tideHeight)
            )

            val p1 = Offset(
                x = w * (0.22f + 0.20f * cos(phase)),
                y = anchorY + dir * h * (0.06f + 0.03f * sin(phase))
            )
            val r1 = w * (0.82f + 0.10f * breathe)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        c2.copy(alpha = baseStrength * 0.85f),
                        c0.copy(alpha = baseStrength * 0.36f),
                        Color.Transparent
                    ),
                    center = p1,
                    radius = r1
                ),
                radius = r1,
                center = p1
            )

            val p2 = Offset(
                x = w * (0.78f - 0.18f * sin(phase * 0.9f)),
                y = anchorY + dir * h * (0.09f + 0.03f * cos(phase))
            )
            val r2 = w * (0.76f + 0.08f * (1f - breathe))
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        c3.copy(alpha = baseStrength * 0.78f),
                        c1.copy(alpha = baseStrength * 0.32f),
                        Color.Transparent
                    ),
                    center = p2,
                    radius = r2
                ),
                radius = r2,
                center = p2
            )

            val p3 = Offset(
                x = w * (0.50f + 0.15f * sin(phase + 1.4f)),
                y = anchorY + dir * h * (0.02f + 0.02f * breathe)
            )
            val r3 = w * 0.58f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        warmAccent.copy(alpha = baseStrength * 0.42f),
                        Color.Transparent
                    ),
                    center = p3,
                    radius = r3
                ),
                radius = r3,
                center = p3
            )
        }
    }
}

@Composable
private fun rememberAmbientAnimStates(
    animate: Boolean,
    driftMs: Int,
    breatheMs: Int,
    idleBreathe: Float,
    minBreathe: Float,
    labelPrefix: String
): Pair<State<Float>, State<Float>> {
    if (!animate) {
        return remember { mutableFloatStateOf(0f) } to remember(idleBreathe) { mutableFloatStateOf(idleBreathe) }
    }
    val transition = rememberInfiniteTransition(label = labelPrefix)
    val phaseState = transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = driftMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "${labelPrefix}_phase"
    )
    val breatheState = transition.animateFloat(
        initialValue = minBreathe,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = breatheMs, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "${labelPrefix}_breathe"
    )
    return phaseState to breatheState
}
