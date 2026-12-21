// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.store

/**
 * Balanced JSON object extractor for LLM responses that may include prose or markdown fences.
 */
object JsonExtractor {

    private const val FENCE = "```"

    fun extractFirstObject(raw: String): String? {
        if (raw.isBlank()) return null
        extractFromFences(raw, jsonOnly = true)?.let { return it }
        extractFromFences(raw, jsonOnly = false)?.let { return it }
        return extractBalanced(raw)
    }

    // Linear fence scan instead of a lazy regex over the whole input (avoids quadratic backtracking).
    private fun extractFromFences(raw: String, jsonOnly: Boolean): String? {
        var searchFrom = 0
        while (true) {
            val open = raw.indexOf(FENCE, searchFrom)
            if (open < 0) return null
            var contentStart = open + FENCE.length
            if (raw.regionMatches(contentStart, "json", 0, 4, ignoreCase = true)) {
                contentStart += 4
            } else if (jsonOnly) {
                searchFrom = open + 1
                continue
            }
            while (contentStart < raw.length && raw[contentStart].isFenceWhitespace()) contentStart++
            val close = raw.indexOf(FENCE, contentStart)
            if (close < 0) return null
            extractBalanced(raw.substring(contentStart, close))?.let { return it }
            searchFrom = close + FENCE.length
        }
    }

    private fun Char.isFenceWhitespace(): Boolean =
        this == ' ' || this == '\t' || this == '\n' || this == '\u000B' || this == '\u000C' || this == '\r'

    private fun extractBalanced(text: String): String? {
        var stack = IntArray(16)
        var depth = 0
        var bestStart = -1
        var bestEnd = -1
        var inString = false
        var escaped = false

        for (i in text.indices) {
            val c = text[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (inString) {
                if (c == '\\') escaped = true else if (c == '"') inString = false
                continue
            }
            if (c == '"') {
                inString = true
                continue
            }

            if (c == '{') {
                if (depth == stack.size) {
                    stack = stack.copyOf(depth * 2)
                }
                stack[depth++] = i
            } else if (c == '}' && depth > 0) {
                val start = stack[--depth]
                if (depth == 0) return text.substring(start, i + 1)
                // Keep the earliest balanced object inside an unclosed outer brace as a fallback.
                if (bestStart < 0 || start < bestStart) {
                    bestStart = start
                    bestEnd = i + 1
                }
            }
        }
        return if (bestStart >= 0) text.substring(bestStart, bestEnd) else null
    }
}
