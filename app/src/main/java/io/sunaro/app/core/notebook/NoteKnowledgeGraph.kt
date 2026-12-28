// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.notebook

import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import java.text.Normalizer

internal data class NoteFullTextHit(
    val meta: NoteMeta,
    val score: Int,
    val matchedSnippet: String,
    val tags: Set<String>
)

/**
 * Local knowledge-graph helpers for the AI notebook:
 * - Inline `#tag` extraction (ignoring Markdown ATX headings, URLs, and fenced code blocks)
 * - `[[WikiLink]]` extraction and backlink resolution
 * - CJK-aware full-text + tag-filtered search
 * - Portable offline Markdown bundle export (with optional redaction)
 */
internal object NoteKnowledgeGraph {
    private val inlineTagRegex = Regex("""(?<![\w/:.#])#([\p{L}\p{N}_-]{1,24})""")
    private val wikiLinkRegex = Regex("""\[\[([^\]\r\n]{1,64})]]""")
    private val wordPattern = Regex("""[a-z0-9]{2,}|[\u4e00-\u9fff]{2,}""")

    fun extractTags(content: String): Set<String> {
        val tags = linkedSetOf<String>()
        var inFence = false
        for (line in content.lineSequence()) {
            val trimmed = line.trimStart()
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                inFence = !inFence
                continue
            }
            if (inFence) continue
            // Skip Markdown ATX headings like "# Title".
            val clean = if (trimmed.startsWith("#") && trimmed.getOrNull(trimmed.takeWhile { it == '#' }.length) == ' ') {
                continue
            } else {
                // Strip URLs before scanning inline hashtags so URL fragments never become tags.
                trimmed.replace(Regex("""https?://\S+"""), " ")
            }
            inlineTagRegex.findAll(clean).forEach { m ->
                val tag = m.groupValues[1].trim()
                if (tag.isNotEmpty()) tags += tag.lowercase()
            }
        }
        return tags
    }

    fun extractWikiLinks(content: String): List<String> =
        wikiLinkRegex.findAll(content)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(20)
            .toList()

    fun backlinks(notes: NoteRepository, targetTitle: String, excludeId: String = ""): List<NoteMeta> {
        val needle = targetTitle.trim().lowercase()
        if (needle.isEmpty()) return emptyList()
        return notes.index.value.notes.filter { meta ->
            if (meta.id == excludeId) return@filter false
            val doc = notes.previewNote(meta.id) ?: return@filter false
            extractWikiLinks(doc.content).any { it.lowercase() == needle }
        }
    }

    fun allTags(notes: NoteRepository): Set<String> {
        val all = linkedSetOf<String>()
        notes.index.value.notes.forEach { meta ->
            notes.previewNote(meta.id)?.let { all += extractTags(it.content) }
        }
        return all
    }

    private fun tokensOf(query: String): Set<String> {
        val norm = Normalizer.normalize(query.trim(), Normalizer.Form.NFKC).lowercase()
        val out = linkedSetOf<String>()
        for (m in wordPattern.findAll(norm)) {
            val v = m.value
            if (v.first() in '\u4e00'..'\u9fff') {
                if (v.length <= 4) out += v
                v.windowed(2).forEach { out += it }
            } else out += v
        }
        if (out.isEmpty() && norm.isNotEmpty()) out += norm
        return out
    }

    fun fullTextSearch(
        notes: NoteRepository,
        query: String,
        tagFilter: String? = null
    ): List<NoteFullTextHit> {
        val cleanTag = tagFilter?.trim()?.removePrefix("#")?.lowercase()?.takeIf { it.isNotEmpty() }
        val cleanQuery = Normalizer.normalize(query.trim(), Normalizer.Form.NFKC).lowercase()
        val tokens = if (cleanQuery.isEmpty()) emptySet() else tokensOf(cleanQuery)
        return notes.index.value.notes.mapNotNull { meta ->
            val doc = notes.previewNote(meta.id) ?: return@mapNotNull null
            val tags = extractTags(doc.content)
            if (cleanTag != null && cleanTag !in tags) return@mapNotNull null
            if (cleanQuery.isEmpty()) {
                return@mapNotNull NoteFullTextHit(meta, 1, meta.preview, tags)
            }
            val titleNorm = Normalizer.normalize(doc.title, Normalizer.Form.NFKC).lowercase()
            val bodyNorm = Normalizer.normalize(doc.content, Normalizer.Form.NFKC).lowercase()
            var score = 0
            if (titleNorm.contains(cleanQuery)) score += 40
            if (bodyNorm.contains(cleanQuery)) score += 15
            if (tags.any { it.contains(cleanQuery) }) score += 25
            for (token in tokens) {
                if (titleNorm.contains(token)) score += 15
                if (bodyNorm.contains(token)) score += 5
            }
            if (score <= 0) return@mapNotNull null
            val snippet = doc.content.lineSequence()
                .map { it.trim() }
                .firstOrNull { line -> tokens.any { line.lowercase().contains(it) } || line.isNotEmpty() }
                .orEmpty()
                .take(120)
            NoteFullTextHit(meta, score, snippet, tags)
        }.sortedWith(compareByDescending<NoteFullTextHit> { it.score }.thenByDescending { it.meta.updatedAt })
    }

    fun exportMarkdownBundle(notes: NoteRepository, redactSensitive: Boolean = false): String = buildString {
        appendLine("# Sunaro 笔记本离线导出")
        appendLine()
        val all = notes.index.value.notes
        appendLine("> 共 ${all.size} 篇笔记${if (redactSensitive) "（已脱敏）" else ""}")
        all.forEach { meta ->
            val doc = notes.previewNote(meta.id) ?: return@forEach
            val tags = extractTags(doc.content)
            val links = extractWikiLinks(doc.content)
            val safeTitle = if (redactSensitive) OutboundPrivacyGateway.redact(doc.title).text else doc.title
            val safeContent = if (redactSensitive) OutboundPrivacyGateway.redact(doc.content).text else doc.content
            appendLine()
            appendLine("---")
            appendLine("## $safeTitle")
            appendLine("- updatedAt: ${doc.updatedAt}")
            if (tags.isNotEmpty()) appendLine("- tags: ${tags.joinToString(", ") { "#$it" }}")
            if (links.isNotEmpty()) appendLine("- links: ${links.joinToString(", ") { "[[$it]]" }}")
            appendLine()
            appendLine(safeContent.trimEnd())
        }
    }.trimEnd()
}
