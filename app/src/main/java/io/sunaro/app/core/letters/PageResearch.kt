// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import kotlinx.coroutines.*
import java.io.IOException

internal object PageResearch {
    private val href = Regex("""(?i)(?:^|\s)href\s*=\s*(?:"([^"]+)"|'([^']+)')""")
    private val unsafe = Regex("""(?i)(?:^|[/._-])(delete|remove|unsubscribe|subscribe|checkout|buy|confirm|download|signout|action|admin|cart|cancel)(?:[/._-]|$)""")

    fun resolve(base: ArticleAddress, tag: String, allowCandidate: Boolean = false): ArticleAddress? {
        if (tag.length > 1024) return null
        val path = href.find(tag)?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() } ?: return null
        if (path.any { it in "\\@?#" || it.isISOControl() }) return null
        val url = base.url.resolve(path) ?: return null
        if ((!allowCandidate && url.host != base.url.host) || unsafe.containsMatchIn(url.pathSegments.joinToString("/"))) return null
        return ArticleAddress.parse(url.toString())
    }

    private fun terms(question: String) = Regex("""[a-z0-9]{2,}|[\u3400-\u9fff]+""")
        .findAll(question.lowercase()).flatMap {
            if (it.value.first().code > 127) it.value.windowed(2).asSequence() else sequenceOf(it.value)
        }.distinct().take(24).toList()

    data class Failure(val url: String, val reason: ArticleFailure?)
    data class Lead(val referringHost: String, val target: ArticleAddress)
    data class Result(
        val sources: List<Evidence>, val errors: List<Failure>, val visits: Int, val exhausted: Boolean,
        val leads: List<Lead> = emptyList(), val terms: List<String> = emptyList(),
        val matched: Int = 0, val visitedUrls: List<String> = emptyList(),
        val fallbackTerms: List<String> = emptyList(), val stoppedEarly: Boolean = false
    ) {
        val failures get() = errors.size
    }

    // A separate, manually entered query. Do not fall back to the project goal or page text.
    fun publicQuery(input: String): String? {
        if (input.length !in 2..100 || input.any { it.isISOControl() }) return null
        val query = input.trim()
        if (query.length < 2 || !Lookup(query, false).allowed() ||
            query.any { !it.isLetterOrDigit() && it !in " -+" } || query.none(Char::isLetter) ||
            query.count(Char::isDigit) >= 7) return null
        return query
    }

    fun safeSeed(site: ArticleAddress) = !unsafe.containsMatchIn(site.url.pathSegments.joinToString("/"))

    fun seeds(input: String): List<ArticleAddress>? {
        if (input.length > 1922) return null
        val lines = input.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.size !in 1..3) return null
        val sites = lines.map { ArticleAddress.parse(it) ?: return null }
        return sites.takeIf { sites.all(::safeSeed) && sites.distinctBy { it.url.host }.size == sites.size }
    }

    suspend fun investigate(seed: ArticleAddress, question: String,
        read: suspend (ArticleAddress) -> ArticlePreview = PublicArticle::read
    ) = investigate(listOf(seed), question, 4, { true }, read)

    suspend fun investigate(
        seeds: List<ArticleAddress>, question: String, budget: Int,
        authorized: () -> Boolean,
        read: suspend (ArticleAddress) -> ArticlePreview = PublicArticle::read
    ): Result = investigate(seeds, question, "", budget, authorized, read)

    suspend fun investigate(
        seeds: List<ArticleAddress>, question: String, fallback: String, budget: Int,
        authorized: () -> Boolean,
        read: suspend (ArticleAddress) -> ArticlePreview = PublicArticle::read
    ): Result = investigate(seeds, question, fallback, budget, authorized, false, read)

    suspend fun investigate(
        seeds: List<ArticleAddress>, question: String, fallback: String, budget: Int,
        authorized: () -> Boolean, stopOnMatch: Boolean,
        read: suspend (ArticleAddress) -> ArticlePreview = PublicArticle::read
    ): Result = withContext(Dispatchers.Default) {
        require(question.isNotBlank() && question.length <= 600)
        require(seeds.size in 1..3 && seeds.all(::safeSeed) && seeds.distinctBy { it.url.host }.size == seeds.size)
        require(budget in seeds.size..6)
        require(fallback.length <= 100)
        val primary = terms(question)
        val alternatives = terms(fallback).filterNot { it in primary }
        // Rank only the already approved pages. Never put either query into a URL.
        fun scoreWith(keys: List<String>, text: String) = keys.count { text.contains(it, true) }
        val approved = seeds.map { it.url.host }.toSet()
        val queue = seeds.associateByTo(linkedMapOf()) { it.url }
        val visited = mutableSetOf<okhttp3.HttpUrl>()
        val results = mutableListOf<Evidence>()
        val errors = mutableListOf<Failure>()
        val leads = linkedMapOf<String, Lead>()
        suspend fun fetch(next: ArticleAddress): Pair<ArticlePreview?, Failure?> {
            currentCoroutineContext().ensureActive()
            if (!authorized()) throw CancellationException()
            val page = try {
                read(next).also { if (it.address.url != next.url) throw ArticleReadFailure(ArticleFailure.REDIRECT) }
            } catch (failure: IOException) {
                return null to Failure(next.url.toString(), (failure as? ArticleReadFailure)?.reason)
            }
            currentCoroutineContext().ensureActive()
            if (!authorized()) throw CancellationException()
            return page to null
        }
        // Bound concurrent downloads to two. Merge in approval order for repeatable citation numbers.
        val initial = seeds.chunked(2).flatMap { pair ->
            pair.map { seed -> async(start = CoroutineStart.UNDISPATCHED) { fetch(seed) } }.awaitAll()
        }
        if (!authorized()) throw CancellationException()
        val retry = alternatives.isNotEmpty() && initial.any { it.first != null } &&
            initial.none { (page, _) -> page != null && scoreWith(primary, page.text) > 0 }
        val extra = if (retry) alternatives else emptyList()
        fun score(text: String) = scoreWith(primary, text) + scoreWith(extra, text)
        var stoppedEarly = false
        while (queue.isNotEmpty() && visited.size < budget) {
            ensureActive()
            if (!authorized()) throw CancellationException()
            if (stopOnMatch && visited.size >= seeds.size && errors.isEmpty() &&
                ResearchAudit.twoMatchingSites(results, primary)) {
                stoppedEarly = true
                break
            }
            // Visit every explicitly selected source before following a ranked lead.
            val next = seeds.firstOrNull { it.url !in visited }
                ?: queue.values.maxBy { score(it.url.pathSegments.joinToString(" ")) }
            queue.remove(next.url)
            visited += next.url
            val (page, error) = initial.getOrNull(visited.size - 1) ?: fetch(next)
            if (page == null) {
                errors += requireNotNull(error)
                continue
            }
            val passage = page.text.chunked(1200).maxByOrNull { score(it) }.orEmpty()
                .dropWhile(Char::isLowSurrogate).dropLastWhile(Char::isHighSurrogate)
            val item = Evidence(next.url.host.take(190) + " · " + visited.size, passage, next.url.toString(), article = true)
            if (!item.valid) errors += Failure(next.url.toString(), ArticleFailure.EMPTY)
            else if (results.none { it.excerpt == passage }) results += item
            for (link in (page.links + page.candidates).take(48)) {
                val path = link.url.pathSegments.joinToString("/")
                if (unsafe.containsMatchIn(path) || link.url in visited) continue
                if (link.url.host in approved) {
                    queue[link.url] = link
                } else {
                    val old = leads[link.url.host]
                    if (old == null || score(path) > score(old.target.url.pathSegments.joinToString("/")))
                        leads[link.url.host] = Lead(next.url.host, link)
                }
            }
        }
        ensureActive()
        if (!authorized()) throw CancellationException()
        Result(results, errors, visited.size, !stoppedEarly && queue.isNotEmpty(),
            leads.values.sortedByDescending { score(it.target.url.pathSegments.joinToString("/")) }.take(6),
            primary, results.count { score(it.excerpt) > 0 }, visited.map { it.toString() }, extra, stoppedEarly)
    }
}

internal enum class CitationReview { EXACT, MIXED, NUMBER, POLARITY, REVIEW }

private val oppositeVerbs = listOf("允许" to "禁止", "包含" to "排除", "允许" to "拒绝")

// Require the same subject and object around a single replaced verb.
// A mixed sentence or an unrelated occurrence alone does not establish a conflict.
private fun oppositeStatement(claim: String, sentence: String): Boolean {
    fun normalized(text: String) = text.filter(Char::isLetterOrDigit).lowercase()
    val first = normalized(claim)
    val second = normalized(sentence)
    return oppositeVerbs.any { (left, right) ->
        val a = if (left in first) left else right
        val b = if (a == left) right else left
        val offset = first.indexOf(a)
        offset >= 0 && first.length - offset - a.length >= 2 &&
            first.lastIndexOf(a) == offset && b !in first &&
            first.replaceRange(offset, offset + a.length, b) == second
    }
}

private val citationNumber = Regex("""[-+]?\d+(?:\.\d+)?%?""")
private val citationNegative = Regex("""不|未|无|否认|没有|\b(?:not|no|never|without)\b""", RegexOption.IGNORE_CASE)

// An exact quotation may coexist with a different statement. This hint never requests a lookup.
private fun hasVariant(claim: String, sentences: List<String>): Boolean {
    val numbered = citationNumber.replace(claim, "#")
    fun affirmative(value: String) = citationNegative.replace(value, "").filterNot(Char::isWhitespace)
    val positive = affirmative(claim)
    val negated = citationNegative.containsMatchIn(claim)
    return sentences.any { other ->
        other != claim && (oppositeStatement(claim, other) ||
            (numbered != claim && citationNumber.containsMatchIn(other) &&
                citationNumber.replace(other, "#") == numbered) ||
            (negated != citationNegative.containsMatchIn(other) && affirmative(other) == positive))
    }
}

internal fun assessCitation(report: String, id: Int, excerpt: String): CitationReview {
    val marker = Regex("""\[S\d+]""")
    val claims = mutableListOf<String>()
    var last = ""
    var start = 0
    for (ref in marker.findAll(report)) {
        val part = report.substring(start, ref.range.first).trim(' ', '\t', ',', '，', '、')
        if (part.isNotEmpty()) last = part.trimEnd('。', '.', '！').split('。', '\n', ';', '；').last().trim()
        if (ref.value == "[S$id]") claims += last
        start = ref.range.last + 1
    }
    if (claims.isEmpty() || claims.any { it.length < 4 }) return CitationReview.REVIEW
    val sentences = excerpt.split(Regex("""[。！？\n；]|[.](?=\s|$)""")).map { it.trim() }
    if (claims.all { it in sentences }) {
        return if (claims.distinct().any { hasVariant(it, sentences) }) CitationReview.MIXED else CitationReview.EXACT
    }
    val number = citationNumber
    val negative = citationNegative
    for (claim in claims) {
        val line = CitationMatch.find("$claim [S$id]", id, excerpt) ?: continue
        if (negative.containsMatchIn(claim) != negative.containsMatchIn(line) ||
            oppositeStatement(claim, line)) return CitationReview.POLARITY
        val values = number.findAll(line).map { it.value }.toSet()
        if (number.findAll(claim).any { it.value !in values }) return CitationReview.NUMBER
    }
    return CitationReview.REVIEW
}
