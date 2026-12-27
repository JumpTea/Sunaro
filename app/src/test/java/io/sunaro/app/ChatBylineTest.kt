// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.brain.authorName
import io.sunaro.app.ui.home.isOfflineReply
import io.sunaro.app.ui.home.portraitOwner
import org.junit.Assert.*
import org.junit.Test

class ChatBylineTest {
    private fun reply(vararg tags: Pair<String, String>) = ChatLine(
        role = ChatRole.ASSISTANT, text = "你好", tags = mapOf(*tags)
    )

    @Test
    fun recordedPersonaWinsOverFormAndNickname() {
        for (persona in HomePersona.entries) {
            val line = reply("persona" to persona.name, "spirit" to "SOLANO", "companion" to "旧署名")
            assertEquals(persona, line.portraitOwner)
            assertEquals("旧署名", line.authorName)
        }
        assertNull(reply("persona" to "unknown", "spirit" to "SOLANO").portraitOwner)
    }

    @Test
    fun solanoFormAndRefoloVisitRemainDistinct() {
        assertEquals(HomePersona.DEFAULT, reply("spirit" to "SOLANO").portraitOwner)
        assertEquals(HomePersona.DEFAULT, reply("spirit" to "REFOLO", "companion" to "小满").portraitOwner)
        assertEquals(HomePersona.DEFAULT, reply("ring" to "CORONA", "companion" to "AI").portraitOwner)
        assertNull(reply("spirit" to "REFOLO").portraitOwner)
        val guest = reply("visit" to "refolo", "persona" to "SOLANO", "offlineReply" to "true")
        assertNull(guest.portraitOwner)
        assertEquals("Refolo", guest.authorName)
        assertFalse(guest.isOfflineReply)
    }

    @Test
    fun namesAndSourcesAloneDoNotIdentifyANewOrHistoricalSpeaker() {
        assertNull(reply().portraitOwner)
        assertNull(reply("companion" to "大肥鱼").portraitOwner)
        assertNull(reply("source" to "vision", "companion" to "AI").portraitOwner)
        assertNull(reply("ring" to "TIDE").portraitOwner)
        assertNull(reply("ring" to "unknown", "companion" to "Solano").portraitOwner)
    }

    @Test
    fun onlyAnExplicitOfflineReplyGetsTheLabel() {
        assertFalse(reply("localOnly" to "true").isOfflineReply)
        assertFalse(reply("offlineReply" to "True").isOfflineReply)
        assertFalse(reply("offlineReply" to "false").isOfflineReply)
        val offline = reply("persona" to "NATIVE", "offlineReply" to "true")
        assertTrue(offline.isOfflineReply)
        for (line in listOf(
            offline.copy(role = ChatRole.SYSTEM),
            offline.copy(role = ChatRole.USER),
            offline.copy(kind = ChatLineKind.NOTICE),
            offline.copy(kind = ChatLineKind.HANDOFF)
        )) {
            assertFalse(line.isOfflineReply)
            assertNull(line.portraitOwner)
        }
    }
}
