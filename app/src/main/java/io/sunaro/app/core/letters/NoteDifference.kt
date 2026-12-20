// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

/** One contiguous edit, retaining complete lines on both sides of the change. */
internal data class NoteDifference(val prefix: Int, val suffix: Int, val removed: String, val added: String) {
    companion object {
        fun compare(before: String, after: String): NoteDifference {
            val limit = minOf(before.length, after.length)
            var start = 0
            var prefix = 0
            var suffix = 0
            var i = 0
            while (i < limit && before[i] == after[i]) {
                if (before[i] == '\n') {
                    start = i + 1
                    prefix++
                }
                i++
            }
            var end = 0
            i = 1
            while (i <= limit - start && before[before.length - i] == after[after.length - i]) {
                if (before[before.length - i] == '\n') {
                    end = i - 1
                    suffix++
                }
                i++
            }
            return NoteDifference(prefix, suffix, before.substring(start, before.length - end),
                after.substring(start, after.length - end))
        }
    }
}
