// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import okhttp3.HttpUrl.Companion.toHttpUrl

/** Only a versioned public citation can be checked. Rebuild the endpoint from its public ID. */
internal class RevisionSource private constructor(val host: String, val id: String, val version: Long) {
    val papers get() = host == "arxiv.org"
    val requestHost get() = if (papers) "export.arxiv.org" else host

    fun endpoint(): String {
        if (papers) return "https://$requestHost/api/query".toHttpUrl().newBuilder()
            .addQueryParameter("id_list", id).addQueryParameter("max_results", "1").build().toString()
        return "https://$requestHost/w/api.php".toHttpUrl().newBuilder().apply {
            addQueryParameter("action", "query")
            addQueryParameter("pageids", id)
            addQueryParameter("prop", "extracts|info")
            addQueryParameter("exintro", "1")
            addQueryParameter("explaintext", "1")
            addQueryParameter("exchars", "1200")
            addQueryParameter("formatversion", "2")
            addQueryParameter("format", "json")
        }.build().toString()
    }

    fun accepts(item: Evidence): Boolean {
        val other = from(item) ?: return false
        return sameSource(other) && other.version >= version
    }

    fun sameSource(other: RevisionSource) = other.host == host && other.id == id

    companion object {
        private val wiki = Regex("""https://((?:en|zh)\.wikipedia\.org)/\?curid=([1-9]\d{0,17})""")
        private val paper = Regex("""https://arxiv\.org/abs/(\d{4}\.\d{4,5}|[a-zA-Z][a-zA-Z.-]{0,31}/\d{7})v([1-9]\d{0,8})""")

        fun from(item: Evidence): RevisionSource? {
            if (item.article || !item.valid) return null
            if (item.revision > 0) {
                val fields = wiki.matchEntire(item.url)?.groupValues ?: return null
                return RevisionSource(fields[1], fields[2], item.revision)
            }
            val fields = paper.matchEntire(item.url)?.groupValues ?: return null
            return RevisionSource("arxiv.org", fields[1], fields[2].toLong())
        }
    }
}

internal fun AgentTaskState.watchableSources(): Map<Int, RevisionSource> {
    if (!hasReviewedReport(null)) return emptyMap()
    val items = reportMaterials()
    return Research.references(output, items).mapNotNull { n ->
        RevisionSource.from(items[n - 1])?.let { n to it }
    }.toMap()
}
