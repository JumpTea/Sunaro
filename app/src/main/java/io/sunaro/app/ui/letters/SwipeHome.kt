// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.ui.shell.DragProgress
import io.sunaro.app.ui.shell.LocalPageActive
import io.sunaro.app.ui.shell.LocalPageGesture
import io.sunaro.app.ui.shell.rememberReduceMotion
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import io.sunaro.app.ui.home.InboxSwipe

@Composable
internal fun Modifier.swipeHome(enabled: Boolean, back: () -> Unit): Modifier {
    val latest by rememberUpdatedState(back)
    val scope = rememberCoroutineScope()
    val offset = remember { DragProgress(scope) }
    val gesture = LocalPageGesture.current
    val active = LocalPageActive.current
    val reduceMotion = rememberReduceMotion()
    val interactive = enabled && active
    var wasActive by remember { mutableStateOf(active) }
    LaunchedEffect(enabled, active, reduceMotion) {
        if (reduceMotion || (active && !wasActive)) {
            // A page that re-enters as the target starts clean instead of inheriting a stale drag.
            offset.grab()
            offset.move(0f)
        } else if (!enabled && active) {
            offset.settle(0f)
        }
        wasActive = active
    }
    return pointerInput(interactive, reduceMotion) {
        if (interactive) {
            val speed = VelocityTracker()
            var distance = 0f
            var valid = false
            var dragging = false
            try {
                detectHorizontalDragGestures(
                    onDragStart = {
                        dragging = true
                        valid = size.width > 0 && it.y < size.height * .84f
                        offset.grab()
                        distance = offset.value * size.width
                        speed.resetTracking()
                    },
                    onDragCancel = {
                        dragging = false
                        offset.settle(0f)
                    },
                    onDragEnd = {
                        dragging = false
                        val velocityPx = speed.calculateVelocity().x
                        val width = size.width.coerceAtLeast(1)
                        val go = valid && InboxSwipe.opens(distance / width, velocityPx / density)
                        if (go) {
                            if (!reduceMotion && offset.value.isFinite()) {
                                gesture?.backward = offset.value.coerceIn(0f, 1f)
                            } else {
                                gesture?.backward = 0f
                            }
                            if (gesture == null || reduceMotion) {
                                offset.grab()
                                offset.move(0f)
                            }
                            latest()
                        } else offset.settle(0f, velocityPx / width)
                    },
                    onHorizontalDrag = { change, amount ->
                        if (valid) {
                            change.consume()
                            speed.addPosition(change.uptimeMillis, change.position)
                            val width = size.width.coerceAtLeast(1)
                            distance = (distance + amount).coerceIn(0f, width * .72f)
                            if (!reduceMotion) offset.move(distance / width)
                        }
                    }
                )
            } finally {
                if (dragging) {
                    dragging = false
                    offset.settle(0f)
                }
            }
        }
    }.graphicsLayer { translationX = if (reduceMotion) 0f else offset.value * size.width }
}
