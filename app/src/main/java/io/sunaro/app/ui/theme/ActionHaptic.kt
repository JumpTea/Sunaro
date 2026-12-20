// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.theme

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView

/** One gate per root, shared by sheets and their content. Only the pulse is coalesced. */
internal class ActionHapticGate {
    private var last = -70L

    fun accept(now: Long): Boolean {
        if (now - last < 70L) return false
        last = now
        return true
    }
}

internal val LocalActionHaptics = staticCompositionLocalOf<ActionHapticGate?> { null }

/** Call from a committed button action, never from pointer-down, scrolling or recomposition. */
@Composable
internal fun rememberActionHaptic(): () -> Unit {
    val gate = LocalActionHaptics.current
    val view = LocalView.current
    return remember(gate, view) {
        {
            if (gate != null && view.isShown && gate.accept(SystemClock.uptimeMillis())) {
                // No bypass flags. Android handles the system preference and device capabilities.
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            }
            Unit
        }
    }
}
