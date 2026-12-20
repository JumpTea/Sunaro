// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

/** Local navigation aid only. Lexical overlap cannot establish whether a claim is true. */
internal object CitationMatch {
    private val marker = Regex("""\[S(\d+)]""")
    private val sentenceEnd = Regex("""[。！？!?；;]+[”’"」』]*|(?<!\.)\.++[”’"]*(?=\s|$)|[\r\n]+""")
    private val terms = Regex("""[\u3400-\u9fff]+|[a-zA-Z]{2,}|\d+(?:\.\d+)?""")
    private val ignored = setOf(
        "is", "as", "at", "it", "in", "of", "to", "an", "or", "on", "by", "be", "we",
        "are", "was", "were", "the", "and", "but", "with", "for", "from", "that", "this",
        "show", "shows", "study", "results", "these", "have", "has", "can", "will",
        "研究", "表明", "显示", "可以", "结果", "发现", "这个", "我们", "据此", "资料", "指出"
    )

    fun find(report: String, id: Int, excerpt: String): String? {
        if (id !in 1..6 || report.length !in 1..8192 || excerpt.length !in 1..4000) return null
        val claims = linkedSetOf<String>()
        var start = 0
        var previous = ""
        for (match in marker.findAll(report)) {
            val before = report.substring(start, match.range.first)
            start = match.range.last + 1
            // Adjacent references share the same claim. Never borrow from a separate line.
            if (before.any { it !in " \t,，、" }) {
                previous = if (before.trimEnd(' ', '\t').lastOrNull() in listOf('\n', '\r')) ""
                    else sentences(before.takeLast(256)).lastOrNull().orEmpty()
            }
            if (match.groupValues[1] != id.toString()) continue
            if (previous.isBlank()) return null
            claims.add(previous)
            if (claims.size > 12) return null
        }
        if (claims.isEmpty()) return null
        val lines = sentences(excerpt).associateWith { tokens(it) }
        // A source chip belongs to the whole report. All its claims must agree on one sentence.
        var selected: String? = null
        for (claim in claims) {
            val line = locate(tokens(claim), lines) ?: return null
            if (selected != null && selected != line) return null
            selected = line
        }
        return selected
    }

    private fun locate(query: Set<String>, lines: Map<String, Set<String>>): String? {
        val total = query.sumOf { weight(it) }
        var best: String? = null
        var high = 0
        var second = 0
        for ((line, words) in lines) {
            val score = words.sumOf { if (it in query) weight(it) else 0 }
            if (score * 3 < total) continue
            if (score > high) {
                second = high
                high = score
                best = line
            } else if (score > second) second = score
        }
        // Three distinct Han pairs or two substantive Latin terms usually clear the threshold.
        return best?.takeIf { high >= 3 && high * 4 > second * 5 &&
            lines.getValue(it).any { word -> !word.first().isDigit() && word in query } }
    }

    private fun sentences(text: String) = sequence {
        var start = 0
        for (boundary in sentenceEnd.findAll(text)) {
            val end = boundary.range.last + 1
            val line = text.substring(start, end).trim()
            if (line.isNotEmpty()) yield(line)
            start = end
        }
        text.substring(start).trim().takeIf { it.isNotEmpty() }?.let { yield(it) }
    }

    private fun tokens(text: String): Set<String> = buildSet {
        for (term in terms.findAll(text)) {
            val word = term.value.lowercase()
            if (word.first() in '\u3400'..'\u9fff') {
                for (i in 1 until word.length) {
                    val pair = word.substring(i - 1, i + 1)
                    if (pair !in ignored) add(pair)
                }
            } else if (word !in ignored) add(word)
        }
    }

    private fun weight(term: String) = if (term.first() in 'a'..'z') 2 else 1
}
