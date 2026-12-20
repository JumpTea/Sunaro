// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

internal data class VisiblePage(val path: String, val text: String) {
    data class Difference(val before: String, val after: String)

    fun difference(next: VisiblePage): Difference? {
        if (path != next.path || text == next.text) return null
        val n = text.commonPrefixWith(next.text).length
        val from = (n - 30).coerceAtLeast(0)
        fun sample(value: String) = value.drop(from).take(200)
            .dropWhile(Char::isLowSurrogate).dropLastWhile(Char::isHighSurrogate)
        return Difference(sample(text), sample(next.text))
    }
}
