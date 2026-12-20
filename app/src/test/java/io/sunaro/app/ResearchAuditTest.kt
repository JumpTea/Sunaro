// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ResearchAuditTest {
    private val seeds = PageResearch.seeds("https://one.example.org/guide\nhttps://two.example.org/guide")!!

    @Test fun looseOverlapCanWarnWithoutConsumingALookup() {
        fun check(claim: String, source: String, expected: Boolean) {
            val task = AgentTaskState("review", TaskKind.DRAFT, 1, evidence = listOf(Evidence("source", source)),
                lookup = Lookup("battery", false))
            val result = StepResult(TaskPhase.REVIEW, "$claim [S1]")
            assertTrue(task.citationsComplete(result.text))
            assertEquals(expected, ResearchAudit.needsLookup(task, result))
            assertFalse(ResearchAudit.needsLookup(task.copy(declined = true), result))
        }
        check("本次试验电池续航达到12小时", "本次试验电池续航达到10小时", true)
        check("本次试验电池续航达到12小时", "上次试验电池续航达到10小时", false)
        check("图书馆允许携带饮料", "图书馆禁止携带饮料", true)
        check("图书馆允许携带饮料", "图书馆允许携带饮料。展厅不允许携带饮料。", false)
        check("图书馆开放自习室", "读者可以使用图书馆的自习室", false)
    }

    @Test fun rejectPartialOrAmbiguousApproval() {
        assertNull(PageResearch.seeds("https://one.example.org/\nhttp://two.example.org/"))
        assertNull(PageResearch.seeds("https://one.example.org/\nhttps://one.example.org/b"))
        assertNull(PageResearch.seeds("https://one.example.org/?private=yes"))
    }

    @Test fun initialSourcesComeBeforeRankedLeadsAndFailuresKeepContext() = runTest {
        val visited = mutableListOf<String>()
        val result = PageResearch.investigate(seeds, "battery", 3, { true }) {
            visited += it.url.host
            if (it === seeds.last()) throw ArticleReadFailure(ArticleFailure.REDIRECT)
            if (it === seeds.first()) PublicArticle.decode(it,
                """<a href="/else">x</a><a href="/battery">battery</a>""".toByteArray(), true)
            else ArticlePreview(it, "battery life", false)
        }
        assertEquals(listOf("one.example.org", "two.example.org", "one.example.org"), visited)
        assertEquals(ArticleFailure.REDIRECT, result.errors.single().reason)
        assertTrue(result.sources.last().url.endsWith("/battery"))
        assertTrue(result.exhausted)
    }

    @Test fun followOnlyLinksBetweenApprovedHosts() = runTest {
        val visited = mutableListOf<String>()
        val result = PageResearch.investigate(seeds, "battery", 6, { true }) {
            visited += it.url.toString()
            if (it == seeds.first()) PublicArticle.decode(it,
                """<a href="https://two.example.org/battery">test</a>
                    <a href="https://two.example.org/delete">delete</a>
                    <a href="https://evil.example.org/battery">external</a>""".toByteArray(), true)
            else ArticlePreview(it, it.url.encodedPath, false)
        }
        assertEquals(seeds.map { it.url.toString() } + "https://two.example.org/battery", visited)
        assertEquals(3, result.visits)
    }

    @Test fun matchingSubjectAndObjectWithOppositeVerbsNeedsReview() {
        fun review(claim: String, source: String) = assessCitation("$claim[S1]", 1, source)
        for ((positive, negative) in listOf("本次活动允许携带宠物入场" to "本次活动禁止携带宠物入场",
            "该套餐包含免费设备维修" to "该套餐排除免费设备维修")) {
            assertEquals(CitationReview.POLARITY, review(positive, negative))
            assertEquals(CitationReview.POLARITY, review(negative, positive))
            assertEquals(CitationReview.EXACT, review(positive, positive))
        }
        assertNotEquals(CitationReview.POLARITY, review("本次活动允许携带宠物入场", "本次活动禁止携带食物入场"))
        assertNotEquals(CitationReview.POLARITY, review("本次活动允许携带宠物入场", "本次活动允许携带宠物入场，禁止喂食"))
    }

    @Test fun englishDurationUnitsNeedReviewWithoutMatchingUnrelatedWords() {
        fun mismatch(a: String, b: String) = ResearchAudit.compare("The test lasted 12 $a[S1]",
            listOf(Evidence("source", "The test lasted 12 $b."))).single().matches.single().units
        assertTrue(mismatch("hours", "minutes"))
        assertTrue(mismatch("mins", "seconds"))
        assertFalse(mismatch("minutes", "minutes"))
        assertFalse(mismatch("hourslater", "minutehand"))
    }

    @Test fun sameNumberDifferentUnitNeedsReview() {
        val row = ResearchAudit.compare("本次试验电池续航达到12小时[S1]",
            listOf(Evidence("资料", "本次试验电池续航达到12分钟。"))).single()
        assertTrue(row.matches.single().units)
        assertFalse(ResearchAudit.compare("本次试验电池续航达到12小时[S1]",
            listOf(Evidence("资料", "本次试验电池续航达到12小时。"))).single().matches.single().units)
    }

    @Test fun independentSeedsOverlapButKeepApprovalOrder() = runTest {
        val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
        val result = PageResearch.investigate(seeds, "price", 2, { true }) {
            if (it == seeds.first()) ready.await() else ready.complete(Unit)
            ArticlePreview(it, it.url.host, false)
        }
        assertEquals(seeds.map { it.url.toString() }, result.sources.map { it.url })
    }

    @Test fun revokeDuringReadCancelsAllRemainingSources() = runTest {
        var allowed = true
        var visits = 0
        try {
            PageResearch.investigate(seeds, "battery", 3, { allowed }) {
                visits++
                allowed = false
                ArticlePreview(it, "battery", false)
            }
            fail()
        } catch (_: CancellationException) {
            assertEquals(1, visits)
        }
    }

    @Test fun compareOnlyClaimsWithExistingSourcesAndKeepDisagreements() {
        val report = "本次试验电池续航达到12小时[S1]。\\n[S2]".replace("\\n", "\n")
        val materials = listOf(Evidence("first", "本次试验电池续航达到12小时。"),
            Evidence("second", "2024年部分本次试验电池续航达到15小时。"))
        val row = ResearchAudit.compare(report, materials).single()
        assertEquals(CitationReview.EXACT, row.matches.first().review)
        val other = row.matches.last()
        assertFalse(other.cited)
        assertTrue(other.scope && other.dates)
        assertEquals(CitationReview.NUMBER, other.review)
        assertTrue(ResearchAudit.compare(report, emptyList()).isEmpty())
    }

    @Test fun livePreviewKeepsOnlyLocalSamePageDifferences() {
        val old = VisiblePage("/a", "x".repeat(1500) + "库存 23")
        assertNull(old.difference(old))
        assertNull(old.difference(VisiblePage("/b", "pending")))
        val diff = old.difference(VisiblePage("/a", "x".repeat(1500) + "库存 24"))!!
        assertTrue(diff.before.endsWith("23"))
        assertTrue(diff.after.endsWith("24"))
        assertTrue(diff.before.length <= 200)
    }
}
