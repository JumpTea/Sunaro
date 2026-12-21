// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vision

import kotlin.math.abs
import kotlin.math.roundToInt

internal data class FocusPoint(val x: Float, val y: Float)

/** Small fixed appearance template. Coordinates are relative to the displayed preview. */
internal class RegionTracker {
    private var template: IntArray? = null
    private var misses = 0
    private var x = 0
    private var y = 0

    fun reset() {
        template = null
        misses = 0
    }

    fun acquire(frame: IntArray, point: FocusPoint): FocusPoint? {
        require(frame.size == WIDTH * HEIGHT)
        reset()
        val focusX = if (point.x.isNaN()) 0.5f else point.x
        val focusY = if (point.y.isNaN()) 0.5f else point.y
        x = (focusX * WIDTH).roundToInt().coerceIn(R, WIDTH - R - 1)
        y = (focusY * HEIGHT).roundToInt().coerceIn(R, HEIGHT - R - 1)
        val patch = IntArray(SIDE * SIDE) {
            frame[(y - R + it / SIDE) * WIDTH + x - R + it % SIDE]
        }
        // A uniform patch cannot distinguish the tapped item from its surroundings.
        if (patch.count { distance(it, patch[patch.size / 2]) > 64 } < 6) return null
        template = patch
        return position()
    }

    fun follow(frame: IntArray): FocusPoint? {
        require(frame.size == WIDTH * HEIGHT)
        val patch = template ?: return null
        var best = Int.MAX_VALUE
        var bx = x
        var by = y
        val radius = 8 + 2 * misses
        val left = maxOf(R, x - radius)
        val right = minOf(WIDTH - R - 1, x + radius)
        val top = maxOf(R, y - radius)
        val bottom = minOf(HEIGHT - R - 1, y + radius)
        for (j in top..bottom) for (i in left..right) {
            val score = score(frame, patch, i, j, best)
            if (score < best) {
                best = score
                bx = i
                by = j
            }
        }
        val limit = best + patch.size * 9
        val ambiguous = best > patch.size * 78 || (top..bottom).any { j ->
            (left..right).any { i ->
                (abs(i - bx) > 3 || abs(j - by) > 3) && score(frame, patch, i, j, limit) < limit
            }
        }
        if (ambiguous) {
            if (++misses >= 3) reset()
            return null
        }
        misses = 0
        x = bx
        y = by
        return position()
    }

    val active get() = template != null

    private fun position() = FocusPoint(x.toFloat() / WIDTH, y.toFloat() / HEIGHT)

    private fun score(frame: IntArray, patch: IntArray, cx: Int, cy: Int, limit: Int): Int {
        var total = 0
        var k = 0
        for (j in cy - R..cy + R) {
            var offset = j * WIDTH + cx - R
            repeat(SIDE) {
                total += distance(frame[offset++], patch[k++])
                if (total >= limit) return total
            }
        }
        return total
    }

    private fun distance(a: Int, b: Int) =
        abs((a and 255) - (b and 255)) +
            abs(((a ushr 8) and 255) - ((b ushr 8) and 255)) +
            abs(((a ushr 16) and 255) - ((b ushr 16) and 255))

    companion object {
        const val WIDTH = 72
        const val HEIGHT = 128
        private const val R = 5
        private const val SIDE = R * 2 + 1
    }
}
