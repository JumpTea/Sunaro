// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

/** Changed passages in reading order. A passage can have an unchanged middle. */
internal data class ReportDifference(
    val removed: List<String>,
    val added: List<String>,
    val grouped: Boolean = false
) {
    companion object {
        private const val MAX_PARTS = 96

        fun compare(before: String, after: String): ReportDifference {
            if (before == after) return ReportDifference(emptyList(), emptyList())
            val middle = NoteDifference.compare(before, after)
            val old = parts(middle.removed)
            val current = parts(middle.added)
            val removed = mutableListOf<String>()
            val added = mutableListOf<String>()

            fun change(left: String, right: String) {
                // Kotlin string helpers preserve UTF-16 pairs at both boundaries.
                val shared = left.commonPrefixWith(right).length
                val start = minOf(startOfLabel(left, shared), startOfLabel(right, shared))
                val a = left.drop(start)
                val b = right.drop(start)
                val suffix = a.commonSuffixWith(b).length
                val end = minOf(suffix, trailingText(a, suffix), trailingText(b, suffix))
                if (a.length > end) removed += a.dropLast(end)
                if (b.length > end) added += b.dropLast(end)
            }

            if (old == null || current == null) {
                change(middle.removed, middle.added)
                return ReportDifference(removed, added, grouped = true)
            }

            // Align unchanged sentences. At most 97 × 97 integers, only for the selected pair.
            val common = Array(old.size + 1) { IntArray(current.size + 1) }
            for (i in old.indices.reversed()) {
                for (j in current.indices.reversed()) {
                    common[i][j] = if (old[i] == current[j]) 1 + common[i + 1][j + 1]
                        else maxOf(common[i + 1][j], common[i][j + 1])
                }
            }
            var i = 0
            var j = 0
            while (i < old.size || j < current.size) {
                if (i < old.size && j < current.size && old[i] == current[j]) {
                    i++
                    j++
                    continue
                }
                val left = i
                val right = j
                while (i < old.size && j < current.size && old[i] != current[j]) {
                    if (common[i + 1][j] >= common[i][j + 1]) i++ else j++
                }
                if (i == old.size || j == current.size) {
                    i = old.size
                    j = current.size
                }
                change(old.subList(left, i).joinToString(""), current.subList(right, j).joinToString(""))
            }
            return ReportDifference(removed, added)
        }

        // Keep the complete [S1] label when only its number changes.
        private fun labelAt(text: String, boundary: Int): Int? {
            for (i in maxOf(0, boundary - 3) until boundary) {
                if (text.startsWith("[S", i) && text.getOrNull(i + 2)?.isDigit() == true &&
                    text.getOrNull(i + 3) == ']') return i
            }
            return null
        }

        private fun startOfLabel(text: String, boundary: Int) = labelAt(text, boundary) ?: boundary

        private fun trailingText(text: String, suffix: Int): Int {
            val label = labelAt(text, text.length - suffix) ?: return suffix
            return text.length - label - 4
        }

        private fun parts(text: String): List<String>? {
            val result = mutableListOf<String>()
            var start = 0
            for (i in text.indices) {
                if (text[i] in "\n。！？；!?" || i == text.lastIndex ||
                    (text[i] == '.' && text[i + 1].isWhitespace())) {
                    if (result.size == MAX_PARTS) return null
                    result += text.substring(start, i + 1)
                    start = i + 1
                }
            }
            return result
        }
    }
}
