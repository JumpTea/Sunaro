// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.CitationMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CitationMatchTest {
    @Test fun repeatedReferencesMustAgreeEvenWhenOneMatchScoresHigher() {
        val text = "Polar ice melts. Solar panels generate clean energy."
        assertNull(CitationMatch.find("Polar ice [S1]. Solar panels generate clean energy [S1]", 1, text))
        assertEquals("Solar panels generate clean energy.",
            CitationMatch.find("Solar panels [S1]. Clean energy [S1]", 1, text))
        assertNull(CitationMatch.find("Solar panels [S1]\r[S1]", 1, text))
        assertNull(CitationMatch.find("2021 2022 2023 [S1]", 1, "Annual sales 2021 2022 2023."))
    }

    @Test fun adjacentSourcesShareOnlyThePrecedingClaim() {
        val report = "雨水收集系统效率提升[S1]。太阳能电池效率提升。[S2] [S3]、[S4][S5]"
        val excerpt = "雨水收集系统效率提升。  太阳能电池效率提升！另有其他用途。"
        assertEquals("雨水收集系统效率提升。", CitationMatch.find(report, 1, excerpt))
        for (id in 2..5) assertEquals("太阳能电池效率提升！", CitationMatch.find(report, id, excerpt))
        assertNull(CitationMatch.find(report, 6, excerpt))
    }

    @Test fun exactOriginalPunctuationCaseAndDecimalSurvive() {
        val line = "Solar ENERGY output increased by 2.5 percent."
        val excerpt = "Storage was stable.\n  " + line + " More tests are needed."
        assertEquals(line, CitationMatch.find("Solar energy output increased [S1]", 1, excerpt))
        assertNull(CitationMatch.find("Rainwater capture [S1]. Solar energy output increased [S2]", 1, excerpt))
    }

    @Test fun avoidsWeakTiedOrAmbiguousMatches() {
        assertNull(CitationMatch.find("研究结果显示[S1]", 1, "研究结果显示存在差异。"))
        assertNull(CitationMatch.find("Solar [S1]", 1, "Solar panels gather light."))
        assertNull(CitationMatch.find("solar panels [S1]", 1, "Solar panels rose. Solar panels fell."))
        assertNull(CitationMatch.find("polar ice [S1]. solar heat [S1]", 1, "Polar ice melts. Solar heat rises."))
        assertNull(CitationMatch.find("solar panels [S1]\n[S2]", 2, "Solar panels rose."))
        assertNull(CitationMatch.find("[S1] Solar panels", 1, "Solar panels rose."))
    }

    @Test fun rejectsOverLimitAndMalformedInput() {
        val excerpt = "Solar panels rose."
        assertNull(CitationMatch.find("Solar panels [S100000000000000]", 1, excerpt))
        assertNull(CitationMatch.find("Solar panels [S0]", 0, excerpt))
        assertNull(CitationMatch.find("Solar panels [S1]", 1, excerpt.repeat(300)))
        assertNull(CitationMatch.find("Solar panels [S1]".repeat(600), 1, excerpt))
    }
}
