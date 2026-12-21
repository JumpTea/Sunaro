// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

internal fun isForbiddenVisibleCodePoint(cp: Int): Boolean =
    (Character.isISOControl(cp) && cp != '\n'.code && cp != '\r'.code && cp != '\t'.code) ||
        Character.getType(cp) == Character.FORMAT.toInt()

/** Rejects NUL/C1/bidi FORMAT (including supplementary-plane code points) and unpaired surrogates. */
internal fun hasForbiddenText(text: String): Boolean {
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            c.isHighSurrogate() -> {
                if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) return true
                val cp = Character.toCodePoint(c, text[i + 1])
                if (isForbiddenVisibleCodePoint(cp)) return true
                i += 2
            }
            c.isLowSurrogate() -> return true
            else -> {
                if (isForbiddenVisibleCodePoint(c.code)) return true
                i++
            }
        }
    }
    return false
}

/** Drops forbidden controls/FORMAT code points and malformed UTF-16 surrogates. */
internal fun sanitizeVisibleText(text: String): String {
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            c.isHighSurrogate() -> {
                if (i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                    val cp = Character.toCodePoint(c, text[i + 1])
                    if (!isForbiddenVisibleCodePoint(cp)) out.append(c).append(text[i + 1])
                    i += 2
                } else i++
            }
            c.isLowSurrogate() -> i++
            else -> {
                if (!isForbiddenVisibleCodePoint(c.code)) out.append(c)
                i++
            }
        }
    }
    return out.toString()
}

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
        !hasForbiddenText(text) &&
        runCatching { text.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess
}
