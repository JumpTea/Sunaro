// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.contextText
import io.sunaro.app.core.brain.authorName
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionNameTest {
    @Test fun templateRedactsAnOldNicknameWithoutRewritingVisibleHistory() {
        val reply = ChatLine(role = ChatRole.ASSISTANT, text = "我是小满", tags =
            mapOf("companion" to "小满", "nameTemplate" to "我是【伙伴名】"))
        assertEquals("小满", reply.authorName)
        assertEquals("我是小满", reply.text)
        assertEquals("我是AI", reply.contextText)
    }

    @Test
    fun historicalAuthorsRemainReadableWithoutShowingRemovedForms() {
        val old = ChatLine(role = ChatRole.ASSISTANT, text = "你好")
        assertEquals("Solano", old.copy(tags = mapOf("spirit" to "SOLANO")).authorName)
        assertEquals("Refolo", old.copy(tags = mapOf("spirit" to "REFOLO")).authorName)
        assertEquals("Refolo", old.copy(tags = mapOf("visit" to "refolo")).authorName)
    }

    @Test
    fun keepsLegacySignatures() {
        val old = ChatLine(role = ChatRole.ASSISTANT, text = "你好", tags = mapOf("ring" to "TIDE"))
        assertEquals("Solano", old.authorName)
        assertEquals("伙伴", old.copy(tags = old.tags + ("companion" to "")).authorName)
    }
}
