// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import io.sunaro.app.surface.live.LiveFramePixels
import io.sunaro.app.surface.live.LiveFrameSize
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class LiveOverlayFrameTest {
    @Test fun sizingPreservesOrientationWithBoundedMemory() {
        assertEquals(LiveFrameSize(640, 1280), LiveFrameSize.fit(1440, 2880))
        assertEquals(LiveFrameSize(1280, 640), LiveFrameSize.fit(2880, 1440))
        assertEquals(LiveFrameSize(412, 926), LiveFrameSize.fit(412, 926))
        assertNull(LiveFrameSize.fit(0, 400))
        assertNull(LiveFrameSize.fit(800, -7))
    }

    @Test fun paddingAndInsetOutsideProtectedRegionNeverCountAsContent() {
        val pixels = page(0, 255)
        assertFalse(LiveFramePixels.readable(pixels, 120, 100, 512))
        assertFalse(LiveFramePixels.readable(page(128, 0), 120, 100, 512))
        assertEquals(0, pixels.position())
        assertFalse(LiveFramePixels.readable(ByteBuffer.allocate(2), 120, 100, 512))
    }

    @Test fun realContentIsReadOnlyWithinPixelRowsAndNeverMovesTheCallerPosition() {
        val pixels = page(125, 255)
        assertTrue(LiveFramePixels.readable(pixels, 120, 100, 512))
        assertEquals(0, pixels.position())
        assertFalse(LiveFramePixels.readable(pixels, 120, 100, 256))
        assertFalse(LiveFramePixels.readable(pixels, 120, 100, Int.MAX_VALUE))
    }

    @Test fun rowPaddingAndTrailingBytesNeverReachEncodedFrame() {
        val pixels = ByteBuffer.wrap(byteArrayOf(9, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10))
        pixels.position(1)
        val packed = LiveFramePixels.pack(pixels, width = 1, height = 2, stride = 6)
        val result = ByteArray(packed.remaining())
        packed.get(result)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 7, 8, 9, 10), result)
        assertEquals(1, pixels.position())
    }

    private fun page(red: Int, alpha: Int): ByteBuffer = ByteBuffer.allocate(100 * 512).apply {
        repeat(100) { y ->
            repeat(128) { x ->
                val edge = y < 8 || y > 90 || x > 119
                put(if (edge) 127 else red.toByte())
                put(0)
                put(0)
                put(if (edge) -1 else alpha.toByte())
            }
        }
        rewind()
    }
}
