// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.overlay

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

data class OrbPoint(val x: Float, val y: Float)

data class OrbViewport(
    val width: Float,
    val height: Float,
    val leftInset: Float = 0f,
    val topInset: Float = 0f,
    val rightInset: Float = 0f,
    val bottomInset: Float = 0f
)

enum class OrbEdge { LEFT, RIGHT }

data class OrbSnapResult(val x: Float, val y: Float, val edge: OrbEdge)

object FloatingOrbGeometry {
    fun clampPosition(
        x: Float,
        y: Float,
        orbSize: Float,
        viewport: OrbViewport,
        margin: Float = 0f
    ): OrbPoint {
        val safeSize = finiteNonNegative(orbSize)
        val safeMargin = finiteNonNegative(margin)
        val width = finiteNonNegative(viewport.width)
        val height = finiteNonNegative(viewport.height)
        val left = finiteNonNegative(viewport.leftInset) + safeMargin
        val top = finiteNonNegative(viewport.topInset) + safeMargin
        val right = width - finiteNonNegative(viewport.rightInset) - safeMargin - safeSize
        val bottom = height - finiteNonNegative(viewport.bottomInset) - safeMargin - safeSize
        return OrbPoint(
            safeFinite(x, left).coerceIn(left, resolveUpper(left, right)),
            safeFinite(y, top).coerceIn(top, resolveUpper(top, bottom))
        )
    }

    fun snapToEdge(
        x: Float,
        y: Float,
        velocityX: Float,
        orbSize: Float,
        viewport: OrbViewport,
        edgeMargin: Float
    ): OrbSnapResult {
        val safeSize = finiteNonNegative(orbSize)
        val safeVelocity = safeFinite(velocityX, 0f)
        val safeX = safeFinite(x, 0f)
        val projectedCenter = safeX + safeVelocity * 0.14f + safeSize / 2f
        val center = finiteNonNegative(viewport.width) / 2f
        val edge = if (projectedCenter <= center) OrbEdge.LEFT else OrbEdge.RIGHT
        val safeMargin = finiteNonNegative(edgeMargin)
        val targetX = when (edge) {
            OrbEdge.LEFT -> finiteNonNegative(viewport.leftInset) + safeMargin
            OrbEdge.RIGHT -> finiteNonNegative(viewport.width) -
                finiteNonNegative(viewport.rightInset) - safeMargin - safeSize
        }
        val clamped = clampPosition(targetX, y, safeSize, viewport, safeMargin)
        return OrbSnapResult(clamped.x, clamped.y, edge)
    }

    fun idleTuckOffsetX(edge: OrbEdge, orbSize: Float, tuckFraction: Float = 0.28f): Float {
        val safeSize = finiteNonNegative(orbSize)
        val fraction = safeFinite(tuckFraction, 0f).coerceIn(0f, 1f)
        return when (edge) {
            OrbEdge.LEFT -> -safeSize * fraction
            OrbEdge.RIGHT -> safeSize * fraction
        }
    }

    fun computeRadialSlots(
        center: OrbPoint,
        count: Int,
        radius: Float,
        itemSize: Float,
        orbEdge: OrbEdge,
        viewport: OrbViewport,
        margin: Float = 8f
    ): List<OrbPoint> {
        if (count <= 0) return emptyList()
        val safeRadius = finiteNonNegative(radius)
        val safeItemSize = finiteNonNegative(itemSize)
        val safeCenter = OrbPoint(safeFinite(center.x, 0f), safeFinite(center.y, 0f))
        val first = when (orbEdge) {
            OrbEdge.LEFT -> -65f
            OrbEdge.RIGHT -> 115f
        }
        val last = when (orbEdge) {
            OrbEdge.LEFT -> 65f
            OrbEdge.RIGHT -> 245f
        }
        val step = if (count == 1) 0f else (last - first) / (count - 1)
        return List(count) { index ->
            val angle = Math.toRadians((first + step * index).toDouble())
            val slotCenter = OrbPoint(
                (safeCenter.x + cos(angle).toFloat() * safeRadius),
                (safeCenter.y + sin(angle).toFloat() * safeRadius)
            )
            clampPosition(
                slotCenter.x - safeItemSize / 2f,
                slotCenter.y - safeItemSize / 2f,
                safeItemSize,
                viewport,
                margin
            )
        }
    }

    fun isInDismissZone(orbCenter: OrbPoint, dismissCenter: OrbPoint, hitRadius: Float): Boolean {
        val safeRadius = finiteNonNegative(hitRadius)
        if (!orbCenter.x.isFinite() || !orbCenter.y.isFinite() ||
            !dismissCenter.x.isFinite() || !dismissCenter.y.isFinite()
        ) return false
        return hypot(
            (orbCenter.x - dismissCenter.x).toDouble(),
            (orbCenter.y - dismissCenter.y).toDouble()
        ) <= safeRadius.toDouble()
    }

    private fun finiteNonNegative(value: Float): Float =
        if (value.isFinite()) value.coerceAtLeast(0f) else 0f

    private fun safeFinite(value: Float, fallback: Float): Float =
        if (value.isFinite()) value else fallback

    private fun resolveUpper(lower: Float, upper: Float): Float =
        if (upper.isFinite() && upper >= lower) upper else lower
}
