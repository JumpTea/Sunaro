// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.plans

/** Pure helper extracting editable checklist lines from a [PlanCard] without mutating the card. */
object PlanCardTodos {
    const val MAX_LINES = 20
    private val bulletPrefix = Regex("""^(?:[-*•·]\s+|\d+[.、)]\s+)""")
    private val checkboxPrefix = Regex("""^(?:\[\s*]|[☐□])\s*""")

    fun extractLines(body: String, title: String = ""): List<String> {
        val normalizedTitle = title.trim()
        val seen = linkedSetOf<String>()
        for (raw in body.lineSequence()) {
            val cleaned = raw.trim()
                .replaceFirst(bulletPrefix, "")
                .replaceFirst(checkboxPrefix, "")
                .trim()
            if (cleaned.isEmpty()) continue
            if (normalizedTitle.isNotEmpty() && cleaned.equals(normalizedTitle, ignoreCase = true)) continue
            seen += cleaned
            if (seen.size >= MAX_LINES) break
        }
        return seen.toList()
    }
}
