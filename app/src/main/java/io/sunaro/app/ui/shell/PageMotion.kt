// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import android.animation.ValueAnimator
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/** Observe the same duration scale as the Compose animations on this screen. */
@Composable
internal fun rememberReduceMotion(): Boolean {
    val scale = rememberCoroutineScope().coroutineContext[MotionDurationScale]
    val platformDisabled = when {
        Build.VERSION.SDK_INT >= 33 -> platformAnimationsOff()
        scale == null -> !ValueAnimator.areAnimatorsEnabled()
        else -> false
    }
    return platformDisabled || scale?.scaleFactor == 0f
}

// Android may deliver the settings notification before ValueAnimator has adopted its new
// value. Observe the animator itself so a stale zero cannot leave a live screen frozen.
@RequiresApi(33)
@Composable
private fun platformAnimationsOff(): Boolean {
    var disabled by remember { mutableStateOf(!ValueAnimator.areAnimatorsEnabled()) }
    DisposableEffect(Unit) {
        val listener = ValueAnimator.DurationScaleChangeListener { disabled = it == 0f }
        ValueAnimator.registerDurationScaleChangeListener(listener)
        disabled = !ValueAnimator.areAnimatorsEnabled()
        onDispose { ValueAnimator.unregisterDurationScaleChangeListener(listener) }
    }
    return disabled
}

/** Touch events write a layer property synchronously. Only settling needs an animation job. */
internal class DragProgress(private val scope: CoroutineScope) {
    private var settling: Job? = null
    var value by mutableFloatStateOf(0f)
        private set

    fun grab() {
        settling?.cancel()
        settling = null
    }
    fun move(position: Float) {
        value = if (position.isFinite()) position.coerceIn(0f, 1f) else 0f
    }
    fun settle(target: Float, velocity: Float = 0f) {
        grab()
        val goal = if (target.isFinite()) target.coerceIn(0f, 1f) else 0f
        if (goal == value) return
        settling = scope.launch {
            val reduced = coroutineContext[MotionDurationScale]?.scaleFactor == 0f ||
                !ValueAnimator.areAnimatorsEnabled()
            if (reduced) {
                move(goal)
                return@launch
            }
            // Limit release speed to the monotonic range of a critically damped spring.
            val stiffness = 480f
            val limit = ((goal - value) * sqrt(stiffness)).coerceIn(-5f, 5f)
            val speed = if (velocity.isFinite()) velocity.coerceIn(minOf(0f, limit), maxOf(0f, limit)) else 0f
            animate(value, goal, speed,
                animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = stiffness, visibilityThreshold = .0005f)) { x, _ ->
                move(x)
            }
            move(goal)
        }
    }
}

/** Only the current page can handle Back during a transition. */
internal val LocalPageActive = compositionLocalOf { true }

/** Inline home content, available only after the previous page has fully left the screen. */
internal val LocalHomeNotice = compositionLocalOf<(@Composable () -> Unit)?> { null }

/** Static, opaque theme backdrop so a dragged page never uncovers pure black. */
@Composable
private fun HomeBackdrop(modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.02f
    val base = if (dark) lerp(scheme.background, scheme.surfaceVariant, .85f) else scheme.background
    val floor = if (base.luminance() < .01f) lerp(base, scheme.onBackground, .24f) else base
    val top = lerp(floor, scheme.primary, if (dark) .22f else .10f)
    val middle = lerp(floor, scheme.surface, if (dark) .35f else .04f)
    val bottom = lerp(floor, scheme.secondary, if (dark) .18f else .08f)
    Box(modifier.background(Brush.verticalGradient(listOf(top, middle, bottom).map { it.copy(alpha = 1f) })))
}

/** Keep the lower plane opaque even between two rapidly interrupted transitions. */
@Composable
internal fun PageDeck(
    phase: ShellPhase,
    tools: Boolean,
    homeNotice: (@Composable () -> Unit)? = null,
    islandVisible: Boolean = false,
    content: @Composable (ShellPhase, Boolean) -> Unit
) {
    val destination = phase to (tools && phase == ShellPhase.HOME)
    val featureState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    LaunchedEffect(tools) { if (!tools) featureState.removeState("features") }
    val transition = updateTransition(destination, label = "shell")
    val reduceMotion = rememberReduceMotion()
    Box(Modifier.fillMaxSize().clipToBounds()) {
        HomeBackdrop(Modifier.fillMaxSize())
        transition.AnimatedContent(
            // Keep header controls usable underneath the compact pill, including on narrow phones.
            modifier = Modifier.fillMaxSize().then(if (islandVisible) Modifier.padding(top = 48.dp) else Modifier),
            transitionSpec = {
                val tabs = setOf(ShellPhase.HOME, ShellPhase.LETTERS)
                val transform = when {
                    reduceMotion -> EnterTransition.None togetherWith ExitTransition.None
                    initialState.first in tabs && targetState.first in tabs ->
                        fadeIn(tween(150)) togetherWith fadeOut(tween(100))
                    initialState.first == ShellPhase.ONBOARDING ->
                        fadeIn(tween(220)) togetherWith fadeOut(tween(180))
                    else -> {
                        val time = tween<androidx.compose.ui.unit.IntOffset>(
                            durationMillis = 300, easing = CubicBezierEasing(.19f, .76f, .2f, 1f))
                        if (targetState.first in tabs) {
                            (slideInHorizontally(time) { -it / 10 } togetherWith
                                slideOutHorizontally(time) { it }).apply { targetContentZIndex = -1f }
                        } else slideInHorizontally(time) { it / 5 } togetherWith
                            slideOutHorizontally(time) { -it / 12 }
                    }
                }
                transform.using(null)
            }
        ) { (target, menu) ->
            val active = target == destination.first && menu == destination.second
            val notice = if (active && target == ShellPhase.HOME && !menu &&
                transition.currentState == destination && !transition.isRunning) homeNotice else null
            CompositionLocalProvider(LocalPageActive provides active, LocalHomeNotice provides notice) {
                // The shared backdrop is already opaque; page layers keep their own backgrounds.
                Box(Modifier.fillMaxSize()) {
                    if (menu) featureState.SaveableStateProvider("features") { content(target, true) }
                    else content(target, false)
                }
            }
        }
    }
}
