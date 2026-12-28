// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.*
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.session.*
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime
import java.time.ZoneId

class LetterBoxTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun changingTheProviderOutsideInboxPausesOnlyModelProjects() = runBlocking {
        val lifecycle = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            with(Fixture(JsonStore(temp.root), lifecycle)) {
                val query = Lookup("solar", false)
                val scheduled = AgentTaskState("compare", TaskKind.DRAFT, time,
                    approvedAt = access.cloudSince, destination = access.destination, lookup = query)
                val reminder = AgentTaskState("review", TaskKind.REMINDER, time)
                val done = scheduled.copy(id = "done", phase = TaskPhase.DONE, output = "retained", lookup = null)
                val waiting = scheduled.copy(id = "waiting", phase = TaskPhase.WAITING, proposed = query, lookup = null)
                val suggestion = Letter("idea", time, offer = ResearchOffer("compare panels", query))
                val initial = Mailbox(tasks = listOf(scheduled, reminder, done, waiting), guidance = "short",
                    messages = listOf(suggestion))
                assertTrue(store.write("letters", Mailbox.serializer(), initial))
                box.start()
                withTimeout(5000) { box.state.first { it.tasks == initial.tasks } }
                assertTrue(settings.update { it.copy(brain = config.copy(model = "other")) })
                val result = withTimeout(5000) { box.state.first { it.tasks.firstOrNull()?.phase == TaskPhase.PAUSED } }
                assertNull(result.tasks.first().lookup)
                assertEquals(reminder, result.tasks[1])
                assertEquals(done, result.tasks[2])
                assertNull(result.tasks[3].proposed)
                assertTrue(result.guidance.isEmpty())
                assertNull(result.messages.single().offer)
                assertTrue(result.messages.single().offerClosed)
                assertEquals(result, result.reconcileProjects(access.offline(), time + 1))
                assertTrue(requests.isEmpty())
            }
        } finally {
            lifecycle.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test fun workerRecoveryPublishesProjectPauseAndOfferRevocationInOneWrite() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            val lookup = Lookup("solar", false)
            val draft = AgentTaskState("compare", TaskKind.DRAFT, time,
                approvedAt = access.cloudSince, destination = access.destination, lookup = lookup)
            val reminder = AgentTaskState("review", TaskKind.REMINDER, time)
            val offer = Letter("idea", time, offer = ResearchOffer("compare panels", lookup))
            val initial = Mailbox(tasks = listOf(draft, reminder), messages = listOf(offer), attempts = 2)
            val published = mutableListOf<Mailbox>()
            val board = TaskBoard(Mutex(), { published.lastOrNull() ?: initial }, { published.add(it) },
                this, { time }, { settings.current().letters }, { box.target()?.id },
                TaskExecutor { error("recovery must not run the project") }, { "interrupted" })
            assertTrue(settings.update { it.copy(brain = config.copy(model = "other")) })
            board.restore()
            board.restore()
            val saved = published.single()
            assertEquals(TaskPhase.PAUSED, saved.tasks.first().phase)
            assertNull(saved.tasks.first().lookup)
            assertEquals(reminder, saved.tasks.last())
            assertEquals(offer.copy(offer = null, offerClosed = true), saved.messages.single())
            assertEquals(2, saved.attempts)
        }
    }

    private class Fixture(val store: JsonStore, scope: CoroutineScope) : BrainProvider, MailDelivery {
        val sessions = SessionRepository(store)
        val id = sessions.createSession(SessionScope.MAIN).id
        val settings = CoreSettingsRepository(store)
        val config = BrainConfig("https://offline.invalid", "fixture")
        val start = LocalDateTime.of(2026, 12, 10, 10, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        var time = start
        var notices = 0
        val requests = mutableListOf<BrainRequest>()
        var response = "一个建议\n第二条"
        var during: suspend () -> Unit = {}
        val access = LetterAccess(since = start, cloudSince = start, notify = true,
            destination = LetterTarget.api(config)!!.id)
        override val mode = BrainMode.CLOUD
        var connected = true
        override fun isReady() = connected
        override fun stream(request: BrainRequest) = flow {
            requests += request
            during()
            emit(BrainChunk.Token(response))
            emit(BrainChunk.Done)
        }
        override fun schedule(time: Long) = Unit
        override fun dismiss() = Unit
        override fun notifyUser() { notices++ }
        init {
            settings.update { it.copy(brain = config) }
            settings.update { it.copy(letters = access) }
            val pending = LetterPolicy.queue(Mailbox(messages = listOf(Letter("private-before", start - 500))),
                "我打算练琴", id, start, access)
            check(store.write("letters", Mailbox.serializer(), pending))
            time = pending.due
        }
        val router = BrainRouter(this, MimicBrain())
        val box = LetterBox(this, { "本机" }, { arrayOf("fixture") }, settings, store,
            router, sessions, scope) { time }
    }

    @Test fun removedApiKeyCannotLeaveTheModelAvailableOrSpendATurn() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            assertNotNull(box.target())
            connected = false
            router.refreshMode()
            assertNull(box.target())
            box.deliver()
            assertTrue(requests.isEmpty())
            assertEquals(0, store.readOrDefault("letters", Mailbox.serializer()) { Mailbox() }.attempts)
        }
    }

    @Test fun legacyDraftIsNotSentUntilSavedAndClearInvalidatesThePreviousEditor() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            val old = store.readOrDefault("letters", Mailbox.serializer()) { Mailbox() }
            assertTrue(store.write("letters", Mailbox.serializer(), old.copy(guidance = "local-only")))
            box.deliver()
            assertTrue(requests.single().turns.none { "local-only" in it.content })
            val draft = box.state.value.currentGuidance()
            assertTrue(draft.draft)
            box.rememberPreference(draft.text, access, draft).join()
            val confirmed = box.state.value.currentGuidance()
            assertTrue(confirmed.approved(access))
            time = box.state.value.due
            box.deliver()
            assertTrue("local-only" in requests.last().turns.first().content)
            box.rememberPreference("", access, confirmed).join()
            box.rememberPreference("stale", access, confirmed).join()
            assertEquals(WorkGuidance(), box.state.value.currentGuidance())
            assertTrue(box.problem.value)
        }
    }

    @Test fun clearingAndResavingTheSameGuidanceRejectsAnOlderReply() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            box.rememberPreference("first instruction", access).join()
            val saved = box.state.value.workGuidance
            during = {
                box.rememberPreference("", access).join()
                box.rememberPreference("first instruction", access).join()
            }
            box.deliver()
            assertEquals(1, requests.size)
            assertTrue("first instruction" in requests.single().turns.first().content)
            assertNotEquals(saved, box.state.value.workGuidance)
            assertEquals(0, notices)
            assertFalse(box.state.value.unread)
            assertEquals("private-before", box.state.value.messages.single().text)
            assertEquals(0L, box.state.value.due)
            assertEquals(1, box.state.value.attempts)
        }
    }

    @Test fun clearingNimMemoriesDuringChatDropsTheLateResultAndPreservesGuidanceAndUserText() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            box.rememberPreference("work-style", access).join()
            assertTrue(box.updateMemory(box.state.value.memory, access) { it.store("请先说结论", time) })
            val current = box.state.value.memory
            during = {
                assertTrue(box.updateMemory(current, access) { PartnerMemory(it.since, it.destination, enabled = false) })
            }
            box.send("帮我核对一下")
            withTimeout(5000) { while (box.busy.value) delay(5) }
            assertTrue("请先说结论" in requests.single().turns.last().content)
            assertTrue("work-style" in requests.single().turns.first().content)
            assertEquals("work-style", box.state.value.workGuidance.text)
            assertTrue(box.state.value.memory.saved.isEmpty())
            assertFalse(box.state.value.memory.enabled)
            assertEquals("帮我核对一下", box.state.value.messages.last().text)
            assertTrue(box.state.value.messages.last().mine)
            assertFalse(box.updateMemory(current, access) { it })
            assertEquals(0, notices)
        }
    }

    @Test fun undoOfReviewedReplacementRequiresTheExactUnchangedMemory() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            assertTrue(box.updateMemory(box.state.value.memory, access) {
                it.copy(learning = true).store("我喜欢骑车", time)?.learn("我不喜欢骑车", time + 1)
            })
            val before = box.state.value.memory
            val entry = before.suggestions.single()
            val replaced = before.conflicts(entry.text, entry)
            assertTrue(box.updateMemory(before, access) { it.store(entry.text, time + 2, entry, replaced) })
            val after = box.state.value.memory
            assertEquals(entry.text, after.saved.single().text)
            assertTrue(box.updateMemory(after, access) { before })
            assertEquals(before, box.state.value.memory)
            assertTrue(box.updateMemory(before, access) { it.copy(learning = false, suggestions = emptyList()) })
            assertFalse(box.updateMemory(after, access) { before })
            assertFalse(box.state.value.memory.learning)
            assertTrue(box.state.value.memory.suggestions.isEmpty())
            assertTrue(requests.isEmpty())
        }
    }

    @Test fun conversationProposalDoesNotAuthorizeAndEditedGoalReturnsToOriginalBubble() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            response = "RESEARCH_ARXIV\nsolar panel\n对比两种光伏板\n我可以查一下材料的寿命差异。"
            box.send("比较太阳能板，私人备注不入项目")
            withTimeout(5000) { while (box.busy.value) delay(5) }
            val line = box.state.value.messages.last()
            val offer = requireNotNull(line.offer)
            assertEquals("solar panel", offer.query.words)
            assertTrue(offer.query.papers)
            assertTrue(box.state.value.tasks.isEmpty())
            assertEquals(1, requests.size)
            assertEquals(0L, box.state.value.due)
            val task = AgentTaskState("只分析成本", TaskKind.DRAFT, time,
                destination = access.destination, approvedAt = access.cloudSince, maxSteps = 1)
            assertTrue(box.tasks.create(task, offer))
            assertFalse(box.tasks.create(task.copy(id = "clone"), offer))
            assertEquals(task.id, box.state.value.messages.last().projectRef)
            assertNull(box.state.value.messages.last().offer)
            assertEquals(1, requests.size)
            response = "REVIEW\n先核对安装成本"
            box.tasks.run(task.id)
            val projectInput = requests.last().turns.last().content
            assertTrue("只分析成本" in projectInput)
            assertFalse("私人备注" in projectInput || "solar panel" in projectInput || "寿命差异" in projectInput)
            assertEquals(task.id, box.state.value.messages.last().taskId)
            assertTrue(box.state.value.unread)
            assertTrue(box.tasks.remove(box.state.value.tasks.single()))
            assertEquals(line.text, box.state.value.messages.last().text)
            assertTrue(box.state.value.messages.last().projectRef.isEmpty())
        }
    }

    @Test fun ordinaryProactiveOfferCanBeDismissedWithoutSchedulingOrReplayingIt() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            response = "RESEARCH_WIKI\n和弦\n比较两种和弦练习方法\n我可以查一下两种练法。"
            box.deliver()
            val offer = requireNotNull(box.state.value.messages.last().offer)
            assertEquals(0L, box.state.value.due)
            box.dismissOffer(offer).join()
            assertTrue(box.state.value.messages.last().offerClosed)
            val task = AgentTaskState(offer.goal, TaskKind.DRAFT, time,
                destination = access.destination, approvedAt = access.cloudSince)
            assertFalse(box.tasks.create(task, offer))
            assertEquals(1, requests.size)
        }
    }

    @Test fun chatReferencesOnlyResolveActualProjectMaterialInCitationOrder() {
        val entries = listOf(Evidence("a", "one"), Evidence("b", "two"))
        assertEquals(listOf(2, 1), Research.references("[S2] [S3] [S1] [S2] [S0] [S99999999999999]", entries))
        assertTrue(Research.references("[S1]", emptyList()).isEmpty())
    }

    @Test fun memoryUsesOnlyRelevantItemsAndNeverEntersProject() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            val first = box.state.value.memory
            assertTrue(box.updateMemory(first, access) { it.copy(learning = true) })
            val before = box.state.value.memory
            val proposed = before.learn("我喜欢吉他和弦", time)
            assertTrue(box.updateMemory(before, access) { proposed })
            box.deliver()
            assertFalse(requests.last().turns.first().content.contains("吉他和弦"))
            assertTrue(box.updateMemory(proposed, access) {
                it.store("我喜欢吉他和弦，回复尽量简短", time, proposed.saved.single())
            })
            assertFalse(box.updateMemory(proposed, access) { it.copy(enabled = false) })
            time = box.state.value.due
            box.deliver()
            assertTrue(requests.last().turns.last().content.contains("回复尽量简短"))
            assertFalse(requests.last().turns.first().content.contains("回复尽量简短"))
            val task = AgentTaskState("吉他和弦练习", TaskKind.DRAFT, time, destination = access.destination,
                approvedAt = access.cloudSince, maxSteps = 1)
            assertTrue(box.tasks.create(task))
            box.tasks.run(task.id)
            assertTrue(requests.last().turns.none { it.content.contains("回复尽量简短") })
            val reopened = LetterBox(this, { "fixture" }, { arrayOf("fixture") }, settings, store,
                BrainRouter(this, MimicBrain()), sessions, this@runBlocking) { time }
            reopened.tasks.restore()
            assertEquals(box.state.value.memory, reopened.state.value.memory)
            reopened.clear().join()
            assertTrue(reopened.state.value.memory.saved.isEmpty())
        }
    }

    @Test fun pauseSurvivesRestartAndOnlyResumesQueuedProjects() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            val reminder = AgentTaskState("reminder", TaskKind.REMINDER, time)
            val project = AgentTaskState("draft", TaskKind.DRAFT, time, destination = access.destination,
                approvedAt = access.cloudSince, maxSteps = 1)
            assertTrue(box.tasks.create(reminder))
            assertTrue(box.tasks.create(project))
            box.pause(true).join()
            val reopened = LetterBox(this, { "fixture" }, { arrayOf("fixture") }, settings, store,
                BrainRouter(this, MimicBrain()), sessions, this@runBlocking) { time }
            reopened.tasks.restore()
            fun phase(id: String) = reopened.state.value.tasks.single { it.id == id }.phase
            reopened.tasks.run(project.id)
            reopened.tasks.run(reminder.id)
            assertTrue(reopened.state.value.paused)
            assertEquals(TaskPhase.QUEUED, phase(project.id))
            assertEquals(TaskPhase.DONE, phase(reminder.id))
            assertTrue(requests.isEmpty())
            reopened.pause(false).join()
            reopened.tasks.run(reminder.id)
            assertEquals(1, reopened.state.value.messages.count { it.taskId == reminder.id })
            assertTrue(requests.isEmpty())
            response = "CONTINUE\nproject-output"
            reopened.tasks.run(project.id)
            assertEquals(TaskPhase.REVIEW, phase(project.id))
            assertEquals(1, requests.size)
        }
    }

    @Test fun offlineReceiptsAreBoundExpiringAndSingleUse() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            val ticket = OfflineTicket("diff", "旧", "新", 5000, "020adff0-dd27-4a03-b1c4-64e838e0407f")
            assertEquals("""{"operation":"diff","left":"旧","right":"新","expires":5000,"id":"020adff0-dd27-4a03-b1c4-64e838e0407f","protocol":1}""", ticket.encode())
            val receipt = """{"id":"${ticket.id}","digest":"9c105253bf37bfddc3b8fc2152fbe1fb966de18362fcee52d6fbdd0c0de8e21f","output":"result","protocol":1}"""
            assertNull(ticket.verify(receipt, 5000))
            assertNull(ticket.copy(left = "other").verify(receipt, 3000))
            time = 3000
            assertTrue(box.exchange(null, ticket))
            assertFalse(box.receive(ticket, "{}"))
            assertTrue(box.receive(ticket, receipt))
            assertFalse(box.receive(ticket, receipt))
            assertEquals(TaskPhase.REVIEW, box.state.value.tasks.single().phase)
            assertTrue(requests.isEmpty())
        }
    }

    @Test fun projectContextDoesNotLeakInEitherDirection() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            box.rememberPreference("preference", access).join()
            val task = AgentTaskState("project-content", TaskKind.DRAFT, time, destination = access.destination,
                approvedAt = access.cloudSince, maxSteps = 1)
            response = "CONTINUE\nproject-output"
            assertTrue(box.tasks.create(task))
            box.tasks.run(task.id)
            assertEquals(TaskPhase.REVIEW, box.state.value.tasks.single().phase)
            assertFalse(requests.single().turns.first().content.contains("preference"))
            response = "idea"
            box.deliver()
            assertTrue(requests.last().turns.first().content.contains("preference"))
            assertFalse(requests.last().turns.last().content.contains("project-output"))
            box.clear().join()
            assertTrue(box.state.value.tasks.isEmpty())
            assertTrue(box.state.value.guidance.isBlank())
            assertEquals(WorkGuidance(), box.state.value.currentGuidance())
            assertEquals(2, box.state.value.attempts)
        }
    }

    @Test fun noReplayOrInfiniteFollowUpAndNoPreConsentHistory() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            box.deliver()
            box.deliver()
            assertEquals(1, requests.size)
            assertFalse(requests.first().turns.last().content.contains("private-before"))
            assertEquals(1, notices)
            assertEquals(2, box.state.value.messages.size)
            val first = box.state.value.messages.last()
            time = requireNotNull(box.state.value.pending).due
            assertTrue(box.deliverNext())
            assertTrue(box.state.value.messages.last().time > first.time)
            assertEquals(3, box.state.value.messages.size)
            assertTrue(box.state.value.unread)
            time = box.state.value.due
            response = "还有个办法"
            box.deliver()
            assertEquals(2, notices)
            assertEquals(0L, box.state.value.due)
            assertTrue(box.state.value.excerpt.isEmpty())
        }
    }

    @Test fun revokedDuringGenerationDiscardsLateResponse() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            during = { settings.update { it.copy(letters = access.stop()) } }
            box.deliver()
            assertEquals(1, requests.size)
            assertEquals(0, notices)
            assertFalse(box.state.value.unread)
        }
    }

    @Test fun changingModelDoesNotTransferGrant() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            settings.update { it.copy(brain = config.copy(model = "other")) }
            box.deliver()
            assertTrue(requests.isEmpty())
            assertEquals("", settings.current().letters.destination)
        }
    }

    @Test fun deletedSourceCannotTriggerCloud() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            sessions.deleteSession(id)
            box.deliver()
            assertTrue(requests.isEmpty())
            assertEquals(0, notices)
        }
    }

    @Test fun silenceConsumesOneOpportunityWithNoNotification() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            response = "SILENT"
            box.deliver()
            assertEquals(1, box.state.value.attempts)
            assertEquals(0L, box.state.value.due)
            assertEquals(0, notices)
        }
    }

    @Test fun longConversationAnswerIsNotCutAtThreeLines() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            val recipient = requireNotNull(ProjectRecipient.from(access, box.target()))
            response = "第一段\n第二段\n第三段\n第四段\n" + "完整".repeat(200)
            assertTrue(box.continueChat("说详细些", recipient, "日历权限=false"))
            withTimeout(5000) { box.busy.first { !it } }
            assertEquals(response, box.state.value.messages.last().text)
            assertTrue("日历权限=false" in requests.single().turns.first().content)
        }
    }

    @Test fun semanticChoiceIsNotGatedByWordsAndCannotOutliveConsent() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            val recipient = requireNotNull(ProjectRecipient.from(access, box.target()))
            response = "WRITE\n这封寄到哪个邮箱呢？"
            val fresh = requireNotNull(box.interpret("另起一封吧", recipient, "当前在收件箱。"))
            assertEquals(AgentTool.WRITE, fresh.tool)
            assertEquals("这封寄到哪个邮箱呢？", fresh.question)
            assertEquals(access.destination, requests.single().letterDestination)
            assertEquals("另起一封吧", requests.single().turns.last().content)
            response = "CHAT"
            assertEquals(AgentTool.CHAT, box.interpret("聊聊写邮件的礼貌", recipient, "")?.tool)
            during = { settings.update { it.copy(letters = access.stop()) } }
            response = "TODAY"
            assertNull(box.interpret("我漏掉什么了吗", recipient, "收件箱"))
            assertNull(box.interpret("再来一封", recipient, ""))
            assertEquals(3, requests.size)
        }
    }

    @Test fun classifierHasNoHistoryAndRegularChatKeepsItsGrant() = runBlocking {
        with(Fixture(JsonStore(temp.root), this)) {
            val recipient = requireNotNull(ProjectRecipient.from(access, box.target()))
            val line = "麻烦瞅瞅最近有什么新信呀"
            response = "RECENT"
            assertNull(box.interpret("查邮件 private@example.org", recipient, ""))
            assertTrue(requests.isEmpty())
            assertEquals(AgentTool.RECENT, box.interpret(line, recipient, "")?.tool)
            val request = requests.single()
            assertEquals(2, request.turns.size)
            assertEquals(line, request.turns.last().content)
            assertTrue(request.turns.none { "private-before" in it.content })
            assertFalse(box.continueChat("过期授权", recipient.copy(approvedAt = start - 1)))
            response = "天气晴朗"
            assertTrue(box.continueChat("讲个故事", recipient))
            withTimeout(5000) { box.busy.first { !it } }
            assertEquals(2, requests.size)
            assertTrue(requests.last().turns.any { "讲个故事" in it.content })
            assertFalse(requests.last().turns.first().content.contains("RESEARCH_"))
            assertEquals("讲个故事", requests.last().turns.last().content)
            assertTrue(requests.last().turns.none { line in it.content || "过期授权" in it.content })
            assertTrue(box.state.value.messages.none { it.text == line })
            assertTrue(box.state.value.messages.any { it.text == "天气晴朗" })
        }
    }
}
