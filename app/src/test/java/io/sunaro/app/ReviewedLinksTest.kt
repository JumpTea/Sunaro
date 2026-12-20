// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ReviewedLinksTest {
    private val one = "https://example.com/"
    private val two = "https://example.org/"
    private val three = "https://example.net/"

    @Test fun pasteRejectsUnsafeLinksAndDeduplicatesBeforeShowingAnyChoices() {
        val candidates = requireNotNull(ReviewedLinks.parse(
            "Results $one https://EXAMPLE.com\n$two http://example.org https://local.test/a " +
            one + "buy " + one + "auth " + one + "a?query=1 " + one + "a#section"))
        assertEquals(listOf(one, two), candidates.candidates.map { it.url.toString() })
        assertEquals(7, candidates.omitted)
        assertNull(PageResearch.seeds(one + "checkout"))
        assertNull(ReviewedLinks.parse("a".repeat(8193)))
    }

    @Test fun mergeDoesNotOverwriteInvalidInputChangeDomainsOrReuseAnOldSelection() {
        val data = "$one $two $three " + one + "second"
        val review = requireNotNull(ReviewedLinks.parse(data))
        val choices = review.candidates
        assertNull(review.merge(one, emptyList()))
        assertNull(review.merge("unreviewed", choices.take(1)))
        assertNull(review.merge(one, choices.takeLast(1)))
        assertNull(review.merge("https://sample.org/", choices.take(3)))
        assertNull(ReviewedLinks.parse(data)!!.merge(one, choices.slice(1..2)))
        assertEquals(listOf(one, three, two), review.merge(one, listOf(choices[2], choices[1]))!!.lines())
    }

    @Test fun candidateLimitIsReported() {
        val review = ReviewedLinks.parse((1..14).joinToString(" ") { "https://part$it.example.com/" })!!
        assertEquals(12, review.candidates.size)
        assertEquals(2, review.omitted)
    }

    @Test fun stopRequiresExplicitChoiceAndAllStartingPagesFirst() = runBlocking {
        val sites = PageResearch.seeds(listOf(one, two, three).joinToString("\n"))!!
        val extra = ArticleAddress.parse(one + "further")!!
        suspend fun run(stop: Boolean, term: String) =
            PageResearch.investigate(sites, term, "battery", 5, { true }, stop) { site ->
                ArticlePreview(site, "Battery research at " + site.url.host, false, links = listOf(extra))
            }
        val reduced = run(true, "battery")
        assertEquals(3, reduced.visits)
        assertTrue(reduced.stoppedEarly)
        assertFalse(reduced.exhausted)
        assertEquals(4, run(false, "battery").visits)
        assertEquals(4, run(true, "energy").visits)
    }

    @Test fun subdomainsDuplicatesMissingTermsAndSyndicationDoNotStopLookup() {
        fun evidence(url: String, value: String) = Evidence("title", value, url, article = true)
        val text = "Battery report " + (100..130).joinToString(" ")
        fun checkPair(url: String, value: String) = ResearchAudit.twoMatchingSites(
            listOf(evidence(one, text), evidence(url, value)), listOf("battery", "report"))
        assertFalse(checkPair("https://docs.example.com/", "Battery report 2"))
        assertFalse(checkPair(two, "Battery life"))
        assertFalse(checkPair(two, text.uppercase()))
        assertFalse(checkPair(two, text + " copied"))
        assertTrue(checkPair(two, "New battery report"))
    }
}
