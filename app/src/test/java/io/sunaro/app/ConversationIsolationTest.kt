// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.agent.AgentTaskKind
import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainProvider
import io.sunaro.app.core.brain.BrainPurpose
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.ConversationEngine
import io.sunaro.app.core.brain.MimicBrain
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionTitleGenerator
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.coroutines.CoroutineContext

class ConversationIsolationTest {
    @get:Rule val folder = TemporaryFolder()
    private val store by lazy { JsonStore(folder.root) }
    private val sessions by lazy { SessionRepository(store) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val bus = SignalBus()
    private val calls = mutableListOf<String>()
    private var fail = true
    private val provider = object : BrainProvider {
        override val mode = BrainMode.CLOUD
        override fun isReady() = true
        override fun stream(request: BrainRequest) = flow {
            if (request.purpose == BrainPurpose.CHAT) {
                calls.add(request.turns.last().content)
                if (fail) {
                    emit(BrainChunk.Error("offline"))
                    return@flow
                }
                emit(BrainChunk.Handoff(AgentTaskKind.CODE))
            }
            emit(BrainChunk.Token("answer"))
            emit(BrainChunk.Done)
        }
    }
    private val engine by lazy {
        val router = BrainRouter(provider, MimicBrain())
        ConversationEngine(router, bus, MemoryStore(store), sessions, SessionTitleGenerator(router, sessions), scope)
    }

    @After fun close() = scope.cancel()

    private suspend fun settle() = withTimeout(5000) {
        scope.coroutineContext[kotlinx.coroutines.Job]!!.children.toList().forEach { it.join() }
    }

    @Test fun staleRetryCannotSendInAnotherSessionOrAfterDeletion() = runBlocking {
        val original = engine.activeSessionId.value
        engine.send("alpha")
        settle()
        val failed = engine.lines.value.last()
        assertEquals("true", failed.tags["error"])
        engine.newSession()
        val before = engine.lines.value
        engine.retryLastTurn(failed.id, "alpha", original)
        settle()
        assertEquals(before, engine.lines.value)
        engine.deleteSession(original)
        engine.retryLastTurn(failed.id, "alpha", original)
        settle()
        assertEquals(listOf("alpha"), calls)
        assertTrue(sessions.loadLines(original).isEmpty())
    }

    @Test fun onlyTheMatchingFailedMessageCanBeRetriedOnce() = runBlocking {
        val original = engine.activeSessionId.value
        engine.send("alpha")
        settle()
        val before = engine.lines.value
        val failed = before.last()
        engine.retryLastTurn(failed.id, "alpha", "different session")
        settle()
        engine.retryLastTurn(before.first().id, "alpha", original)
        settle()
        engine.retryLastTurn(failed.id, "different", original)
        settle()
        assertEquals(before, engine.lines.value)
        fail = false
        engine.retryLastTurn(failed.id, "alpha", original)
        settle()
        engine.retryLastTurn(failed.id, "alpha", original)
        settle()
        assertEquals(listOf("alpha", "alpha"), calls)
        assertEquals(1, engine.lines.value.count { it.role == ChatRole.USER })
        assertFalse(engine.lines.value.any { it.tags["error"] == "true" })
        assertTrue(engine.lines.value.any { it.text == "answer" })
    }

    @Test fun switchingOnTheFinalMoodCannotAppendOldHandoffToNewSession() = runBlocking {
        fail = false
        val original = engine.activeSessionId.value
        // Deliver the switch synchronously at the same boundary every run, without a timing loop.
        val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            bus.stream(Topics.BRAIN_MOOD).first()
            engine.newSession()
        }
        engine.send("alpha")
        settle()
        assertTrue(observer.isCompleted)
        assertFalse(engine.lines.value.any { it.kind == ChatLineKind.HANDOFF || it.text == "answer" })
        assertTrue(sessions.loadLines(original).any { it.text == "alpha" })
    }

    @Test fun switchingAfterReplyPublicationCannotReplaceTheOriginalTranscript() = runBlocking {
        fail = false
        val original = engine.activeSessionId.value
        val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            engine.lines.first { list -> list.any { it.kind == ChatLineKind.HANDOFF } }
            engine.newSession()
        }
        engine.send("alpha")
        settle()
        assertTrue(observer.isCompleted)
        val saved = sessions.loadLines(original)
        assertTrue(saved.any { it.text == "alpha" })
        assertTrue(saved.any { it.text == "answer" })
        assertEquals("alpha", saved.single { it.kind == ChatLineKind.HANDOFF }.task?.prompt)
        assertFalse(engine.lines.value.any { it.text == "alpha" || it.text == "answer" })
    }

    @Test fun switchingDuringRetryPreservesTheQuestionAndNeverStartsANewRequest() = runBlocking {
        val original = engine.activeSessionId.value
        engine.send("alpha")
        settle()
        val failed = engine.lines.value.last()
        val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            engine.lines.first { list -> list.none { it.id == failed.id } }
            engine.newSession()
        }
        engine.retryLastTurn(failed.id, "alpha", original)
        settle()
        assertTrue(observer.isCompleted)
        assertEquals(1, sessions.loadLines(original).count { it.text == "alpha" })
        assertFalse(engine.lines.value.any { it.text == "alpha" })
        assertEquals(listOf("alpha"), calls)
        assertFalse(engine.busy.value)
    }

    @Test fun switchingBeforeDispatchReleasesTheWaitingCallerWithoutDelivery() = runBlocking {
        val queue = ArrayDeque<Runnable>()
        val queued = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { queue.addLast(block) }
        }
        val router = BrainRouter(provider, MimicBrain())
        val chat = ConversationEngine(
            router, bus, MemoryStore(store), sessions, SessionTitleGenerator(router, sessions),
            CoroutineScope(scope.coroutineContext + queued)
        )
        val reply = async(start = CoroutineStart.UNDISPATCHED) { chat.sendAndAwaitReply("queued") }
        assertTrue(chat.busy.value)
        chat.newSession()
        while (queue.isNotEmpty()) queue.removeFirst().run()
        assertEquals(null, withTimeout(3000) { reply.await() })
        assertFalse(chat.busy.value)
        assertFalse(chat.lines.value.any { it.text == "queued" })
        assertTrue(calls.isEmpty())
    }
}
