// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * A persistent, seeded cloud. Every grain moves along an orbit through a slowly
 * deforming volume. No fixed outline, anatomy, or per-frame random sampling.
 */
internal class WindField(val count: Int, private val lively: Boolean) {
    private val random = Random(if (lively) 73 else 127)
    private val radius = FloatArray(count) { kotlin.math.sqrt(random.nextFloat()) }
    private val angle = FloatArray(count) { random.nextFloat() * 6.2831855f }
    private val depth = FloatArray(count) { random.nextFloat() * 2f - 1f }
    val points = FloatArray(count * 2)

    fun update(phase: Float, activity: Float, growth: Float, tilt: Float, spread: Float, trail: Float = 0f) {
        val t = phase * (2 * PI).toFloat()
        val breath = sin(t * 3f)
        val rotation = if (lively) -0.65f + 0.6f * sin(t * 2f) else -0.23f + 0.36f * sin(t)
        val scale = (1f + 0.085f * breath - activity * 0.19f + 0.065f * growth) * spread
        val c = cos(rotation) * scale
        val s = sin(rotation) * scale
        val squeeze = 0.88f + 0.15f * cos(t * 2f + tilt)
        for (i in radius.indices) {
            val r = radius[i]
            val z = depth[i]
            val a = angle[i] + t + 0.74f * sin(t * 2f + z * 2f + r)
            val eddy = sin(a * 3f - t * 2f + z) + 0.53f * cos(5f * a + t)
            val fold = 0.046f * sin(t * 2f + 3f * z + 4f * r)
            val release = if (i % 11 == 0) 0.14f * (0.5f + 0.5f * sin(t * 3f + angle[i])) else 0f
            val track = r * (0.284f + 0.05f * eddy + release)
            val px = track * cos(a) * (if (lively) 1.13f else 1f) + fold
            val py = track * sin(a) * squeeze * (if (lively) 0.75f else 1f) +
                0.057f * sin(8f * px + t * 2f + z * 0.6f)
            val lag = 0.02f + 0.24f * r * r + release
            points[i * 2] = px * c - py * s - trail * lag
            points[i * 2 + 1] = px * s + py * c + 0.022f * sin(t * 2f)
        }
    }
}
