// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import java.time.LocalDate
import java.time.DateTimeException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Local, conservative comparison. Text equality is never treated as proof of truth. */
internal object ResearchAudit {
    data class Match(
        val id: Int, val text: String?, val review: CitationReview, val dates: Boolean,
        val scope: Boolean, val cited: Boolean, val units: Boolean, val pastDeadline: LocalDate?
    )
    data class Row(
        val claim: String, val matches: List<Match>, val sites: Int,
        val webCitations: Int, val duplicateText: Boolean,
        val overlappingSources: List<Pair<Int, Int>>
    )
    private val marker = Regex("""\[S(\d+)]""")
    private val years = Regex("""(?<!\d)(?:19|20)\d{2}(?!\d)""")
    private val dates = Regex("""(?<!\d)((?:19|20)\d{2})[-/.年](\d{1,2})(?:[-/.月](\d{1,2}))?(?!\d)""")
    private fun dateKeys(text: String) = dates.findAll(text).map {
        val (year, month, day) = it.destructured
        Triple(year, month.toInt(), day.toIntOrNull())
    }.toSet()
    // An explicit deadline in the excerpt is a cue to check the source, never a verdict.
    private val deadline = Regex(
        """(?:有效期至|有效至|截止日期(?:为)?|截止到|截止至|\bvalid (?:until|through)|\bexpires on)\s*[:：]?\s*""" +
            """((?:19|20)\d{2})(?:年(\d{1,2})月(\d{1,2})日|([-/.])(\d{1,2})\4(\d{1,2}))(?!\d)""",
        RegexOption.IGNORE_CASE
    )

    private fun pastDeadline(excerpt: String, today: LocalDate): LocalDate? {
        val matches = deadline.findAll(excerpt).take(2).toList()
        val (year, month, day, _, m, d) = matches.singleOrNull()?.destructured ?: return null
        return try {
            LocalDate.of(year.toInt(), (month.ifEmpty { m }).toInt(), (day.ifEmpty { d }).toInt())
                .takeIf { it.isBefore(today) }
        } catch (_: DateTimeException) {
            null
        }
    }

    private val quantities = Regex(
        """(?<![0-9])[-+]?\d++(?:\.\d++)?\s*(?:小时|分钟|秒|毫秒|年|个月|天|美元|元|万元|千克|毫克|克|公里|米|厘米|毫升|升|度|%|hours?|minutes?|seconds?|days?|weeks?|months?|years?|hrs?|mins?|secs?|mah|kwh|wh|kw|kg|mg|km|cm|mm|ml|gb|mb|tb|ms|hz|w|h|g|m|s)(?![a-z])""",
        RegexOption.IGNORE_CASE
    )
    private val qualifications = Regex("""仅限|仅在|只在|不适用|部分|少数|可能|最多|至少|截至|仅供|预计|\b(?:only|may|some|until|except|estimated)\b""",
        RegexOption.IGNORE_CASE)

    /** A missing or conflicting reference may use only an unspent, pre-approved lookup. */
    fun needsLookup(task: AgentTaskState, result: StepResult): Boolean {
        if (!task.cloud || task.lookup == null || task.declined || !task.permitsValid() ||
            task.lookupRecord != null || task.checks.isNotEmpty() || task.reservedSteps >= task.maxSteps ||
            task.evidence.isEmpty() || result.lookupReason.isNotBlank() || result.proposed != null ||
            result.state !in setOf(TaskPhase.REVIEW, TaskPhase.QUEUED) || result.text.isBlank()) return false
        if (!task.citationsComplete(result.text)) return true
        return compare(result.text, task.evidence).any { row ->
            row.matches.any { match ->
                match.cited && match.text != null && (match.dates || match.scope || match.units ||
                    match.review == CitationReview.NUMBER || match.review == CitationReview.POLARITY) &&
                    comparableWording(row.claim, match.text)
            }
        }
    }

    // Keep weaker differences visible to the reader without spending a pre-approved lookup on them.
    private val variable = Regex(
        """[-+]?\d+(?:[.,]\d+)*%?|允许|禁止|拒绝|包含|排除|没有|不|未|无|\b(?:not|no|never|without)\b""",
        RegexOption.IGNORE_CASE
    )

    private fun comparableWording(claim: String, source: String): Boolean {
        fun frame(text: String) = variable.replace(text.lowercase(), "").filter(Char::isLetter)
        val subject = frame(claim)
        return subject.length >= 4 && subject == frame(source)
    }

    fun compare(report: String, sources: List<Evidence>, today: LocalDate = LocalDate.now()): List<Row> {
        val claims = linkedMapOf<String, MutableSet<Int>>()
        var last = ""
        var start = 0
        for (token in marker.findAll(report)) {
            val prefix = report.substring(start, token.range.first).trim(' ', '\t', ',', '，', '、')
            if (prefix.isNotEmpty()) {
                last = prefix.trimEnd('。', '.', '！', '!', '?', '？')
                    .split('。', '\n', ';', '；', '！', '？').last().trim()
            }
            start = token.range.last + 1
            if (last.length !in 4..256) continue
            val id = token.groupValues[1].toIntOrNull() ?: continue
            if (id in 1..sources.size) claims.getOrPut(last) { mutableSetOf() }.add(id)
        }
        // Group subdomains, without a DNS request. Separate sites may still syndicate one source.
        val sites = sources.map { source ->
            source.url.toHttpUrlOrNull()?.takeIf { source.article && it.isHttps }?.let {
                it.topPrivateDomain() ?: it.host
            }
        }
        val excerpts = sources.map { it.excerpt.filterNot(Char::isWhitespace).lowercase() }
        val deadlines = sources.map { pastDeadline(it.excerpt, today) }
        val overlap by lazy { overlappingExcerpts(excerpts) }
        return claims.map { (claim, ids) ->
            val matches = sources.mapIndexedNotNull { index, source ->
                val id = index + 1
                val cited = id in ids
                val line = CitationMatch.find("$claim [S$id]", id, source.excerpt)
                val review = assessCitation("$claim [S$id]", id, source.excerpt)
                if (!cited && line == null && review != CitationReview.EXACT && review != CitationReview.MIXED) return@mapIndexedNotNull null
                fun tokens(regex: Regex, value: String) = regex.findAll(value.lowercase()).map { it.value.replace(" ", "") }.toSet()
                val text = if (review == CitationReview.EXACT || review == CitationReview.MIXED) claim else line
                Match(id, text, review,
                    text != null && (tokens(years, text) != tokens(years, claim) || dateKeys(text) != dateKeys(claim)),
                    text != null && tokens(qualifications, text) != tokens(qualifications, claim), cited,
                    text != null && tokens(quantities, text) != tokens(quantities, claim), if (cited) deadlines[index] else null)
            }
            val domains = ids.mapNotNull { sites[it - 1] }
            val duplicates = ids.map { excerpts[it - 1] }.distinct().size < ids.size
            val shared = if (ids.size < 2) emptyList() else overlap.filter { (a, b) -> a in ids && b in ids }
            Row(claim, matches, domains.distinct().size, domains.size, duplicates, shared)
        }
    }

    // Bounded to the project's six excerpts. Compare distinct spans, so repeated boilerplate
    // cannot accumulate votes. This is a review hint only and never consumes a lookup.
    // This is a download-saving heuristic, never a claim about source independence.
    fun twoMatchingSites(sources: List<Evidence>, terms: List<String>): Boolean {
        if (terms.isEmpty()) return false
        val matching = sources.filter { item ->
            item.article && terms.all { item.excerpt.contains(it, ignoreCase = true) }
        }
        if (matching.size < 2) return false
        val sites = matching.map { it.url.toHttpUrlOrNull()?.topPrivateDomain() }
        val normalized = matching.map { it.excerpt.filter(Char::isLetterOrDigit).lowercase() }
        val overlap = overlappingExcerpts(normalized)
        for (i in matching.indices) for (j in i + 1 until matching.size) {
            if (sites[i] != null && sites[j] != null && sites[i] != sites[j] &&
                normalized[i] != normalized[j] && (i + 1 to j + 1) !in overlap) return true
        }
        return false
    }

    private fun overlappingExcerpts(excerpts: List<String>): List<Pair<Int, Int>> {
        val spans = excerpts.map { text ->
            text.take(4000).filter(Char::isLetterOrDigit).windowed(5).toSet()
        }
        return buildList {
            for (a in spans.indices) for (b in a + 1 until spans.size) {
                if (excerpts[a] == excerpts[b]) continue
                val first = spans[a]
                val second = spans[b]
                val smaller = if (first.size <= second.size) first else second
                val larger = if (smaller === first) second else first
                if (smaller.size >= 40 && smaller.count { it in larger } * 5 >= smaller.size * 4) {
                    add(a + 1 to b + 1)
                }
            }
        }
    }
}
