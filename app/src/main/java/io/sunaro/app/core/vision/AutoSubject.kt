// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vision

import io.sunaro.app.core.vision.RegionTracker.Companion.HEIGHT
import io.sunaro.app.core.vision.RegionTracker.Companion.WIDTH
import kotlin.math.abs

/** Look for compact contrast on both axes. Require a second sighting before locking. */
internal class AutoSubject {
    private val scores = IntArray(WIDTH * HEIGHT)
    private var previous: IntArray? = null
    private var last = -1

    fun reset() {
        previous = null
        last = -1
    }

    fun find(frame: IntArray): FocusPoint? {
        if (frame.size != WIDTH * HEIGHT) return null
        val before = previous
        previous = frame.copyOf()
        var changed = 0
        if (before != null && before.size == frame.size) for (i in frame.indices step 8) {
            if (distance(frame[i], before[i]) > 90) changed++
        }
        val localMotion = changed in 1..230
        var best = -1
        var peak = 0
        for (y in 8 until HEIGHT - 8 step 2) for (x in 8 until WIDTH - 8 step 2) {
            val i = y * WIDTH + x
            val c = frame[i]
            fun contrast(offset: Int) = minOf(distance(c, frame[i - offset]), distance(c, frame[i + offset]))
            val detail = minOf(contrast(5), contrast(5 * WIDTH)) +
                minOf(contrast(4 + WIDTH * 4), contrast(4 - WIDTH * 4))
            val bias = 100 - abs(x - WIDTH / 2) - abs(y - HEIGHT / 2) / 2
            val motion = if (localMotion && before != null && distance(c, before[i]) > 90) 24 else 0
            val score = if (detail < 160) 0 else detail * (bias + motion)
            scores[i] = score
            if (score > peak) {
                peak = score
                best = i
            }
        }
        val prior = last
        last = -1
        if (best < 0) return null
        val x = best % WIDTH
        val y = best / WIDTH
        fun near(i: Int) = abs(i % WIDTH - x) <= 8 && abs(i / WIDTH - y) <= 8
        for (i in scores.indices) if (scores[i] * 10 >= peak * 9 && !near(i)) return null
        last = best
        if (prior < 0 || !near(prior)) return null
        return FocusPoint(x.toFloat() / WIDTH, y.toFloat() / HEIGHT)
    }

    private fun distance(a: Int, b: Int) = abs((a and 255) - (b and 255)) +
        abs((a shr 8 and 255) - (b shr 8 and 255)) + abs((a shr 16 and 255) - (b shr 16 and 255))
}
