// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vision

import kotlin.math.abs

/**
 * Small, volatile spatial sample. A horizontal dHash alone collapses e.g. sunsets,
 * blank pages and horizontal stripes to zero. Compare vertical edges and colour too.
 */
class VisualSignature private constructor(
    private val horizontal: Long,
    private val vertical: Long,
    private val pixels: IntArray
) {
    private fun edgeDistance(other: VisualSignature) =
        (horizontal xor other.horizontal).countOneBits() + (vertical xor other.vertical).countOneBits()

    private fun colourDistance(other: VisualSignature): Int {
        var sum = 0
        for (i in pixels.indices) {
            val a = pixels[i]
            val b = other.pixels[i]
            sum += abs(red(a) - red(b)) + abs(green(a) - green(b)) + abs(blue(a) - blue(b))
        }
        return sum / (pixels.size * 3)
    }

    fun similarTo(other: VisualSignature, burst: Boolean): Boolean {
        val edges = edgeDistance(other)
        if (edges > if (burst) 25 else 16) return false
        return colourDistance(other) <= if (burst) 20 else 14
    }

    /** Reject exposure flicker and small hand tremors before sending another scene. */
    internal fun changedFrom(previous: VisualSignature): Boolean {
        val distance = colourDistance(previous)
        return distance >= 28 || (distance >= 12 && edgeDistance(previous) >= 26)
    }

    companion object {
        const val SIDE = 9

        private fun red(pixel: Int) = (pixel ushr 16) and 255
        private fun green(pixel: Int) = (pixel ushr 8) and 255
        private fun blue(pixel: Int) = pixel and 255
        private fun luma(pixel: Int) = (red(pixel) * 30 + green(pixel) * 59 + blue(pixel) * 11) / 100

        fun sample(pixelAt: (x: Int, y: Int) -> Int): VisualSignature {
            val rgb = IntArray(SIDE * SIDE) { pixelAt(it % SIDE, it / SIDE) }
            val luminance = IntArray(rgb.size) { luma(rgb[it]) }
            var h = 0L
            var v = 0L
            for (y in 0..7) for (x in 0..7) {
                val i = y * SIDE + x
                val mask = 1L shl (y * 8 + x)
                // Ignore small JPEG quantisation differences near a flat edge.
                if (luminance[i] - luminance[i + 1] > 3) h = h or mask
                if (luminance[i] - luminance[i + SIDE] > 3) v = v or mask
            }
            return VisualSignature(h, v, rgb)
        }
    }
}
