// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.AccessOptions
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.*
import io.sunaro.app.core.session.*
import io.sunaro.app.core.store.JsonStore
import java.nio.file.Files
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DreamPipelineTest {
    private class Fixture(store: JsonStore) {
        var access = AccessOptions(sharedPages = setOf("MAIN"), cloudDream = true)
        val sessions = SessionRepository(store)
        val memory = MemoryStore(store) { access }
        val requests = mutableListOf<String>()
        var during: () -> Unit = {}
        var failed = false
        var answer = """{"summary":"更新","upsertFacts":[{"summary":"偏好短句"}]}"""
        private val cloud = object : BrainProvider {
            override val mode = BrainMode.CLOUD
            override fun isReady() = true
            override fun stream(request: BrainRequest) = flow {
                assertEquals(BrainPurpose.MEMORY_DREAM, request.purpose)
                requests += request.turns.last().content
                during()
                emit(BrainChunk.Token(answer))
                if (failed) emit(BrainChunk.Error("中断"))
                emit(BrainChunk.Done)
            }
        }
        private val bus = SignalBus()
        val habits = HabitLogStore(store, bus)
        val dreamer = MemoryDreamer(memory, sessions, habits,
            BrainRouter(cloud, MimicBrain()), bus) { access }

        fun seed(text: String = "我喜欢短句", scope: SessionScope = SessionScope.MAIN) {
            val id = sessions.ensureActiveSession(scope, "测试").id
            sessions.saveLines(id, scope, listOf(
                ChatLine(role = ChatRole.USER, text = text),
                ChatLine(role = ChatRole.ASSISTANT, text = "助手猜测"),
                ChatLine(role = ChatRole.USER, text = "本机限定", tags = mapOf("localOnly" to "true"))
            ))
        }
    }

    private fun scenario(block: suspend Fixture.() -> Unit) {
        val dir = Files.createTempDirectory("dream_test").toFile()
        try { runBlocking { Fixture(JsonStore(dir)).block() } } finally { dir.deleteRecursively() }
    }

    @Test fun sendsOnlySharedUserTurnsAndSkipsUnchangedWork() = scenario {
        seed()
        seed("相册独有", SessionScope.GALLERY)
        assertEquals("CLOUD", dreamer.dream("periodic").getOrThrow().mode)
        val sent = requests.single()
        assertTrue(sent.contains("我喜欢短句"))
        listOf("助手猜测","相册独有","本机限定").forEach { assertFalse(sent.contains(it)) }
        val version = memory.profile.value.version
        repeat(24) { assertEquals("SKIPPED", dreamer.dream("periodic").getOrThrow().mode) }
        assertEquals(version, memory.profile.value.version)
        assertEquals(1, requests.size)
        assertEquals("偏好短句", memory.profile.value.facts.single().summary)
    }

    @Test fun revocationStopsBothCloudCommitAndFallback() = scenario {
        seed()
        during = { access = access.copy(cloudDream = false) }
        assertTrue(dreamer.dream().isFailure)
        assertTrue(memory.profile.value.dreamLog.isEmpty())
        assertEquals("LOCAL", dreamer.dream().getOrThrow().mode)
        assertEquals(1, requests.size)
    }

    @Test fun restrictedPagesCannotRebuildMixedRoutinesFromUnscopedEvents() = scenario {
        seed()
        repeat(3) { habits.record(HabitKind.MANUAL_CONTROL, "sample", "混合时段样本") }
        val prior = LongTermFact("n", "偏好", "笔记样本", sourceScope = "NOTEBOOK")
        memory.applyDreamResult(listOf(prior), emptySet(), DreamRecord(mode = "LOCAL", summary = "test"))
        assertEquals("CLOUD", dreamer.dream().getOrThrow().mode)
        assertFalse(requests.single().contains("混合时段样本"))
        assertFalse(requests.single().contains("笔记样本"))
        access = access.copy(cloudDream = false)
        assertEquals("LOCAL", dreamer.dream().getOrThrow().mode)
        assertTrue(memory.profile.value.routines.isEmpty())
        assertTrue(prior in memory.profile.value.facts)
        access = AccessOptions(cloudDream = true)
        assertEquals("CLOUD", dreamer.dream().getOrThrow().mode)
        assertTrue(requests.last().contains("混合时段样本"))
        assertTrue(requests.last().contains("笔记样本"))
    }

    @Test fun editingDuringConsolidationRejectsOldResultAndPreservesManualCorrection() = scenario {
        seed()
        assertTrue(memory.editFact(null, "偏好短句"))
        val id = memory.profile.value.facts.single().id
        during = { assertTrue(memory.editFact(id, "偏好完整解释")) }
        assertTrue(dreamer.dream().isFailure)
        assertEquals("偏好完整解释", memory.profile.value.facts.single().summary)
        assertTrue(memory.profile.value.dreamLog.isEmpty())
        assertEquals("LOCAL", dreamer.dream().getOrThrow().mode)
        assertEquals(1, requests.size)
        assertEquals("偏好完整解释", memory.profile.value.facts.single().summary)
    }

    @Test fun finalPermissionCheckRejectsAnOtherwiseCurrentResult() = scenario {
        val before = memory.profile.value
        val record = DreamRecord(mode = "LOCAL", summary = "过期结果")
        assertNull(memory.applyDreamResult(emptyList(), emptySet(), record,
            expectedVersion = before.version, stillCurrent = { false }))
        assertEquals(before, memory.profile.value)
    }

    @Test fun newerTurnsSurviveLateResult() = scenario {
        seed()
        during = { memory.observe("我改变主意了", "好的", "calm") }
        assertTrue(dreamer.dream().isFailure)
        assertEquals(1, memory.profile.value.pendingTurnsCount)
        assertTrue(memory.profile.value.facts.isEmpty())
    }

    @Test fun rejectsInterruptedStreamEvenWithParsableJson() = scenario {
        seed()
        failed = true
        val result = dreamer.dream().getOrThrow()
        assertEquals("LOCAL", result.mode)
        assertTrue(result.summary.contains("云端未完成"))
        assertEquals("对话 · 我喜欢短句", memory.profile.value.facts.single().summary)
    }

    @Test fun offlineConsolidationDistinguishesCorrectionsFromOneOffRequests() = scenario {
        access = access.copy(cloudDream = false)
        val id = sessions.ensureActiveSession(SessionScope.MAIN, "测试").id
        sessions.saveLines(id, SessionScope.MAIN, listOf(
            "我以前喜欢长篇解释。", "我现在更喜欢简短的回答，先给结论。", "这一次请把标题改成蓝色。", "我喜欢什么？"
        ).map { ChatLine(role = ChatRole.USER, text = it) })
        assertEquals("LOCAL", dreamer.dream().getOrThrow().mode)
        assertEquals("对话 · 我喜欢简短的回答", memory.profile.value.facts.single().summary)
        assertTrue(requests.isEmpty())
    }

    @Test fun latestUserMessageWinsEvenWhenAnOlderSessionHasNewerActivity() = scenario {
        access = access.copy(cloudDream = false, sharedPages = setOf("MAIN", "NOTEBOOK"))
        fun save(scope: SessionScope, vararg lines: ChatLine) {
            val id = sessions.ensureActiveSession(scope, "测试").id
            sessions.saveLines(id, scope, lines.toList())
        }
        save(SessionScope.NOTEBOOK,
            ChatLine(role = ChatRole.USER, text = "我喜欢红茶", createdAt = 100),
            ChatLine(role = ChatRole.ASSISTANT, text = "我喜欢果汁", createdAt = 500))
        assertEquals(1, dreamer.dream().getOrThrow().addedCount)
        save(SessionScope.MAIN,
            ChatLine(role = ChatRole.USER, text = "我不再喜欢红茶，我现在更喜欢绿茶。", createdAt = 200),
            ChatLine(role = ChatRole.USER, text = "我喜欢蓝色，但只限今天", createdAt = 210),
            ChatLine(role = ChatRole.USER, text = "请翻译，我喜欢咖啡", createdAt = 220))
        val record = dreamer.dream().getOrThrow()
        assertEquals(1, record.prunedCount)
        assertEquals(setOf("对话 · 我不喜欢红茶", "对话 · 我喜欢绿茶"),
            memory.profile.value.facts.map { it.summary }.toSet())
        assertEquals(0, dreamer.dream().getOrThrow().addedCount)
        assertTrue(requests.isEmpty())
    }

    @Test fun deletionDuringCloudRequestPreventsRecreationFromOldHistory() = scenario {
        seed()
        assertTrue(memory.editFact(null, "人工记忆"))
        during = { assertTrue(memory.removeFact(memory.profile.value.facts.single().id)) }
        assertTrue(dreamer.dream().isFailure)
        assertEquals("LOCAL", dreamer.dream().getOrThrow().mode)
        assertEquals(1, requests.size)
        assertTrue(memory.profile.value.facts.isEmpty())
    }

    @Test fun manualFactCannotBePrunedOrReportedAsPruned() = scenario {
        seed()
        memory.editFact(null, "人工记录")
        val id = memory.profile.value.facts.single().id
        answer = """{"summary":"清理","pruneIds":["$id","missing"]}"""
        assertEquals(0, dreamer.dream().getOrThrow().prunedCount)
        assertEquals(id, memory.profile.value.facts.single().id)
    }
}
