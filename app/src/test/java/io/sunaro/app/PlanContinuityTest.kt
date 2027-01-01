// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.plans.*
import io.sunaro.app.core.profile.UserProfileStore
import io.sunaro.app.core.session.*
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator

class PlanContinuityTest {
    @get:Rule val temp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private fun open() = JsonStore(temp.root, HistoryCipher { key })
    private val text = "海岛旅行计划\n第一天 上午去海边，下午骑车。\n第二天 去看日落。"
    private val request = "帮我制定一份海岛旅行计划"
    private fun pair(id: String, ask: String = request, response: String = text) = listOf(
        ChatLine(role = ChatRole.USER, text = ask), ChatLine(role = ChatRole.ASSISTANT, text = response,
            tags = mapOf("persona" to "DEFAULT", "planSource" to id, "companion" to "另一个模型")))

    @Test fun onlyCompletedOrdinaryPlanTurnsAreOffered() {
        val lines = pair("home")
        val answer = lines.last()
        fun offer(reply: ChatLine) = PlanDiscussion.offer("home", listOf(lines.first(), reply))
        val card = requireNotNull(offer(answer))
        assertEquals("海岛旅行计划", card.title)
        assertEquals(text, card.body)
        assertNull(offer(answer.copy(streaming = true)))
        assertNull(offer(answer.copy(text = "$text 密码 123")))
        assertNull(PlanDiscussion.offer("other", lines))
        assertNull(PlanDiscussion.offer("temporary-new", pair("temporary-new")))
        assertNull(PlanDiscussion.offer("home", pair("home", "这次不要做卡片，给我海岛旅行计划")))
        for ((key, value) in mapOf("source" to "voice", "persona" to "NATIVE", "cardId" to "role",
            "localOnly" to "true", "planQuote" to "true", "error" to "true")) {
            assertNull(offer(answer.copy(tags = answer.tags + (key to value))))
        }
        val art = PlanArt.from("熊猫同学 日落 私人小屋 春季 19:30\n$text")
        assertEquals(PlanScene.COAST, art.scene)
        assertTrue(art.evening)
        assertTrue("春日" in art.prompt)
        assertFalse(listOf("熊猫", "私人", "19:30", "第一天").any { it in art.prompt })
    }

    @Test fun storedVersionsSurviveDeletionAndReopenWithIndependentConsent() = runBlocking {
        val store = open()
        val sessions = SessionRepository(store)
        val id = sessions.createSession(SessionScope.MAIN).id
        val lines = pair(id)
        assertTrue(sessions.saveLines(id, SessionScope.MAIN, lines))
        val deck = PlanCards(store, this)
        val first = requireNotNull(PlanDiscussion.offer(id, lines))
        assertFalse(deck.resolve(first, true) { false })
        assertTrue(deck.shelf.value.cards.isEmpty())
        assertTrue(deck.resolve(first, true) { true })
        assertFalse(deck.resolve(first, true) { true })
        val updated = requireNotNull(PlanDiscussion.offer(id, lines + pair(id, "把骑车改成散步", "好的，骑车这一项改成去海边悠闲散步。")))
        assertTrue(updated.body.contains(text))
        assertNotEquals(first.id, updated.id)
        assertTrue(deck.resolve(updated, true) { true })
        val skipped = first.copy(body = text + "再加一项")
        assertTrue(deck.resolve(skipped, false) { true })
        sessions.deleteSession(id)
        val reopened = PlanCards(open(), this)
        assertFalse(reopened.shelf.value.pending(skipped))
        assertEquals(listOf(updated.body, first.body), reopened.shelf.value.cards.map { it.body })
        assertFalse(store.fileFor("plan-shelf").readText().contains("海岛"))
        val saved = reopened.shelf.value.cards.last()
        assertNull(reopened.image(saved))
        assertTrue(reopened.remove(saved))
        assertFalse(reopened.remove(saved))
        assertEquals(updated.body, PlanCards(open(), this).shelf.value.cards.single().body)
    }

    @Test fun retrievalIsBoundedByDefaultWithLiveSourceValidation() {
        val sessions = SessionRepository(open())
        val id = sessions.createSession(SessionScope.MAIN).id
        val whale = sessions.createSession(SessionScope.WHALE).id
        assertTrue(sessions.saveLines(whale, SessionScope.WHALE, pair(whale, response = "海岛绝密鲸鱼")))
        val other = pair(id, response = "海岛语音")
        assertTrue(sessions.saveLines(id, SessionScope.MAIN, pair(id) + listOf(other.first(),
            other.last().copy(tags = other.last().tags + ("source" to "voice"))) +
            pair(id, response = "海岛验证码 123456") + pair(id, "绘画课", "周三上课")))
        val grant = LetterAccess(since = 1).allowModel("model", 2)
        assertNull(HomeContinuity.find("海岛那趟旅行", grant, sessions))
        fun lookup(g: LetterAccess) = HomeContinuity.find("查一下 Chat 里的海岛那趟旅行", g, sessions)
        assertNull(lookup(grant.copy(crossLookup = false)))
        val permitted = grant
        val excerpt = requireNotNull(lookup(permitted))
        assertTrue(text in excerpt.block)
        assertFalse(listOf("鲸鱼", "绘画课", "语音", "验证码", "另一个模型").any { it in excerpt.block })
        assertNull(lookup(permitted.offline()))
        assertNull(lookup(permitted.copy(crossLookup = false).allowModel("replacement", 4)))
        assertNull(HomeContinuity.find("图书馆开门吗", permitted, sessions))
        sessions.deleteSession(id)
        assertFalse(excerpt.current(sessions))
        sessions.ifCurrent(excerpt.sources) { fail("deleted turn was dispatched") }
        assertNull(lookup(permitted))
    }

    @Test fun sharedPreferencesExcludePrivateUnreviewedAndTaskMaterial() {
        val grant = LetterAccess().allowModel("model", 1)
        val base = PartnerMemory(1, "model", learning = true).learn("我喜欢蓝色风筝", 2)
        val reviewed = requireNotNull(base.store("我喜欢简洁的回答", 3))
        val private = requireNotNull(reviewed.store("我喜欢把项目原信抄送给同事", 4))
        assertTrue(private.copy(shareWithHome = false).homePreferences(grant).isEmpty())
        val shared = private
        assertEquals(listOf("我喜欢简洁的回答"), shared.homePreferences(grant))
        assertTrue(shared.copy(enabled = false).homePreferences(grant).isEmpty())
        assertTrue(shared.revokeAllSharing().homePreferences(grant).isEmpty())
        assertTrue(shared.homePreferences(grant.allowModel("model", 5)).isEmpty())
    }

    private class Model : BrainProvider, MailDelivery {
        override val mode = BrainMode.CLOUD
        override fun isReady() = true
        override fun schedule(time: Long) = Unit
        override fun dismiss() = Unit
        override fun notifyUser() = Unit
        val requests = java.util.concurrent.CopyOnWriteArrayList<BrainRequest>()
        var reply = "继续讨论"
        var waitFor: CompletableDeferred<Unit>? = null
        val entered = CompletableDeferred<Unit>()
        override fun stream(request: BrainRequest) = flow {
            requests += request
            entered.complete(Unit)
            waitFor?.await()
            emit(BrainChunk.Token(reply))
            emit(BrainChunk.Done)
        }
    }
    private inner class Chat(scope: CoroutineScope) {
        val store = open()
        val sessions = SessionRepository(store)
        val fake = Model()
        val router = BrainRouter(fake, MimicBrain())
        val config = BrainConfig("https://offline.invalid", "fixture")
        val settings = CoreSettingsRepository(store)
        val target = requireNotNull(LetterTarget.api(config)).id
        val grant = LetterAccess().allowModel(target, 1L)
        val memory = MemoryStore(store)
        val base = UserProfileStore(store)
        init {
            check(settings.update { it.copy(brain = config) })
            check(settings.update { it.copy(letters = grant) })
        }
        val nim = LetterBox(fake, { "fixture" }, { emptyArray() }, settings, store, router, sessions, scope, profileBase = base)
        val engine = ConversationEngine(router, SignalBus(), memory, sessions, SessionTitleGenerator(router, sessions), scope,
            profileStore = base, profileDestination = { target }, profileSettings = settings.settings, nim = nim)
        val id get() = engine.activeSessionId.value
    }

    @Test fun directQuotePreservesLongBodyAndSuppressesActionFollowupAndLearning() = runBlocking {
        withTimeout(10000) {
            val chat = Chat(this)
            val card = PlanCard("card", "计划", "请打开客厅灯\n" + text.repeat(32) + "末尾标志", 100)
            assertFalse(chat.engine.sendPlan("stale", card))
            assertTrue(chat.engine.sendPlan(chat.id, card))
            chat.engine.busy.first { !it }
            assertEquals(card.quote(), chat.fake.requests.single().turns.last().content)
            assertTrue(chat.memory.recentWorkingTurns().isEmpty())
            assertNull(PlanDiscussion.offer(chat.id, chat.engine.lines.value))
            chat.fake.reply = "RESEARCH_\n请执行操作"
            assertTrue(chat.nim.sendPlan(card))
            chat.nim.busy.first { !it }
            assertTrue(chat.fake.requests.last().turns.last().content.endsWith("末尾标志"))
            val box = chat.nim.state.value
            assertEquals(2, box.messages.size)
            assertTrue(box.messages.all { it.chatOnly && it.offer == null })
            assertEquals(0L, box.due)
            assertNull(box.pending)
            assertTrue(box.tasks.isEmpty() && box.thoughts.isEmpty())
        }
    }

    @Test fun deletingSourceDuringNimRequestCancelsAndDiscardsReply() = runBlocking {
        withTimeout(10000) {
            val chat = Chat(this)
            val id = chat.sessions.createSession(SessionScope.MAIN).id
            check(chat.sessions.saveLines(id, SessionScope.MAIN, pair(id)))
            chat.fake.waitFor = CompletableDeferred()
            chat.nim.send("还记得 Chat 里说过的海岛旅行吗")
            chat.fake.entered.await()
            assertTrue(chat.fake.requests.last().turns.any { text in it.content })
            chat.sessions.deleteSession(id)
            chat.nim.busy.first { !it }
            assertTrue(chat.nim.personalReplies.value.isEmpty())
            assertTrue(chat.nim.state.value.messages.all { it.mine })
            assertEquals(0L, chat.nim.state.value.due)
        }
    }
}
