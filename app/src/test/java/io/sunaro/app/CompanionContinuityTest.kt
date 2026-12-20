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

    @Test fun guestAndNicknameStayDistinctWithoutRewritingExistingNames() = runBlocking {
        val store = JsonStore(files.root)
        val old = "Ｒｅｆｏｌｏ"
        assertTrue(store.write("companion_name", String.serializer(), old))
        val profile = CompanionName(store)
        assertEquals(old, profile.name.value)
        for (candidate in listOf("Refolo", " ReFoLo ", old, "　ＲｅＦｏＬｏ ")) {
            assertFalse(CompanionName.valid(candidate))
            assertFalse(profile.save(candidate))
            assertEquals(old, profile.name.value)
        }
        assertTrue(profile.save("  青鸟  "))
        assertEquals("青鸟", CompanionName(store).name.value)
        assertTrue(profile.save(""))
        assertEquals("Solano", HomePersona.SOLANO.signature(CompanionName(store).name.value))
    }

    @Test fun failedNameAndPersonaWritesKeepTheLastConfirmedChoice() = runBlocking {
        val store = JsonStore(files.root)
        val profile = CompanionName(store)
        val settings = CoreSettingsRepository(store)
        assertTrue(profile.save("青鸟"))
        assertTrue(settings.update { it.copy(persona = HomePersona.WHALE) })
        for (key in listOf("companion_name", "core_settings")) {
            File(files.newFolder("$key.json.tmp"), "held").writeText("fixture")
        }
        assertFalse(profile.save("月光"))
        assertFalse(settings.update { it.copy(persona = HomePersona.NATIVE) })
        assertEquals("青鸟", profile.name.value)
        assertEquals("青鸟", CompanionName(store).name.value)
        assertEquals(HomePersona.WHALE, settings.current().persona)
        assertEquals(HomePersona.WHALE, CoreSettingsRepository(store).current().persona)
    }

    @Test fun persistedRepliesUseSendTimeSignaturesAndOnlySolanoCanInviteTheVisitor() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = JsonStore(files.root)
            val settings = CoreSettingsRepository(store)
            val profile = CompanionName(store)
            assertTrue(profile.save("月光"))
            var chatCalls = 0
            lateinit var engine: ConversationEngine
            val provider = object : BrainProvider {
                override val mode = BrainMode.CLOUD
                override fun isReady() = true
                override fun servesDeepSeek() = true
                override fun stream(request: BrainRequest) = flow<BrainChunk> {
                    if (request.purpose == BrainPurpose.CHAT) {
                        chatCalls++
                        if (chatCalls == 1) {
                            assertTrue(profile.save("青鸟"))
                            assertTrue(engine.selectPersona(HomePersona.NATIVE) {
                                settings.update { it.copy(persona = HomePersona.NATIVE) }
                            })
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
                guestGreeting = { "来访" }, currentName = { profile.name.value }, spiritHistory = SpiritHistory(store)
            )
            engine.currentAvatar = { WindSpirit.REFOLO }
            val replies = linkedMapOf<String, String>()
            suspend fun send(text: String, signature: String) {
                val answer = engine.sendAndAwaitReply(text)
                assertEquals(if (signature == "Refolo") "来访" else "收到", answer)
                val reply = engine.lines.value.last()
                assertEquals(signature, reply.authorName)
                replies[reply.id] = signature
            }
            send("你好", "月光")
            assertFalse(Refolo.calledBy("Refolo", HomePersona.NATIVE))
            send("Refolo", "AI")
            val original = engine.activeSessionId.value
            assertTrue(engine.selectPersona(HomePersona.WHALE) { settings.update { it.copy(persona = HomePersona.WHALE) } })
            assertFalse(Refolo.calledBy("Refolo", HomePersona.WHALE))
            send("Refolo", "大肥鱼")
            val whale = engine.activeSessionId.value
            assertNotEquals(original, whale)
            assertTrue(engine.selectPersona(HomePersona.SOLANO) { settings.update { it.copy(persona = HomePersona.SOLANO) } })
            assertEquals(original, engine.activeSessionId.value)
            assertTrue(Refolo.calledBy("Refolo", HomePersona.SOLANO))
            send("Refolo", "Refolo")
            for (form in Ring.entries + WindSpirit.entries) {
                engine.currentAvatar = { form }
                send(form.displayName, "青鸟")
            }
            assertEquals(7, chatCalls)
            val restored = SessionRepository(store).let { it.loadLines(original) + it.loadLines(whale) }
            assertEquals(replies, restored.filter { it.id in replies }.associate { it.id to it.authorName })
            val traces = SpiritHistory(store).growth.value
            assertEquals(2L, traces.refolo.turns)
            assertEquals(1L, traces.solano.turns)
        } finally {
            scope.cancel()
        }
    }
}
