// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelProfilesTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun modelComesBeforeGatewayAndHostsMatchExactly() {
        fun brand(model: String, url: String = "https://openrouter.ai/api/v1") = ModelBrand.resolve(BrainConfig(url, model))
        assertEquals(ModelBrand.CLAUDE, brand("anthropic/claude-sonnet-4.5"))
        assertEquals(ModelBrand.DEEPSEEK, brand("deepseek-ai/DeepSeek-R1"))
        assertEquals(ModelBrand.QWEN, brand("Qwen/Qwen3-32B"))
        assertEquals(ModelBrand.OPENAI, brand("gpt-4o-mini"))
        assertEquals(ModelBrand.GROK, brand("x-ai/Grok-4-fast:free"))
        assertEquals(ModelBrand.GEMINI, brand("models/gemini-3.1-pro"))
        assertEquals(ModelBrand.ZHIPU, brand("z-ai/glm-4.7"))
        assertEquals(ModelBrand.KIMI, brand("moonshot-v1-8k"))
        assertEquals(ModelBrand.OPENROUTER, brand("alias"))
        assertEquals(ModelBrand.UNKNOWN, brand("alias", "https://api.openai.com.example.org/gemini"))
        assertEquals(ModelBrand.UNKNOWN, brand("gptlike", "https://example.org/deepseek"))
        assertEquals(ModelBrand.UNKNOWN, ModelBrand.resolve(BrainConfig()))
        assertEquals(ModelBrand.DEEPSEEK, ModelBrand.resolve(BrainConfig(model = "gpt-4o"), deepSeekAccount = true))
        assertEquals("AI", ModelIdentity().label)
        assertEquals("River", ModelIdentity(ModelBrand.QWEN, "River").label)
    }

    @Test fun legacyNameMigratesOnceAndExplicitResetSurvivesReload() = runBlocking {
        val key = KeyGenerator.getInstance("AES").generateKey()
        val store = JsonStore(files.root, HistoryCipher { key })
        assertTrue(store.write("companion_name", String.serializer(), "纸船"))
        val ai = AiDisplayName(store)
        assertEquals("纸船", ai.name.value)
        assertFalse(store.exists("companion_name"))
        assertFalse(store.fileFor("ai_display").readText().contains("纸船"))
        assertFalse(ai.save("line\nbreak"))
        assertFalse(ai.save("\u202Ethis"))
        assertFalse(ai.save("X".repeat(33)))
        assertEquals("纸船", ai.name.value)
        assertTrue(ai.save("  River  "))
        assertEquals("River", AiDisplayName(store).name.value)
        assertTrue(ai.save("  "))
        assertTrue(store.write("companion_name", String.serializer(), "旧名"))
        assertEquals("", AiDisplayName(store).name.value)
        assertFalse(store.exists("companion_name"))
    }

    private fun profile(id: String) = NativeProfile(id, "Local-$id", BrainConfig("https://example.org/v1", "model-$id"),
        memory = "note-$id", thumbnail = "photo-$id")

    @Test fun mainAndOtherModelsOnlyShareExplicitNotes() {
        val main = NativeBook.MAIN_ID
        val start = NativeBook(mainMemory = "note-main").add(profile("A"))
            .append("A", "private-A", "reply-A").add(profile("B"))
        val joined = start.transfer(main, "A", MemoryAction.SHARE)
        val changed = joined.editMemory("A", "joint")
        assertEquals("joint", changed.mainMemory)
        assertEquals("note-B", changed.selected!!.memory)
        assertTrue(runCatching { changed.transfer("B", "A", MemoryAction.SHARE) }.isFailure)
        assertTrue(runCatching { changed.transfer("B", main, MemoryAction.COPY) }.isFailure)
        val edited = changed.transfer("A", "B", MemoryAction.SHARE).editMemory(main, "shared")
        assertTrue(edited.items.all { it.memory == "shared" })
        val isolated = edited.isolate("A")
        val a = isolated.select("A").selected!!
        assertTrue(a.memory.isEmpty())
        assertEquals("private-A", a.history.first().content)
        assertTrue(isolated.selected!!.request("hey").turns.none { "private-A" in it.content || "reply-A" in it.content })
        assertEquals("shared", isolated.mainMemory)
        val reloaded = CoreJson.decodeFromString(NativeBook.serializer(), CoreJson.encodeToString(NativeBook.serializer(), isolated))
        assertEquals(isolated, reloaded)
        assertEquals("shared", reloaded.isolate(main).selected!!.memory)
        assertTrue(reloaded.isolate(main).mainMemory.isEmpty())
        assertEquals("note-main\nnote-A", start.transfer("A", main, MemoryAction.COPY).mainMemory)
        val moved = start.transfer(main, "B", MemoryAction.MOVE)
        assertTrue(moved.mainMemory.isEmpty())
        assertEquals("note-B\nnote-main", moved.selected!!.memory)
    }

    @Test fun credentialCleanupIsRestrictedToRemovedProfiles() {
        val remaining = profile("aa")
        val deleted = profile("a")
        val book = NativeBook().add(remaining)
        assertEquals(listOf(deleted.slot), book.orphanedSlots(
            listOf(remaining.slot, "native_aa_legacy", deleted.slot, "account", "api_key")
        ))
    }

    @Test fun portraitAndAuthorshipNeverEnterTheRequest() {
        val start = NativeBook().add(profile("A")).append("A", "one", "two").add(profile("B"))
        val active = start.select("A").edit("A", "Private-Label", "note").portrait("A", "new-photo")
            .append("A", "three", "four")
        val a = active.selected!!
        assertEquals("new-photo", a.thumbnail)
        assertEquals("photo-B", active.select("B").selected!!.thumbnail)
        assertEquals(listOf("Local-A", "Private-Label"), a.authors)
        val req = a.request("five")
        assertTrue(req.turns.none { "Label" in it.content || "Local-A" in it.content || "photo" in it.content })
        assertTrue(req.turns.first().content.contains("note"))
        assertEquals(listOf("one", "two", "three", "four", "five"), req.turns.drop(1).map { it.content })
        assertTrue(runCatching { active.edit("A", "local-Ｂ", "bad") }.isFailure)
        val trimmed = (1..25).fold(active) { b, i -> b.append("A", "q$i", "a$i") }.selected!!
        assertEquals(40, trimmed.history.size)
        assertEquals(20, trimmed.authors.size)
        assertEquals("q20", trimmed.request("q26").turns[1].content)
    }
}
