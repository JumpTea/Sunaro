// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.appearance.AmbientStyle
import io.sunaro.app.appearance.GlowPosition
import io.sunaro.app.appearance.MicroFxConfig
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.ConversationEngine
import io.sunaro.app.ui.home.withoutHomeGreeting
import org.junit.Assert.*
import org.junit.Test

class HomePresentationTest {
    @Test
    fun autoGlowFollowsThemeAndManualPositionsWin() {
        val auto = MicroFxConfig().glowPosition
        assertFalse(auto.atBottom(false, AmbientStyle.SOFT_ORB))
        assertTrue(auto.atBottom(true, AmbientStyle.SOFT_ORB))
        assertTrue(auto.atBottom(false, AmbientStyle.AURORA))
        assertTrue(GlowPosition.BOTTOM.atBottom(false, AmbientStyle.SOFT_ORB))
        assertFalse(GlowPosition.TOP.atBottom(true, AmbientStyle.SOFT_ORB))
    }

    @Test
    fun onlyInitialStockGreetingsAreHidden() {
        val greeting = ChatLine(role = ChatRole.ASSISTANT, text = ConversationEngine.DEFAULT_GREETING)
        val legacy = greeting.copy(text = "夜色刚好，" + greeting.text)
        val user = greeting.copy(role = ChatRole.USER)
        assertTrue(listOf(greeting).withoutHomeGreeting().isEmpty())
        assertEquals(listOf(user, greeting), listOf(legacy, user, greeting).withoutHomeGreeting())
        for (line in listOf(user, greeting.copy(kind = ChatLineKind.NOTICE),
            greeting.copy(streaming = true), greeting.copy(text = "今天有新的消息"))) {
            assertEquals(listOf(line), listOf(line).withoutHomeGreeting())
        }
    }
}
