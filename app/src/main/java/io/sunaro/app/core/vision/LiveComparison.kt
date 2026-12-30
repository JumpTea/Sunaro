// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vision

import io.sunaro.app.core.brain.ImageAttachment

/** References never survive a pause or cross an approval. A historical selection is single-use. */
internal class LiveComparison(private var chosen: ImageAttachment? = null) {
    private class Sample(val image: ImageAttachment, val signature: VisualSignature)
    private var pinned: Sample? = null
    private var recent: Sample? = null

    private var earlier: Sample? = null
    private var lastAsked: Sample? = null

    fun pin(enabled: Boolean): Boolean {
        pinned = if (enabled) recent else null
        return pinned != null
    }

    fun select(question: String?, signature: VisualSignature, compareMode: Boolean = false): ImageAttachment? {
        if (question == null) return null
        if (!requestsComparison(question) && (!compareMode || DECLINE.containsMatchIn(compactForDecline(question)))) return null
        chosen?.let { return it }
        if (PIN.containsMatchIn(question)) return pinned?.image
        if (ASKED.containsMatchIn(question)) lastAsked?.let { return it.image }
        val last = recent ?: return null
        return if (signature.changedFrom(last.signature)) last.image else earlier?.image ?: last.image
    }

    fun sent(image: ImageAttachment, signature: VisualSignature, asked: Boolean) {
        val last = recent
        if (last != null && signature.changedFrom(last.signature)) earlier = last
        val sample = Sample(image, signature)
        recent = sample
        if (asked) {
            lastAsked = sample
            chosen = null
        }
    }

    fun clear() {
        chosen = null
        pinned = null
        recent = null
        earlier = null
        lastAsked = null
    }

    companion object {
        private val COMPARE_ZH = listOf(
            "比对", "对比", "比较", "变化", "差别", "区别", "不同", "不一样",
            "变了", "有变", "前后", "和刚才", "跟刚才"
        )
        private val COMPARE_EN = Regex(
            "(?i)\\b(compare|difference|changed|earlier|before and after)\\b"
        )
        private val PIN = Regex("锁定|固定参考|标记帧|(?i)\\bpinned\\b")
        private val ASKED = Regex("上次问|刚才问|上一问|上个问题")
        private val DECLINE = Regex(
            "(不用|不要|别|无需|不必)[\\s\\S]{0,12}?(对比|比对|比较|看之前|看刚才|用锁定|看锁定|用旧图)|" +
                "只看现在|只看当前|(?i)do\\s*(?:n['’]?t|not)\\s*compare"
        )

        fun requestsComparison(text: String): Boolean {
            val cleaned = cleanForCompare(text)
            if (!matchesCompare(cleaned)) return false
            return !DECLINE.containsMatchIn(compactForDecline(text))
        }

        private fun matchesCompare(text: String): Boolean {
            if (COMPARE_ZH.any { text.contains(it) }) return true
            if (hasEarlierComparison(text)) return true
            return COMPARE_EN.containsMatchIn(text)
        }

        /**
         * Equivalent to the old "上次.*(比|一样)" pattern, but scanned once so that
         * repeated "上次" tokens can never trigger quadratic backtracking.
         */
        private fun hasEarlierComparison(text: String): Boolean {
            var seenEarlier = false
            var i = 0
            while (i < text.length) {
                if (text[i] == '\n') {
                    seenEarlier = false
                    i++
                    continue
                }
                if (text.startsWith("上次", i)) {
                    seenEarlier = true
                    i += 2
                    continue
                }
                if (seenEarlier && (text[i] == '比' || text.startsWith("一样", i))) return true
                i++
            }
            return false
        }

        private fun isFormatOrControl(ch: Char): Boolean {
            val code = ch.code
            return ch.isISOControl() ||
                code == 0x200B || code in 0x200D..0x200F ||
                code in 0x202A..0x202E || code in 0x2060..0x2069 ||
                code == 0x061C || code == 0xFEFF
        }

        /** Keep whitespace so English word boundaries survive, drop invisible directions/controls. */
        private fun cleanForCompare(text: String): String {
            var needsClean = false
            for (ch in text) {
                if (isFormatOrControl(ch)) {
                    needsClean = true
                    break
                }
            }
            if (!needsClean) return text
            return buildString(text.length) {
                for (ch in text) if (!isFormatOrControl(ch)) append(ch)
            }
        }

        /** Whitespace and invisible controls become zero-width for explicit-decline detection. */
        private fun compactForDecline(text: String): String = buildString(text.length) {
            for (ch in text) {
                if (!ch.isWhitespace() && !Character.isSpaceChar(ch) && !isFormatOrControl(ch)) append(ch)
            }
        }
    }
}
