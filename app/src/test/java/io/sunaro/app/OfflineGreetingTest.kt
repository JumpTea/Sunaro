// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainPurpose
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.BrainProvider
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.ChatTurn
import io.sunaro.app.core.brain.MimicBrain
import io.sunaro.app.core.brain.OfflineGreeting
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfflineGreetingTest {
    @Test
    fun onlyAnActualFallbackReplyUsesTheOfflineLabel() = runBlocking {
        val provider = MimicBrain { "local" }
        val offline = object : BrainProvider by provider { override fun isReady() = false }
        val request = BrainRequest(listOf(ChatTurn(ChatRole.USER, "你好")))
        var count = 0
        BrainRouter(offline, provider).stream(request) { count++ }.toList()
        assertEquals(1, count)
        BrainRouter(provider, provider).stream(request) { count++ }.toList()
        BrainRouter(offline, provider).stream(request.copy(deepSeekOnly = true)) { count++ }.toList()
        assertEquals(1, count)
    }

    @Test
    fun recognizesOnlyStandaloneGreetingsAndHelp() {
        assertEquals(R.string.local_hello, OfflineGreeting.message("  Hi！  "))
        assertEquals(R.string.local_intro, OfflineGreeting.message("你是谁？"))
        assertEquals(R.string.local_capabilities, OfflineGreeting.message("你能帮我什么？"))
        assertNull(OfflineGreeting.message("你好，帮我查一下今天的天气"))
        assertNull(OfflineGreeting.message("他说「你能做什么」"))
    }

    @Test
    fun capabilityQuestionGetsLocalHelpInsteadOfADeviceAction() = runBlocking {
        val request = BrainRequest(listOf(ChatTurn(ChatRole.USER, "你能做什么？")))
        val result = MimicBrain { id -> if (id == R.string.local_capabilities) "help" else "other" }
            .stream(request).toList()
        assertEquals(listOf("help"), result.filterIsInstance<BrainChunk.Token>().map { it.text })
        assertEquals(BrainChunk.Done, result.last())
    }

    @Test
    fun offlineProviderNeverMakesUpPrivateDataOrProposals() = runBlocking {
        val provider = MimicBrain { "offline" }
        for (purpose in listOf(
            BrainPurpose.RULE_SYNTHESIS, BrainPurpose.DIGEST, BrainPurpose.MEMORY_DREAM,
            BrainPurpose.NOTEBOOK_ASSIST, BrainPurpose.GALLERY_INDEX
        )) {
            val request = BrainRequest(listOf(ChatTurn(ChatRole.USER, "test")), purpose)
            assertEquals(listOf(BrainChunk.Error("offline")), provider.stream(request).toList())
        }
    }
}
