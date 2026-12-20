// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.MimicBrain
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.DreamRecord
import io.sunaro.app.core.evolution.HabitLogStore
import io.sunaro.app.core.evolution.LongTermFact
import io.sunaro.app.core.evolution.MemoryDreamer
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.evolution.Routine
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class MemoryStoreTest {

    @Test
    fun memoryStore_observesConsolidatesDreamsAndClears() {
        val dir = Files.createTempDirectory("sunaro_memory_test").toFile()
        try {
            val store = JsonStore(dir)
            val memory = MemoryStore(store)
            var dreamTriggered = false
            memory.onDreamThresholdReached = { dreamTriggered = true }

            repeat(12) { idx ->
                memory.observe("我有点累，想安静开启护眼 #$idx", "好的，我陪你。", "calm")
            }

            assertTrue(dreamTriggered)
            assertTrue(memory.profile.value.traits.containsKey("preference.quiet"))
            assertTrue(memory.profile.value.traits.containsKey("preference.soft_light"))
            assertEquals(2, memory.profile.value.episodes.size)

            val fact1 = LongTermFact(id = "f1", category = "preference", summary = "喜欢深夜写代码", confidence = 0.7)
            val factDup = LongTermFact(id = "f2", category = "preference", summary = "喜欢深夜写代码！", confidence = 0.9)
            val routine = Routine(label = "夜间护眼", windowHint = "22:00-02:00", confidence = 0.85)

            memory.applyDreamResult(
                upserts = listOf(fact1, factDup),
                pruneIds = emptySet(),
                record = DreamRecord(mode = "CLOUD", summary = "整理完成"),
                upsertRoutines = listOf(routine)
            )
            assertEquals(1, memory.profile.value.facts.size)
            assertEquals(0.9, memory.profile.value.facts.first().confidence, 0.001)
            assertEquals(0, memory.profile.value.pendingTurnsCount)
            assertTrue(memory.promptContext().contains("喜欢深夜写代码"))

            memory.removeFact("f1")
            assertTrue(memory.profile.value.facts.isEmpty())

            memory.clearAllMemory()
            assertTrue(memory.promptContext().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun memoryDreamer_localDreamUsesCleanChineseLabels() = runBlocking {
        val dir = Files.createTempDirectory("sunaro_dreamer_test").toFile()
        try {
            val store = JsonStore(dir)
            val memory = MemoryStore(store)
            val sessions = SessionRepository(store)
            val meta = sessions.ensureActiveSession(SessionScope.MAIN, "你好")
            sessions.saveLines(
                meta.id,
                SessionScope.MAIN,
                listOf(ChatLine(role = ChatRole.USER, text = "我喜欢在晚上听轻音乐"))
            )
            val bus = SignalBus()
            val offlineCloud = object : io.sunaro.app.core.brain.BrainProvider {
                override val mode = io.sunaro.app.core.brain.BrainMode.CLOUD
                override fun isReady(): Boolean = false
                override fun stream(request: io.sunaro.app.core.brain.BrainRequest) =
                    kotlinx.coroutines.flow.emptyFlow<io.sunaro.app.core.brain.BrainChunk>()
            }
            val dreamer = MemoryDreamer(
                memory = memory,
                sessions = sessions,
                habitLog = HabitLogStore(store, bus),
                router = BrainRouter(offlineCloud, MimicBrain()),
                bus = bus
            )
            val res = dreamer.dream(trigger = "periodic")
            assertTrue(res.isSuccess)
            val record = res.getOrNull()!!
            assertTrue(record.summary.contains("定时"))
            assertFalse(record.summary.contains("periodic"))
            assertTrue(memory.profile.value.facts.any { it.summary.startsWith("对话 ·") })
            sessions.saveLines(meta.id, SessionScope.MAIN, listOf(
                ChatLine(role = ChatRole.USER, text = "我喜欢在晚上听轻音乐"),
                ChatLine(role = ChatRole.USER, text = "我不再喜欢在晚上听轻音乐"),
                ChatLine(role = ChatRole.USER, text = "你喜欢什么？")
            ))
            assertTrue(dreamer.dream().isSuccess)
            assertEquals("对话 · 我不喜欢在晚上听轻音乐", memory.profile.value.facts.single().summary)
        } finally {
            dir.deleteRecursively()
        }
    }
}
