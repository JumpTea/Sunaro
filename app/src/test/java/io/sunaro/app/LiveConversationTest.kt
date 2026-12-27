// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.AccessOptions
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.session.*
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

class LiveConversationTest : BrainProvider {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val requests = mutableListOf<BrainRequest>()
    override val mode = BrainMode.CLOUD
    override fun isReady() = true
    override fun stream(request: BrainRequest) = flow {
        requests.add(request)
        emit(BrainChunk.Token("fixture-answer"))
        emit(BrainChunk.Done)
    }

    private var access = AccessOptions()
    private val store by lazy { JsonStore(temp.root) }
    private val memory by lazy { MemoryStore(store) { access } }
    private val repo by lazy { SessionRepository(store) }
    private val router = BrainRouter(this, MimicBrain())
    private val chat by lazy {
        ConversationEngine(router, SignalBus(), memory, repo, SessionTitleGenerator(router, repo), scope)
    }
    @Test fun attachmentBelongsToItsSessionAndNeverDispatchesOrReplays() = runBlocking {
        val id = chat.activeSessionId.value
        val release = CompletableDeferred<Unit>()
        val result = CompletableDeferred<String>()
        val before = memory.recentWorkingTurns()
        assertFalse(chat.sendAttachment("other", HomePersona.DEFAULT, "错位", {}) { error("unexpected") })
        assertFalse(chat.sendAttachment(id, HomePersona.WHALE, "错位", {}) { error("unexpected") })
        assertTrue(chat.sendAttachment(id, HomePersona.DEFAULT, "附件问题", { release.complete(Unit) }) { result.await() })
        assertFalse(chat.sendAttachment(id, HomePersona.DEFAULT, "重复", {}) { error("unexpected") })
        result.complete("分析结果")
        withTimeout(5000) { release.await() }
        assertEquals("分析结果", chat.lines.value.last().text)
        assertFalse(chat.busy.value)
        assertTrue(requests.isEmpty())
        assertEquals(before, memory.recentWorkingTurns())
        chat.sendAndAwaitReply("普通会话")
        assertFalse(requests.last().turns.any { "分析结果" in it.content || "附件问题" in it.content })
    }

    @Test fun attachmentStopReleasesCaptureAndRejectsLateAnswer() = runBlocking {
        val id = chat.activeSessionId.value
        val release = CompletableDeferred<Unit>()
        assertTrue(chat.sendAttachment(id, HomePersona.DEFAULT, "停止", { release.complete(Unit) }) {
            awaitCancellation()
        })
        chat.stop()
        withTimeout(5000) { release.await() }
        assertFalse(chat.busy.value)
        assertFalse(chat.lines.value.any { it.thinking })
    }

    @Test fun temporaryAttachmentIsNotPersisted() = runBlocking {
        chat.toggleTemporary()
        val id = chat.activeSessionId.value
        val release = CompletableDeferred<Unit>()
        assertTrue(chat.sendAttachment(id, HomePersona.DEFAULT, "临时附件", { release.complete(Unit) }) { "临时分析" })
        withTimeout(5000) { release.await() }
        chat.toggleTemporary()
        assertNull(repo.getMeta(id))
        assertFalse(temp.root.listFiles()!!.any { "临时分析" in it.readText() || "临时附件" in it.readText() })
    }

    @After fun close() { scope.cancel() }

    @Test fun privateWindowJoinsVoiceAndVisionButNeverTouchesNormalHistoryOrDreaming() = runBlocking {
        val normal = chat.activeSessionId.value
        memory.editFact(null, "我喜欢蓝色")
        chat.sendAndAwaitReply("普通会话")
        val before = repo.loadLines(normal)
        val working = memory.recentWorkingTurns()
        chat.toggleTemporary()
        val privateId = chat.activeSessionId.value
        assertTrue(privateId.isTemporaryChat)
        assertEquals(normal, repo.activeSessionId(SessionScope.MAIN))
        requests.clear()
        chat.sendAndAwaitReply("仅本次-语音") {}
        val context = chat.liveContext(privateId, "蓝色")
        assertTrue("仅本次-语音" in context)
        assertFalse("普通会话" in context || "我喜欢蓝色" in context)
        chat.beginVisualQuestion(privateId, "仅本次-图像")!!.invoke("仅本次-回答")
        chat.sendAndAwaitReply("再说一次")
        assertTrue(requests.all { it.purpose == BrainPurpose.CHAT })
        assertTrue(requests.last().turns.any { "仅本次-回答" in it.content })
        assertFalse(requests.any { request -> request.turns.any { "我喜欢蓝色" in it.content } })
        chat.toggleTemporary()
        assertEquals(normal, chat.activeSessionId.value)
        assertEquals(before, chat.lines.value)
        assertEquals(working, memory.recentWorkingTurns())
        assertNull(repo.getMeta(privateId))
        assertFalse(temp.root.listFiles()!!.any { "仅本次" in it.readText() })
        assertTrue(repo.recentSnippetsAcrossScopes().none { "仅本次" in it.text })
    }

    @Test fun visualReferenceUsesRelevantPreferencesOnlyAndLateRepliesAreIsolated() = runBlocking {
        memory.editFact(null, "我喜欢蓝色")
        memory.editFact(null, "周三开会")
        val original = chat.activeSessionId.value
        chat.sendAndAwaitReply("我之前在做手工") {}
        val prompt = chat.liveContext(original, "蓝色怎么样")
        assertTrue("手工" in prompt && "我喜欢蓝色" in prompt && "开会" !in prompt)
        access = access.copy(useMemory = false)
        assertFalse(chat.liveContext(original, "蓝色怎么样").contains("我喜欢蓝色"))
        access = AccessOptions()
        val user = "这个房间怎么这么暗"
        val reply = checkNotNull(chat.beginVisualQuestion(original, user))
        reply("照片是逆光拍摄")
        reply("重复的迟到回答")
        withTimeout(5000) {
            while (memory.recentWorkingTurns().lastOrNull()?.userText != user) delay(5)
        }
        assertTrue(memory.recentWorkingTurns().last().assistantText.isEmpty())
        assertFalse("preference.soft_light" in memory.profile.value.traits)
        assertEquals(1, chat.lines.value.count { it.text == "照片是逆光拍摄" })
        chat.sendAndAwaitReply("怎么解决")
        assertTrue(requests.last { it.purpose == BrainPurpose.CHAT }.turns.any { "逆光" in it.content })
        val late = chat.beginVisualQuestion(original, "另一个问题")!!
        chat.newSession()
        late("不应出现")
        assertEquals("", chat.liveContext(original, "蓝色"))
        assertTrue(chat.lines.value.none { "不应出现" in it.text })
        assertTrue(repo.loadLines(original).none { "不应出现" in it.text })
    }
}
