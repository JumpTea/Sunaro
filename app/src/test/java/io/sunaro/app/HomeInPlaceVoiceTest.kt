// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.AccessOptions
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionTitleGenerator
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.voice.*
import io.sunaro.app.core.voice.HomeVoiceMode.Page
import io.sunaro.app.core.voice.VoiceRichCardParser.Kind
import io.sunaro.app.ui.shell.HomeDrafts
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

class HomeInPlaceVoiceTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun expansionNeedsARequestForDetail() {
        for (text in listOf("你好", "给我一个拥抱", "给我一个笑话", "How are you?", "巴黎在哪个国家", "2 + 2?", "What is a planet?",
            "今天过得如何？", "你最近心情如何", "今天天气如何？", "How was your day?",
            "35啊，然后。", "好的，还有。", "嗯，以及。",
            "一句话总结新闻", "Compare them briefly", "验证码", "listen", "What is the country code for France?", "什么是代码")) {
            assertFalse(text, VoiceDetailHeuristics.needsExpandedText(text))
        }
        for (text in listOf("今天有什么新闻", "帮我制定三日行程", "给我两个例子", "列10个地名", "Top 10 books", "整理一份购物清单", "比较一下两套方案",
            "给我 Kotlin 代码", "分步骤讲解", "News digest", "Compare these options", "List the steps", "怎么安装 Android Studio", "Give me 5 examples",
            "用 Kotlin 写一个函数", "Write a Python function",
            "什么是代码，详细说说", "What is the difference between a list and a table?",
            "Plan my trip", "Explain how this works in detail", "show me a step-by-step guide")) {
            assertTrue(text, VoiceDetailHeuristics.needsExpandedText(text))
        }
    }

    @Test fun parallelTracksAreRedactedAndSpeechNeverWaitsForTheWrittenAnswer() = runBlocking {
        withTimeout(10_000) {
            val oralStarted = CompletableDeferred<Unit>()
            val detailStarted = CompletableDeferred<Unit>()
            val detailFinish = CompletableDeferred<Unit>()
            val speech = CompletableDeferred<String>()
            val calls = java.util.concurrent.CopyOnWriteArrayList<BrainRequest>()
            val model = object : BrainProvider {
                override val mode = BrainMode.CLOUD
                override fun isReady() = true
                override fun stream(request: BrainRequest) = flow {
                    calls.add(request)
                    val written = "独立可读" in request.turns.first().content
                    if (written) {
                        emit(BrainChunk.Token("## Notes"))
                        detailStarted.complete(Unit)
                        oralStarted.await()
                        detailFinish.await()
                        emit(BrainChunk.Token("\n- detail"))
                    } else {
                        emit(BrainChunk.Token("Hello"))
                        oralStarted.complete(Unit)
                        if ("news" in request.turns.last().content) detailStarted.await()
                        emit(BrainChunk.Token(" there"))
                    }
                    emit(BrainChunk.Done)
                }
            }
            val router = BrainRouter(model, MimicBrain())
            val store = JsonStore(temp.root)
            val repo = SessionRepository(store)
            val chat = ConversationEngine(router, SignalBus(), MemoryStore(store) { AccessOptions() },
                repo, SessionTitleGenerator(router, repo), this)
            val id = chat.activeSessionId.value
            val audio = mutableListOf<String>()
            val result = async {
                chat.sendAndAwaitReply("news digest 验证码 718293", expectedSessionId = id,
                    spokenReady = { speech.complete(it) }) { audio += it }
            }
            assertEquals("Hello there", speech.await())
            assertFalse(result.isCompleted)
            assertTrue(chat.busy.value)
            val current = chat.lines.value.last()
            assertEquals("Hello there", current.text)
            assertEquals("## Notes", current.tags["voiceExpanded"])
            assertEquals(listOf("Hello", "Hello there"), audio)
            assertEquals(2, calls.size)
            assertTrue(calls.all { req -> req.turns.none { "718293" in it.content } })
            detailFinish.complete(Unit)
            assertEquals("Hello there", result.await())
            val saved = repo.loadLines(id).filter { it.tags["source"] == "voice" }
            assertEquals(2, saved.size)
            assertEquals("## Notes\n- detail", saved.last().tags["voiceExpanded"])
            assertEquals("Hello there", saved.last().text)
            calls.clear()
            chat.sendAndAwaitReply("Hi", expectedSessionId = id, spokenReady = {}) {}
            assertEquals(1, calls.size)
            assertNull(chat.lines.value.last().tags["voiceExpanded"])
            calls.clear()
            chat.sendAndAwaitReply("news", expectedSessionId = id) {}
            assertEquals(1, calls.size)
            assertNull(chat.lines.value.last().tags["voiceExpanded"])
        }
    }

    @Test fun cancelAndSessionSwitchEachStopBothVoiceRequests() = runBlocking {
        withTimeout(10_000) {
            for (switch in listOf(false, true)) {
                val started = kotlinx.coroutines.channels.Channel<Unit>(2)
                val stopped = kotlinx.coroutines.channels.Channel<Unit>(2)
                val model = object : BrainProvider {
                    override val mode = BrainMode.CLOUD
                    override fun isReady() = true
                    override fun stream(request: BrainRequest) = flow {
                        try {
                            emit(BrainChunk.Token("partial"))
                            started.send(Unit)
                            awaitCancellation()
                        } finally { stopped.trySend(Unit) }
                    }
                }
                val router = BrainRouter(model, MimicBrain())
                val store = JsonStore(temp.newFolder())
                val repo = SessionRepository(store)
                val chat = ConversationEngine(router, SignalBus(), MemoryStore(store) { AccessOptions() },
                    repo, SessionTitleGenerator(router, repo), this)
                val id = chat.activeSessionId.value
                val result = async { chat.sendAndAwaitReply("详细计划", expectedSessionId = id, spokenReady = {}) {} }
                repeat(2) { started.receive() }
                if (switch) {
                    chat.newSession()
                    assertNull(result.await())
                    assertTrue(chat.lines.value.none { it.tags["source"] == "voice" })
                } else result.cancelAndJoin()
                repeat(2) { stopped.receive() }
                assertFalse(chat.busy.value)
                assertTrue(repo.loadLines(id).none { it.streaming || it.thinking })
            }
        }
    }

    @Test fun briefingsAcceptTitledPairsAndLongLists() {
        for (text in listOf(
            "- **预算** 200\n- 时间两小时\n- 地铁往返",
            "### 行前准备\n\n* 带伞\n* 带水",
            "Key points:\n1. Reduced wait\n2. Lower cost\n3. No transfer",
            "要点：\n•天气晴朗\n•注意防晒",
            "**Supplies**\r\n+ water\r\n\r\n+ food"
        )) assertEquals(text, Kind.BRIEFING, VoiceRichCardParser.parse(text).single().kind)
    }

    @Test fun plansAndTimelinesAreDistinctFromBriefings() {
        for (text in listOf(
            "1. Pack lunch\n2. Leave home",
            "1) Prepare\n2) Build\n3) Inspect", "1.预热\n2.烘焙",
            "日程安排\n- 洽谈\n- 复盘",
            "08:30 签到\n14:00 返程",
            "- **09:30** Coffee\n- **10:45** Workshop",
            "第一步：打开设置\n第二步：选择外观",
            "Day 1 - Paris\nDay 2 - Lyon",
            "周一 开会\n周二 出差"
        )) assertEquals(text, Kind.PLAN, VoiceRichCardParser.parse(text).single().kind)
    }

    @Test fun tablesKeepColumnsEscapesAndCopyableSource() {
        val source = "| 名称 | 价格 |\n| :--- | ---: |\n| A\\|B | 18 |\n| C | 20 |"
        val table = VoiceRichCardParser.parse("前言\n$source\n结束").single()
        assertEquals(Kind.TABLE, table.kind)
        assertEquals(1, table.start)
        assertEquals(5, table.endExclusive)
        assertEquals(source, table.copyText)
        assertEquals(listOf("A|B", "18"), table.rows[1])
        assertEquals(listOf("C", "20"), table.rows.last())
        assertEquals(Kind.TABLE, VoiceRichCardParser.parse("Left | Right\n---|---\na|b").single().kind)
    }

    @Test fun codeIsVerbatimAndCannotSpawnNestedCards() {
        val body = "  val x = 1\n\n- one\n- two\n- three\nx|y\n---|---\na|b\n"
        val code = VoiceRichCardParser.parse("Example\n```kotlin\n$body\n```\nDone").single()
        assertEquals(Kind.CODE, code.kind)
        assertEquals("kotlin", code.language)
        assertEquals(body, code.copyText)
        assertEquals("hello", VoiceRichCardParser.parse("~~~\nhello\n~~~").single().copyText)
        assertTrue(VoiceRichCardParser.parse("```sh\n$body").isEmpty())
    }

    @Test fun mixedSectionsKeepTheOriginalOrderAndExcludeSurroundingProse() {
        val message = "Intro\n- A\n- B\n- C\n\nThen run\n```sh\n  echo ok\n```\nDone."
        val cards = VoiceRichCardParser.parse(message)
        assertEquals(listOf(Kind.BRIEFING, Kind.CODE), cards.map { it.kind })
        val plain = message.lines().filterIndexed { i, _ -> cards.none { i in it.start until it.endExclusive } }
        assertEquals(listOf("Intro", "", "Then run", "Done."), plain)
    }

    @Test fun casualTurnsAndBrokenMarkdownStayPlain() {
        for (text in listOf(
            "", "好的。明天见！", "See you at 10:15.\nI'll bring coffee.",
            "We have 1.5 hours.\n2.5 km left.", "2026. A year\n2027. Another",
            "- short\n- pair", "### One thing\n- just this", "A | B\nx | y", "|a|b|\n|---|---|\n|x|",
            "Money is tight.\nSunshine is free.", "1.2 不是步骤\n3.4 也不是",
            "Try `val x = 1`.\nNo rush.", "```\n```", "09:00 wake up\nWe can talk later."
        )) assertTrue(text, VoiceRichCardParser.parse(text).isEmpty())
    }

    @Test fun cameraSwitchPreservesUserChoicesAndClosesOnlyTheEditor() {
        val idle = HomeVoiceMode()
        assertEquals(Page.IDLE, idle.page)
        assertEquals(idle, idle.video().type(true).captions(false))
        val home = idle.start()
        assertTrue(home.captions)
        assertEquals(Page.IN_HOME_VOICE, home.page)
        val typing = home.captions(false).type(true)
        assertTrue(typing.typing)
        val muted = VoiceLiveState(VoicePhase.LISTENING, .65f).toggleMicrophone()
        assertTrue(muted.muted)
        assertEquals(0f, muted.micEnergy, 0f)
        val camera = typing.video()
        assertEquals(Page.FULL_SCREEN_VIDEO, camera.page)
        assertFalse(camera.typing)
        assertEquals(camera, camera.type(true).video())
        val returned = camera.home()
        assertEquals(home.captions(false), returned)
        val resumed = muted.backToVoice(muted.muted, paused = false)
        assertTrue(resumed.muted)
        assertEquals(VoicePhase.IDLE, resumed.phase)
        assertFalse(resumed.toggleMicrophone().muted)
        assertEquals(VoicePhase.PAUSED, resumed.backToVoice(muted = true, paused = true).phase)
        assertEquals(idle, returned.type(true).end())
        assertEquals(home, camera.end().start())
    }

    @Test fun liveCaptionNeverReplaysThePreviousSpeaker() {
        val sample = VoiceLiveState(VoicePhase.LISTENING, userTranscript = "new", assistantTranscript = "old")
        assertEquals("new", sample.liveCaption)
        assertEquals("", sample.toggleMicrophone().liveCaption)
        assertEquals("new", sample.copy(phase = VoicePhase.TRANSCRIBING).liveCaption)
        assertEquals("new", sample.copy(phase = VoicePhase.THINKING).liveCaption)
        val speaking = sample.copy(phase = VoicePhase.SPEAKING, assistantTranscript = "reply")
        assertEquals("new", speaking.liveCaption)
        assertEquals("", speaking.copy(userTranscript = "").liveCaption)
        assertEquals("", speaking.toggleMicrophone().liveCaption)
        assertEquals("", speaking.copy(phase = VoicePhase.IDLE).liveCaption)
        assertEquals("", speaking.copy(paused = true).liveCaption)
        assertEquals("", speaking.backToVoice(false, false).liveCaption)
    }

    @Test fun pendingSpeechWaitsForTypedReplyAndBothPersistExactlyOnce() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val provider = object : BrainProvider {
            override val mode = BrainMode.CLOUD
            override fun isReady() = true
            override fun stream(request: BrainRequest) = flow {
                gate.await()
                emit(BrainChunk.Token("- A\n- B\n- C"))
                emit(BrainChunk.Done)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val router = BrainRouter(provider, MimicBrain())
            val store = JsonStore(temp.root)
            val repo = SessionRepository(store)
            val chat = ConversationEngine(router, SignalBus(), MemoryStore(store) { AccessOptions() },
                repo, SessionTitleGenerator(router, repo), scope)
            val id = chat.activeSessionId.value
            val editor = HomeDrafts { chat.activeSessionId.value }.Editor(id)
            editor.edit("typed")
            assertTrue(editor.submit(editor.text) { chat.sendDraft(id, it) })
            assertTrue(chat.busy.value)
            val voice = async(start = CoroutineStart.UNDISPATCHED) {
                chat.sendAndAwaitReply("spoken", expectedSessionId = id) {}
            }
            assertFalse(voice.isCompleted)
            gate.complete(Unit)
            assertEquals("- A\n- B\n- C", withTimeout(5000) { voice.await() })
            val lines = repo.loadLines(id).takeLast(4)
            assertEquals(listOf("typed", "- A\n- B\n- C", "spoken", "- A\n- B\n- C"), lines.map { it.text })
            assertEquals(listOf(null, null, "voice", "voice"), lines.map { it.tags["source"] })
            assertEquals("", editor.text)
            assertEquals(Kind.BRIEFING, VoiceRichCardParser.parse(lines.last().text).single().kind)

            // A queued second utterance owns neither a pending attachment nor the next chat.
            val release = CompletableDeferred<Unit>()
            assertTrue(chat.sendAttachment(id, HomePersona.DEFAULT, "photo", { release.complete(Unit) }) {
                awaitCancellation()
            })
            val cancelled = async(start = CoroutineStart.UNDISPATCHED) {
                chat.sendAndAwaitReply("cancelled", expectedSessionId = id) {}
            }
            cancelled.cancelAndJoin()
            assertTrue(chat.busy.value)
            val late = async(start = CoroutineStart.UNDISPATCHED) {
                chat.sendAndAwaitReply("late", expectedSessionId = id) {}
            }
            chat.newSession()
            assertNull(withTimeout(5000) { late.await() })
            withTimeout(5000) { release.await() }
            assertTrue((repo.loadLines(id) + chat.lines.value).none { it.text in setOf("cancelled", "late") })
        } finally {
            scope.cancel()
        }
    }

    @Test fun randomizedMarkdownHasOrderedLosslessBoundedRanges() {
        val random = Random(62)
        val tokens = listOf("```", "~~~", "- item", "1. step", "9:20", "│", "a|b", "-|-", "||", "", "标题：", "ok")
        repeat(1200) {
            val lines = List(random.nextInt(2, 90)) { tokens.random(random) }
            val cards = VoiceRichCardParser.parse(lines.joinToString("\n"))
            assertTrue(cards.size <= 16)
            var last = 0
            cards.forEach {
                assertTrue(it.start >= last && it.endExclusive > it.start)
                assertEquals(lines.subList(it.start, it.endExclusive).joinToString("\n"), it.source)
                last = it.endExclusive
            }
        }
        assertTrue(VoiceRichCardParser.parse("- x\n".repeat(20_000)).isEmpty())
    }
}
