// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.AccessOptions
import io.sunaro.app.core.agent.AgentTaskKind
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.session.*
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CharacterConversationTest {
    @get:Rule val files = TemporaryFolder()
    private val job = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val store by lazy { JsonStore(files.root) }
    private val notes by lazy { MemoryStore(store) }
    private val library by lazy { CharacterCards(store) }
    private val repo by lazy { SessionRepository(store) }
    private val requests = mutableListOf<BrainRequest>()
    private var wait: CompletableDeferred<Unit>? = null
    private val observed = mutableListOf<String>()
    private val router = BrainRouter(object : BrainProvider {
        override val mode = BrainMode.CLOUD
        override fun isReady() = true
        override fun servesDeepSeek() = true
        override fun stream(request: BrainRequest) = flow {
            requests += request
            wait?.await()
            if (request.turns.last().content == "工具测试") {
                emit(BrainChunk.Handoff(AgentTaskKind.entries.first()))
                emit(BrainChunk.Token("""<world_action>{"kind":"node","nodeId":"light.a"}</world_action>"""))
            }
            emit(BrainChunk.Token("回答"))
            emit(BrainChunk.Done)
        }
    }, MimicBrain())

    private val chatRequest get() = requests.last { it.purpose == BrainPurpose.CHAT }
    private val sent get() = chatRequest.turns.joinToString { it.content }

    private fun engine(id: String = "") = ConversationEngine(
        router, SignalBus(), notes, repo, SessionTitleGenerator(router, repo), job,
        cards = library, initialCardId = id,
        initialPersona = if (id.isBlank()) HomePersona.DEFAULT else HomePersona.CARD,
        whaleMemory = WhaleMemory(store),
        identity = { _, _ -> ModelIdentity(ModelBrand.GEMINI, "local-display-only") },
        profileMemory = { "main-note" }
    ).apply { onOrdinaryText = { _, text, _ -> observed += text } }

    private fun card(name: String): CharacterCard {
        val first = requireNotNull(library.add(CardDraft(name, "persona-$name", "hello-$name")))
        assertTrue(library.change(first, "note-$name"))
        return requireNotNull(library.find(first.id))
    }

    @After fun finish() { job.cancel() }

    @Test fun cardsKeepSeparateTextAndVoiceContextAcrossTemporaryChatAndReload() = runBlocking {
        val a = card("Alpha")
        val b = card("Beta")
        assertTrue(WhaleMemory(store).save("", "whale-only"))
        val chat = engine()
        val main = chat.activeSessionId.value
        chat.sendAndAwaitReply("main-turn")
        assertTrue("main-note" in sent)
        assertFalse("local-display-only" in sent)
        assertEquals("local-display-only", chat.lines.value.last().authorName)
        assertFalse(chat.selectPersona(HomePersona.CARD, "missing") { true })
        assertFalse(chat.selectPersona(HomePersona.CARD, a.id) { false })
        assertEquals(main, chat.activeSessionId.value)
        assertTrue(chat.selectPersona(HomePersona.CARD, a.id) { true })
        val first = chat.activeSessionId.value
        assertEquals(a.id, repo.getMeta(first)?.cardId)
        chat.sendAndAwaitReply("alpha-turn")
        assertTrue("persona-Alpha" in sent && "note-Alpha" in sent)
        assertFalse("main-" in sent || "whale-only" in sent || "local-display-only" in sent)
        val system = chatRequest.turns.first()
        assertEquals("Alpha", chat.lines.value.last().authorName)
        val partial = mutableListOf<String>()
        assertEquals("回答", chat.sendAndAwaitReply("alpha-voice", expectedSessionId = first) { partial += it })
        assertEquals(system, chatRequest.turns.first())
        assertTrue("alpha-turn" in sent)
        assertEquals("voice", chat.lines.value.last().tags["source"])
        assertEquals(a.id, chat.lines.value.last().tags["cardId"])
        assertTrue(chat.selectPersona(HomePersona.CARD, b.id) { true })
        val second = chat.activeSessionId.value
        assertNotEquals(first, second)
        assertFalse(chat.sendDraft(first, "late-draft"))
        assertNull(chat.sendAndAwaitReply("late-voice", expectedSessionId = first) {})
        chat.switchSession(first)
        chat.deleteSession(first)
        assertEquals(second, chat.activeSessionId.value)
        assertNotNull(repo.getMeta(first))
        chat.sendAndAwaitReply("beta-turn")
        assertTrue("persona-Beta" in sent && "note-Beta" in sent)
        assertFalse("Alpha" in sent || "alpha-" in sent)
        chat.toggleTemporary()
        chat.sendAndAwaitReply("temporary-turn")
        assertTrue("persona-Beta" in sent)
        assertFalse("note-Beta" in sent || "main-note" in sent || "beta-turn" in sent)
        chat.toggleTemporary()
        assertEquals(second, chat.activeSessionId.value)
        assertFalse(chat.lines.value.any { it.text == "temporary-turn" })
        val restored = engine(a.id)
        assertEquals(first, restored.activeSessionId.value)
        assertTrue(restored.lines.value.any { it.text == "alpha-voice" })
        assertFalse(restored.lines.value.any { it.text == "beta-turn" })
        assertEquals(listOf("main-turn"), observed)
        assertEquals(observed, notes.recentWorkingTurns().map { it.userText })
        assertTrue(repo.recentSnippetsAcrossScopes(allowed = setOf("CARD")).isEmpty())
        assertFalse(AccessOptions(sharedPages = setOf("CARD")).shares("CARD"))
        assertFalse(requests.filter { it.purpose == BrainPurpose.SESSION_TITLE }.any {
            it.turns.any { t -> "alpha-" in t.content || "beta-" in t.content }
        })
        assertTrue(restored.selectPersona(HomePersona.WHALE) { true })
        restored.sendAndAwaitReply("whale-turn")
        assertTrue("whale-only" in sent && "Alpha" !in sent && "main-note" !in sent)
        assertTrue(restored.selectPersona(HomePersona.DEFAULT) { true })
        restored.sendAndAwaitReply("main-again")
        assertTrue("main-turn" in sent && "Alpha" !in sent && "Beta" !in sent && "whale-only" !in sent)
    }

    @Test fun importedContentCannotRouteTasksAndSwitchCancelsDelayedVoice() = runBlocking {
        val a = card("Alpha")
        val b = card("Beta")
        val chat = engine(a.id)
        val first = chat.activeSessionId.value
        assertNull(chat.interpretHome(first, "开灯"))
        assertEquals("回答", chat.sendAndAwaitReply("工具测试"))
        assertNull(chat.suggestion.value)
        assertNull(chat.lightConfirmation.value)
        assertTrue(chat.lines.value.none { it.task != null || "world_action" in it.text })
        val gate = CompletableDeferred<Unit>()
        wait = gate
        val voice = async(start = CoroutineStart.UNDISPATCHED) {
            chat.sendAndAwaitReply("voice-stopped", expectedSessionId = first) {}
        }
        assertTrue(chat.busy.value)
        assertTrue(chat.selectPersona(HomePersona.CARD, b.id) { true })
        gate.complete(Unit)
        assertNull(withTimeout(1500) { voice.await() })
        assertTrue(chat.lines.value.isEmpty())
        assertTrue(observed.isEmpty())
    }

    @Test fun pagedHistorySearchAndDeleteAreOwnedByCardId() {
        val a = card("Alpha")
        val b = card("Beta")
        val chat = engine(a.id)
        val first = chat.activeSessionId.value
        val lines = List(321) { ChatLine(role = ChatRole.USER, text = "page-$it", tags = mapOf("cardId" to a.id)) }
        assertTrue(repo.saveLines(first, SessionScope.CARD, lines))
        assertEquals(lines, repo.loadLines(first))
        assertTrue(repo.search(SessionScope.CARD, "page-12", b.id).isEmpty())
        assertEquals(first, repo.search(SessionScope.CARD, "page-12", a.id).single().id)
        assertNull(repo.selectSession(SessionScope.CARD, first, b.id))
        assertFalse(chat.removeCard(a))
        val second = repo.createSession(SessionScope.CARD, cardId = a.id)
        assertTrue(chat.selectPersona(HomePersona.CARD, b.id) { true })
        val beta = chat.activeSessionId.value
        assertTrue(chat.removeCard(a))
        assertNull(library.find(a.id))
        assertNull(repo.getMeta(first))
        assertNull(repo.getMeta(second.id))
        assertFalse(files.root.listFiles().orEmpty().any { first in it.name || second.id in it.name })
        assertEquals(beta, SessionRepository(store).activeSessionId(SessionScope.CARD, b.id))
        assertNotNull(CharacterCards(store).find(b.id))
    }

    @Test fun independentProfileNeverUsesTemporaryOrMainChatByAccident() = runBlocking {
        val chat = engine()
        val main = chat.activeSessionId.value
        chat.toggleTemporary()
        chat.sendAndAwaitReply("temporary")
        assertFalse("main-note" in sent)
        requests.clear()
        assertTrue(chat.selectPersona(HomePersona.NATIVE) { true })
        assertEquals(main, chat.activeSessionId.value)
        assertFalse(chat.owns(main))
        assertFalse(chat.sendDraft(main, "unintended"))
        assertNull(chat.sendAndAwaitReply("voice") {})
        assertNull(chat.beginVisualQuestion(main, "picture"))
        assertNull(chat.interpretHome(main, "开灯"))
        assertTrue(requests.isEmpty())
        assertTrue(chat.selectPersona(HomePersona.DEFAULT) { true })
        assertTrue(chat.owns(main))
        assertTrue(chat.lines.value.none { it.text == "temporary" })
    }
}
