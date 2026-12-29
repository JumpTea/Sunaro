// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.vision.*
import org.junit.Assert.*
import org.junit.Test

class LiveFrameGateTest {
    private fun colour(rgb: Int) = VisualSignature.sample { _, _ -> rgb }

    @Test fun waitsForExposureSkipsFlickerAndAnswersEvenOnStaticScene() {
        val gate = LiveFrameGate()
        val solid = colour(0x76aadd)
        assertFalse(gate.accept(0, solid, false))
        assertFalse(gate.accept(90, solid, false))
        assertFalse(gate.accept(300, solid, false))
        assertTrue(gate.accept(300, solid, true))
        repeat(180) { index -> assertFalse(gate.accept(600L + 300L * index, colour(0x76aadd + index % 8), false)) }
        assertTrue(gate.accept(54_340, solid, true))
        assertFalse(gate.accept(54_600, solid, false))
    }

    @Test fun waitsForThePanToSettleThenChecksTheNewSceneOnce() {
        val gate = LiveFrameGate()
        assertTrue(gate.accept(0, colour(0x778899), true))
        val calls = (0..300).filter { i ->
            gate.accept(i * 100L, colour(if (i % 2 == 0) 0xeeeeee else 0x111111), false)
        }
        assertTrue(calls.isEmpty())
        assertTrue(gate.accept(30300, colour(0xeeeeee), false))
        assertFalse(gate.accept(35000, colour(0xeeeeee), false))
        assertFalse(gate.accept(35400, colour(0x111111), false))
        assertTrue(gate.accept(35700, colour(0x111111), false))
    }

    @Test fun prioritySkipsSpacingOnlyForQuestions() {
        val gate = LiveFrameGate()
        assertTrue(gate.accept(0, colour(0xff0000), true))
        assertFalse(gate.accept(400, colour(0x0000ff), false))
        assertFalse(gate.accept(800, colour(0x0000ff), false))
        assertTrue(gate.accept(840, colour(0x0000ff), true))
        assertFalse(gate.accept(1100, colour(0xff0000), false))
    }

    @Test fun previewFillsBoundsPreservesAspectAndPrefersBoundedBuffers() {
        val portrait = PreviewSize(1080, 2400)
        val landscape = PreviewSize(2400, 1080)
        val buffer = PreviewSize(1280, 720)
        assertEquals(buffer, portrait.select(listOf(PreviewSize(3264, 2448), PreviewSize(640, 480), buffer)))
        assertEquals(PreviewSize(403, 896), portrait.fit(896))
        assertEquals(PreviewSize(320, 200), PreviewSize(320, 200).fit(896))
        for (sensor in listOf(0, 90, 270)) for (display in listOf(0, 90, 180, 270)) {
            val view = if (display % 180 == 0) portrait else landscape
            val tx = previewTransform(view, buffer, sensor, display)
            val w = view.width * tx.scaleX
            val h = view.height * tx.scaleY
            val natural = buffer.rotated(sensor)
            assertEquals(natural.width.toFloat() / natural.height, w / h, .001f)
            assertEquals(-display, tx.rotation)
            assertTrue(w + 0.001f >= view.rotated(display).width)
            assertTrue(h + 0.001f >= view.rotated(display).height)
        }
    }
}
