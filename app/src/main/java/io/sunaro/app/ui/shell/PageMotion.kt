// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import android.content.ContentResolver
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.animation.ValueAnimator
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/** System "remove animations" (animator duration scale 0) disables decorative motion. */
@Composable
internal fun rememberReduceMotion(): Boolean {
    val resolver = LocalContext.current.applicationContext.contentResolver
    var reduced by remember(resolver) { mutableStateOf(animationScaleIsZero(resolver)) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = animationScaleIsZero(resolver)
            }
        }
        runCatching {
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer
            )
        }
        onDispose { runCatching { resolver.unregisterContentObserver(observer) } }
    }
    return reduced
}

private fun animationScaleIsZero(resolver: ContentResolver): Boolean {
    val scale = runCatching {
        Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }.getOrDefault(1f)
    return scale == 0f || !ValueAnimator.areAnimatorsEnabled()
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

internal class PageGesture {
    var forward = 0f
    var backward = 0f
}

internal val LocalPageGesture = staticCompositionLocalOf<PageGesture?> { null }

/** True while a page matches the deck's current destination and may own page gestures. */
internal val LocalPageActive = compositionLocalOf { true }

/** Inline home content, available only after the previous page has fully left the screen. */
internal val LocalHomeNotice = compositionLocalOf<(@Composable () -> Unit)?> { null }

private data class GestureHandoff(val revealed: Float, val held: Float)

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
    content: @Composable (ShellPhase, Boolean) -> Unit
) {
    val gesture = remember { PageGesture() }
    val destination = phase to (tools && phase == ShellPhase.HOME)
    val transition = updateTransition(destination, label = "shell")
    val reduceMotion = rememberReduceMotion()
    // Snapshot the one-shot drag handoff before clearing it so an interrupted or repeated
    // transition can never reuse a stale reveal/held offset.
    val handoff = remember(destination) {
        GestureHandoff(
            revealed = if (destination.first == ShellPhase.LETTERS && gesture.forward.isFinite())
                gesture.forward.coerceIn(0f, 1f) else 0f,
            held = if (gesture.backward.isFinite()) gesture.backward.coerceIn(0f, 1f) else 0f
        )
    }
    LaunchedEffect(destination) {
        gesture.forward = 0f
        gesture.backward = 0f
    }
    LaunchedEffect(transition.currentState, transition.targetState) {
        if (transition.currentState == transition.targetState) {
            gesture.forward = 0f
            gesture.backward = 0f
        }
    }
    CompositionLocalProvider(LocalPageGesture provides gesture) {
        Box(Modifier.fillMaxSize().clipToBounds()) {
            HomeBackdrop(Modifier.fillMaxSize())
            transition.AnimatedContent(
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    val home = ShellPhase.HOME to false
                    val returning = targetState == home ||
                        (initialState.first == ShellPhase.LETTERS && targetState.first == ShellPhase.HOME)
                    val entering = initialState == home || targetState.first == ShellPhase.LETTERS
                    val transform = if (reduceMotion) {
                        EnterTransition.None togetherWith ExitTransition.None
                    } else {
                        val ease = CubicBezierEasing(.19f, .76f, .2f, 1f)
                        val revealed = if (targetState.first == ShellPhase.LETTERS) handoff.revealed else 0f
                        val held = handoff.held
                        val completed = if (returning) held else revealed
                        val time = tween<androidx.compose.ui.unit.IntOffset>(
                            durationMillis = (300 - 160 * completed).toInt(), easing = ease)
                        when {
                            initialState.first == ShellPhase.ONBOARDING ->
                                fadeIn(tween(220)) togetherWith fadeOut(tween(180))
                            returning -> (slideInHorizontally(time) { -it / 10 } togetherWith
                                slideOutHorizontally(time) { (it * (1f - held)).toInt() }).apply {
                                    targetContentZIndex = -1f
                                }
                            entering -> (slideInHorizontally(time) { (it * (1f - revealed)).toInt() } togetherWith
                                slideOutHorizontally(time) { -it / 10 })
                            else -> (slideInHorizontally(time) { it / 5 } togetherWith
                                slideOutHorizontally(time) { -it / 12 })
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
                    Box(Modifier.fillMaxSize()) { content(target, menu) }
                }
            }
        }
    }
}
