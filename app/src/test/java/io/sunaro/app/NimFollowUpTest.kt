// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.LongTermFact
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.profile.UserProfileStore
import io.sunaro.app.core.session.*
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.vault.AttachmentBatch
import io.sunaro.app.core.vault.LocalDocumentParser
import io.sunaro.app.core.vault.ReviewedAttachment
import io.sunaro.app.core.vault.SentAttachment
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator

class NimFollowUpTest {
    @get:Rule val temp = TemporaryFolder()

    private class Fixture(val store: JsonStore, val scope: CoroutineScope) : BrainProvider, MailDelivery {
        val sessions = SessionRepository(store)
        val settings = CoreSettingsRepository(store)
        val memory = MemoryStore(store) { settings.current().access }
        val profile = UserProfileStore(store)
        val model = BrainConfig("https://fixture.invalid", "local")
        val destination = requireNotNull(LetterTarget.api(model)).id
        val grant = LetterAccess(since = 1, notify = true).allowModel(destination, 1)
        var now = System.currentTimeMillis()
        var notifications = 0
        val wakeups = mutableListOf<Long>()
        var beforeResult: suspend () -> Unit = {}
        var reply = "收到"
        val requests = mutableListOf<BrainRequest>()
        override val mode = BrainMode.CLOUD
        override fun isReady() = true
        override fun stream(request: BrainRequest) = flow {
            requests += request
            beforeResult()
            emit(BrainChunk.Token(reply))
            emit(BrainChunk.Done)
        }
        override fun schedule(time: Long) = Unit
        override fun dismiss() = Unit
        override fun notifyUser() { notifications++ }
        override fun reviewProjects(at: Long) { wakeups += at }
        init {
            check(settings.update { it.copy(brain = model) })
            check(settings.update { it.copy(letters = grant) })
        }
        val router = BrainRouter(this, MimicBrain())
        fun open(reader: BriefReader? = null) = LetterBox(this, { "fixture" }, { arrayOf("Nim") }, settings, store,
            router, sessions, scope, memory.profile, profileBase = profile, briefReader = reader,
            briefDelivery = object : BriefDelivery {
                override fun schedule(due: Long?, retryDay: Long?, purgeAt: Long?) = Unit
                override fun publish(count: Int) = Unit
                override fun dismiss() = Unit
            }) { now }
        val box = open()
        fun engine(service: LetterBox = box) = ConversationEngine(router, SignalBus(), memory, sessions,
            SessionTitleGenerator(router, sessions), scope, profileStore = profile, profileDestination = { destination },
            profileSettings = settings.settings, nim = service)
        fun session() = sessions.createSession(SessionScope.MAIN).id
        suspend fun line(words: String, id: String = session(), voice: Boolean = false): Pair<String, ChatLine> {
            val line = ChatLine(role = ChatRole.USER, text = words, createdAt = now,
                tags = if (voice) mapOf("source" to "voice") else emptyMap())
            check(sessions.saveLines(id, SessionScope.MAIN, sessions.loadLines(id) + line))
            box.observeProject(id, line)
            return id to line
        }
    }

    private fun fixture(block: suspend Fixture.() -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val key = KeyGenerator.getInstance("AES").generateKey()
        try {
            withTimeout(10_000) { Fixture(JsonStore(temp.newFolder(), HistoryCipher { key }), scope).block() }
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test fun textAndFinalVoiceTrackWithoutCreatingTasksOrLosingLongSilentProjects() = fixture {
        val home = engine()
        home.send("我这周要做一个展览网站")
        home.busy.first { !it }
        val initial = sessions.loadLines(home.activeSessionId.value).single { it.role == ChatRole.USER }
        assertTrue(ProjectEvidence.accepts(initial))
        assertTrue(ProjectEvidence.safe(initial.text))
        assertTrue(ProjectEvidence.candidate(initial.text))
        assertEquals("展览网站", ProjectEvidence.title(initial.text))
        assertTrue(store.exists("nim-following"))
        val first = box.following().single()
        assertEquals("展览网站", first.title)
        now += 45 * BRIEF_DAY
        val id = home.activeSessionId.value
        val voice = ChatLine(role = ChatRole.USER, text = "展览网站周五给林然看样", createdAt = now,
            tags = mapOf("source" to "voice"))
        assertTrue(sessions.saveLines(id, SessionScope.MAIN, sessions.loadLines(id) + voice))
        home.recordFinalVoiceProject(id, voice)
        home.recordFinalVoiceProject(id, voice)
        while (box.following().single().facts.size < 2) yield()
        now += 135 * BRIEF_DAY
        line("展览网站改用手机看样", voice = true)
        val active = open().following().single()
        assertEquals(first.id, active.id)
        assertEquals(3, active.facts.size)
        assertEquals(first.firstSeen, active.firstSeen)
        assertTrue(box.state.value.tasks.isEmpty())
        assertTrue(box.state.value.thoughts.isEmpty())
        assertEquals("", box.state.value.excerpt)
        assertFalse(store.fileFor("nim-following").readText().contains("展览网站"))
    }

    @Test fun finalMicrophoneWordsFromVideoSurviveAndOnlyThoseWordsCanStartAProject() = fixture {
        val home = engine()
        val session = home.activeSessionId.value
        val words = "我这周要做一个展览网站"
        val reply = requireNotNull(home.beginLiveReply(session, words, video = true, local = false,
            expanded = true, onSaved = home::recordFinalVoiceProject))
        reply.heard("好。", true)
        reply.detail("## 分步计划", true)
        val line = home.lines.value.single { it.role == ChatRole.USER }
        assertTrue(ProjectEvidence.accepts(line))
        assertFalse(ProjectEvidence.accepts(line.copy(tags = line.tags + ("camera" to "true"))))
        while (box.following().isEmpty()) delay(5)
        assertEquals("展览网站", box.following().single().title)
        assertEquals(listOf(words, "好。"), sessions.loadLines(session).filter { "realtime" in it.tags }.map { it.text })
        assertEquals("## 分步计划", sessions.loadLines(session).last().tags["voiceExpanded"])
    }

    @Test fun screenshotDuringPlaybackDoesNotFreezeHistoryAtThePartialCaption() = fixture {
        val home = engine()
        val session = home.activeSessionId.value
        val saved = CompletableDeferred<Unit>()
        val reply = requireNotNull(home.beginLiveReply(session, "请介绍当前画面", true, false, true) { _, _ ->
            saved.complete(Unit)
        })
        reply.heard("前半句")
        reply.detail("第一段")
        val image = SentAttachment("fixture", "截图.jpg", true, 72, "digest")
        assertTrue(home.attachLiveScreenshot(session, image))
        reply.heard("前半句和后半句。", true)
        reply.detail("第一段和第二段。", true)
        saved.await()
        val history = sessions.loadLines(session)
        val message = history.single { it.role == ChatRole.ASSISTANT && "realtime" in it.tags }
        assertEquals("前半句和后半句。", message.text)
        assertEquals("第一段和第二段。", message.tags["voiceExpanded"])
        assertFalse(message.streaming)
        assertEquals(listOf(image), SentAttachment.from(history.last().tags["attachments"]))
        assertFalse(ProjectEvidence.accepts(history.last()))
    }

    @Test fun liveToolAndCrossLookupAreDisplayOnlyEvenIfASecondTurnSavesTheWindow() = fixture {
        val home = engine()
        val session = home.activeSessionId.value
        requireNotNull(home.beginLiveReply(session, "我这周要做一个展览网站", false, true, true,
            home::recordFinalVoiceProject)).apply {
            heard("只有本次可见", true)
            detail("私密邮件内容", true)
        }
        val shown = home.lines.value.single { it.role == ChatRole.USER }
        assertFalse(ProjectEvidence.accepts(shown))
        assertFalse(ProjectEvidence.accepts(shown.copy(tags = mapOf("source" to "voice", "localOnly" to "true"))))
        assertTrue(sessions.saveLines(session, SessionScope.MAIN, home.lines.value))
        assertTrue(sessions.loadLines(session).none { "realtime" in it.tags })
        assertTrue(box.following().isEmpty())
        assertTrue(home.liveContext(session, "邮件").let { !it.contains("只有本次") && !it.contains("展览") })
        home.clearLivePrivate(session)
        assertTrue(home.lines.value.none { "realtime" in it.tags })
        assertFalse(home.busy.value)
    }

    @Test fun separateProjectsAndSameNameWithDifferentPeopleAreNotMerged() = fixture {
        line("我在做展览网站，周五给林然看样")
        line("我准备参加春季摄影展")
        line("我在做展览网站，周三给小周看样")
        line("展览网站给林然看样的时间改到周四")
        val active = box.following()
        assertEquals(3, active.size)
        assertEquals(2, active.single { it.contact == "林然" }.facts.size)
        assertEquals(1, active.single { it.contact == "小周" }.facts.size)
        line("展览网站看样改到周一")
        assertTrue(box.following().filter { it.contact.isNotBlank() }.none { it.facts.size > 2 })
    }

    @Test fun deletionKeepsOnlyIndependentEvidenceAcrossRestartAndStaleCallbacks() = fixture {
        val (date, old) = line("我在做展览网站，周五给林然看样")
        val (plan, _) = line("我在做展览网站，手机端报名流程还没完成")
        assertTrue(memory.editFact(null, "展览网站计划上线"))
        val fact = memory.profile.value.facts.single()
        val project = box.following().single()
        assertEquals(3, project.facts.size)
        val home = engine()
        home.newSession()
        val opening = requireNotNull(home.projectOpening(home.activeSessionId.value))
        sessions.deleteSession(date)
        assertFalse(home.acceptProjectOpening(opening) { true })
        box.observeProject(date, old)
        assertEquals(2, box.following().single().facts.size)
        assertEquals("", box.following().single().contact)
        sessions.deleteSession(plan)
        assertEquals(1, box.following().single().facts.size)
        assertEquals(project.id, box.following().single().id)
        val backup = store.fileFor("nim-following").readBytes()
        assertTrue(memory.removeFact(fact.id))
        assertTrue(box.following().isEmpty())
        store.fileFor("nim-following").resolveSibling("nim-following.json.bak").writeBytes(backup)
        assertTrue(open().following().isEmpty())
        memory.applyDreamResult(listOf(LongTermFact("copy", "偏好", fact.summary, sourceScope = "MAIN")), emptySet(),
            io.sunaro.app.core.evolution.DreamRecord(mode = "local", summary = "copy", addedCount = 1, mergedCount = 0, prunedCount = 0))
        memory.applyDreamResult(listOf(LongTermFact("copy-2", "手动保存", "我在做另一个展览网站", sourceScope = "USER")),
            emptySet(), io.sunaro.app.core.evolution.DreamRecord(mode = "local", summary = "copy"))
        assertTrue(open().following().isEmpty())
    }

    @Test fun noPermissionNoPrivateModeNoUntrustedCopiesAndRevocationInvalidateOpening() = fixture {
        check(settings.update { it.copy(letters = grant.withoutHome()) })
        val (id, line) = line("我在做展览网站")
        assertTrue(box.following().isEmpty())
        check(settings.update { it.copy(letters = grant.copy(since = now + 1)) })
        box.observeProject(id, line)
        now += 2
        listOf("vision", "attachment", "screen").forEach { source ->
            val other = line.copy(tags = mapOf("source" to source), createdAt = now)
            sessions.saveLines(id, SessionScope.MAIN, listOf(other))
            box.observeProject(id, other)
        }
        box.observeProject("temporary-hidden", line)
        assertTrue(box.following().isEmpty())
        line("我在做展览网站")
        val home = engine()
        home.newSession()
        val opening = requireNotNull(home.projectOpening(home.activeSessionId.value))
        assertTrue(box.setCrossLookup(false))
        assertFalse(home.acceptProjectOpening(opening) { true })
        assertTrue(box.following().isEmpty())
        assertTrue(box.setCrossLookup(true))
        assertTrue(open().following().isEmpty())
    }

    @Test fun openingIsSingleUseAndNeverInvokesTheModelOrTools() = fixture {
        line("我在做展览网站，周五给林然看样")
        val home = engine()
        home.newSession()
        val opening = requireNotNull(home.projectOpening(home.activeSessionId.value))
        assertEquals("展览网站", opening.title)
        assertTrue(requests.isEmpty())
        val replies = coroutineScope {
            List(2) { async { home.acceptProjectOpening(opening) { true } } }.awaitAll()
        }
        assertEquals(1, replies.count { it })
        assertEquals(1, home.lines.value.count { it.role == ChatRole.USER })
        assertTrue("手机" in home.lines.value.last().text)
        assertTrue(requests.isEmpty())
        assertTrue(box.state.value.tasks.isEmpty())
        home.newSession()
        assertNull(home.projectOpening(home.activeSessionId.value))
    }

    @Test fun aPersistedVoiceTurnWinsEvenWhenTheScreenStillShowsTheGreeting() = fixture {
        line("我准备参加春季摄影展")
        val home = engine()
        home.newSession()
        val id = home.activeSessionId.value
        val offer = requireNotNull(home.projectOpening(id))
        val spoken = ChatLine(role = ChatRole.USER, text = "先说点别的", tags = mapOf("source" to "voice"))
        assertTrue(sessions.saveLines(id, SessionScope.MAIN, listOf(spoken)))
        assertFalse(home.acceptProjectOpening(offer) { true })
        assertEquals(listOf(spoken), sessions.loadLines(id))
    }

    @Test fun comparisonPausedWhileWaitingLeavesNoLateResultOrResumableJob() = fixture {
        val recipient = requireNotNull(ProjectRecipient.from(grant, box.target()))
        val file = LocalDocumentParser.read("item.txt", "first version".byteInputStream())
        val batch = AttachmentBatch(listOf(ReviewedAttachment(file)), box.target(), null)
        val entered = CompletableDeferred<Unit>()
        beforeResult = { entered.complete(Unit); awaitCancellation() }
        assertTrue(box.continueChat("请核对材料，做好告诉我", recipient, attachments = batch))
        entered.await()
        assertTrue(box.state.value.messages.last().comparison.isNotEmpty())
        box.pause(true).join()
        box.busy.first { !it }
        assertTrue("已停止" in box.state.value.messages.last().text)
        assertTrue(box.state.value.messages.all { it.comparison.isEmpty() })
        box.pause(false).join()
        val restored = open()
        assertTrue(restored.backgroundAllowed())
        assertTrue("已停止" in restored.state.value.messages.last().text)
        assertEquals(1, requests.size)
    }

    @Test fun privateChecklistFitsTheActualActivityAndDoesNotGiveThePreviewAnyHints() = fixture {
        line("我准备做一个私人健康检查项目，周四复诊", voice = true)
        line("I am planning a budget review")
        line("我准备参加一场产品经理面试")
        val projects = box.following()
        val visit = projects.single { "健康" in it.title }
        val offer = visit.opening("home", now, 0L) { true }
        assertTrue(offer.sensitive)
        assertEquals("", offer.source)
        assertEquals("", offer.title)
        assertFalse(offer.landscape)
        assertEquals("有一件私事需要留意", offer.question)
        assertTrue("就诊" in visit.guide().text)
        assertFalse("第一版" in visit.guide().text)
        val money = projects.single { "budget" in it.title }
        assertTrue(money.sensitive)
        assertTrue("账单" in money.guide().text)
        assertTrue("面试" in projects.single { it.title == "产品经理面试" }.guide().question)
        assertTrue(requests.isEmpty())
        assertTrue(box.state.value.tasks.isEmpty())
    }

    @Test fun weekdayAndMeasureWordsStayOutOfTheTitleAndDoNotRevealPrivateActivities() = fixture {
        line("我下周四要去复诊", voice = true)
        line("我准备下周五整理收支")
        line("我准备参加英语考试")
        line("我计划去苏州旅行")
        line("我准备和伴侣商量婚礼")
        line("我今天想喝水")
        val projects = box.following().associateBy { it.title }
        assertEquals(setOf("复诊", "整理收支", "英语考试", "苏州旅行", "和伴侣商量婚礼"), projects.keys)
        assertNotNull(projects.getValue("复诊").deadline)
        assertTrue("复习" in projects.getValue("英语考试").guide().text)
        assertTrue("出发" in projects.getValue("苏州旅行").guide().text)
        for (name in listOf("复诊", "整理收支", "和伴侣商量婚礼")) {
            val offer = projects.getValue(name).opening("home", now, 0L) { true }
            assertTrue(offer.sensitive)
            assertEquals("", offer.title)
            assertEquals("有一件私事需要留意", offer.question)
        }
        for (text in listOf("门诊", "就诊", "整理收支", "a clinic appointment", "household bills"))
            assertTrue(text, ProjectEvidence.hidden(text))
        assertTrue(box.state.value.tasks.isEmpty())
    }

    @Test fun privatePreviewAndDismissalNeverRevealOrStopTheProject() = fixture {
        line("我准备做一个私人健康检查项目，周四复诊")
        val home = engine()
        home.newSession()
        val offer = requireNotNull(home.projectOpening(home.activeSessionId.value))
        assertTrue(offer.sensitive)
        assertEquals("", offer.title)
        assertEquals("", offer.source)
        assertEquals("有一件私事需要留意", offer.question)
        home.dismissProjectOpening(offer)
        assertFalse(home.acceptProjectOpening(offer) { true })
        home.newSession()
        assertNull(home.projectOpening(home.activeSessionId.value))
        assertEquals(1, box.following().size)
    }

    @Test fun explicitStopLeavesSavedWorkAndRejectsOldEvidence() = fixture {
        val (id, text) = line("我在做展览网站")
        assertTrue(box.updateMemory(box.state.value.memory, grant) { it.store("我在做展览网站", now) })
        assertEquals(2, box.following().single().facts.size)
        val previous = store.fileFor("nim-following").readBytes()
        val home = engine()
        home.send("停止跟踪这个项目")
        home.busy.first { !it }
        assertTrue("停止" in home.lines.value.last().text)
        assertTrue(requests.isEmpty())
        box.observeProject(id, text)
        assertTrue(open().following().isEmpty())
        assertEquals(1, box.state.value.memory.saved.size)
        store.fileFor("nim-following").writeBytes(previous)
        val restored = open()
        restored.observeProject(id, text)
        assertTrue(restored.following().isEmpty())
    }

    @Test fun deletingManualEvidenceSurvivesTheReturnOfOldMemoryAndIndexFiles() = fixture {
        assertTrue(memory.editFact(null, "我打算参加春季摄影展"))
        val original = memory.profile.value.facts.single()
        assertEquals("春季摄影展", box.following().single().title)
        val previous = store.fileFor("nim-following").readBytes()
        val oldMemory = store.fileFor("memory_profile").readBytes()
        assertTrue(memory.removeFact(original.id))
        assertTrue(box.following().isEmpty())
        store.fileFor("nim-following").writeBytes(previous)
        store.fileFor("memory_profile").writeBytes(oldMemory)
        val restored = Fixture(store, scope)
        assertTrue(restored.box.following().isEmpty())
    }

    @Test fun savingTheSameFactElsewhereDoesNotTurnADismissedCardIntoNews() = fixture {
        val (id, _) = line("我准备参加春季摄影展", voice = true)
        val home = engine()
        home.newSession()
        home.dismissProjectOpening(requireNotNull(home.projectOpening(home.activeSessionId.value)))
        assertTrue(memory.editFact(null, "我打算参加春季摄影展"))
        assertEquals(2, box.following().single().facts.size)
        home.newSession()
        assertNull(home.projectOpening(home.activeSessionId.value))
        sessions.deleteSession(id)
        assertEquals(1, box.following().single().facts.size)
        home.newSession()
        assertNull(home.projectOpening(home.activeSessionId.value))
        line("春季摄影展今天刚开放报名")
        home.newSession()
        assertEquals("春季摄影展", home.projectOpening(home.activeSessionId.value)?.title)
    }

    @Test fun paraphrasesDoNotResetDismissalAndOneFreshUpdateWinsAfterFortyFiveDays() = fixture {
        line("我准备参加春季摄影展")
        val home = engine()
        home.newSession()
        val offer = requireNotNull(home.projectOpening(home.activeSessionId.value))
        home.dismissProjectOpening(offer)
        line("我打算参加春季摄影展")
        home.newSession()
        assertNull(home.projectOpening(home.activeSessionId.value))
        now += 45 * BRIEF_DAY
        line("我在做展览网站")
        line("春季摄影展今天刚开放报名")
        home.newSession()
        val best = requireNotNull(home.projectOpening(home.activeSessionId.value))
        assertEquals("春季摄影展", best.title)
        assertTrue("报名" in best.question)
        assertNull(home.projectOpening(home.activeSessionId.value))
        assertFalse(home.acceptProjectOpening(best) { false })
        home.newSession()
        assertFalse(home.acceptProjectOpening(best) { true })
        assertNull(home.projectOpening(best.session))
        home.switchSession(best.session)
        assertNull(home.projectOpening(best.session))
    }

    @Test fun memoryOnlyEditDeletionAndPausedOrWrongAccountAreEnforced() = fixture {
        assertTrue(box.updateMemory(box.state.value.memory, grant) { it.store("我在做春季摄影展", now) })
        val id = box.following().single().id
        val home = engine()
        home.newSession()
        val offer = requireNotNull(home.projectOpening(home.activeSessionId.value))
        box.pause(true).join()
        assertFalse(home.projectOpeningCurrent(offer))
        box.pause(false).join()
        assertFalse(home.acceptProjectOpening(offer) { true })
        assertEquals(id, box.following().single().id)
        assertTrue(box.updateMemory(box.state.value.memory, grant) { book ->
            book.store("我在做春季摄影展，周三给林然看样", now + 1, book.saved.single())
        })
        assertEquals(id, box.following().single().id)
        assertEquals("林然", box.following().single().contact)
        assertTrue(box.updateMemory(box.state.value.memory, grant) { it.copy(saved = emptyList()) })
        assertTrue(open().following().isEmpty())
        line("我在做展览网站")
        check(settings.update { it.copy(letters = grant.allowModel("different", now + 1)) })
        assertTrue(box.following().isEmpty())
        assertFalse(home.acceptProjectOpening(offer) { true })
    }

    @Test fun deadlineWakeupIsUniqueAndStopCancelsNotificationsWithoutCreatingATask() = fixture {
        now = java.time.LocalDate.of(2026, 12, 7).atTime(10, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        line("我在做展览网站，周五给林然看样")
        val wake = wakeups.single()
        assertTrue(wake > now)
        now = wake
        box.reviewProjects()
        box.reviewProjects()
        assertEquals(1, notifications)
        assertEquals(1, box.state.value.messages.count { it.proactive })
        assertTrue(box.state.value.tasks.isEmpty())
        box.send("停止跟踪展览网站")
        box.busy.first { !it }
        assertTrue(box.following().isEmpty())
        assertEquals(0L, wakeups.last())
        assertFalse(box.state.value.messages.any { it.proactive })
        assertTrue(requests.isEmpty())
    }

    @Test fun authorizedMailCanChangeAQuietProjectButRevocationBlocksAnInFlightTap() = fixture {
        now = java.time.LocalDate.of(2026, 12, 7).atTime(10, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        line("我在做展览网站")
        now += 45 * BRIEF_DAY
        val mail = BriefSource(BriefKind.MAIL, "fixture", "one")
        val event = MorningItem(mail.key, 3, "v1", BriefAction.MOVE, "展览网站看样", now,
            old = now + BRIEF_DAY * 4, start = now + BRIEF_DAY * 3, received = now)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val reader = object : BriefReader {
            override suspend fun directory(kinds: Set<BriefKind>) = BriefDirectory(listOf(BriefChoice(mail, "fixture")))
            override suspend fun read(source: BriefSource, prior: BriefProgress, now: Long, allowed: () -> Boolean) =
                BriefBatch(listOf(event), 2, 3)
            override suspend fun verify(source: BriefSource, point: BriefProgress, item: MorningItem, now: Long,
                allowed: () -> Boolean): BriefOriginal {
                started.complete(Unit)
                release.await()
                return BriefOriginal(item)
            }
        }
        val service = open(reader)
        assertTrue(service.backgroundAllowed())
        val briefs = requireNotNull(service.briefings)
        assertTrue(briefs.authorize(mail, emptyMap()))
        assertEquals(setOf(mail.key), briefs.scan())
        service.reviewProjects()
        val message = service.state.value.messages.single()
        assertTrue(message.proactive && "改到" in message.text && "邮件" in message.text)
        val home = engine(service)
        home.newSession()
        val offer = requireNotNull(home.projectOpening(home.activeSessionId.value))
        coroutineScope {
            val result = async { home.acceptProjectOpening(offer) { true } }
            started.await()
            briefs.revokeAccount(mail.id)
            release.complete(Unit)
            assertFalse(result.await())
        }
        service.reviewProjects()
        assertTrue(service.state.value.messages.isEmpty())
        assertNull(service.following().single().event)
        assertTrue(requests.isEmpty())
    }

    @Test fun delegatedComparisonChecksOriginalsBeforeAndAfterAndDoesNotRelayCommands() = fixture {
        val recipient = requireNotNull(ProjectRecipient.from(grant, box.target()))
        val checks = IntArray(3)
        var removed = false
        fun files() = AttachmentBatch(List(3) { index ->
            val file = LocalDocumentParser.read("item$index.txt", "input $index".byteInputStream())
            ReviewedAttachment(file) { checks[index]++; check(!removed) }
        }, box.target(), null)
        reply = "材料 1 和材料 3 相同，材料 2 缺少日期。"
        assertTrue(box.continueChat("核对这三份材料，做好告诉我", recipient, attachments = files()))
        box.busy.first { !it }
        assertArrayEquals(intArrayOf(2, 2, 2), checks)
        assertTrue(box.state.value.messages.last().text.contains("材料 2 缺少日期"))
        assertTrue(box.state.value.messages.last().text.contains("3 份"))
        beforeResult = { removed = true }
        reply = "不能显示的过期内容"
        assertTrue(box.continueChat("核对这些资料", recipient, attachments = files()))
        box.busy.first { !it }
        assertTrue("已停止" in box.state.value.messages.last().text)
        assertTrue(box.state.value.messages.none { reply in it.text })
        assertTrue(box.state.value.tasks.isEmpty())
        assertTrue(box.state.value.thoughts.isEmpty())
        assertEquals(2, requests.size)
    }

    @Test fun namedLookupIsReadOnlyWhenNothingIsAvailableAndDoesNotLearnEitherQuestion() = fixture {
        val home = engine()
        home.send("我上次跟 Nim 说过什么？")
        home.busy.first { !it }
        assertEquals(uiString(R.string.follow_unavailable), home.lines.value.last().text)
        box.send("上次我在 Chat 里说过什么？")
        box.busy.first { !it }
        assertTrue(box.state.value.messages.all { it.chatOnly })
        assertTrue(memory.recentWorkingTurns().isEmpty())
        assertTrue(box.state.value.thoughts.isEmpty())
        assertTrue(box.following().isEmpty())
        assertTrue(requests.isEmpty())
        for (input in listOf("不要去查 Nim 的资料", "如果我上次跟 Nim 说过这个呢", "调查 Nim 的设计",
            "Translate: what did I tell Nim", "别查询 Nim", "Nim 上次更新了什么版本")) {
            assertFalse(input, CrossEntityLookup.requestsNim(input))
        }
        for (input in listOf("我想查一下日程", "check home lights", "last chat with Nim", "检查 Chat 界面")) {
            assertFalse(input, CrossEntityLookup.requestsHome(input))
        }
        assertTrue(CrossEntityLookup.requestsNim("What did I last tell Nim?"))
        assertTrue(CrossEntityLookup.requestsHome("What did I discuss in Chat last time?"))
    }

    @Test fun casualAndQuotedPhrasesCannotCreateOrCloseProjects() = fixture {
        for (input in listOf("我准备睡觉", "我打算喝口水", "我在做什么？", "今天检查一下", "我不打算做展览网站",
            "例如我准备做展览网站", "邮件里写着我在做展览网站", "我希望你明天试试", "I want to sleep",
            "I am not building a website", "I want to know about the project")) line(input)
        assertTrue(box.following().isEmpty())
        val (session, _) = line("我在做展览网站")
        for (input in listOf("如果展览网站已经完成", "展览网站已经完成了吗？", "他说停止跟踪展览网站",
            "我没有说过展览网站已经完成", "“停止跟踪展览网站”")) line(input, session)
        assertEquals(1, box.following().size)
        val fake = ChatLine(role = ChatRole.USER, text = "展览网站已经完成", createdAt = now)
        box.observeProject(session, fake)
        assertEquals(1, box.following().size)
        line(fake.text, session)
        assertTrue(box.following().isEmpty())
    }

    @Test fun editedSourceAndAnOlderRepeatedCallbackCannotRestorePriorFacts() = fixture {
        val (session, old) = line("我在做展览网站，周五给林然看样")
        val home = engine()
        home.newSession()
        val offer = requireNotNull(home.projectOpening(home.activeSessionId.value))
        val updated = old.copy(text = "我在做展览网站，周三给小周看样")
        check(sessions.saveLines(session, SessionScope.MAIN, listOf(updated)))
        box.observeProject(session, updated)
        box.observeProject(session, old)
        assertFalse(home.acceptProjectOpening(offer) { true })
        assertEquals("小周", box.following().single().contact)
        assertEquals(1, box.following().single().facts.size)
        assertTrue(requests.isEmpty())
    }

    @Test fun completingOnePartDoesNotStopTheProjectAndAPhaseChangeOffersANewAction() = fixture {
        val (id, _) = line("我准备参加春季摄影展")
        val home = engine()
        home.newSession()
        val original = requireNotNull(home.projectOpening(home.activeSessionId.value))
        home.dismissProjectOpening(original)
        now += BRIEF_DAY
        line("春季摄影展的选片已经完成", id)
        assertEquals(1, box.following().size)
        line("春季摄影展已提交报名材料", id)
        home.newSession()
        val review = requireNotNull(home.projectOpening(home.activeSessionId.value))
        assertEquals(original.projectId, review.projectId)
        assertNotEquals(original.question, review.question)
        assertTrue("已提交" in review.source)
    }

    @Test fun stopProtectsUnqualifiedFutureUpdatesAndPreservesTheOtherContact() = fixture {
        line("我在做展览网站，周五给林然看样")
        box.send("停止跟踪展览网站")
        box.busy.first { !it }
        line("展览网站看样改到周四")
        assertTrue(box.following().isEmpty())
        line("我在做展览网站，周三给小周看样")
        assertEquals("小周", box.following().single().contact)
    }

    @Test fun englishVoiceAndPersonalProjectsAreHandledWithoutTranslatingTitles() = fixture {
        val (session, _) = line("I am building a museum website for Friday", voice = true)
        assertEquals("museum website", box.following().single().title)
        line("I am planning a family wedding", session)
        assertTrue(box.following().single { it.title == "family wedding" }.sensitive)
        line("I am preparing a medical report")
        line("I am planning a budget review")
        assertEquals(3, box.following().count { it.sensitive })
        box.send("Stop tracking museum website")
        box.busy.first { !it }
        assertTrue(box.following().all { it.sensitive })
        assertTrue(requests.isEmpty())
    }

    @Test fun typingOrChangingRoleWhileTheCardIsVisibleAbortsInPlace() = fixture {
        line("我打算参加城市摄影展")
        val home = engine()
        home.newSession()
        val offer = requireNotNull(home.projectOpening(home.activeSessionId.value))
        home.toggleTemporary()
        assertNull(home.projectOpening(home.activeSessionId.value))
        assertFalse(home.acceptProjectOpening(offer) { true })
        home.toggleTemporary()
        assertFalse(home.acceptProjectOpening(offer) { true })
        home.newSession()
        line("城市摄影展已开放报名")
        val updated = requireNotNull(home.projectOpening(home.activeSessionId.value))
        home.send("另一个问题")
        assertFalse(home.acceptProjectOpening(updated) { true })
        home.busy.first { !it }
        assertEquals(listOf("另一个问题"), home.lines.value.filter { it.role == ChatRole.USER }.map { it.text })
        assertTrue(home.selectPersona(HomePersona.WHALE) { true })
        home.newSession()
        assertNull(home.projectOpening(home.activeSessionId.value))
    }
}
