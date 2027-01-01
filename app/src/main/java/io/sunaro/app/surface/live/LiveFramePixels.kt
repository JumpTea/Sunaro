// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.live

import java.nio.ByteBuffer
import kotlin.math.roundToInt

internal data class LiveFrameSize(val width: Int, val height: Int) {
    companion object {
        fun fit(width: Int, height: Int): LiveFrameSize? {
            if (width <= 0 || height <= 0) return null
            val scale = minOf(1.0, 1280.0 / maxOf(width, height))
            return LiveFrameSize(
                (width * scale).roundToInt().coerceAtLeast(1),
                (height * scale).roundToInt().coerceAtLeast(1)
            )
        }
    }
}

internal object LiveFramePixels {
    /**
     * Android redacts secure surfaces. Do not treat status bars or row padding around a
     * blank, redacted page as a successful capture. A very dark page can also be unavailable.
     */
    fun readable(pixels: ByteBuffer, width: Int, height: Int, stride: Int): Boolean {
        if (width <= 0 || height <= 0 || stride < width * 4L ||
            pixels.remaining() < (height - 1L) * stride + width * 4L
        ) return false
        var visible = 0
        for (row in 3..16) {
            val y = height * row / 20
            for (column in 2..17) {
                val x = width * column / 20
                val offset = pixels.position() + y * stride + x * 4
                if ((pixels.get(offset + 3).toInt() and 255) < 32) continue
                for (channel in 0..2) {
                    if ((pixels.get(offset + channel).toInt() and 255) > 12) {
                        if (++visible >= 4) return true
                        break
                    }
                }
            }
        }
        return false
    }

    fun pack(pixels: ByteBuffer, width: Int, height: Int, stride: Int): ByteBuffer {
        val source = pixels.duplicate()
        if (stride == width * 4) return source
        val packed = ByteBuffer.allocate(width * height * 4)
        for (y in 0 until height) {
            val start = pixels.position() + y * stride
            source.limit(start + width * 4).position(start)
            packed.put(source)
        }
        packed.flip()
        return packed
    }
}
