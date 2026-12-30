// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

/** Check the original draft before trimming or collapsing spaces. Each parser still matches a whole command. */
internal fun String.isDirectRequest(): Boolean {
    if (length !in 1..256 || !LetterPolicy.wellFormed(this)) return false
    for ((index, ch) in withIndex()) {
        if (LetterPolicy.unsafeChar(ch) || ch in "\"“”‘「」『』《》<>«»＂＇\u0060\uFFFD") return false
        // A word-internal apostrophe is valid in today's, what's and King's Cross.
        if ((ch == '\'' || ch == '’') &&
            (getOrNull(index - 1)?.isLetter() != true || getOrNull(index + 1)?.isLetter() != true)) return false
    }
    return true
}
