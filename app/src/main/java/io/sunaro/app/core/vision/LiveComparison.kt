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

    fun select(question: String?, signature: VisualSignature): ImageAttachment? {
        if (question == null) return null
        chosen?.let { return it }
        if (!requestsComparison(question)) return null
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
        private val COMPARE = Regex(
            "比对|对比|比较|变化|差别|区别|不同|不一样|变了|有变|前后|和刚才|跟刚才|上次.*(比|一样)|" +
                "(?i)\\b(compare|difference|changed|earlier|before and after)\\b"
        )
        private val PIN = Regex("锁定|固定参考|标记帧|(?i)\\bpinned\\b")
        private val ASKED = Regex("上次问|刚才问|上一问|上个问题")
        private val DECLINE = Regex("(不用|不要|别|无需|不必).{0,5}(对比|比对|比较|看之前|看刚才|用锁定|看锁定|用旧图)|只看现在|只看当前|(?i)do(n.t| not) compare")
        fun requestsComparison(text: String) = COMPARE.containsMatchIn(text) && !DECLINE.containsMatchIn(text)
    }
}
