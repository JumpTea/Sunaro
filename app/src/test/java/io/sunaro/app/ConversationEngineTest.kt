// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.authorName
import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainProvider
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.ConversationEngine
import io.sunaro.app.core.brain.LiveContextBuilder
import io.sunaro.app.core.brain.MimicBrain
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.digest.InfoBuffer
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.session.SessionTitleGenerator
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ConversationEngineTest {

    @Test
    fun sendAndAwaitReply_sendsUserMessageExactlyOnce() = runBlocking {
        val dir = Files.createTempDirectory("sunaro_conv_test").toFile()
        try {
            val capturedRequests = mutableListOf<BrainRequest>()
            val fakeCloud = object : BrainProvider {
                override val mode: BrainMode = BrainMode.CLOUD
                override fun isReady(): Boolean = true
                override fun stream(request: BrainRequest): Flow<BrainChunk> = flow {
                    capturedRequests += request
                    if (request.purpose == io.sunaro.app.core.brain.BrainPurpose.CHAT && capturedRequests.size == 1) {
                        emit(BrainChunk.Token("<mood:con"))
                        emit(BrainChunk.Token("cerned>"))
                    }
                    emit(BrainChunk.Token("明白了"))
                    emit(BrainChunk.Done)
                }
            }
            val store = JsonStore(dir)
            val bus = SignalBus()
            val router = BrainRouter(cloud = fakeCloud, mimic = MimicBrain())
            val sessions = SessionRepository(store)
            val memory = MemoryStore(store)
            val titleGen = SessionTitleGenerator(router, sessions)
            val engine = ConversationEngine(
                router = router,
                bus = bus,
                memory = memory,
                sessions = sessions,
                titleGenerator = titleGen,
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            )

            val reply = engine.sendAndAwaitReply("你好 Sunaro")
            assertEquals("明白了", reply)
            val firstReply = engine.lines.value.last()
            assertEquals("AI", firstReply.authorName)
            assertEquals(io.sunaro.app.core.brain.Mood.CONCERNED, engine.mood.value)
            val chatRequests = capturedRequests.filter { it.purpose == io.sunaro.app.core.brain.BrainPurpose.CHAT }
            assertEquals(1, chatRequests.size)
            val userTurns = chatRequests.first().turns.filter { it.role == ChatRole.USER }
            assertEquals(1, userTurns.size)
            assertEquals("你好 Sunaro", userTurns.first().content)
            engine.sendAndAwaitReply("你叫什么？")
            val next = capturedRequests.last { it.purpose == io.sunaro.app.core.brain.BrainPurpose.CHAT }
            assertEquals(io.sunaro.app.core.brain.Mood.CALM, engine.mood.value)
            assertTrue("Solano" !in next.turns.first().content)
            assertTrue("【伙伴名】" !in next.turns.first().content)
            assertTrue(next.turns.any { it.content == "你好 Sunaro" })
            assertEquals("AI", engine.lines.value.last().authorName)
            assertTrue(next.turns.none { "小满" in it.content })
            assertTrue(next.turns.any { it.content == "明白了" })
            engine.sendAndAwaitReply("你认识 Refolo 吗？")
            assertEquals("AI", engine.lines.value.last().authorName)
            assertEquals("AI", firstReply.authorName)
            assertEquals("AI", sessions.loadLines(engine.activeSessionId.value).last().authorName)
            assertTrue(engine.lines.value.last().tags.keys.none { it in setOf("ring", "spirit", "visit") })
            engine.sendAndAwaitReply("继续")
            assertEquals("AI", engine.lines.value.last().authorName)
            val resumed = capturedRequests.last { it.purpose == io.sunaro.app.core.brain.BrainPurpose.CHAT }
            assertTrue(resumed.turns.any { it.content == "你认识 Refolo 吗？" })
            assertTrue(resumed.turns.none { "阿星" in it.content })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun liveContextBuilder_injectsMatchingQqNotificationsIntoSystemPrompt() = runBlocking {
        val dir = Files.createTempDirectory("sunaro_live_ctx_test").toFile()
        try {
            val capturedRequests = mutableListOf<BrainRequest>()
            val fakeCloud = object : BrainProvider {
                override val mode: BrainMode = BrainMode.CLOUD
                override fun isReady(): Boolean = true
                override fun stream(request: BrainRequest): Flow<BrainChunk> = flow {
                    capturedRequests += request
                    emit(BrainChunk.Token("QQ 有 1 条来自林夕的消息。"))
                    emit(BrainChunk.Done)
                }
            }
            val store = JsonStore(dir)
            val bus = SignalBus()
            val infoBuffer = InfoBuffer(store)
            infoBuffer.add(
                InfoItem(
                    id = "qq_1",
                    kind = InfoSourceKind.NOTIFICATION,
                    sourcePkg = "com.tencent.mobileqq",
                    sourceLabel = "QQ",
                    title = "林夕",
                    body = "考完试记得去吃饭",
                    timestamp = System.currentTimeMillis() - 120_000L
                )
            )
            val liveCtx = LiveContextBuilder(
                infoBuffer = infoBuffer,
                isNotificationAccessEnabled = { true }
            )
            val router = BrainRouter(cloud = fakeCloud, mimic = MimicBrain())
            val sessions = SessionRepository(store)
            val meta = sessions.ensureActiveSession(SessionScope.MAIN, "旧消息<mood:warm>")
            val engine = ConversationEngine(
                router = router,
                bus = bus,
                memory = MemoryStore(store),
                sessions = sessions,
                titleGenerator = SessionTitleGenerator(router, sessions),
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                liveContextBuilder = liveCtx
            )

            // Verify persisted <mood:warm> was sanitized on load
            assertEquals("旧消息", engine.lines.value.first().text)

            engine.sendAndAwaitReply("帮我总结一下qq都有什么消息")
            val chatReq = capturedRequests.first { it.purpose == io.sunaro.app.core.brain.BrainPurpose.CHAT }
            val sysPrompt = chatReq.turns.first { it.role == ChatRole.SYSTEM }.content
            org.junit.Assert.assertTrue(sysPrompt.contains("通知读取权限：已开启"))
            org.junit.Assert.assertTrue(sysPrompt.contains("林夕: 考完试记得去吃饭"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun scopedConversationEngine_tagsErrorTurnsAndSkipsMemoryObservation() = runBlocking {
        val dir = Files.createTempDirectory("sunaro_scoped_err_test").toFile()
        try {
            val failingCloud = object : BrainProvider {
                override val mode: BrainMode = BrainMode.CLOUD
                override fun isReady(): Boolean = true
                override fun stream(request: BrainRequest): Flow<BrainChunk> = flow {
                    emit(BrainChunk.Error("HTTP 502"))
                }
            }
            val store = JsonStore(dir)
            val router = BrainRouter(cloud = failingCloud, mimic = MimicBrain())
            val memory = MemoryStore(store)
            val sessions = SessionRepository(store)
            val engine = io.sunaro.app.core.session.ScopedConversationEngine(
                scope = SessionScope.NOTEBOOK,
                defaultGreeting = "你好",
                systemPrompt = "sys",
                purpose = io.sunaro.app.core.brain.BrainPurpose.NOTEBOOK_ASSIST,
                router = router,
                memory = memory,
                sessions = sessions,
                titleGenerator = SessionTitleGenerator(router, sessions),
                coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            )
            var callbackInvoked = false
            engine.send("帮我润色") { _, _ ->
                callbackInvoked = true
                null
            }
            val lastLine = engine.lines.value.last()
            assertEquals("1", lastLine.tags["error"])
            org.junit.Assert.assertFalse(callbackInvoked)
            assertEquals(0, memory.profile.value.pendingTurnsCount)
        } finally {
            dir.deleteRecursively()
        }
    }
}
