// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.profile.*
import io.sunaro.app.core.session.*
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator

class ProfileIsolationRegressionTest {
    @get:Rule val temp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private fun reopen() = JsonStore(temp.root, HistoryCipher { key })

    // Distinguish the user-entered name from a unique phrase only the simulated model produced.
    private val name = "檐下青柚"
    private val echo = "雾港纸鸢"
    private val repeated = "我喜欢$name 和$echo"
    private val homeFact = "书架放着铜色木马"
    private val whaleNote = "深海水母灯"
    private val nimNote = "回答先说结论，再举苔原松果的例子"

    private fun String.excludes(vararg values: String) {
        values.forEach { assertFalse("Unexpected marker $it", it in this) }
    }

    private val BrainRequest.prompt get() = turns.joinToString("\n") { it.content }
    private fun BrainRequest.onlyInSystem(marker: String) {
        assertEquals(ChatRole.SYSTEM, turns.first().role)
        assertTrue(marker in turns.first().content)
        assertEquals(1, prompt.split(marker).size - 1)
    }

    private inner class Fixture(val scope: CoroutineScope) : BrainProvider, MailDelivery {
        val store = reopen()
        val profile = UserProfileStore(store)
        val memory = MemoryStore(store)
        val whale = WhaleMemory(store)
        val cards = CharacterCards(store)
        val sessions = SessionRepository(store)
        val config = BrainConfig("https://offline.invalid", "fixture")
        var destination = requireNotNull(LetterTarget.api(config)).id
        val requests = CopyOnWriteArrayList<BrainRequest>()
        override val mode = BrainMode.CLOUD
        override fun isReady() = true
        override fun servesDeepSeek() = true
        override fun schedule(time: Long) = Unit
        override fun dismiss() = Unit
        override fun notifyUser() = Unit

        lateinit var respond: suspend FlowCollector<BrainChunk>.() -> Unit
        fun answer(text: String) {
            respond = { emit(BrainChunk.Token(text)); emit(BrainChunk.Done) }
        }
        override fun stream(request: BrainRequest) = flow<BrainChunk> {
            requests += request
            if (request.purpose == BrainPurpose.SESSION_TITLE) {
                emit(BrainChunk.Token("普通话题"))
                emit(BrainChunk.Done)
            } else respond()
        }

        val router = BrainRouter(this, MimicBrain())
        val accountEpoch = kotlinx.coroutines.flow.MutableStateFlow(Any())
        val home = ConversationEngine(router, SignalBus(), memory, sessions,
            SessionTitleGenerator(router, sessions), scope, cards = cards, whaleMemory = whale,
            isStreamingEnabled = { true }, profileStore = profile, accountEpoch = accountEpoch,
            profileDestination = { account -> if (account) LetterTarget.ACCOUNT else destination })
        val id get() = home.activeSessionId.value

        fun enable(preferred: String = name, policy: ProfileSharePolicy = ProfileSharePolicy()) {
            val result = profile.save(profile.current.copy(enabled = true, preferredName = preferred, sharePolicy = policy))
            assertTrue(result is ProfileSaveResult.Saved)
        }

        suspend fun ask(text: String, reply: String = "风平浪静"): BrainRequest {
            answer(reply)
            val before = requests.size
            assertEquals(reply, home.sendAndAwaitReply(text))
            // The engine completes the caller before its child title job finishes.
            scope.coroutineContext.job.children.toList().joinAll()
            return requests.drop(before).single { it.purpose == BrainPurpose.CHAT }.also {
                assertEquals(text, it.turns.last().content)
            }
        }

        suspend fun interrupt(afterDone: Boolean = false, change: () -> Unit) {
            val paused = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            respond = {
                emit(BrainChunk.Token(repeated))
                if (afterDone) emit(BrainChunk.Done)
                paused.complete(Unit)
                resume.await()
                if (!afterDone) {
                    emit(BrainChunk.Token("延迟尾句"))
                    emit(BrainChunk.Done)
                }
            }
            val pending = scope.async { home.sendAndAwaitReply("说说港口") }
            try {
                paused.await()
                requests.last().onlyInSystem(name)
                change()
            } finally {
                resume.complete(Unit)
            }
            assertNull(pending.await())
            assertFalse(home.busy.value)
            assertFalse(home.lines.value.any { it.streaming || it.thinking })
            home.lines.value.forEach { it.text.excludes(name, echo, "延迟尾句") }
            assertCleanHistory()
            assertTrue(memory.recentWorkingTurns().isEmpty())
        }

        fun assertCleanHistory() {
            val disk = SessionRepository(reopen())
            val meta = requireNotNull(disk.getMeta(id))
            meta.preview.excludes(name, echo, "延迟尾句")
            meta.title.excludes(name, echo, "延迟尾句")
            val lines = disk.loadLines(id)
            assertTrue(lines.any { it.text == "说说港口" })
            lines.forEach { it.text.excludes(name, echo, "延迟尾句") }
        }
    }

    private fun scenario(block: suspend Fixture.() -> Unit) = runBlocking {
        withTimeout(10_000) { Fixture(this).block() }
    }

    @Test fun homeEchoIsExcludedFromTitlesLearningIntentLiveContextAndLaterTurns() = scenario {
        enable()
        val ordinary = mutableListOf<String>()
        home.onOrdinaryText = { _, text, _ -> ordinary += text }
        ask("聊聊山风", repeated).onlyInSystem(name)
        assertTrue(requests.none { it.purpose == BrainPurpose.SESSION_TITLE })
        requireNotNull(sessions.getMeta(id)).title.excludes(name, echo)
        home.liveContext(id, "山风").excludes(name, echo)
        answer("CHAT")
        assertEquals(AgentTool.CHAT, home.interpretHome(id, "再聊一会")?.tool)
        requests.last().prompt.excludes(name, echo)
        val second = ask("后来呢")
        second.onlyInSystem(name)
        second.prompt.excludes(echo)
        assertTrue(profile.clear())
        ask("继续聊聊").prompt.excludes(name, echo)
        ordinary.forEach { it.excludes(name, echo) }
        memory.recentWorkingTurns().forEach { it.assistantText.excludes(name, echo) }
        memory.promptContext().excludes(name, echo)

        // Prove that the same provider, observer and history work for an ordinary conversation.
        home.newSession()
        ask("说说岛屿", "岸边白塔")
        assertTrue("说说岛屿" in ordinary)
        assertTrue("岸边白塔" in home.liveContext(id, "岛屿"))
        assertTrue(memory.recentWorkingTurns().any { it.assistantText == "岸边白塔" })
        val title = requests.single { it.purpose == BrainPurpose.SESSION_TITLE }
        assertTrue("岸边白塔" in title.prompt)
        title.prompt.excludes(name, echo)
    }

    @Test fun clearingThenReopeningAndEnablingAnotherProfileNeverRevivesOldReplies() = scenario {
        enable()
        ask("海边有哪些树", repeated).onlyInSystem(name)
        val savedId = id
        assertTrue(profile.clear())
        with(Fixture(scope)) {
            assertEquals(savedId, id)
            assertTrue(sessions.loadLines(id).any { it.text == "海边有哪些树" })
            assertTrue(profile.current.enabled)
            assertFalse(profile.current.hasContent())
            enable("冬日云雀")
            val next = ask("再举一个例子")
            next.onlyInSystem("冬日云雀")
            next.prompt.excludes(name, echo)
            home.liveContext(id, "海边").excludes(name, echo)
        }
    }

    @Test fun whaleAndHomeKeepTheirOwnNotesAndTemporaryChatGetsNeither() = scenario {
        assertTrue(memory.editFact(null, homeFact))
        assertTrue(whale.save("", whaleNote))
        enable(policy = ProfileSharePolicy(whale = true))
        val main = ask("谈谈书架", repeated)
        main.onlyInSystem(name)
        main.onlyInSystem(homeFact)
        main.prompt.excludes(whaleNote)
        assertTrue(home.selectPersona(HomePersona.WHALE) { true })
        val sea = ask("谈谈潮汐", repeated)
        assertTrue(sea.deepSeekOnly)
        sea.onlyInSystem(name)
        sea.onlyInSystem(whaleNote)
        sea.prompt.excludes(homeFact, echo, "谈谈书架")
        home.toggleTemporary()
        val temporary = id
        ask("临时海湾").prompt.excludes(name, echo, whaleNote, homeFact, "谈谈潮汐")
        home.toggleTemporary()
        assertNull(sessions.getMeta(temporary))
        enable(policy = ProfileSharePolicy(whale = false))
        val excluded = ask("继续说潮汐")
        excluded.onlyInSystem(whaleNote)
        excluded.prompt.excludes(name, echo, "临时海湾")
        assertTrue(home.selectPersona(HomePersona.DEFAULT) { true })
        val back = ask("回到书架")
        back.onlyInSystem(name)
        back.prompt.excludes(echo, whaleNote, "谈谈潮汐", "临时海湾")
        assertEquals(whaleNote, WhaleMemory(reopen()).text.value)
    }

    @Test fun cardPermissionDoesNotFollowOtherCardsOrAChangedReceiverOrNote() = scenario {
        val first = requireNotNull(cards.add(CardDraft("桐叶", "爱观察花草")))
        val other = requireNotNull(cards.add(CardDraft("雪松", "爱观察星空")))
        assertTrue(home.selectPersona(HomePersona.CARD, first.id) { true })
        enable()
        ask("讲讲树木").prompt.excludes(name)
        val granted = destination
        enable(policy = ProfileSharePolicy(characterCard = true).withEntity(
            ProfileSurface.CHARACTER_CARD, first.id, first.profileFingerprint(granted), included = true))
        ask("说说秋叶", repeated).onlyInSystem(name)
        assertTrue(home.selectPersona(HomePersona.CARD, other.id) { true })
        ask("说说星空").prompt.excludes(name, echo, "说说秋叶")
        assertTrue(home.selectPersona(HomePersona.CARD, first.id) { true })
        destination = requireNotNull(LetterTarget.api(config.copy(model = "other"))).id
        assertNotEquals(granted, destination)
        ask("继续说树叶").prompt.excludes(name, echo)
        destination = granted
        val generation = profile.current.generation
        assertTrue(cards.change(first, note = "偏好栗色落叶"))
        val edited = ask("再说一种树")
        assertEquals(generation, profile.current.generation)
        edited.onlyInSystem("偏好栗色落叶")
        edited.prompt.excludes(name, echo)
    }

    @Test fun editingCardDuringGenerationDiscardsTheOldReplyEvenWithoutAProfileEdit() = scenario {
        val card = requireNotNull(cards.add(CardDraft("山谷", "爱讲旅行故事")))
        assertTrue(home.selectPersona(HomePersona.CARD, card.id) { true })
        enable(policy = ProfileSharePolicy(characterCard = true).withEntity(
            ProfileSurface.CHARACTER_CARD, card.id, card.profileFingerprint(destination), included = true))
        interrupt { assertTrue(cards.change(card, note = "只说远山")) }
        ask("下一处景色").prompt.excludes(name, echo, "延迟尾句")
    }

    @Test fun clearingAndReauthorizingDuringAStreamCannotCommitTheOldGeneration() = scenario {
        enable()
        interrupt {
            assertTrue(profile.clear())
            enable("夏夜飞萤")
        }
        val next = ask("说说山路")
        next.onlyInSystem("夏夜飞萤")
        next.prompt.excludes(name, echo, "延迟尾句")
    }

    @Test fun revocationAndAccountReplacementCancelSilentProvidersEvenAfterDone() = scenario {
        for (afterDone in listOf(false, true)) {
            enable()
            val paused = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            respond = {
                emit(BrainChunk.Token(repeated))
                if (afterDone) emit(BrainChunk.Done)
                paused.complete(Unit)
                try { awaitCancellation() } finally { cancelled.complete(Unit) }
            }
            val pending = scope.async { home.sendAndAwaitReply("说说港口") }
            paused.await()
            if (afterDone) accountEpoch.value = Any() else assertTrue(profile.clear())
            cancelled.await()
            assertNull(pending.await())
            assertFalse(home.busy.value)
            assertFalse(home.lines.value.any { "profileGen" in it.tags })
            assertCleanHistory()
        }
    }

    @Test fun idleScreenDropsCompletedPrivateRepliesOnClear() = scenario {
        val live = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))
        try {
            with(Fixture(live)) {
                enable()
                home.start()
                answer(repeated)
                assertEquals(repeated, home.sendAndAwaitReply("说说港口"))
                assertTrue(home.lines.value.any { it.text == repeated })
                assertTrue(profile.clear())
                home.lines.first { lines -> lines.none { "profileGen" in it.tags } }
                assertCleanHistory()
            }
        } finally { live.cancel() }
    }

    @Test fun feedbackSaveAndStopCannotPersistAReplyBeforeItsFlowReturns() = scenario {
        val notice = ChatLine(role = ChatRole.ASSISTANT, text = "本地提示", kind = ChatLineKind.NOTICE)
        sessions.saveLines(id, SessionScope.MAIN, home.lines.value + notice)
        with(Fixture(scope)) {
            enable()
            interrupt(afterDone = true) {
                home.markNoticeFeedback(notice.id, "helpful")
                assertTrue(sessions.loadLines(id).any { it.id == notice.id && it.tags["feedback"] == "helpful" })
                assertCleanHistory()
                home.stop()
            }
            assertTrue(profile.clear())
            ask("聊点别的").prompt.excludes(name, echo)
        }
    }

    @Test fun failedVoiceTurnAndItsRetryNeverUseTextConsentOrReplayATextEcho() = scenario {
        enable()
        ask("谈谈晚霞", repeated).onlyInSystem(name)
        val question = "还有哪些颜色"
        respond = { emit(BrainChunk.Error("暂时不可用")) }
        home.sendAndAwaitReply(question, onPartial = {})
        val failed = home.lines.value.single { it.tags["retryPrompt"] == question }
        requests.last().prompt.excludes(name, echo)
        answer("还有橙色")
        home.retryLastTurn(failed.id, question, id)
        home.busy.first { !it }
        assertEquals("还有橙色", home.lines.value.last().text)
        requests.last().prompt.excludes(name, echo)
        val partials = mutableListOf<String>()
        answer("也有紫色")
        assertEquals("也有紫色", home.sendAndAwaitReply("再说一种", onPartial = { partials += it }))
        assertTrue(partials.isNotEmpty())
        requests.last().prompt.excludes(name, echo)
    }

    @Test fun nimVoiceWithAndWithoutCaptionsIntentAndMailCannotReusePersonalText() = scenario {
        val settings = CoreSettingsRepository(store)
        val now = 1_800_000_000_000L
        assertTrue(settings.update { it.copy(brain = config) })
        assertTrue(settings.update { it.copy(letters = LetterAccess().allowModel(destination, now)) })
        val grant = settings.current().letters
        val box = LetterBox(this, { "本机" }, { arrayOf("Nim") }, settings, store, router, sessions,
            scope, profile = memory.profile, profileBase = profile, clock = { now })
        val recipient = requireNotNull(ProjectRecipient.from(grant, box.target()))
        assertTrue(memory.editFact(null, homeFact))
        assertTrue(box.updateMemory(box.state.value.memory, grant) { it.copy(learning = true).store(nimNote, now) })
        val expected = box.state.value.memory
        enable()
        answer(repeated)
        assertTrue(box.continueChat("谈谈林间小路", recipient))
        box.busy.first { !it }
        val text = requests.single()
        text.onlyInSystem(name)
        assertTrue(nimNote in text.prompt)
        text.prompt.excludes(homeFact)
        assertEquals(repeated, box.personalReplies.value.single().text)

        answer("CHAT")
        assertEquals(AgentTool.CHAT, box.interpret("聊聊山路", recipient, "当前是 Nim")?.tool)
        answer("春游\n一起去看花吧")
        assertEquals("春游\n一起去看花吧", box.writeLetter("代拟春游邀请", null, recipient))
        answer("湖边有小径")
        assertEquals("湖边有小径", box.voiceAnswer("哪里适合散步", grant))
        val captions = mutableListOf<String>()
        answer("午后去比较好")
        assertEquals("午后去比较好", box.voiceAnswer("什么时候去", grant) { captions += it })
        assertTrue(captions.isNotEmpty())
        assertEquals(5, requests.size)
        requests.drop(1).forEach { it.prompt.excludes(name, echo, homeFact) }
        val saved = requireNotNull(reopen().read("letters", Mailbox.serializer()))
        assertEquals(expected, saved.memory)
        assertTrue(saved.messages.any { it.text == "湖边有小径" })
        saved.messages.forEach { it.text.excludes(name, echo) }
        assertNull(saved.pending)
    }
}
