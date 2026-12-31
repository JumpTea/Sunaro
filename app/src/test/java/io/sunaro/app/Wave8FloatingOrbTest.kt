// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.desk.DeskLaunchContract
import io.sunaro.app.surface.overlay.FloatingOrbGeometry
import io.sunaro.app.surface.overlay.OrbEdge
import io.sunaro.app.surface.overlay.OrbPoint
import io.sunaro.app.surface.overlay.OrbViewport
import io.sunaro.app.ui.shell.ShellPhase
import io.sunaro.app.ui.shell.deskDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave8FloatingOrbTest {
    private val viewport = OrbViewport(320f, 640f, leftInset = 8f, topInset = 24f, rightInset = 10f, bottomInset = 28f)

    @Test
    fun clampPositionHonorsBoundsInsetsAndMalformedValues() {
        val point = FloatingOrbGeometry.clampPosition(-100f, 999f, 54f, viewport, margin = 6f)
        assertEquals(14f, point.x, 0.001f)
        assertEquals(552f, point.y, 0.001f)

        val malformed = FloatingOrbGeometry.clampPosition(Float.NaN, Float.POSITIVE_INFINITY, -54f, viewport)
        assertTrue(malformed.x.isFinite())
        assertTrue(malformed.y.isFinite())
        assertEquals(8f, malformed.x, 0.001f)
        assertEquals(24f, malformed.y, 0.001f)
    }

    @Test
    fun snapToEdgeUsesProjectedVelocityAndClampsY() {
        val left = FloatingOrbGeometry.snapToEdge(20f, -100f, 0f, 54f, viewport, 12f)
        assertEquals(OrbEdge.LEFT, left.edge)
        assertEquals(20f, left.x, 0.001f)
        assertEquals(36f, left.y, 0.001f)

        val right = FloatingOrbGeometry.snapToEdge(20f, 999f, 2200f, 54f, viewport, 12f)
        assertEquals(OrbEdge.RIGHT, right.edge)
        assertEquals(244f, right.x, 0.001f)
        assertEquals(546f, right.y, 0.001f)
    }

    @Test
    fun idleTuckOffsetIsSignedAndFractionIsClamped() {
        assertEquals(-54f, FloatingOrbGeometry.idleTuckOffsetX(OrbEdge.LEFT, 54f, 2f), 0.001f)
        assertEquals(0f, FloatingOrbGeometry.idleTuckOffsetX(OrbEdge.RIGHT, 54f, -1f), 0.001f)
        assertEquals(13.5f, FloatingOrbGeometry.idleTuckOffsetX(OrbEdge.RIGHT, 54f, 0.25f), 0.001f)
    }

    @Test
    fun radialSlotsStayInsideAllViewportEdges() {
        val viewports = listOf(
            viewport,
            OrbViewport(320f, 640f, leftInset = 16f, topInset = 32f, rightInset = 0f, bottomInset = 20f),
            OrbViewport(320f, 640f, leftInset = 0f, topInset = 20f, rightInset = 18f, bottomInset = 0f)
        )
        for (edge in OrbEdge.entries) {
            for (candidate in viewports) {
                val center = when (edge) {
                    OrbEdge.LEFT -> OrbPoint(candidate.leftInset + 27f, candidate.topInset + 28f)
                    OrbEdge.RIGHT -> OrbPoint(candidate.width - candidate.rightInset - 27f, candidate.height - candidate.bottomInset - 28f)
                }
                val slots = FloatingOrbGeometry.computeRadialSlots(center, 5, 116f, 72f, edge, candidate, 8f)
                assertEquals(5, slots.size)
                slots.forEach { slot ->
                    assertTrue(slot.x >= candidate.leftInset + 8f - 0.001f)
                    assertTrue(slot.y >= candidate.topInset + 8f - 0.001f)
                    assertTrue(slot.x + 72f <= candidate.width - candidate.rightInset - 8f + 0.001f)
                    assertTrue(slot.y + 72f <= candidate.height - candidate.bottomInset - 8f + 0.001f)
                }
            }
        }
    }

    @Test
    fun dismissZoneHandlesInsideOutsideBoundaryAndMalformedPoints() {
        val center = OrbPoint(100f, 100f)
        val dismiss = OrbPoint(130f, 140f)
        assertTrue(FloatingOrbGeometry.isInDismissZone(center, dismiss, 50f))
        assertFalse(FloatingOrbGeometry.isInDismissZone(center, dismiss, 49f))
        assertTrue(FloatingOrbGeometry.isInDismissZone(center, dismiss, 50f))
        assertFalse(FloatingOrbGeometry.isInDismissZone(OrbPoint(Float.NaN, 0f), dismiss, 100f))
    }

    @Test
    fun newDeskTargetsAreUniqueAndMappedToTheCorrectShellPhase() {
        val targets = listOf(
            DeskLaunchContract.TARGET_VIDEO_CALL,
            DeskLaunchContract.TARGET_VOICE_LIVE,
            DeskLaunchContract.TARGET_NIM_CALL,
            DeskLaunchContract.TARGET_NIM_VIDEO_CALL
        )
        assertEquals(4, targets.toSet().size)
        assertTrue(targets.all(String::isNotBlank))
        assertEquals(ShellPhase.HOME, deskDestination(DeskLaunchContract.TARGET_VIDEO_CALL))
        assertEquals(ShellPhase.HOME, deskDestination(DeskLaunchContract.TARGET_VOICE_LIVE))
        assertEquals(ShellPhase.LETTERS, deskDestination(DeskLaunchContract.TARGET_NIM_CALL))
        assertEquals(ShellPhase.LETTERS, deskDestination(DeskLaunchContract.TARGET_NIM_VIDEO_CALL))
    }
}
