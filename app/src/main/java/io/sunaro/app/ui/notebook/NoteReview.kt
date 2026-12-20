// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.notebook

internal enum class NoteReviewResult { APPLIED, CHANGED, SAVE_FAILED }

/** The original can change while the disk write is in flight, including from another screen. */
internal suspend fun commitNoteReview(
    current: () -> Boolean,
    saveOriginal: suspend () -> Boolean,
    apply: () -> Unit
): NoteReviewResult {
    if (!current()) return NoteReviewResult.CHANGED
    if (!saveOriginal()) return NoteReviewResult.SAVE_FAILED
    if (!current()) return NoteReviewResult.CHANGED
    apply()
    return NoteReviewResult.APPLIED
}

/** Bound both height (many empty lines) and width (one huge paragraph) of each text layout. */
internal fun noteTextParts(text: String): List<String> = buildList {
    var start = 0
    while (start < text.length) {
        var end = start
        var breaks = 0
        while (end < text.length && end - start < 1024 && breaks < 24) {
            val c = text[end++]
            when {
                c == '\r' -> {
                    if (text.getOrNull(end) == '\n') end++
                    breaks++
                }
                c == '\n' -> breaks++
                c.isHighSurrogate() && text.getOrNull(end)?.isLowSurrogate() == true -> end++
            }
        }
        add(text.substring(start, end))
        start = end
    }
}
