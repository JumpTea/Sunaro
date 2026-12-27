// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.onboarding

import android.os.Build
import android.os.VibrationEffect
import android.provider.Settings
import android.view.View
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.core.actuator.playTouchEffect
import io.sunaro.app.core.actuator.touchVibrator
import io.sunaro.app.ui.theme.LocalActionHaptics
import kotlin.math.abs

/** Slider snaps the displayed value even in the gaps. Only the physical stops should buzz. */
internal fun initiativeStop(x: Float, width: Float, inset: Float, radius: Float, rtl: Boolean): Int? {
    if (x !in 0f..width || width <= inset * 2 || radius <= 0f) return null
    val at = if (rtl) width - x else x
    val tolerance = minOf(radius, (width - 2 * inset) / 6)
    return when {
        at <= inset + tolerance -> 0
        abs(at - width / 2) <= tolerance -> 1
        at >= width - inset - tolerance -> 2
        else -> null
    }
}

internal data class TouchPattern(val durations: List<Long>, val amplitudes: List<Int>)

internal fun initiativePattern(level: Int, variable: Boolean): TouchPattern = when (level) {
    0 -> if (variable) TouchPattern(listOf(65, 60), listOf(54, 32))
        else TouchPattern(listOf(18, 92), listOf(255, 0))
    1 -> if (variable) TouchPattern(listOf(65, 35), listOf(162, 124))
        else TouchPattern(listOf(52, 32), listOf(255, 0))
    2 -> TouchPattern(listOf(1_000), listOf(255))
    else -> error("Unknown initiative level")
}

internal class HeldStop(private val start: (Int) -> Unit, private val cancel: () -> Unit) {
    private var active: Int? = null
    fun update(next: Int?) {
        if (active == next) return
        if (active != null) cancel()
        active = next
        if (next != null) start(next)
    }
}

@Suppress("DEPRECATION")
private fun View.touchEnabled(): Boolean = isHapticFeedbackEnabled && isShown && hasWindowFocus() &&
    (Build.VERSION.SDK_INT >= 33 || Settings.System.getInt(
        context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1
    ) != 0)

/** Listen without consuming: Material owns selection, nested scrolling and accessibility. */
@Composable
internal fun Modifier.initiativeHaptics(): Modifier {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (LocalActionHaptics.current == null || !LocalWindowInfo.current.isWindowFocused ||
        lifecycle != Lifecycle.State.RESUMED) return this
    val view = LocalView.current
    val motor = remember(view) { runCatching { touchVibrator(view.context)?.takeIf { it.hasVibrator() } }.getOrNull() }
        ?: return this
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return pointerInput(motor, rtl) {
        val inset = (StarTrackHeight / 2).toPx()
        val radius = 14.dp.toPx()
        val slop = viewConfiguration.touchSlop
        val held = HeldStop(start = { level ->
            runCatching {
                val pulse = initiativePattern(level, motor.hasAmplitudeControl())
                motor.playTouchEffect(VibrationEffect.createWaveform(
                    pulse.durations.toLongArray(), pulse.amplitudes.toIntArray(), 0
                ))
            }
        }, cancel = { runCatching { motor.cancel() } })
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!runCatching { view.touchEnabled() }.getOrDefault(false)) return@awaitEachGesture
            try {
                var finger = first
                while (finger.pressed && finger.id == first.id) {
                    val point = finger.position
                    val delta = point - first.position
                    if (point.y !in 0f..size.height.toFloat() ||
                        (abs(delta.y) > slop && abs(delta.y) > abs(delta.x))) break
                    held.update(initiativeStop(point.x, size.width.toFloat(), inset, radius, rtl))
                    finger = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                }
            } finally {
                // Also runs on ACTION_CANCEL, screen changes, loss of focus and app backgrounding.
                held.update(null)
            }
        }
    }
}
