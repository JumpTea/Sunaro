// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

internal data class VisiblePage(val path: String, val text: String) {
    data class Difference(val before: String, val after: String)

    fun difference(next: VisiblePage): Difference? {
        if (path != next.path || text == next.text) return null
        val n = text.commonPrefixWith(next.text).length
        fun sample(value: String, from: Int): String {
            var start = from.coerceIn(0, value.length)
            var end = minOf(value.length, start + 200)
            if (start < end && value[start].isLowSurrogate() && start > 0 && value[start - 1].isHighSurrogate())
                start++
            if (end > start && value[end - 1].isHighSurrogate() && end < value.length && value[end].isLowSurrogate())
                end--
            return value.substring(start, end)
        }
        val from = (n - 30).coerceAtLeast(0)
        var before = sample(text, from)
        var after = sample(next.text, from)
        if (before == after) {
            // Preserve the first differing code unit if boundary trimming removed it.
            val pairBefore = n > 0 && n < text.length && text[n].isLowSurrogate() && text[n - 1].isHighSurrogate()
            val pairNext = n > 0 && n < next.text.length && next.text[n].isLowSurrogate() &&
                next.text[n - 1].isHighSurrogate()
            val start = if (pairBefore || pairNext) n - 1 else n
            fun divergent(value: String): String {
                var end = minOf(value.length, start + 200)
                if (end > start && value[end - 1].isHighSurrogate() && end < value.length && value[end].isLowSurrogate())
                    end--
                return value.substring(start, end)
            }
            before = divergent(text)
            after = divergent(next.text)
        }
        return Difference(before, after)
    }
}
