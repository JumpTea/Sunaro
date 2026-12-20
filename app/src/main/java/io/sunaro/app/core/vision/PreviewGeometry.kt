// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vision

import kotlin.math.abs
import kotlin.math.max

internal data class PreviewSize(val width: Int, val height: Int) {
    val area get() = width.toLong() * height
    private val aspect get() = max(width, height).toFloat() / minOf(width, height)
    fun rotated(degrees: Int) = if (degrees % 180 == 0) this else PreviewSize(height, width)

    fun fit(longEdge: Int): PreviewSize {
        val divisor = max(1f, max(width, height).toFloat() / longEdge)
        return PreviewSize((width / divisor).toInt().coerceAtLeast(1), (height / divisor).toInt().coerceAtLeast(1))
    }

    fun select(options: List<PreviewSize>): PreviewSize {
        val withinBudget = options.filter { max(it.width, it.height) <= 1280 && minOf(it.width, it.height) >= 400 }
        return withinBudget.minWithOrNull(compareBy<PreviewSize> { abs(it.aspect - aspect) }.thenByDescending { it.area })
            ?: options.minBy { abs(it.area - 640L * 480) }
    }
}

internal data class PreviewTransform(val scaleX: Float, val scaleY: Float, val rotation: Int)

/** TextureView corrects sensor rotation but stretches each dimension to its own bounds. */
internal fun previewTransform(
    view: PreviewSize, buffer: PreviewSize, sensorAngle: Int, displayAngle: Int
): PreviewTransform {
    val natural = buffer.rotated(sensorAngle)
    val oriented = natural.rotated(displayAngle)
    val scale = max(view.width.toFloat() / oriented.width, view.height.toFloat() / oriented.height)
    return PreviewTransform(scale * natural.width / view.width, scale * natural.height / view.height, -displayAngle)
}
