// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.appearance

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure Kotlin hex & HSV color helpers (zero Compose or Android Graphics dependencies).
 */
object ColorMath {

    private val hexRegex = Regex("^#?([0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")

    // Only trim ordinary ASCII whitespace. C0 separators such as U+001C..U+001F
    // are control characters, not decoration, and must not be accepted around hex.
    private fun String.trimHexWhitespace(): String {
        var start = 0
        var end = length
        while (start < end && isHexWhitespace(this[start])) start++
        while (end > start && isHexWhitespace(this[end - 1])) end--
        return if (start == 0 && end == length) this else substring(start, end)
    }

    private fun isHexWhitespace(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000B' || c == '\u000C'

    fun isValidHex(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val trimmed = raw.trimHexWhitespace()
        if (trimmed.isEmpty()) return false
        return hexRegex.matches(trimmed)
    }

    fun parseHex(raw: String, fallback: Long = 0xFF000000L): Long {
        val cleaned = raw.trimHexWhitespace().removePrefix("#")
        if (!hexRegex.matches(cleaned)) return fallback
        return runCatching {
            val parsed = cleaned.toLong(16)
            if (cleaned.length == 6) 0xFF000000L or parsed else parsed and 0xFFFFFFFFL
        }.getOrDefault(fallback)
    }

    fun toHex(argb: Long, includeAlpha: Boolean = false): String {
        return if (includeAlpha) {
            String.format("#%08X", argb and 0xFFFFFFFFL)
        } else {
            String.format("#%06X", argb and 0xFFFFFFL)
        }
    }

    fun hueOf(hex: String): Float {
        val argb = parseHex(hex)
        val r = ((argb shr 16) and 0xFF) / 255f
        val g = ((argb shr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC
        if (delta < 1e-5f) return 0f
        val h = when (maxC) {
            r -> ((g - b) / delta) % 6f
            g -> (b - r) / delta + 2f
            else -> (r - g) / delta + 4f
        } * 60f
        return if (h < 0f) h + 360f else h
    }

    fun withHue(baseHex: String, newHue: Float, minSaturation: Float = 0.65f, minValue: Float = 0.85f): String {
        val argb = parseHex(baseHex)
        val r = ((argb shr 16) and 0xFF) / 255f
        val g = ((argb shr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val safeMinSaturation = if (minSaturation.isFinite()) minSaturation.coerceIn(0f, 1f) else 0.65f
        val safeMinValue = if (minValue.isFinite()) minValue.coerceIn(0.25f, 1f) else 0.85f
        val sat = if (maxC < 1e-5f) safeMinSaturation else max((maxC - minC) / maxC, safeMinSaturation)
        val v = max(maxC, safeMinValue).coerceIn(0.25f, 1f)
        val hue = if (newHue.isFinite()) ((newHue % 360f) + 360f) % 360f else 0f
        return hsvToHex(hue, sat.coerceIn(0f, 1f), v)
    }

    fun hsvToHex(hue: Float, saturation: Float, value: Float): String {
        val safeHue = if (hue.isFinite()) ((hue % 360f) + 360f) % 360f else 0f
        val safeSaturation = if (saturation.isNaN()) 0f else saturation.coerceIn(0f, 1f)
        val safeValue = if (value.isNaN()) 0f else value.coerceIn(0f, 1f)
        val c = safeValue * safeSaturation
        val x = c * (1f - abs((safeHue / 60f) % 2f - 1f))
        val m = safeValue - c
        val (rf, gf, bf) = when {
            safeHue < 60f -> Triple(c, x, 0f)
            safeHue < 120f -> Triple(x, c, 0f)
            safeHue < 180f -> Triple(0f, c, x)
            safeHue < 240f -> Triple(0f, x, c)
            safeHue < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((rf + m) * 255f).roundToInt().coerceIn(0, 255)
        val g = ((gf + m) * 255f).roundToInt().coerceIn(0, 255)
        val b = ((bf + m) * 255f).roundToInt().coerceIn(0, 255)
        val argb = 0xFF000000L or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
        return toHex(argb)
    }
}
