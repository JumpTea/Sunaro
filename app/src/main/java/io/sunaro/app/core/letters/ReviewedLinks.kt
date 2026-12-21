// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

/** Local paste only. A URL must occupy a full whitespace-delimited token. Never repair a rejected URL. */
internal class ReviewedLinks private constructor(
    val candidates: List<ArticleAddress>, val omitted: Int
) {
    fun merge(existing: String, selected: List<ArticleAddress>): String? {
        if (selected.isEmpty() || selected.size > 3 || selected.any { it !in candidates }) return null
        val old = if (existing.isBlank()) emptyList() else PageResearch.seeds(existing) ?: return null
        val proposal = (old + selected).joinToString("\n") { it.url.toString() }
        return proposal.takeIf { PageResearch.seeds(it) != null }
    }

    companion object {
        const val MAX_INPUT = 8192
        private val tokens = Regex("""\S+""")
        fun parse(input: String): ReviewedLinks? {
            if (input.length > MAX_INPUT) return null
            val found = linkedMapOf<String, ArticleAddress>()
            var skipped = 0
            for (match in tokens.findAll(input)) {
                val token = match.value
                if (!token.contains("://")) continue
                val site = if (hasForbiddenText(token)) null else ArticleAddress.parse(token)?.takeIf {
                    PageResearch.safeSeed(it) && !hasForbiddenText(it.url.toString())
                }
                if (site == null || found.size >= 12 || site.url.toString() in found ||
                    token.any { it in "<>\"" } || token.indexOf("://", 8) >= 0) {
                    skipped++
                } else found[site.url.toString()] = site
            }
            return ReviewedLinks(found.values.toList(), skipped)
        }
    }
}
