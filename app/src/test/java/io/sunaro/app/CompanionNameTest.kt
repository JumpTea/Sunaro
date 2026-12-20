// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.appearance.AppearanceRepository
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.CompanionName
import io.sunaro.app.core.brain.Refolo
import io.sunaro.app.core.brain.WindSpirit
import io.sunaro.app.core.brain.authorName
import io.sunaro.app.core.store.JsonStore
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionNameTest {
    @Test
    fun localNameSurvivesRestartAndStaysOutOfThemes() = runBlocking {
        val dir = Files.createTempDirectory("companion").toFile()
        try {
            val store = JsonStore(dir)
            val profile = CompanionName(store)
            assertEquals("", profile.name.value)
            assertTrue(profile.save("  小满  "))
            assertFalse(profile.save("bad\nname"))
            assertFalse(profile.save("a".repeat(21)))
            assertEquals("小满", CompanionName(store).name.value)
            assertFalse("小满" in AppearanceRepository(store).exportPackage())
            assertTrue(profile.save("  "))
            assertEquals("", CompanionName(store).name.value)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun formsKeepHistoricalAuthorsAndOnlyDirectCallsInviteTheGuest() {
        assertEquals("晨雾", WindSpirit.SOLANO.displayName)
        assertEquals("流萤", WindSpirit.REFOLO.displayName)
        val old = ChatLine(role = ChatRole.ASSISTANT, text = "你好")
        assertEquals("Solano", old.copy(tags = mapOf("spirit" to "SOLANO")).authorName)
        assertEquals("Refolo", old.copy(tags = mapOf("spirit" to "REFOLO")).authorName)
        assertTrue(Refolo.calledBy(" Refolo！"))
        assertTrue(Refolo.calledBy("你认识refolo吗？"))
        assertFalse(Refolo.calledBy("帮我翻译 Refolo 这个词"))
        assertFalse(CompanionName.valid("refolo"))
    }

    @Test
    fun keepsLegacySignaturesAndHidesPartialTokens() {
        val old = ChatLine(role = ChatRole.ASSISTANT, text = "你好", tags = mapOf("ring" to "TIDE"))
        assertEquals("潮汐", old.authorName)
        assertEquals("伙伴", old.copy(tags = old.tags + ("companion" to "")).authorName)
        assertEquals("我是", CompanionName.render("我是【伙伴", "小满", streaming = true))
        assertEquals("我是小满", CompanionName.render("我是【伙伴名】", "小满", streaming = true))
        assertEquals("【提示】", CompanionName.render("【提示】", "小满", streaming = true))
    }
}
