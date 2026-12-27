// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionTitleGenerator
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CompanionContinuityTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun oldMainChatUpgradesWithoutACharacterAndKeepsOtherPreferences() {
        val store = JsonStore(files.root)
        store.fileFor("core_settings").writeText("""{"persona":"SOLANO","dreamingEnabled":true}""")
        val settings = CoreSettingsRepository(store)
        assertEquals(HomePersona.DEFAULT, settings.current().persona)
        assertTrue(settings.current().dreamingEnabled)
        assertEquals("AI", settings.current().persona.signature())
        assertFalse(settings.current().persona.prompt().contains("Solano"))
        assertTrue(settings.update { it.copy(dreamingEnabled = false) })
        assertFalse("SOLANO" in store.fileFor("core_settings").readText())
    }

    @Test fun failedPersonaWritesKeepTheLastConfirmedChoice() {
        val store = JsonStore(files.root)
        val settings = CoreSettingsRepository(store)
        assertTrue(settings.update { it.copy(persona = HomePersona.WHALE) })
        File(files.newFolder("core_settings.json.tmp"), "held").writeText("fixture")
        assertFalse(settings.update { it.copy(persona = HomePersona.NATIVE) })
        assertEquals(HomePersona.WHALE, settings.current().persona)
        assertEquals(HomePersona.WHALE, CoreSettingsRepository(store).current().persona)
    }

    @Test fun persistedRepliesUseSendTimeSignaturesAndOrdinaryNamesDoNotInterceptChat() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = JsonStore(files.root)
            val settings = CoreSettingsRepository(store)
            var chatCalls = 0
            var display = ModelIdentity()
            lateinit var engine: ConversationEngine
            val provider = object : BrainProvider {
                override val mode = BrainMode.CLOUD
                override fun isReady() = true
                override fun servesDeepSeek() = true
                override fun stream(request: BrainRequest) = flow<BrainChunk> {
                    if (request.purpose == BrainPurpose.CHAT) {
                        chatCalls++
                        if (chatCalls == 1) {
                            display = ModelIdentity(ModelBrand.CLAUDE, "River")
                        }
                    }
                    emit(BrainChunk.Token("收到"))
                    emit(BrainChunk.Done)
                }
            }
            val router = BrainRouter(cloud = provider, mimic = MimicBrain())
            val sessions = SessionRepository(store)
            engine = ConversationEngine(
                router, SignalBus(), MemoryStore(store), sessions, SessionTitleGenerator(router, sessions), scope,
                identity = { _, _ -> display }
            )
            val replies = linkedMapOf<String, String>()
            suspend fun send(text: String, signature: String) {
                val answer = engine.sendAndAwaitReply(text)
                assertEquals("收到", answer)
                val reply = engine.lines.value.last()
                assertEquals(signature, reply.authorName)
                replies[reply.id] = signature
            }
            send("你好", "AI")
            send("Refolo", "River")
            val original = engine.activeSessionId.value
            assertTrue(engine.selectPersona(HomePersona.WHALE) { settings.update { it.copy(persona = HomePersona.WHALE) } })
            send("Refolo", "大肥鱼")
            val whale = engine.activeSessionId.value
            assertNotEquals(original, whale)
            assertTrue(engine.selectPersona(HomePersona.DEFAULT) { settings.update { it.copy(persona = HomePersona.DEFAULT) } })
            assertEquals(original, engine.activeSessionId.value)
            send("Refolo", "River")
            assertEquals(4, chatCalls)
            val restored = SessionRepository(store).let { it.loadLines(original) + it.loadLines(whale) }
            assertEquals(replies, restored.filter { it.id in replies }.associate { it.id to it.authorName })
        } finally {
            scope.cancel()
        }
    }
}
