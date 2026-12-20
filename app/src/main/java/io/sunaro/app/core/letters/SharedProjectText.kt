// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

/** Accept one literal string, including a link as inert text. Never infer a goal or tool action. */
internal object SharedProjectText {
    const val MAX_INPUT = 12000

    fun accept(
        singleSend: Boolean,
        type: String?,
        text: String?,
        hasAttachment: Boolean,
        clipCount: Int,
        clipText: String?
    ): String? {
        if (!singleSend || !type.equals("text/plain", true) || hasAttachment || text == null ||
            clipCount !in 0..1 || (clipCount == 1 && clipText != text)) return null
        return text.takeIf { valid(it, MAX_INPUT) }
    }

    fun excerpt(text: String, start: Int, end: Int): String? {
        if (start !in 0..text.length || end !in start..text.length || text.length > MAX_INPUT) return null
        val selected = if (start == end) text else text.substring(start, end)
        return selected.takeIf { valid(it, 4000) }?.trim()
    }

    private fun valid(text: String, max: Int) = text.length in 1..max && text.isNotBlank() &&
        text.none { it.isISOControl() && it !in "\n\r\t" } &&
        runCatching { text.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess
}
