// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.Letter
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.ui.home.titleId
import io.sunaro.app.ui.home.homeRoute
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class HomeModelDirectoryTest {
    @Test fun listedModelsAreBoundedDeduplicatedAndCachedPerCredential() = runBlocking {
        var key = "fixture"
        var address = "https://example.invalid/v1/chat/completions/"
        var clock = 0L
        var calls = 0
        val body = """{"data":[{"id":"a"},{"id":"a"},{"id":"../bad"},{"id":"b/c"},{"id":2},{"id":"https://bad"}]}"""
        val directory = ModelDirectory({ BrainConfig(address, "a") to key }, { request ->
            calls++
            assertEquals("https://example.invalid/v1/models", request.url.toString())
            assertEquals("Bearer $key", request.header("Authorization"))
            body
        }, { clock })
        repeat(2) { assertEquals(listOf("a", "b/c"), directory.list()) }
        assertEquals(1, calls)
        key = "changed"
        directory.list()
        clock += java.util.concurrent.TimeUnit.MINUTES.toNanos(6)
        directory.list()
        assertEquals(3, calls)
        for (url in listOf("http://example.invalid", "https://user@example.invalid", "https://example.invalid?query")) {
            address = url
            assertTrue(directory.list().isEmpty())
        }
        assertEquals(3, calls)
        val many = (0..100).joinToString(",") { """{"id":"m-$it"}""" }
        assertEquals(64, ModelDirectory.parse("""{"data":[$many]}""").size)
    }

    @Test fun failuresAndDestinationChangesAreSilent() = runBlocking {
        var key = "test"
        val config = BrainConfig("https://example.invalid/v1", "a")
        assertTrue(ModelDirectory({ config to key }, { error("unreachable") }).list().isEmpty())
        assertTrue(ModelDirectory({ config to key }, { "not json" }).list().isEmpty())
        assertTrue(ModelDirectory({ config to key }, {
            key = "other"
            """{"data":[{"id":"stale"}]}"""
        }).list().isEmpty())
    }

    @Test fun accountThinkingChangesOnlyTheHomeChatPayload() {
        val request = BrainRequest(listOf(ChatTurn(ChatRole.USER, "Hello")), homeText = true)
        fun payload(level: ReasoningEffort, input: BrainRequest = request) =
            Json.parseToJsonElement(DeepSeekChat.messages(input, level)).jsonObject
        val default = payload(ReasoningEffort.DEFAULT)
        assertFalse("thinking" in default)
        for (level in ReasoningEffort.entries) {
            val data = payload(level)
            assertFalse("output_config" in data)
            if (level != ReasoningEffort.DEFAULT) assertEquals(buildJsonObject {
                put("type", if (level == ReasoningEffort.OFF) "disabled" else "enabled")
            }, data["thinking"])
            assertEquals(default, payload(level, request.copy(letterDestination = io.sunaro.app.core.letters.LetterTarget.ACCOUNT)))
        }
    }

    @Test fun accountHistoryAlternatesEvenAfterAbortedQuestionsAndSplitAnswers() {
        val turns = listOf(ChatTurn(ChatRole.ASSISTANT, "welcome"), ChatTurn(ChatRole.USER, "列出今日头条"),
            ChatTurn(ChatRole.SYSTEM, "context"), ChatTurn(ChatRole.USER, "在吗"),
            ChatTurn(ChatRole.ASSISTANT, "在"), ChatTurn(ChatRole.ASSISTANT, "请说"),
            ChatTurn(ChatRole.USER, "继续"))
        val data = Json.parseToJsonElement(DeepSeekChat.messages(BrainRequest(turns, homeText = true))).jsonObject
        assertEquals("context", data.getValue("system").jsonPrimitive.content)
        val rows = data.getValue("messages").jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "assistant", "user"), rows.map { it.getValue("role").jsonPrimitive.content })
        assertEquals(listOf("列出今日头条\n\n在吗", "在\n\n请说", "继续"), rows.map { it.getValue("content").jsonPrimitive.content })
    }

    @Test fun oldHistoryDefaultsAndAllThinkingLevelsRemainAvailable() {
        assertEquals(5, ReasoningEffort.entries.map { it.titleId }.distinct().size)
        assertTrue(CoreJson.decodeFromString<Letter>("""{"text":"hi","time":1}""").attachments.isEmpty())
        assertTrue(CoreJson.decodeFromString<Mailbox>("{}").messages.isEmpty())
        assertFalse(CoreJson.decodeFromString<io.sunaro.app.core.CoreSettings>("{}").preferHomeApi)
    }

    @Test fun homeSwitchLeavesTheAccountAvailableToNimAndVision() {
        val config = io.sunaro.app.core.CoreSettings(brain = BrainConfig("https://example.invalid", "one"))
        assertEquals(config.homeRoute, config.copy(brain = config.brain.copy(reasoningEffort = ReasoningEffort.HIGH)).homeRoute)
        assertNotEquals(config.homeRoute, config.copy(brain = config.brain.copy(model = "two")).homeRoute)
        assertNotEquals(config.homeRoute, config.copy(preferHomeApi = true).homeRoute)
        val account = object : BrainProvider {
            override val mode = BrainMode.CLOUD
            override fun isReady() = true
            override fun visionTarget() = VisionTarget.account(this)
            override fun stream(request: BrainRequest) = kotlinx.coroutines.flow.emptyFlow<BrainChunk>()
        }
        var api = false
        val router = BrainRouter(account, MimicBrain(), account, preferHomeApi = { api }, useAccountVision = { true })
        assertTrue(router.usesAccountForHome())
        api = true
        assertFalse(router.usesAccountForHome())
        assertTrue(router.usesAccountForChat())
        assertTrue(router.visionTarget()?.isAccount == true)
    }
}
