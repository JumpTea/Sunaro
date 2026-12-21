// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vision

import kotlin.math.abs
import kotlin.math.max

internal data class PreviewSize(val width: Int, val height: Int) {
    val area get() = width.toLong() * height
    private val aspect: Float
        get() {
            val longSide = max(width, height)
            val shortSide = minOf(width, height)
            if (longSide <= 0 || shortSide <= 0) return 0f
            return longSide.toFloat() / shortSide
        }
    fun rotated(degrees: Int) = if (degrees % 180 == 0) this else PreviewSize(height, width)

    fun fit(longEdge: Int): PreviewSize {
        val edge = longEdge.coerceAtLeast(1)
        val divisor = max(1f, max(width, height).toFloat() / edge)
        return PreviewSize((width / divisor).toInt().coerceAtLeast(1), (height / divisor).toInt().coerceAtLeast(1))
    }

    fun select(options: List<PreviewSize>): PreviewSize {
        if (options.isEmpty()) return DEFAULT
        val withinBudget = options.filter { max(it.width, it.height) <= 1280 && minOf(it.width, it.height) >= 400 }
        return withinBudget.minWithOrNull(compareBy<PreviewSize> { abs(it.aspect - aspect) }.thenByDescending { it.area })
            ?: options.minBy { abs(it.area - 640L * 480) }
    }

    companion object {
        private val DEFAULT = PreviewSize(1280, 720)
    }
}

internal data class PreviewTransform(val scaleX: Float, val scaleY: Float, val rotation: Int)

/** TextureView corrects sensor rotation but stretches each dimension to its own bounds. */
internal fun previewTransform(
    view: PreviewSize, buffer: PreviewSize, sensorAngle: Int, displayAngle: Int
): PreviewTransform {
    val viewWidth = view.width.coerceAtLeast(1)
    val viewHeight = view.height.coerceAtLeast(1)
    val safeBuffer = PreviewSize(buffer.width.coerceAtLeast(1), buffer.height.coerceAtLeast(1))
    val natural = safeBuffer.rotated(sensorAngle)
    val oriented = natural.rotated(displayAngle)
    val scale = max(viewWidth.toFloat() / oriented.width, viewHeight.toFloat() / oriented.height)
    return PreviewTransform(
        scale * natural.width / viewWidth,
        scale * natural.height / viewHeight,
        -displayAngle
    )
}
