// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import kotlinx.serialization.Serializable
import java.util.UUID

/** Local draft only. A suggestion never grants a project or a network request. */
@Serializable
internal data class ResearchOffer(
    val goal: String,
    val query: Lookup,
    val id: String = UUID.randomUUID().toString()
) {
    val valid get() = goal.length in 5..240 && plain(goal) && query.allowed() && plain(query.words)

    companion object {
        const val INSTRUCTION = """
仅当查公开证据能实质推进用户当前的事、且用户没有拒绝时，可改用研究提议。第一行只写 RESEARCH_WIKI 或 RESEARCH_ARXIV。第二行写不含个人信息的公开检索词（最多100字，论文用英文），第三行写独立、可编辑的研究目标（5至240字），第四行起用一至三行自然说明值得核对的具体差异和理由。不要包含联系人、地址、网址、私有材料或承诺已开始工作。提议不等于执行，须用户另行授权。"""
        private val unsafe = Regex("""[@:/\\<>]|身份证|手机号码|家庭住址|银行卡|password|secret|token""", RegexOption.IGNORE_CASE)
        private fun hasBalancedSurrogates(text: String): Boolean {
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c.isHighSurrogate()) {
                    if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) return false
                    i += 2
                } else if (c.isLowSurrogate()) {
                    return false
                } else {
                    i++
                }
            }
            return true
        }
        private fun plain(text: String) = text.isNotBlank() && !LetterPolicy.sensitive(text) &&
            !unsafe.containsMatchIn(text) && text.none { it.isISOControl() || it.category == CharCategory.FORMAT } &&
            hasBalancedSurrogates(text)
    }
}

internal data class PartnerReply(val lines: List<String>, val offer: ResearchOffer? = null, val checklist: String = "") {
    companion object {
        fun parse(raw: String): PartnerReply {
            val parts = raw.trim().split('\n', limit = 4)
            val tag = parts.first().trim()
            if (!tag.startsWith("RESEARCH_")) return PartnerReply(LetterPolicy.split(raw))
            if (tag !in setOf("RESEARCH_WIKI", "RESEARCH_ARXIV") || parts.size != 4) return PartnerReply(emptyList())
            val draft = ResearchOffer(parts[2].trim(), Lookup(parts[1].trim(), tag == "RESEARCH_ARXIV"))
            val lines = LetterPolicy.split(parts[3])
            if (!draft.valid || lines.isEmpty() || lines.any(LetterPolicy::sensitive)) return PartnerReply(emptyList())
            return PartnerReply(lines, draft)
        }
    }
}

internal fun Mailbox.offerAvailable(line: Letter): Boolean {
    val draft = line.offer ?: return false
    return !paused && !line.offerClosed && line.projectRef.isBlank() && !line.mine && line.taskId.isEmpty() && draft.valid &&
        (line.thread.isEmpty() || thoughts.any {
            it.id == line.thread && it.stage in setOf(ThoughtStage.SHARED, ThoughtStage.WAITING)
        })
}
