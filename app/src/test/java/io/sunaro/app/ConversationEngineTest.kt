// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.authorName
import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainProvider
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.WindSpirit
import io.sunaro.app.core.brain.SpiritHistory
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
            var name = "小满"
            val capturedRequests = mutableListOf<BrainRequest>()
            val fakeCloud = object : BrainProvider {
                override val mode: BrainMode = BrainMode.CLOUD
                override fun isReady(): Boolean = true
                override fun stream(request: BrainRequest): Flow<BrainChunk> = flow {
                    capturedRequests += request
                    if (request.avatar == WindSpirit.SOLANO) {
                        emit(BrainChunk.Token("<mood:con"))
                        emit(BrainChunk.Token("cerned>"))
                    }
                    emit(BrainChunk.Token("我是【伙伴名】"))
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
                currentName = { name },
                guestGreeting = { "来访测试" },
                spiritHistory = SpiritHistory(store),
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            )

            engine.currentAvatar = { WindSpirit.SOLANO }
            val reply = engine.sendAndAwaitReply("你好 Sunaro")
            assertEquals("我是小满", reply)
            val firstReply = engine.lines.value.last()
            assertEquals("小满", firstReply.authorName)
            assertEquals(io.sunaro.app.core.brain.Mood.CONCERNED, engine.mood.value)
            val chatRequests = capturedRequests.filter { it.purpose == io.sunaro.app.core.brain.BrainPurpose.CHAT }
            assertEquals(1, chatRequests.size)
            val userTurns = chatRequests.first().turns.filter { it.role == ChatRole.USER }
            assertEquals(1, userTurns.size)
            assertEquals("你好 Sunaro", userTurns.first().content)
            assertEquals(WindSpirit.SOLANO, chatRequests.single().avatar)
            engine.currentAvatar = { WindSpirit.REFOLO }
            engine.sendAndAwaitReply("你叫什么？")
            val next = capturedRequests.last { it.purpose == io.sunaro.app.core.brain.BrainPurpose.CHAT }
            assertEquals(WindSpirit.REFOLO, next.avatar)
            assertEquals(io.sunaro.app.core.brain.Mood.CALM, engine.mood.value)
            assertTrue(next.turns.first().content.startsWith(WindSpirit.REFOLO.introduction))
            assertTrue(next.turns.any { it.content == "你好 Sunaro" })
            assertEquals("小满", engine.lines.value.last().authorName)
            assertTrue(next.turns.none { "小满" in it.content })
            assertTrue(next.turns.any { it.content == "我是【伙伴名】" })
            name = "阿星"
            assertEquals("REFOLO", engine.lines.value.last().tags["spirit"])
            for (ring in io.sunaro.app.core.brain.Ring.entries) {
                engine.currentAvatar = { ring }
                engine.sendAndAwaitReply("你是谁")
                val request = capturedRequests.last { it.purpose == io.sunaro.app.core.brain.BrainPurpose.CHAT }
                assertEquals("阿星", engine.lines.value.last().authorName)
                assertEquals("小满", firstReply.authorName)
                assertEquals(ring, request.avatar)
                assertTrue(request.turns.first().content.startsWith(ring.introduction))
                assertEquals(ring.name, engine.lines.value.last().tags["ring"])
                assertEquals(null, engine.lines.value.last().tags["spirit"])
            }
            val before = capturedRequests.size
            assertEquals("来访测试", engine.sendAndAwaitReply("你认识 Refolo 吗？"))
            assertEquals("Refolo", engine.lines.value.last().authorName)
            assertEquals("Refolo", sessions.loadLines(engine.activeSessionId.value).last().authorName)
            assertEquals(before, capturedRequests.size)
            name = ""
            engine.sendAndAwaitReply("继续")
            assertEquals("Solano", engine.lines.value.last().authorName)
            val resumed = capturedRequests.last { it.purpose == io.sunaro.app.core.brain.BrainPurpose.CHAT }
            assertTrue(resumed.turns.none { it.content == "来访测试" || it.content == "你认识 Refolo 吗？" })
            val restored = SpiritHistory(store).growth.value
            assertEquals(1L, restored.solano.turns)
            assertEquals(1L, restored.refolo.turns)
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
                bus = bus,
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
