// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.AccessOptions
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.evolution.sharesAllPages
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.session.SessionTitleGenerator
import io.sunaro.app.core.session.SessionTranscript
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator

class WhaleIsolationTest {
    @get:Rule val files = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val cipher = HistoryCipher { KeyGenerator.getInstance("AES").generateKey() }
    private val store by lazy { JsonStore(files.root, cipher) }
    private val common by lazy { MemoryStore(store) }
    private val whale by lazy { WhaleMemory(store) }
    private val repo by lazy { SessionRepository(store) }
    private val observed = mutableListOf<String>()
    private val provider = TestModel()
    private val router = BrainRouter(provider, MimicBrain())

    private class TestModel : BrainProvider {
        override val mode = BrainMode.CLOUD
        var online = true
        var official = true
        var fail = false
        var blocked: CompletableDeferred<Unit>? = null
        val requests = mutableListOf<BrainRequest>()
        val chats get() = requests.filter { it.purpose == BrainPurpose.CHAT }
        override fun isReady() = online
        override fun servesDeepSeek() = official && online
        override fun stream(request: BrainRequest) = flow {
            requests.add(request)
            blocked?.await()
            if (fail) {
                emit(BrainChunk.Error("offline"))
                return@flow
            }
            emit(BrainChunk.Token("fixture"))
            emit(BrainChunk.Done)
        }
    }

    private fun engine(persona: HomePersona = HomePersona.DEFAULT) = ConversationEngine(
        router, SignalBus(), common, repo, SessionTitleGenerator(router, repo), scope,
        initialPersona = persona, whaleMemory = whale
    ).apply {
        onOrdinaryText = { _, text, _ -> observed.add(text) }
    }

    @After fun close() { scope.cancel() }

    @Test fun separateTranscriptsMemoryPromptsAndNoGlobalObservers() = runBlocking {
        assertTrue(common.editFact(null, "normal-fact"))
        assertTrue(whale.save("", "whale-fact"))
        val chat = engine()
        val original = chat.activeSessionId.value
        chat.sendAndAwaitReply("normal-turn")
        assertTrue(chat.selectPersona(HomePersona.WHALE) { true })
        val fish = chat.activeSessionId.value
        assertNotEquals(original, fish)
        assertEquals(SessionScope.WHALE, repo.getMeta(fish)?.scope)
        assertFalse(chat.sendDraft(original, "stale-draft"))
        assertNull(chat.sendAndAwaitReply("late-voice", accountVoice = true, expectedSessionId = original) {})
        assertFalse(chat.lines.value.any { it.text == "late-voice" })
        assertTrue(chat.sendDraft(fish, "whale-turn"))
        val request = provider.chats.last()
        assertTrue(request.deepSeekOnly)
        assertTrue(request.turns.first().content.contains("whale-fact"))
        assertFalse(request.turns.any { it.content.contains("normal-") })
        assertEquals(listOf("normal-turn"), observed)
        assertEquals(observed, common.recentWorkingTurns().map { it.userText })
        assertFalse(repo.recentSnippetsAcrossScopes().any { it.scope == SessionScope.WHALE })
        assertTrue(repo.recentSnippetsAcrossScopes(allowed = setOf("WHALE")).isEmpty())
        assertTrue(AccessOptions().sharesAllPages())
        assertFalse(AccessOptions(sharedPages = setOf("WHALE")).shares("WHALE"))
        assertFalse(provider.requests.filter { it.purpose == BrainPurpose.SESSION_TITLE }.any {
            it.turns.any { turn -> "whale-turn" in turn.content }
        })
        val reloaded = engine(HomePersona.WHALE)
        assertEquals(fish, reloaded.activeSessionId.value)
        assertTrue(reloaded.lines.value.any { it.text == "whale-turn" })
        reloaded.switchSession(original)
        reloaded.deleteSession(original)
        assertEquals(fish, reloaded.activeSessionId.value)
        assertNotNull(repo.getMeta(original))
        assertTrue(reloaded.selectPersona(HomePersona.NATIVE) { true })
        assertEquals(original, reloaded.activeSessionId.value)
        assertFalse(reloaded.sendDraft(original, "late-independent-turn"))
        assertTrue(reloaded.selectPersona(HomePersona.DEFAULT) { true })
        assertTrue(reloaded.sendDraft(original, "normal-again"))
        assertFalse(provider.chats.last().turns.any { it.content.contains("whale-") })
    }

    @Test fun noOfflineFallbackThirdPartyOrServiceChange() = runBlocking {
        val chat = engine(HomePersona.WHALE)
        provider.official = false
        assertFalse(router.whaleReady())
        chat.sendAndAwaitReply("no third party")
        assertTrue(provider.requests.isEmpty())
        assertEquals("true", chat.lines.value.last().tags["error"])
        provider.online = false
        chat.sendAndAwaitReply("no mimic")
        assertTrue(provider.requests.isEmpty())
        assertEquals("true", chat.lines.value.last().tags["error"])
        provider.online = true
        val account = TestModel()
        val split = BrainRouter(provider, MimicBrain(), account)
        val request = BrainRequest(listOf(ChatTurn(ChatRole.USER, "fixture")), homeText = true, deepSeekOnly = true)
        assertTrue(split.whaleReady())
        assertEquals("fixture", split.complete(request).getOrThrow())
        account.online = false
        provider.official = true
        assertTrue(split.complete(request).isFailure)
        assertTrue(provider.requests.isEmpty())
        assertFalse(chat.selectPersona(HomePersona.NATIVE) { false })
        assertTrue(chat.whale)
    }

    @Test fun accountFailureCannotBeRetriedOrReplayedOnSavedApiAfterExpiry() = runBlocking {
        val account = TestModel().apply { fail = true }
        val split = BrainRouter(provider, MimicBrain(), account)
        val chat = ConversationEngine(split, SignalBus(), common, repo, SessionTitleGenerator(split, repo), scope)
        val id = chat.activeSessionId.value
        val prompt = "account-failure"
        chat.sendAndAwaitReply(prompt)
        val failure = chat.lines.value.last()
        assertEquals("true", failure.tags["account"])
        account.online = false
        chat.retryLastTurn(failure.id, prompt, id)
        assertEquals("true", chat.lines.value.last().tags["error"])
        assertTrue(provider.requests.isEmpty())
        assertTrue(repo.recentSnippetsAcrossScopes().none { prompt in it.text })
        chat.sendAndAwaitReply("next-api-turn")
        assertEquals(1, provider.chats.size)
        assertTrue(provider.requests.none { request -> request.turns.any { prompt in it.content } })
        assertEquals(1, account.chats.size)
    }

    @Test fun onlyOfficialModelAtExactOfficialOrigin() {
        val config = BrainConfig(DeepSeekAccount.ENDPOINT, VisionTarget.FLASH)
        assertTrue(DeepSeekAccount.supportsWhale(config))
        assertTrue(DeepSeekAccount.supportsWhale(BrainConfig("https://api.deepseek.com/v1", "deepseek-v4-pro")))
        assertFalse(DeepSeekAccount.supportsWhale(config.copy(model = "other")))
        for (endpoint in listOf("http://api.deepseek.com", "https://api.deepseek.com.example.invalid",
            "https://api.deepseek.com@other.invalid", "https://api.deepseek.com/other")) {
            assertFalse(DeepSeekAccount.supportsWhale(config.copy(endpoint = endpoint)))
        }
    }

    @Test fun temporaryVoiceAndVisualCannotReadSharedMemoryOrFeedDreams() = runBlocking {
        assertTrue(whale.save("", "only-whale"))
        assertTrue(common.editFact(null, "蓝色 shared"))
        val chat = engine(HomePersona.WHALE)
        val fish = chat.activeSessionId.value
        assertEquals("", chat.liveContext(fish, "蓝色"))
        assertNull(chat.sendAndAwaitReply("voice") {})
        assertTrue(provider.requests.isEmpty())
        val reply = requireNotNull(chat.beginVisualQuestion(fish, "whale-picture"))
        reply("picture-response")
        assertTrue(chat.liveContext(fish, "蓝色").contains("whale-picture"))
        assertFalse(chat.liveContext(fish, "蓝色").contains("shared"))
        val later = requireNotNull(chat.beginVisualQuestion(fish, "whale-late"))
        chat.toggleTemporary()
        later("late-response")
        chat.sendAndAwaitReply("temporary")
        assertFalse(provider.chats.last().turns.any { it.content.contains("only-whale") || it.content.contains("whale-picture") })
        chat.toggleTemporary()
        assertEquals(fish, chat.activeSessionId.value)
        assertTrue(chat.lines.value.none { it.text == "late-response" || it.text == "temporary" })
        assertTrue(common.recentWorkingTurns().isEmpty())
        assertTrue(observed.isEmpty())
    }

    @Test fun memoryIsEncryptedBoundedAndOldEditsCannotRestoreDeletedData() = runBlocking {
        assertTrue(whale.save("", "test-private-note"))
        assertFalse(store.fileFor("whale_memory").readText().contains("test-private-note"))
        assertEquals("test-private-note", WhaleMemory(JsonStore(files.root, cipher)).text.value)
        assertFalse(whale.save("test-private-note", "x".repeat(WhaleMemory.LIMIT + 1)))
        assertTrue(whale.save("test-private-note", "new"))
        assertTrue(whale.save("new", ""))
        assertFalse(whale.save("new", "stale"))
        assertEquals("", WhaleMemory(JsonStore(files.root, cipher)).text.value)
    }

    @Test fun switchingDuringReplyCancelsInFlightTurnAndRestoresRightHistory() = runBlocking {
        val chat = engine(HomePersona.WHALE)
        val whaleSession = chat.activeSessionId.value
        val hold = CompletableDeferred<Unit>()
        provider.blocked = hold
        assertTrue(chat.sendDraft(whaleSession, "pending-whale"))
        assertTrue(chat.busy.value)
        assertTrue(chat.selectPersona(HomePersona.DEFAULT) { true })
        hold.complete(Unit)
        assertFalse(chat.busy.value)
        assertFalse(chat.lines.value.any { it.text == "pending-whale" || it.text == "fixture" })
        assertTrue(chat.selectPersona(HomePersona.WHALE) { true })
        assertEquals(whaleSession, chat.activeSessionId.value)
        assertTrue(chat.lines.value.any { it.text == "pending-whale" })
        assertTrue(common.recentWorkingTurns().isEmpty())
    }

    @Test fun mismatchedTranscriptIsNeverDisplayedSearchedOrOverwrittenWithGreeting() {
        val original = repo.ensureActiveSession(SessionScope.MAIN)
        val name = "session_${original.id}"
        val secret = ChatLine(role = ChatRole.USER, text = "isolated-fixture")
        val transcript = SessionTranscript(original.id, SessionScope.WHALE, listOf(secret))
        assertTrue(store.write(name, SessionTranscript.serializer(), transcript))
        assertTrue(engine().lines.value.none { it.text == secret.text })
        assertTrue(repo.search(SessionScope.MAIN, secret.text).isEmpty())
        assertEquals(transcript, store.read(name, SessionTranscript.serializer()))
    }

    @Test fun legacyWhaleFailureCannotBeRetriedThroughOrdinaryChat() = runBlocking {
        val old = repo.ensureActiveSession(SessionScope.MAIN)
        val prompt = "old-whale-failure"
        val failure = ChatLine(role = ChatRole.ASSISTANT, text = "offline",
            tags = mapOf("persona" to "WHALE", "error" to "true", "retryPrompt" to prompt))
        assertTrue(repo.saveLines(old.id, old.scope, listOf(ChatLine(role = ChatRole.USER, text = prompt), failure)))
        provider.official = false
        val chat = engine()
        assertEquals(prompt, chat.lines.value.first().text)
        assertFalse("retryPrompt" in chat.lines.value.last().tags)
        chat.retryLastTurn(failure.id, prompt, old.id)
        assertTrue(provider.requests.isEmpty())
        assertTrue(observed.isEmpty())
        assertTrue(common.recentWorkingTurns().isEmpty())
        assertEquals(failure.id, chat.lines.value.last().id)
    }

    @Test fun knownWhaleTurnsFromPreviousVersionStayVisibleWithoutReuse() = runBlocking {
        val legacy = repo.ensureActiveSession(SessionScope.MAIN)
        assertTrue(repo.saveLines(legacy.id, SessionScope.MAIN, listOf(
            ChatLine(role = ChatRole.USER, text = "old-whale-question"),
            ChatLine(role = ChatRole.ASSISTANT, text = "old-whale-answer", tags = mapOf("persona" to "WHALE"))
        )))
        val chat = engine()
        assertTrue(chat.lines.value.any { it.text == "old-whale-answer" })
        assertFalse(chat.liveContext(legacy.id, "fixture").contains("old-whale"))
        chat.sendAndAwaitReply("new-normal")
        assertFalse(provider.chats.last().turns.any { "old-whale" in it.content })
        assertTrue(repo.recentSnippetsAcrossScopes().none { "old-whale" in it.text })
        assertTrue(chat.selectPersona(HomePersona.WHALE) { true })
        assertTrue(chat.lines.value.none { "old-whale" in it.text })
    }
}
