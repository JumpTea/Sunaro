// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.notebook

import io.sunaro.app.core.mail.MailChecklist
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import java.text.Normalizer

/** Local note match summary returned to Nim before any cloud context is ever built. */
data class NoteSearchMatch(
    val id: String,
    val title: String,
    val preview: String,
    val updatedAt: Long,
    val score: Int
)

/** Redacted local notebook context snapshot bound to exact note revision timestamps. */
internal data class NoteExcerpt(val versions: Map<String, Long>, val block: String) {
    fun current(notes: NoteRepository): Boolean {
        if (versions.isEmpty()) return false
        val index = notes.index.value.notes
        return versions.all { (id, updatedAt) ->
            index.singleOrNull { it.id == id }?.updatedAt == updatedAt
        }
    }
}

/** Deterministic local notebook commands accepted by Nim across all initiative tiers. */
sealed interface NoteCommand {
    data class Search(val query: String) : NoteCommand
    data class ExtractTodos(val query: String) : NoteCommand
    data class Append(val targetTitle: String, val content: String) : NoteCommand
}

/**
 * Bidirectional notebook ↔ Nim helpers:
 * - Deterministic local search, unchecked TODO extraction, and CAS-safe append preview.
 * - Redacted, length-bounded context builder for opt-in/tier-2 cloud retrieval that never grants
 *   tool permissions and never writes back to long-term memory.
 */
object NoteContinuity {
    const val MAX_MATCHES = 5
    const val MAX_SNIPPET_CHARS = 320
    const val MAX_TOTAL_CONTEXT_CHARS = 960

    private val uncheckedLine = Regex("""^\s*(?:[-*•·]\s+)?(?:\[\s*]|☐|□)\s+(.+)$""")
    private val searchPrefix = Regex("""^(?:请|帮我)?(?:查找?|搜索?|找一下|打开|看看)\s*笔记\s*(?:[:：]\s*|\s+)(.+)$""")
    private val todoExtractPrefix = Regex("""^(?:请|帮我)?(?:从|把)?\s*笔记\s*(?:[:：]\s*|\s+)?(.*?)(?:里的|中的|的)?(?:待办|清单|未完成项)(?:提取出来|整理出来|转成清单|列出来)?$""")
    private val appendRegex = Regex("""^(?:请|帮我)?(?:追加|补充|添加)(?:到|进)?笔记\s*《?([^《》：:\n]{1,40})》?\s*[:：]\s*(.+)$""")
    private val negationOrQuestion = Regex("""[?？]|不要|别|不用|能不能|可不可以|怎么|如何|为什么""")

    /** Tier-2 defaults to enabled when a cloud model is connected; Tier 0/1 default to disabled. */
    fun isCloudRetrievalEnabled(
        initiativeLevel: Int,
        hasCloudModel: Boolean,
        explicitOverride: Boolean?
    ): Boolean {
        if (!hasCloudModel) return false
        return explicitOverride ?: (initiativeLevel == 2)
    }

    private val englishSearch = Regex("""(?i)(?:please +)?(?:find|search)(?: +my)? +notes? +(?:about|for) +(.{1,60})""")
    private val englishExtract = Regex("""(?i)(?:please +)?extract +(?:tasks|to-?dos) +from +(?:my +|the +)?note +(.{1,60})""")
    private val englishAppend = Regex("""(?i)(?:please +)?append +to +(?:my +|the +)?note +([^:：]{1,40})[:：] *(.+)""")

    fun parseCommand(raw: String): NoteCommand? {
        val input = raw.trim().trimEnd('。', '！', '!')
        if (input.isEmpty() || input.length > 400) return null
        if (negationOrQuestion.containsMatchIn(input)) return null

        if (raw.length <= 400 && !raw.any(Char::isISOControl) && !io.sunaro.app.core.mail.hasInvisibleMark(raw)) {
            englishSearch.matchEntire(input)?.let { return NoteCommand.Search(it.groupValues[1].trim()) }
            englishExtract.matchEntire(input)?.let { return NoteCommand.ExtractTodos(it.groupValues[1].trim()) }
            englishAppend.matchEntire(raw.trim())?.destructured?.let { (title, body) ->
                if (title.isNotBlank() && body.isNotBlank()) return NoteCommand.Append(title.trim(), body.trim())
            }
        }

        appendRegex.matchEntire(input)?.let { m ->
            val title = m.groupValues[1].trim()
            val body = m.groupValues[2].trim()
            if (title.isNotEmpty() && body.isNotEmpty()) return NoteCommand.Append(title, body)
        }
        todoExtractPrefix.matchEntire(input)?.let { m ->
            val query = m.groupValues[1].trim().trimEnd('》').trimStart('《').trim()
            if (input.contains("待办") || input.contains("清单") || input.contains("未完成")) {
                return NoteCommand.ExtractTodos(query)
            }
        }
        searchPrefix.matchEntire(input)?.let { m ->
            val q = m.groupValues[1].trim()
            if (q.isNotEmpty() && q.length <= 60) return NoteCommand.Search(q)
        }
        return null
    }

    private val wordPattern = Regex("""[a-z0-9]{2,}|[\u4e00-\u9fff]{2,}""")

    private fun queryTokens(normalized: String): Set<String> {
        val tokens = linkedSetOf<String>()
        for (match in wordPattern.findAll(normalized)) {
            val v = match.value
            if (v.first() in '\u4e00'..'\u9fff') {
                if (v.length <= 4) tokens += v
                v.windowed(2).forEach { tokens += it }
            } else {
                tokens += v
            }
        }
        if (tokens.isEmpty()) normalized.split(Regex("""\s+""")).filter { it.isNotEmpty() }.forEach { tokens += it }
        return tokens
    }

    fun search(
        notes: NoteRepository,
        query: String,
        limit: Int = MAX_MATCHES
    ): List<NoteSearchMatch> {
        val q = Normalizer.normalize(query.trim(), Normalizer.Form.NFKC).lowercase()
        if (q.isEmpty() || limit <= 0) return emptyList()
        val tokens = queryTokens(q)
        if (tokens.isEmpty()) return emptyList()

        return notes.index.value.notes.mapNotNull { meta ->
            val doc = notes.previewNote(meta.id) ?: return@mapNotNull null
            val titleNorm = Normalizer.normalize(doc.title, Normalizer.Form.NFKC).lowercase()
            val bodyNorm = Normalizer.normalize(doc.content, Normalizer.Form.NFKC).lowercase()
            var score = 0
            if (titleNorm == q) score += 100
            if (titleNorm.contains(q)) score += 40
            if (bodyNorm.contains(q)) score += 15
            for (token in tokens) {
                if (titleNorm.contains(token)) score += 20
                if (bodyNorm.contains(token)) score += 5
            }
            if (score <= 0) null
            else NoteSearchMatch(
                id = doc.id,
                title = doc.title,
                preview = doc.content.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().take(120),
                updatedAt = doc.updatedAt,
                score = score
            )
        }.sortedWith(compareByDescending<NoteSearchMatch> { it.score }.thenByDescending { it.updatedAt })
            .take(limit)
    }

    fun extractUncheckedTodos(content: String): List<String> {
        val result = linkedSetOf<String>()
        for (line in content.lineSequence()) {
            val match = uncheckedLine.matchEntire(line) ?: continue
            val item = match.groupValues[1].trim()
            if (item.isNotEmpty() && MailChecklist.safeItem(item)) result += item
        }
        return result.toList()
    }

    fun appendContent(before: NoteDocument, addition: String): String {
        val clean = addition.trim()
        if (clean.isEmpty()) return before.content
        return if (before.content.isBlank()) clean else "${before.content.trimEnd()}\n$clean"
    }

    /**
     * Builds a redacted, length-bounded read-only context block for cloud chat retrieval.
     * Every title and snippet passes through [OutboundPrivacyGateway.redact] before leaving device.
     */
    fun buildRedactedContextBlock(notes: NoteRepository, query: String): String =
        findContext(notes, query)?.block.orEmpty()

    /**
     * Finds up to 3 relevant local notes, redacts titles and bodies through
     * [OutboundPrivacyGateway], and binds exact note `updatedAt` timestamps so stale or deleted
     * notes immediately invalidate any transient reply referencing them.
     */
    internal fun findContext(notes: NoteRepository, query: String): NoteExcerpt? {
        val matches = search(notes, query, limit = 3)
        if (matches.isEmpty()) return null
        val sb = StringBuilder()
        sb.appendLine("[本机笔记只读参考 · 已脱敏，不授予任何操作权限]")
        var used = sb.length
        val versions = linkedMapOf<String, Long>()
        for (match in matches) {
            val doc = notes.previewNote(match.id) ?: continue
            val safeTitle = OutboundPrivacyGateway.redact(doc.title).text.take(60)
            val safeBody = OutboundPrivacyGateway.redact(doc.content.trim()).text
                .replace(Regex("""\s+"""), " ")
                .take(MAX_SNIPPET_CHARS)
            val entry = "- 《$safeTitle》（版本:${doc.updatedAt}）：$safeBody\n"
            if (used + entry.length > MAX_TOTAL_CONTEXT_CHARS) break
            sb.append(entry)
            used += entry.length
            versions[doc.id] = doc.updatedAt
        }
        return if (versions.isNotEmpty() && used > 40) {
            NoteExcerpt(versions, sb.toString().trimEnd())
        } else null
    }
}
