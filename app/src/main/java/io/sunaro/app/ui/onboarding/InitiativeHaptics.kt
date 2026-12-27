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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.core.actuator.playTouchEffect
import io.sunaro.app.core.actuator.touchVibrator
import io.sunaro.app.ui.theme.LocalActionHaptics
import kotlin.math.abs
import kotlin.math.roundToInt

/** The star and the motor share these detents. The quiet space between adjacent stops is intentional. */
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

internal data class InitiativePosition(val raw: Float, val stop: Int?) {
    val star: Float get() = stop?.div(2f) ?: raw
    val level: Int get() = stop ?: (raw * 2).roundToInt()
}

/** Track the active pointer even if it drifts off the thin track during a horizontal drag. */
internal class InitiativeDrag(
    private val startX: Float,
    private val startY: Float,
    private val width: Float,
    private val inset: Float,
    private val slop: Float,
    private val rtl: Boolean
) {
    var horizontal = false
        private set
    private var last: Int? = null

    fun sample(x: Float, y: Float): InitiativePosition? {
        if (!x.isFinite() || !y.isFinite() || !width.isFinite() || width <= 2 * inset) return null
        if (!horizontal) {
            val dx = abs(x - startX)
            val dy = abs(y - startY)
            if (dy > slop && dy > dx) return null // let the parent scroll
            if (dx > slop) horizontal = true
        }
        val position = x.coerceIn(0f, width)
        val along = if (rtl) width - position else position
        val raw = ((along - inset) / (width - 2 * inset)).coerceIn(0f, 1f)
        // Allow a little extra movement before letting go of a captured stop. No timer or
        // second MOVE is required to start the motor, even when the user holds perfectly still.
        val enter = minOf(inset * 2.5f, (width - 2 * inset) * .145f)
        val leave = enter + inset * .5f
        val expanded = initiativeStop(position, width, inset, leave, rtl)
        last = if (last != null && expanded == last) last else initiativeStop(position, width, inset, enter, rtl)
        return InitiativePosition(raw, last)
    }
}

/** Two turns in the first half, three in the second, with continuous angular velocity. */
internal fun initiativeAngle(fraction: Float): Float {
    val p = fraction.coerceIn(0f, 1f)
    return 360f * p * (3f + 2f * p)
}

internal data class TouchPattern(val durations: List<Long>, val amplitudes: List<Int>, val repeat: Int = 0)

internal fun initiativePattern(level: Int, variable: Boolean): TouchPattern = when (level) {
    0 -> if (variable) TouchPattern(listOf(28, 500), listOf(96, 56), 1)
        else TouchPattern(listOf(18, 92), listOf(255, 0))
    1 -> if (variable) TouchPattern(listOf(28, 500), listOf(182, 138), 1)
        else TouchPattern(listOf(51, 43), listOf(255, 0))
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

/** One pointer owns the preview, motor and final selection. A vertical scroll never selects a level. */
@Composable
internal fun Modifier.initiativeDrag(
    onPosition: (InitiativePosition?) -> Unit,
    onTurn: ((Float?) -> Unit)?,
    onRelease: (Int) -> Unit
): Modifier {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (!LocalWindowInfo.current.isWindowFocused ||
        lifecycle != Lifecycle.State.RESUMED) return this
    val view = LocalView.current
    val enabled = LocalActionHaptics.current != null
    val motor = remember(view, enabled) {
        if (enabled) runCatching { touchVibrator(view.context)?.takeIf { it.hasVibrator() } }.getOrNull() else null
    }
    val showPosition by rememberUpdatedState(onPosition)
    val turn by rememberUpdatedState(onTurn)
    val commit by rememberUpdatedState(onRelease)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return pointerInput(motor, rtl, view) {
        val inset = (StarTrackHeight / 2).toPx()
        val slop = viewConfiguration.touchSlop
        val held = HeldStop(start = { level ->
            if (motor != null) runCatching {
                val pulse = initiativePattern(level, motor.hasAmplitudeControl())
                motor.playTouchEffect(VibrationEffect.createWaveform(
                    pulse.durations.toLongArray(), pulse.amplitudes.toIntArray(), pulse.repeat
                ))
            }
        }, cancel = { runCatching { motor?.cancel() } })
        awaitEachGesture {
            val first = awaitFirstDown()
            val feedback = motor != null && runCatching { view.touchEnabled() }.getOrDefault(false)
            val drag = InitiativeDrag(first.position.x, first.position.y, size.width.toFloat(), inset, slop, rtl)
            val start = drag.sample(first.position.x, first.position.y) ?: return@awaitEachGesture
            var released: Int? = null
            try {
                var finger = first
                while (finger.id == first.id && !finger.isConsumed) {
                    val point = finger.position
                    val position = drag.sample(point.x, point.y) ?: break
                    if (finger.changedToUp()) {
                        released = position.level
                        finger.consume()
                        break
                    }
                    if (!finger.pressed) break
                    if (drag.horizontal) finger.consume()
                    if (feedback) held.update(position.stop)
                    showPosition(position)
                    if (drag.horizontal) turn?.invoke(initiativeAngle(position.raw) - initiativeAngle(start.raw))
                    finger = awaitPointerEvent().changes.singleOrNull() ?: break
                }
            } finally {
                // Also runs on ACTION_CANCEL, screen changes, loss of focus and app backgrounding.
                held.update(null)
                showPosition(null)
                if (drag.horizontal) turn?.invoke(null)
            }
            // Never persist a preview on cancellation, multi-touch, focus loss or navigation.
            if (released != null && view.isShown && view.hasWindowFocus()) commit(released)
        }
    }
}
