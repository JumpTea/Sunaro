// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import org.junit.Assert.*
import org.junit.Test
import okhttp3.HttpUrl.Companion.toHttpUrl

class ResearchTest {
    private val items = listOf(Evidence("A", "one"), Evidence("B", "two"))

    @Test fun remainingCapacityAndValidationAgreeAtEachLookupBoundary() {
        for ((sites, chars) in listOf(12_000, 9_600, 8_400).withIndex()) {
            val limit = MaterialLimit.forSites(sites)
            val count = 6 - sites
            assertEquals(count, limit.remainingCount(emptyList()))
            assertEquals(chars, limit.remainingChars(emptyList()))
            val fullCount = List(count) { Evidence("资料", "段落$it") }
            assertTrue(Research.valid(fullCount, limit))
            assertEquals(0, limit.remainingCount(fullCount))
            val tooMany = fullCount + Evidence("更多", "补充")
            assertFalse(Research.valid(tooMany, limit))
            assertEquals(0, limit.remainingCount(tooMany))
            val existing = listOf(Evidence("一", "甲".repeat(4000)), Evidence("二", "乙".repeat(4000)))
            val exact = existing + Evidence("三", "丙".repeat(chars - 8000))
            assertEquals(chars - 8000, limit.remainingChars(existing))
            assertTrue(Research.valid(exact, limit))
            assertEquals(0, limit.remainingChars(exact))
            val over = exact + Evidence("四", "丁")
            assertFalse(Research.valid(over, limit))
            assertEquals(0, limit.remainingChars(over))
            if (sites != 0) {
                assertTrue(Research.room(exact, paired = sites == 2))
                assertFalse(Research.room(over, paired = sites == 2))
            }
        }
    }

    @Test fun switchingLookupSitesAndRemovingItemsRestoresDraftSpace() {
        val selected = List(5) { Evidence("记录", "$it".repeat(1800)) }
        val paired = MaterialLimit.forSites(2)
        assertFalse(Research.valid(selected, paired))
        assertEquals(0, paired.remainingCount(selected))
        assertEquals(0, paired.remainingChars(selected))
        val reduced = selected.dropLast(1)
        assertTrue(Research.valid(reduced, paired))
        assertEquals(1200, paired.remainingChars(reduced))
        val single = MaterialLimit.forSites(1)
        assertEquals(1, single.remainingCount(reduced))
        assertEquals(2400, single.remainingChars(reduced))
        assertTrue(Research.valid(selected, single))
        val normal = MaterialLimit.forSites(0)
        assertEquals(1, normal.remainingCount(selected))
        assertEquals(3000, normal.remainingChars(selected))
        assertTrue(Research.valid(selected + Evidence("末份", "末".repeat(3000)), normal))
    }

    @Test fun queryIsOnlyOneParameter() {
        val query = "太阳 &gsrsearch=other"
        val url = Research.endpoint(query, false).toHttpUrl()
        assertEquals("zh.wikipedia.org", url.host)
        assertEquals(listOf(query), url.queryParameterValues("gsrsearch"))
        assertEquals("extracts|info", url.queryParameter("prop"))
        assertEquals("1", url.queryParameter("exintro"))
        assertEquals("1200", url.queryParameter("exchars"))
        assertEquals("all:$query", Research.endpoint(query, true).toHttpUrl().queryParameter("search_query"))
    }

    @Test fun normalizedPublicSources() {
        val wiki = """{"query":{"pages":[{"title":"Title","extract":"solar","pageid":42,"lastrevid":101}]}}"""
        val w = Research.wiki(wiki, "en.wikipedia.org").single()
        assertEquals("solar", w.excerpt)
        assertTrue(w.valid)
        assertEquals("https://en.wikipedia.org/w/index.php?oldid=101", w.permalink)
        assertTrue(Research.note("report", listOf(w)).contains(w.permalink))
        assertFalse(w.copy(url = "https://arxiv.org/abs/2401.12345").valid)
        assertTrue(runCatching { Research.wiki(wiki, "example.org") }.isFailure)
        assertFalse(w.copy(url = "https://invalid.example").valid)
        val feed = """<feed xmlns="http://www.w3.org/2005/Atom"><entry><id>http://arxiv.org/abs/2401.12345v2</id>
            <title>Solar</title><summary>A &amp; B</summary></entry></feed>"""
        assertEquals("A & B", PublicResearch.parseFeed(feed).single().excerpt)
        assertTrue(PublicResearch.parseFeed(feed.replace("arxiv.org", "other.example")).isEmpty())
        assertTrue(runCatching { PublicResearch.parseFeed("<!DOCTYPE x>" + feed) }.isFailure)
    }

    @Test fun materialAndReferencesStayBounded() {
        assertTrue(Research.valid(items))
        assertFalse(Research.note("report", items).contains("one"))
        assertTrue(Research.note("report", items).contains("[S2] B"))
        assertFalse(Research.valid(items + items))
        assertFalse(Research.valid(List(4) { Evidence("x", "$it".repeat(4000)) }))
        assertTrue(Research.cited("A [S1] B [S2]", items))
        assertFalse(Research.cited("[S1][S1]", items))
        assertFalse(Research.cited("[S1][S2][S3]", items))
        assertFalse(Research.cited("[S9999999999999]", items))
        val draft = AgentTaskState("goal", TaskKind.DRAFT, 1)
        assertFalse(draft.request().turns.last().content.contains("one"))
        assertTrue(draft.copy(evidence = items).request().turns.last().content.contains("one"))
    }

    @Test fun malformedNumericSourcesNeverCountEvenAmongEnoughValidOnes() {
        for (bad in listOf("[S01]", "[S0]", "[S3]", "[S9999999999999999]", "[S 1]", "[S+1]", "[S-1]", "[S１]")) {
            assertFalse(bad, Research.cited("[S1][S2] $bad", items))
            assertEquals(bad, listOf(2), Research.references("$bad [S2]", items))
        }
        val prose = "[Sunaro]、[SDK] 和 [S3 Bucket] [S2][S1][S2]"
        assertTrue(Research.cited(prose, items))
        assertEquals(listOf(2, 1), Research.references(prose, items))
    }

    @Test fun everySiteUsesTheSameCanonicalIdsAsThePreview() {
        val task = AgentTaskState("goal", TaskKind.DRAFT, 1).copy(
            evidence = items + Evidence("C", "three"),
            checks = listOf(SourceCheck(Lookup("test", false), listOf(1, 2)), SourceCheck(Lookup("test", true), listOf(3)))
        )
        assertFalse(task.citationsComplete("[S1][S2]"))
        assertFalse(task.citationsComplete("[S1][S3][S03]"))
        assertTrue(task.citationsComplete("[S3][S2]"))
        assertEquals(listOf(3, 2), Research.references("[S3][S2]", task.evidence))
    }

    @Test fun duplicateHitsDoNotSpendTheOtherSitesLastSlot() {
        val wiki = Lookup("solar", false)
        val papers = Lookup("solar", true)
        val old = List(4) { Evidence("old", "old-$it", "https://en.wikipedia.org/?curid=${it + 1}") }
        val task = AgentTaskState("goal", TaskKind.DRAFT, 1).copy(evidence = old)
        val a = Evidence("A", "wiki")
        val b = Evidence("B", "paper")
        val merged = task.mergeChecks(listOf(
            wiki to listOf(a, Evidence("extra", "extra")),
            papers to listOf(old[0].copy(excerpt = "updated"), old[1].copy(url = ""), b)
        ))
        assertEquals(old + a + b, merged.evidence)
        assertEquals(listOf(listOf(5), listOf(6)), merged.checks.map { it.ids })
        assertTrue(merged.citationsComplete("[S5][S6]"))
        assertFalse(merged.citationsComplete("[S1][S5]"))
    }

    @Test fun pairSelectionAccountsForSharedExcerptsAndRemainingSpace() {
        val wiki = Lookup("solar", false)
        val papers = Lookup("solar", true)
        val old = List(4) { Evidence("old", "$it".repeat(2100)) }
        val task = AgentTaskState("goal", TaskKind.DRAFT, 1).copy(evidence = old)
        val short = Evidence("short", "W".repeat(1200))
        val paper = Evidence("paper", "P".repeat(2400))
        val merged = task.mergeChecks(listOf(
            papers to listOf(paper.copy(excerpt = short.excerpt), paper),
            wiki to listOf(short)
        ))
        assertEquals(old + paper + short, merged.evidence)
        val tight = task.copy(evidence = old.dropLast(1) + Evidence("longer", "X".repeat(2101)))
        val shorter = paper.copy(excerpt = "P".repeat(2399))
        val backedOff = tight.mergeChecks(listOf(papers to listOf(paper, shorter), wiki to listOf(short)))
        assertEquals(tight.evidence + shorter + short, backedOff.evidence)
        assertEquals(12000, backedOff.evidence.sumOf { it.excerpt.length })
    }

    @Test fun extractsKeepRankingAndLegacyLinks() {
        val paper = Research.paper("https://arxiv.org/abs/2401.12345v1",
            "a".repeat(199) + "🍃", "b".repeat(2399) + "🍃")!!
        assertEquals(199, paper.title.length)
        assertEquals(2399, paper.excerpt.length)
        val long = "x".repeat(1199) + "🍃"
        val raw = """{"query":{"pages":[
            {"index":3,"pageid":5,"title":"C","extract":"c"},
            {"index":2,"pageid":5,"title":"B","extract":"b"},
            {"index":1,"pageid":6,"title":"A","extract":"$long"},
            {"pageid":0,"title":"Z","extract":"z"},
            {"pageid":7,"title":"D","extract":null}
        ]}}"""
        val hits = Research.wiki(raw, "zh.wikipedia.org")
        assertEquals(listOf("A", "B"), hits.map { it.title })
        assertEquals(1199, hits.first().excerpt.length)
        val old = kotlinx.serialization.json.Json.decodeFromString(Evidence.serializer(),
            """{"title":"B","excerpt":"b","url":"https://zh.wikipedia.org/?curid=5"}""")
        assertEquals(old, hits.last())
        assertEquals(old.url, old.permalink)
    }

    @Test fun emptySearchAndServiceFailureDiffer() {
        fun parse(raw: String) = Research.wiki(raw, "en.wikipedia.org")
        assertTrue(parse("""{"batchcomplete":true}""").isEmpty())
        assertTrue(runCatching { parse("""{"error":{},"batchcomplete":true}""") }.isFailure)
        assertTrue(runCatching { parse("{}") }.isFailure)
    }
}
