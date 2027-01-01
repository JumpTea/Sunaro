// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.PhoneAction
import io.sunaro.app.core.profile.*
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionTitleGenerator
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.vision.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneOffset
import javax.crypto.KeyGenerator

@OptIn(ExperimentalCoroutinesApi::class)
class Wave6VisionAndContinuityTest {
    @get:Rule val temp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private fun store() = JsonStore(temp.root, HistoryCipher { key })
    private class Model : BrainProvider, MailDelivery {
        val config = BrainConfig("https://vision.invalid", "fixture")
        val target = requireNotNull(VisionTarget.from(config))
        val requests = mutableListOf<BrainRequest>()
        var reply = "先插入蓝色的一端。"
        var wait = 0L
        var beforeSend: (ProfileDispatch?) -> Unit = {}
        var failure: String? = null
        override val mode = BrainMode.CLOUD
        override fun isReady() = true
        override fun visionTarget() = target
        override fun stream(request: BrainRequest) = flow {
            beforeSend(currentCoroutineContext()[ProfileDispatch])
            requests += request
            delay(wait)
            failure?.let { emit(BrainChunk.Error(it)); return@flow }
            reply.chunked(2).forEach { emit(BrainChunk.Token(it)) }
            emit(BrainChunk.Done)
        }
        override fun schedule(time: Long) = Unit
        override fun notifyUser() = Unit
        override fun dismiss() = Unit
    }

    @Test fun existingAccountGrantSurvivesHomeApiAndThinkingChangesAndGuardsBothChats() = runBlocking {
        withTimeout(10_000) {
            val store = store()
            val settings = CoreSettingsRepository(store)
            val model = Model()
            val grant = LetterAccess().allowModel(LetterTarget.ACCOUNT, 1L)
            assertTrue(settings.update { it.copy(letters = grant, brain = model.config) })
            assertTrue(settings.update { it.copy(brain = model.config.copy(model = "second"), preferHomeApi = true) })
            assertTrue(settings.update { it.copy(brain = it.brain.copy(reasoningEffort = ReasoningEffort.OFF)) })
            assertTrue(settings.update { it.copy(preferHomeApi = false) })
            assertEquals(grant, CoreSettingsRepository(store).current().letters)
            val router = BrainRouter(MimicBrain(), MimicBrain(), model, { settings.current().preferHomeApi })
            val sessions = SessionRepository(store)
            val base = UserProfileStore(store)
            val home = MemoryStore(store)
            val nim = LetterBox(model, { "fixture" }, { emptyArray() }, settings, store, router, sessions,
                this, home.profile, profileBase = base)
            val engine = ConversationEngine(router, SignalBus(), home, sessions, SessionTitleGenerator(router, sessions),
                this, profileStore = base, profileDestination = { LetterTarget.ACCOUNT },
                profileSettings = settings.settings, nim = nim)
            var guarded = 0
            model.beforeSend = { dispatch ->
                if (dispatch != null) {
                    assertNull(dispatch.submit("wrong") { fail("wrong destination") })
                    assertEquals(true, dispatch.submit(LetterTarget.ACCOUNT) { guarded++; true })
                }
            }
            for (populated in listOf(false, true)) {
                if (populated) assertTrue(base.save(base.current.copy(preferredName = "小树")) is ProfileSaveResult.Saved)
                engine.send("在吗")
                engine.busy.first { !it }
                assertEquals(model.reply, engine.lines.value.last().text)
                val recipient = requireNotNull(ProjectRecipient.from(grant, nim.target()))
                assertTrue(nim.continueChat("你好", recipient))
                nim.busy.first { !it }
                assertNull(nim.chatProblem.value)
                assertEquals(LetterTarget.ACCOUNT, model.requests.last().letterDestination)
                assertEquals(if (populated) 2 else 0, guarded)
            }
            assertEquals(4, model.requests.size)
            assertEquals(model.reply, nim.personalReplies.value.single().text)
            model.failure = uiString(R.string.ui_seek_rate_limit)
            nim.send("再试一次")
            nim.busy.first { !it }
            assertEquals(model.failure, nim.chatProblem.value)
            assertTrue(nim.state.value.messages.none { it.text == model.failure })
            model.failure = null
            nim.send("重新发送")
            nim.busy.first { !it }
            assertNull(nim.chatProblem.value)
            val rows = kotlinx.serialization.json.Json.parseToJsonElement(DeepSeekChat.messages(model.requests.last()))
                as kotlinx.serialization.json.JsonObject
            assertTrue("再试一次" !in rows.getValue("messages").toString()) // personal turns stay out of history
        }
    }

    @Test fun foregroundAccountStreamSurvivesThirtySecondsWithoutExtendingBackgroundTasks() = runTest {
        val model = Model().apply { wait = 35_000 }
        val grant = LetterAccess().allowModel(LetterTarget.ACCOUNT, 1L)
        val box = Mailbox(messages = listOf(Letter("你好", 2L, mine = true)))
        val requests = LetterRequests(BrainRouter(MimicBrain(), MimicBrain(), model),
            kotlinx.coroutines.flow.MutableStateFlow(box), { emptyArray() }, { 2L }, { grant },
            { LetterTarget(grant.destination, "account") }, { true })
        val result = requests.generate(grant, box, false, chatError = { fail(it) })
        assertEquals(model.reply, result?.lines?.single())
        assertNull(requests.complete(model.requests.single(), grant))
    }

    @Test fun unrelatedHomeAppendsKeepNimContextButEditsAndDeletionRevokeIt() {
        val sessions = SessionRepository(store())
        val id = sessions.createSession(SessionScope.MAIN).id
        val settings = CoreSettings(letters = LetterAccess().allowModel(LetterTarget.ACCOUNT, 1L))
        val ask = ChatLine(role = ChatRole.USER, text = "计划去海岛旅行")
        val reply = ChatLine(role = ChatRole.ASSISTANT, text = "海岛东部有一座灯塔", tags = mapOf("persona" to "DEFAULT"))
        fun lookup() = requireNotNull(CrossEntityLookup.fromHome("查一下 Chat 里聊过的海岛旅行", settings, PartnerMemory(), sessions) { emptyList() })
        assertTrue(sessions.saveLines(id, SessionScope.MAIN, listOf(ask, reply)))
        val excerpt = lookup()
        assertTrue(sessions.saveLines(id, SessionScope.MAIN, listOf(ask, reply, ChatLine(role = ChatRole.USER, text = "在吗"))))
        var submitted = false
        excerpt.ifCurrent(sessions) { submitted = true }
        assertTrue(submitted && excerpt.current(sessions))
        assertTrue(sessions.saveLines(id, SessionScope.MAIN, listOf(ask, reply.copy(text = "海岛西部有一片树林"))))
        assertFalse(excerpt.current(sessions))
        excerpt.ifCurrent(sessions) { fail("sent an edited source") }
        val replacement = lookup()
        sessions.deleteSession(id)
        assertFalse(replacement.current(sessions))
        replacement.ifCurrent(sessions) { fail("sent a deleted source") }
    }

    private class Lens : LiveSpeech, LiveFrameSource {
        val spoken = mutableListOf<String>()
        val heard = Channel<String>(Channel.UNLIMITED)
        var words: ((String) -> Unit)? = null
        var rgb = 0x111111
        override var inputActive = false
        var samples = 0
        override fun signature() = VisualSignature.sample { _, _ -> rgb }
        override suspend fun compress() = ImageAttachment(base64Data = "frame-${++samples}")
        override suspend fun listen(level: (Float) -> Unit) = heard.receive()
        override suspend fun listen(level: (Float) -> Unit, partial: (String) -> Unit): String {
            words = partial
            return listen(level)
        }
        override suspend fun speak(text: String, caption: (String) -> Unit, interrupt: () -> Unit) {
            spoken += text
            caption(text.take(3))
            delay(100)
            caption(text)
        }
        override fun close() = Unit
    }

    @Test fun directEntryRequiresOnlyUsableCameraAndAppropriateDestination() {
        val target = Model().target
        assertEquals(LiveEntry.PERMISSION, liveEntry(false, target, false))
        assertEquals(LiveEntry.MODEL, liveEntry(true, null, false))
        assertEquals(LiveEntry.MODEL, liveEntry(true, target, true))
        assertEquals(LiveEntry.START, liveEntry(true, target, false))
        assertNotEquals(true, CoreSettings().saveLiveMedia)
    }

    @Test fun standbyThenHandsFreeCoachingNeverFlashesAnEmptyOrSilentCaption() = runTest {
        val model = Model()
        val lens = Lens()
        val live = LiveVisionSession(backgroundScope, BrainRouter(model, MimicBrain()), model.target,
            lens, StandardTestDispatcher(testScheduler))
        fun frame(time: Long) {
            live.onFrame(lens, time)
            runCurrent()
        }
        repeat(16) { lens.rgb = lens.rgb xor 0xffffff; frame(it * 500L) }
        assertEquals(LivePhase.WATCHING, live.status.value.phase)
        assertEquals(0, lens.samples)
        assertTrue(model.requests.isEmpty())
        val partial = requireNotNull(lens.words)
        partial("怎么接")
        partial("")
        assertEquals("怎么接", live.status.value.transcript)
        lens.heard.trySend("怎么接这根线")
        runCurrent()
        assertEquals(LiveSpeaker.USER, live.status.value.speaker)
        frame(8000)
        assertEquals(LiveSpeaker.ASSISTANT, live.status.value.speaker)
        assertEquals(model.reply.take(3), live.status.value.transcript)
        advanceTimeBy(110)
        partial("late")
        val first = live.status.value
        assertEquals(LivePhase.SUPERVISING, first.phase)
        assertEquals(model.reply, first.transcript)
        lens.rgb += 2
        frame(9000)
        frame(10000)
        lens.rgb = 0xffffff
        frame(11000)
        frame(11500)
        assertEquals(1, model.requests.size)
        lens.inputActive = true
        frame(12000)
        assertEquals(1, model.requests.size)
        assertEquals(first, live.status.value)
        lens.inputActive = false
        var now = 12350L
        for (ignored in listOf("[SILENT]", "  ", "", "识别不到明确画面", "画面模糊", "No meaningful change.")) {
            model.reply = ignored
            model.wait = 200
            val before = model.requests.size
            frame(now)
            frame(now + 350)
            assertEquals(before + 1, model.requests.size)
            val prompt = model.requests.last().turns.last().content
            assertTrue("怎么接这根线" in prompt && "[SILENT]" in prompt && first.transcript in prompt)
            assertEquals(first, live.status.value)
            advanceTimeBy(210)
            assertEquals(first, live.status.value)
            assertEquals(1, lens.spoken.size)
            lens.rgb = lens.rgb xor 0xffffff
            now += 4500
        }
        model.wait = 0
        model.reply = "方向对了，按紧卡扣。"
        frame(now)
        frame(now + 350)
        advanceTimeBy(110)
        assertEquals(model.reply, lens.spoken.last())
        assertEquals(model.reply, live.status.value.transcript)
        assertTrue(live.ask("现在看开关"))
        assertEquals("现在看开关", live.status.value.transcript)
        assertEquals(LiveSpeaker.USER, live.status.value.speaker)
        frame(now + 400)
        advanceTimeBy(110)
        lens.rgb = lens.rgb xor 0xffffff
        model.wait = 5000
        frame(now + 5000)
        frame(now + 5350)
        val next = model.requests.last().turns.last().content
        assertTrue("现在看开关" in next && "接这根线" !in next)
        val count = model.requests.size
        live.toggleMute()
        advanceTimeBy(6000)
        assertEquals(LivePhase.WATCHING, live.status.value.phase)
        assertEquals(3, lens.spoken.size)
        lens.rgb = lens.rgb xor 0xffffff
        frame(now + 12000)
        frame(now + 12500)
        assertEquals(count, model.requests.size)
        live.close()
        frame(now + 13000)
        assertEquals(LivePhase.ENDED, live.status.value.phase)
        assertTrue(live.status.value.transcript.isEmpty())
    }

    @Test fun globalBasicsAndLocalReplyTagsAreIndependentAndCanBeForgotten() {
        val store = store()
        val profile = UserProfileStore(store)
        assertTrue(profile.current.enabled)
        val base = profile.current.copy(preferredName = "小树", language = ProfileLanguage.EN,
            schedulePreset = ProfileSchedulePreset.NIGHT_OWL, timeZoneId = "Asia/Shanghai")
        assertTrue(profile.save(base) is ProfileSaveResult.Saved)
        for (surface in ProfileSurface.entries) {
            val block = profile.snapshotFor(surface).block
            if (surface in setOf(ProfileSurface.HOME_DEFAULT, ProfileSurface.NIM)) {
                assertTrue("小树" in block && "Asia/Shanghai" in block && "English" in block)
            } else assertEquals("", block)
        }
        val behavior = BehaviorStore(store)
        assertTrue(behavior.state.value.replies.enabled)
        assertEquals(listOf(ReplyPreference.SHORT), behavior.state.value.replies.observe("I prefer short answers").learned)
        assertFalse(ReplyPreferences().enabled) // extra AI profiles keep their independent default
        assertTrue(behavior.update { it.copy(replies = it.replies.observe("以后用中文回答，先说结论")) })
        val prefs = BehaviorStore(store).state.value.replies
        assertEquals(listOf(ReplyPreference.CHINESE, ReplyPreference.CONCLUSION), prefs.learned)
        assertTrue(behavior.update { it.copy(replies = prefs.copy(learned = prefs.learned - ReplyPreference.CHINESE)) })
        assertEquals(listOf(ReplyPreference.CONCLUSION), BehaviorStore(store).state.value.replies.learned)
        assertTrue(behavior.update { it.copy(replies = ReplyPreferences(enabled = false)) })
        assertTrue(behavior.state.value.replies.observe("以后用中文回答").learned.isEmpty())
        assertTrue(profile.save(profile.current.copy(enabled = false)) is ProfileSaveResult.Saved)
        assertTrue(profile.snapshotFor(ProfileSurface.NIM).block.isEmpty())
    }

    @Test fun bothDirectionsAreRedactedDisplayOnlyAndRevokeTogether() = runBlocking {
        withTimeout(10000) {
            val store = store()
            val model = Model()
            val router = BrainRouter(model, MimicBrain())
            val settings = CoreSettingsRepository(store)
            val target = requireNotNull(LetterTarget.api(model.config)).id
            val grant = LetterAccess().allowModel(target, 1L)
            assertTrue(grant.crossLookup && !grant.watchesHome)
            val stopped = grant.copy(since = 1L, crossLookup = false)
            assertFalse(stopped.watchesHome)
            assertFalse(stopped.allows("main", 2L))
            assertTrue(settings.update { it.copy(brain = model.config) })
            assertTrue(settings.update { it.copy(letters = grant) })
            val home = MemoryStore(store)
            val sessions = SessionRepository(store)
            val base = UserProfileStore(store)
            val nim = LetterBox(model, { "fixture" }, { emptyArray() }, settings, store, router, sessions,
                this, home.profile, profileBase = base)
            val engine = ConversationEngine(router, SignalBus(), home, sessions, SessionTitleGenerator(router, sessions),
                this, profileStore = base, profileDestination = { target }, profileSettings = settings.settings, nim = nim)
            assertTrue(home.editFact(null, "骑车喜欢蓝色头盔"))
            assertTrue(nim.updateMemory(nim.state.value.memory, grant) { it.store("我喜欢海岛旅行", 2L) })
            val original = nim.state.value.memory
            assertTrue(original.shareHome && original.shareWithHome)
            model.reply = "海岛东岸有灯塔，标记 /storage/emulated/0/private.jpg"
            nim.send("想去海岛旅行")
            nim.busy.first { !it }
            assertTrue(nim.state.value.messages.any { "灯塔" in it.text })
            val history = nim.state.value.messages
            model.reply = "灯塔就在东岸。"
            assertNull(nim.forHome("海岛旅行怎么走", HomePersona.DEFAULT, false))
            assertNull(CrossEntityLookup.fromHome("骑车路线", settings.current(), original, sessions) { error("implicit") })
            engine.send("查一下 Nim 里聊过的海岛旅行怎么走")
            engine.busy.first { !it }
            val homeRequest = model.requests.last().turns.first().content
            assertTrue("灯塔" in homeRequest && "我喜欢海岛旅行" in homeRequest)
            assertTrue("已脱敏" in homeRequest && "private.jpg" !in homeRequest)
            assertTrue(engine.lines.value.last().text.startsWith(uiString(R.string.follow_from_nim)))
            assertEquals(history, nim.state.value.messages)
            assertTrue(home.recentWorkingTurns().isEmpty())
            assertFalse(sessions.loadLines(engine.activeSessionId.value).any { "灯塔" in it.text })
            val prior = sessions.createSession(SessionScope.MAIN).id
            assertTrue(sessions.saveLines(prior, SessionScope.MAIN, listOf(
                ChatLine(role = ChatRole.USER, text = "周末骑车"),
                ChatLine(role = ChatRole.ASSISTANT, text = "去湖边骑车 /storage/emulated/0/private.jpg",
                    tags = mapOf("persona" to "DEFAULT")))))
            model.reply = "去湖边骑车，戴蓝色头盔。"
            nim.send("查一下 Chat 里聊过的骑车路线")
            nim.busy.first { !it }
            val nimRequest = model.requests.last().turns.first().content
            assertTrue("湖边" in nimRequest && "蓝色头盔" in nimRequest)
            assertTrue("已脱敏" in nimRequest && "private.jpg" !in nimRequest)
            assertTrue(nim.personalReplies.value.last().text.startsWith(uiString(R.string.follow_from_home)))
            assertFalse(nim.state.value.messages.any { "湖边" in it.text })
            assertEquals(original, nim.state.value.memory)
            assertEquals("骑车喜欢蓝色头盔", home.profile.value.facts.single().summary)
            // A later turn with the global profile alone cannot mask revocation of a prior shared reply.
            assertTrue(base.save(base.current.copy(preferredName = "小树")) is ProfileSaveResult.Saved)
            model.reply = "东岸的白色灯塔"
            engine.send("参考 Nim 里聊过的海岛旅行继续")
            engine.busy.first { !it }
            assertTrue(engine.lines.value.any { it.text.endsWith(model.reply) })
            model.reply = "猫咪喜欢纸箱"
            engine.send("猫咪喜欢什么")
            engine.busy.first { !it }
            val unrelated = model.requests.last().turns.first().content
            assertTrue("小树" in unrelated && "灯塔" !in unrelated && "海岛" !in unrelated)
            assertTrue(engine.lines.value.any { it.text == model.reply })
            val snapshot = requireNotNull(nim.forHome("查 Nim 里的海岛旅行", HomePersona.DEFAULT, false))
            assertTrue(snapshot.current())
            nim.send("另一条无关消息")
            nim.busy.first { !it }
            assertTrue(snapshot.current())
            assertTrue(nim.setCrossLookup(false))
            assertFalse(snapshot.current())
            model.reply = "再给它一根逗猫棒"
            engine.send("继续说猫咪")
            engine.busy.first { !it }
            assertFalse(engine.lines.value.any { "东岸的白色灯塔" in it.text })
            assertTrue(engine.lines.value.any { it.text == "猫咪喜欢纸箱" })
            assertNull(nim.forHome("查 Nim 里的海岛旅行", HomePersona.DEFAULT, false))
            assertNull(CrossEntityLookup.fromHome("骑车", settings.current(), original, sessions) { error("disabled") })
            assertFalse(CoreSettingsRepository(store).current().letters.crossLookup)
            assertTrue(nim.setCrossLookup(true))
            assertFalse(snapshot.current())
            assertNotNull(nim.forHome("查 Nim 里的海岛旅行", HomePersona.DEFAULT, false))
        }
    }

    @Test fun snippetsRequireOrdinaryCompletedTextAndExcludeAllOtherEntitiesAndMail() {
        val settings = CoreSettings(letters = LetterAccess().allowModel("model", 1L))
        val ask = Letter("海岛旅行", 2L, mine = true)
        val answer = Letter("海岛的灯塔", 3L, textReplyTo = 2L, dispatch = "ordinary")
        val book = PartnerMemory(1L, "model", saved = listOf(
            NimMemory("海岛的秘密建议", 2L, suggested = true), NimMemory("海岛的邮件正文", 2L),
            NimMemory("海岛的秘密项目", 2L, taskScope = "unrecognized")))
        val box = Mailbox(messages = listOf(ask, answer), memory = book, guidance = "海岛的私人工作指令")
        fun read(box: Mailbox) = CrossEntityLookup.fromNim("查 Nim 里的海岛旅行", settings, box, HomePersona.DEFAULT, false)
        val excerpt = requireNotNull(read(box))
        assertTrue("灯塔" in excerpt && "秘密" !in excerpt && "邮件" !in excerpt && "私人" !in excerpt)
        for (persona in HomePersona.entries.filterNot { it == HomePersona.DEFAULT }) {
            assertNull(CrossEntityLookup.fromNim("查 Nim 里的海岛旅行", settings, box, persona, false))
        }
        assertNull(CrossEntityLookup.fromNim("查 Nim 里的海岛旅行", settings, box, HomePersona.DEFAULT, true))
        assertNull(read(box.copy(paused = true)))
        assertNull(read(box.copy(memory = book.revokeAllSharing())))
        for (other in listOf(answer.copy(chatOnly = true), answer.copy(fromHome = true), answer.copy(thread = "call"),
            answer.copy(proactive = true), answer.copy(textReplyTo = null), answer.copy(taskId = "task"),
            answer.copy(text = "海岛邮件正文"), answer.copy(text = "海岛 user@example.invalid"))) {
            assertNull(read(box.copy(messages = listOf(ask, other))))
        }
        val long = box.copy(messages = List(8) { listOf(ask, answer.copy(text = "海岛".repeat(900))) }.flatten())
        assertTrue(requireNotNull(read(long)).length <= CrossEntityLookup.MAX_CHARS)
    }

    @Test fun sharingNeverAuthorizesExternalWritesOrDirectCalls() {
        for (kind in listOf(RoutineStepKind.SEND_MAIL_DRAFT, RoutineStepKind.OPEN_CALENDAR_DRAFT,
            RoutineStepKind.CONTROL_HOME_DEVICE)) {
            val step = RoutineStep(kind, true)
            val routine = NimRoutine(title = "fixture", steps = listOf(step))
            assertEquals(RoutineStepRisk.EXTERNAL_EFFECT, kind.risk)
            assertFalse(routine.effectiveAutoRunFor(step, 100, 2, false))
            assertTrue(NimRoutines.dryRun(routine, Mailbox(), 100, tier = 2).confirmStepLabels.isNotEmpty())
        }
        for ((text, tool) in listOf("拨号 10086" to NimTool.PHONE, "请帮我给10086发短信，说查话费" to NimTool.SMS)) {
            val action = PhoneAction.parse(text, 100L, ZoneOffset.UTC) as PhoneAction.Draft
            assertEquals(tool, action.step.tool)
            assertFalse(Mailbox().permits(tool))
        }
    }
}
