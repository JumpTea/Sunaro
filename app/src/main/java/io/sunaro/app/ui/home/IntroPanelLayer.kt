// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import io.sunaro.app.appearance.IntroPanelConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Process-scoped tracker so the holographic calibration projection runs once on first home entry.
 */
object IntroPlaybackTracker {
    @Volatile
    var playedThisProcess: Boolean = false
}

/**
 * Pure atmospheric optical-glass projection behind [HomeScreen].
 * Materializes gently from the ambient light and dissolves cleanly back into it —
 * never boxed, never pasted-on, never obscures or intercepts user interaction.
 */
@Composable
fun IntroPanelLayer(
    config: IntroPanelConfig,
    modifier: Modifier = Modifier
) {
    val shouldPlay = remember(config.enabled) {
        config.enabled && !IntroPlaybackTracker.playedThisProcess
    }

    val scaleAnim = remember { Animatable(0.95f) }
    val alphaAnim = remember { Animatable(0f) }
    val driftYAnim = remember { Animatable(10f) }

    LaunchedEffect(shouldPlay) {
        if (!shouldPlay) return@LaunchedEffect
        IntroPlaybackTracker.playedThisProcess = true

        // 1. Ethereal light materialization (no harsh mechanical snap!)
        launch {
            scaleAnim.animateTo(1.0f, animationSpec = tween(durationMillis = 820, easing = FastOutSlowInEasing))
        }
        launch {
            driftYAnim.animateTo(0f, animationSpec = tween(durationMillis = 820, easing = FastOutSlowInEasing))
        }
        alphaAnim.animateTo(0.36f, animationSpec = tween(durationMillis = 760, easing = FastOutSlowInEasing))

        // 2. Serene floating hold in background air
        delay(config.holdMs.coerceIn(1000L, 4200L))

        // 3. Organic dissolve back into the ambient glow
        launch {
            scaleAnim.animateTo(1.025f, animationSpec = tween(durationMillis = 850, easing = FastOutSlowInEasing))
        }
        launch {
            driftYAnim.animateTo(-8f, animationSpec = tween(durationMillis = 850, easing = FastOutSlowInEasing))
        }
        alphaAnim.animateTo(0f, animationSpec = tween(durationMillis = 820, easing = FastOutSlowInEasing))
    }

    if (!shouldPlay || alphaAnim.value <= 0.004f) return

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        HoloCalibrationPanel(
            labels = config.labels,
            modifier = Modifier.graphicsLayer {
                scaleX = scaleAnim.value
                scaleY = scaleAnim.value
                translationY = driftYAnim.value
                alpha = alphaAnim.value
            }
        )
    }
}
