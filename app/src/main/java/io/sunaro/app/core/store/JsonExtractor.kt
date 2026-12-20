// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.store

/**
 * Balanced JSON object extractor for LLM responses that may include prose or markdown fences.
 */
object JsonExtractor {

    private val JSON_FENCE_REGEX = Regex("```json\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
    private val FENCE_REGEX = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE)

    fun extractFirstObject(raw: String): String? {
        if (raw.isBlank()) return null
        for (match in JSON_FENCE_REGEX.findAll(raw)) {
            extractBalanced(match.groupValues[1])?.let { return it }
        }
        for (match in FENCE_REGEX.findAll(raw)) {
            extractBalanced(match.groupValues[1])?.let { return it }
        }
        return extractBalanced(raw)
    }

    private fun extractBalanced(text: String): String? {
        var start = -1
        var depth = 0
        var inString = false
        var escaped = false

        for (i in text.indices) {
            val c = text[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (c == '\\' && inString) {
                escaped = true
                continue
            }
            if (c == '"') {
                inString = !inString
                continue
            }
            if (inString) continue

            if (c == '{') {
                if (depth == 0) start = i
                depth++
            } else if (c == '}' && depth > 0) {
                depth--
                if (depth == 0 && start >= 0) {
                    return text.substring(start, i + 1)
                }
            }
        }
        return null
    }
}
