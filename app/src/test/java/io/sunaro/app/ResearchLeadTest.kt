// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ResearchLeadTest {
    @Test fun exactQuoteDoesNotHideDifferentStatementsInEitherOrder() {
        for ((claim, other) in listOf(
            "该馆允许带宠物入场" to "该馆禁止带宠物入场",
            "本次活动支持提前预约" to "本次活动不支持提前预约",
            "本次测试耗时12.5分钟" to "本次测试耗时15分钟",
            "Visitors may enter" to "Visitors may not enter"
        )) {
            for (excerpt in listOf("$claim。$other。", "$other。$claim。")) {
                val match = ResearchAudit.compare("$claim [S1]", listOf(Evidence("材料", excerpt))).single().matches.single()
                assertEquals(excerpt, CitationReview.MIXED, match.review)
                assertFalse(match.dates || match.scope || match.units)
            }
        }
    }

    @Test fun independentSubjectsAndRepetitionKeepExactQuote() {
        val claim = "本馆允许12人入场"
        val excerpt = "$claim。分馆禁止12人入场。分馆允许30人入场。$claim。"
        assertEquals(CitationReview.EXACT, assessCitation("$claim [S1]", 1, excerpt))
    }

    private val notice = "图书馆计划周六开放自习室，读者能够提前预约靠窗座位，晚间增设两小时安静阅读时间，儿童活动仍在一层大厅举行。"

    @Test fun sharedPassagesAreReportedOnlyForJointlyCitedSources() {
        val materials = listOf(Evidence("original", notice), Evidence("news", "本周公告：" + notice),
            Evidence("other", "图书馆计划周六开放自习室，学生需要到服务台登记借阅卡，沙龙活动另行通知。"))
        val rows = ResearchAudit.compare("图书馆计划周六开放自习室[S1][S2][S3]。读者能够提前预约靠窗座位[S1][S3]", materials)
        assertEquals(listOf(1 to 2), rows.first().overlappingSources)
        assertFalse(rows.first().duplicateText)
        assertTrue(rows.last().overlappingSources.isEmpty())
    }

    @Test fun similarPassagesDoNotConcealContradictoryNumbers() {
        val original = notice + "本次活动有120个预约名额。"
        val row = ResearchAudit.compare("本次活动有120个预约名额[S1][S2]", listOf(
            Evidence("one", original), Evidence("two", original.replace("120", "250")))).single()
        assertEquals(listOf(1 to 2), row.overlappingSources)
        assertEquals(CitationReview.NUMBER, row.matches.last().review)
    }

    @Test fun shortOrRepetitiveMaterialDoesNotSuggestSyndication() {
        for (text in listOf("活动时间待定", "活动时间待定".repeat(60), notice)) {
            val other = if (text == notice) text else "公告：" + text
            val row = ResearchAudit.compare("活动时间待定[S1][S2]",
                listOf(Evidence("one", text), Evidence("two", other))).single()
            assertTrue(row.overlappingSources.isEmpty())
            assertEquals(text == other, row.duplicateText)
        }
    }

    @Test fun unapprovedDomainsStayOfflineUntilAddedToNextRun() = runBlocking {
        val root = ArticleAddress.parse("https://example.com/")!!
        val other = ArticleAddress.parse("https://example.org/")!!
        val best = ArticleAddress.parse("https://example.org/market")!!
        val unsafe = ArticleAddress.parse("https://example.net/buy")!!
        val seen = mutableListOf<String>()
        val read: suspend (ArticleAddress) -> ArticlePreview = {
            seen += it.url.host
            ArticlePreview(it, "market data published by " + it.url.host, false, candidates = listOf(other, best, unsafe))
        }
        val first = PageResearch.investigate(listOf(root), "market", 4, { true }, read)
        assertEquals(listOf("example.com"), seen)
        assertEquals(listOf("market"), first.terms)
        assertEquals(1, first.matched)
        assertEquals(best.url, first.leads.single().target.url)
        assertEquals(listOf(root.url.toString()), first.visitedUrls)
        seen.clear()
        val second = PageResearch.investigate(listOf(root, best), "economy", 2, { true }, read)
        assertEquals(listOf("example.com", "example.org"), seen)
        assertTrue(second.leads.isEmpty())
        assertEquals(0, second.matched)
    }

    @Test fun groupsSubdomainsAndDetectsSyndicatedExcerpts() {
        val claim = "The meeting starts on 2026-12-18"
        val sources = listOf("one.example.com", "two.example.com", "example.org").map {
            Evidence(it, claim, "https://$it/", article = true)
        }
        val row = ResearchAudit.compare("$claim [S1][S2][S3]", sources).single()
        assertEquals(2, row.sites)
        assertEquals(3, row.webCitations)
        assertTrue(row.duplicateText)
        assertTrue(row.matches.none { it.dates })
    }

    @Test fun sameYearDifferentDayIsFlagged() {
        val row = ResearchAudit.compare("The meeting starts on 2026-12-18 [S1]",
            listOf(Evidence("notice", "The meeting starts on 2026-12-19"))).single()
        assertTrue(row.matches.single().dates)
        assertEquals(0, row.webCitations)
    }

    @Test fun fallbackRescoresOnlyApprovedLinksAndPassagesWithoutExtraVisits() = runBlocking {
        val root = ArticleAddress.parse("https://example.com/")!!
        val other = ArticleAddress.parse("https://example.org/energy")!!
        val old = ArticleAddress.parse("https://example.com/archive")!!
        val best = ArticleAddress.parse("https://example.com/energy")!!
        val calls = mutableListOf<String>()
        val result = PageResearch.investigate(listOf(root), "battery", "Energy battery", 2, { true }) {
            calls += it.url.toString()
            if (it == root) ArticlePreview(it, "a".repeat(1200) + "energy outlook", false,
                links = listOf(old, best), candidates = listOf(other))
            else ArticlePreview(it, "energy data", false)
        }
        assertEquals(listOf(root.url.toString(), best.url.toString()), calls)
        assertEquals(listOf("energy"), result.fallbackTerms)
        assertEquals("energy outlook", result.sources.first().excerpt)
        assertEquals(2, result.matched)
        assertEquals(other, result.leads.single().target)
        assertTrue(result.exhausted)
    }

    @Test fun anySeedMatchKeepsOriginalTermsAndOrder() = runBlocking {
        val roots = PageResearch.seeds("https://example.com/\nhttps://example.org/")!!
        val result = PageResearch.investigate(roots, "电池", "能源", 2, { true }) {
            ArticlePreview(it, if (it == roots.last()) "电池容量" else "能源成本", false)
        }
        assertTrue(result.fallbackTerms.isEmpty())
        assertEquals(1, result.matched)
        assertEquals(roots.map { it.url.toString() }, result.visitedUrls)
    }

    @Test fun noExtraLookupWithEmptyFailedOrRepeatedTerms() = runBlocking {
        val roots = PageResearch.seeds("https://example.com/")!!
        for (term in listOf("!", "battery", " ")) {
            val result = PageResearch.investigate(roots, "battery", term, 1, { true }) {
                ArticlePreview(it, "Today", false)
            }
            assertTrue(result.fallbackTerms.isEmpty())
            assertEquals(0, result.matched)
        }
        val failed = PageResearch.investigate(roots, "battery", "energy", 1, { true }) {
            throw java.io.IOException()
        }
        assertEquals(1, failed.failures)
        assertTrue(failed.fallbackTerms.isEmpty())
    }

    @Test fun onlySingleExplicitPastDeadlineInCitedExcerptIsFlagged() {
        val today = java.time.LocalDate.of(2026, 12, 18)
        val claim = "活动接受报名"
        fun checkDate(text: String): java.time.LocalDate? {
            val row = ResearchAudit.compare("$claim[S1]", listOf(
                Evidence("notice", "$claim。$text"), Evidence("other", "$claim。有效至2025年1月1日")), today).single()
            assertNull(row.matches.last().pastDeadline)
            return row.matches.first().pastDeadline
        }
        for (text in listOf("有效至2026年12月17日", "Valid until 2026-12-17", "截止日期为：2026/12/17")) {
            assertEquals(today.minusDays(1), checkDate(text))
        }
        for (text in listOf("截止到2026年12月18日", "有效至2027年1月1日", "2020年1月1日发布",
            "有效至2026-02-29", "有效至2026-02/01", "截止日期2020年1月", "有效至2020-01-01，延期有效至2027-01-01")) {
            assertNull(checkDate(text))
        }
    }

    @Test fun webDiscoveryAcceptsOnlySeparateShortPublicTerms() {
        assertEquals("太阳能 2026", PageResearch.publicQuery(" 太阳能 2026 "))
        assertEquals("battery life", PageResearch.publicQuery("battery life"))
        for (invalid in listOf("", "a", "  ", "user@example.org", "site.com", "https://example.org",
            "123-456-7890", "密码", "ab\u200Bcd", "demo\n", "a".repeat(101), "abc123456789")) {
            assertNull(PageResearch.publicQuery(invalid))
        }
    }
}
