// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import androidx.compose.ui.unit.dp
import io.sunaro.app.ui.shell.ChatHeader
import io.sunaro.app.ui.shell.HomeActivity
import io.sunaro.app.ui.shell.MainTab
import io.sunaro.app.ui.shell.MainNavigation
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.plans.*
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.ui.home.Feature
import io.sunaro.app.ui.home.FeaturePins
import io.sunaro.app.ui.home.FeatureText
import io.sunaro.app.ui.home.matching
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator

class Wave6NavAndPlanCardsTest {
    @get:Rule val temp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private fun store() = JsonStore(temp.root, HistoryCipher { key })
    private val outline = "复习计划\n1. 阅读第一章\n2. 完成练习题"
    private fun exchange(ask: String = "给我一份复习计划", reply: String = outline, at: Long = 10L) = listOf(
        Letter(ask, at, mine = true),
        Letter(reply, at + 1, dispatch = "text-$at", textReplyTo = at)
    )

    @Test fun navigationHasThreeAccessibleTabsAndDistinctActiveGlyphs() {
        assertEquals(3, MainTab.entries.map { it.label }.distinct().size)
        val icons = MainTab.entries.flatMap { listOf(it.icon(false), it.icon(true)) }
        assertEquals(6, icons.map { it.name }.distinct().size)
        assertTrue(icons.all { it.defaultWidth == 24.dp && it.defaultHeight == 24.dp })
    }

    @Test fun collapsedDockPersistsAcrossTabsAndHidesForKeyboardAndOverlays() {
        var collapsed = false
        var tab = MainTab.HOME
        fun nav() = MainNavigation(tab, collapsed, { collapsed = !collapsed }) { tab = it }
        assertEquals(R.string.nav_collapse, nav().toggleLabel)
        assertEquals(0f, nav().chevronRotation)
        nav().toggle()
        for (target in MainTab.entries) {
            nav().select(target)
            assertEquals(target, nav().tab)
            assertEquals(R.string.nav_expand, nav().toggleLabel)
            assertEquals(180f, nav().chevronRotation)
            assertTrue(nav().visible(true, false, false))
            assertFalse(nav().visible(true, false, true))
            assertFalse(nav().visible(true, true, false))
            assertFalse(nav().visible(false, false, false))
        }
        nav().toggle()
        assertFalse(nav().collapsed)
    }

    @Test fun activeTabsNeverShowDotsAndTheCollapsedHandleAggregatesHiddenActivity() {
        for (tab in MainTab.entries) for (home in listOf(true, false)) for (nim in listOf(true, false)) {
            val nav = MainNavigation(tab, false, {}, home, nim) {}
            assertEquals(home && tab != MainTab.HOME, nav.dotFor(MainTab.HOME))
            assertEquals(nim && tab != MainTab.NIM, nav.dotFor(MainTab.NIM))
            assertFalse(nav.dotFor(MainTab.TOOLS))
            assertFalse(nav.handleDot)
            assertEquals(MainTab.entries.any(nav::dotFor), nav.copy(collapsed = true).handleDot)
        }
    }

    @Test fun homeActivityRecognizesUpdatesAndCompletionButIgnoresReplayedStateAndRemovals() {
        val line = ChatLine(role = ChatRole.ASSISTANT, text = "partial", streaming = true)
        val before = HomeActivity("session", line, setOf("existing"))
        assertFalse(before.hasUpdate(before))
        assertFalse(before.copy(reply = null, proposals = emptySet()).hasUpdate(before))
        assertFalse(before.copy(session = "other", reply = line.copy(text = "history")).hasUpdate(before))
        assertFalse(before.copy(reply = line.copy(text = "")).hasUpdate(before))
        assertTrue(before.copy(reply = line.copy(text = "updated")).hasUpdate(before))
        assertTrue(before.copy(reply = line.copy(streaming = false)).hasUpdate(before))
        assertTrue(before.copy(proposals = setOf("new")).hasUpdate(before))
    }

    @Test fun narrowHeadersKeepFullTouchTargetsAndRoomForTheirLabel() {
        assertEquals(48.dp, ChatHeader.action)
        for (scale in listOf(1f, 1.3f, 2f)) {
            val header = ChatHeader.forSpace(320.dp, scale)
            assertEquals(ChatHeader.COMPACT, header)
            val home = 320.dp - ChatHeader.action * 3 - header.homeGutter * 2 - SunaroSpace.xs * 2
            assertEquals(152.dp, home)
            assertEquals(112.dp, 320.dp - ChatHeader.action * 4 - header.nimGutter * 2)
        }
        assertEquals(ChatHeader.REGULAR, ChatHeader.forSpace(412.dp, 1f))
    }

    @Test fun concreteTextOnlyAndNoPrivateOrPausedMaterial() {
        val lines = exchange()
        val box = Mailbox(messages = lines)
        val offer = requireNotNull(PlanDiscussion.nimOffer(box))
        assertEquals("复习计划", offer.title)
        assertEquals(outline, offer.body)
        assertNull(PlanDiscussion.nimOffer(box.copy(paused = true)))
        assertNull(PlanDiscussion.nimOffer(box.copy(pauseRevision = -1)))
        assertNull(PlanDiscussion.nimOffer(box.copy(messages = lines.take(1))))
        val reply = lines.last()
        for (other in listOf(
            reply.copy(chatOnly = true), reply.copy(textReplyTo = null), reply.copy(textReplyTo = 12),
            reply.copy(proactive = true), reply.copy(fromHome = true), reply.copy(thread = "thought"),
            reply.copy(taskId = "task"), reply.copy(projectRef = "project"), reply.copy(offerClosed = true),
            reply.copy(text = outline + "\n密码"), reply.copy(text = "Which subjects would you like to cover? ".repeat(3))
        )) assertNull(PlanDiscussion.nimOffer(box.copy(messages = listOf(lines.first(), other))))
        for (ask in listOf(lines.first().copy(chatOnly = true), Letter("不要制卡片，给我复习计划", 10, mine = true),
            Letter("password study plan", 10, mine = true), Letter("No cards, just a plan", 10, mine = true))) {
            assertNull(PlanDiscussion.nimOffer(box.copy(messages = listOf(ask, reply))))
        }
        val revised = requireNotNull(PlanDiscussion.nimOffer(box.copy(
            messages = lines + exchange("第二项改成背单词", "好的，第二项改成背十个新的英语单词。", 20))))
        assertNotEquals(offer.id, revised.id)
        assertTrue(revised.body.startsWith(outline))
    }

    @Test fun englishPlansStillRequireConcreteSteps() {
        for ((question, answer) in listOf(
            "Help me make a study plan" to "Monday: Read a chapter\nTuesday: Review the notes",
            "Create an itinerary" to "Day 1 Visit the coast\nDay 2 Walk the trails",
            "Build a roadmap" to "Week 1 Draft the pages\nWeek 2 Test the layout",
            "Make a schedule" to "09:00 Read a chapter\n10:30 Review the notes"
        )) {
            assertEquals(answer, PlanDiscussion.nimOffer(Mailbox(messages = exchange(question, answer)))?.body)
        }
    }

    @Test fun onlyTheFinalDeliveredBubbleCanOfferTheWholePlan() {
        val question = Letter("Give me a checklist", 100L, mine = true)
        val parts = listOf("Travel checklist", "- Pack a jacket", "- Bring a map")
        val first = Mailbox(messages = listOf(question)).receiveFirst(
            PartnerReply(parts), 200L, LetterAccess(), textReplyTo = question.time)
        assertNull(PlanDiscussion.nimOffer(first))
        val second = first.pending!!.advance(first, first.pending!!.due)
        assertNull(PlanDiscussion.nimOffer(second))
        assertNull(PlanDiscussion.nimOffer(second.copy(pending = null)))
        val last = second.pending!!.advance(second, second.pending!!.due)
        val plan = requireNotNull(PlanDiscussion.nimOffer(last))
        assertEquals(parts.joinToString("\n"), plan.body)
        val home = listOf(ChatLine(role = ChatRole.USER, text = question.text),
            ChatLine(role = ChatRole.ASSISTANT, text = plan.body, tags = mapOf("planSource" to "home")))
        assertEquals(plan.id, PlanDiscussion.offer("home", home)?.id)
    }

    @Test fun realNimConsentSurvivesChatDeletionButNeverAuthorizesActions() = runBlocking {
        withTimeout(10_000L) {
            val store = store()
            val settings = CoreSettingsRepository(store)
            val config = BrainConfig("https://fixture.invalid", "offline-test")
            val grant = LetterAccess().allowModel(requireNotNull(LetterTarget.api(config)).id, 1)
            check(settings.update { it.copy(brain = config) })
            check(settings.update { it.copy(letters = grant) })
            val answer = outline + "\n3. 检查答案"
            val model = object : BrainProvider, MailDelivery {
                override val mode = BrainMode.CLOUD
                override fun isReady() = true
                override fun stream(request: BrainRequest) = flow {
                    emit(BrainChunk.Token(answer))
                    emit(BrainChunk.Done)
                }
                override fun schedule(time: Long) = Unit
                override fun dismiss() = Unit
                override fun notifyUser() = Unit
            }
            val service = LetterBox(model, { "" }, { arrayOf("Nim") }, settings, store,
                BrainRouter(model, MimicBrain()), SessionRepository(store), this)
            val recipient = requireNotNull(ProjectRecipient.from(grant, service.target()))
            val deck = PlanCards(store, this)
            assertTrue(service.continueChat("帮我制定复习计划", recipient))
            service.busy.first { !it }
            val stale = requireNotNull(PlanDiscussion.nimOffer(service.state.value))
            assertTrue(deck.shelf.value.cards.isEmpty())
            service.pause(true).join()
            assertFalse(service.resolvePlan(deck, stale, true))
            service.pause(false).join()
            assertFalse(service.resolvePlan(deck, stale, true))
            val fresh = requireNotNull(PlanDiscussion.nimOffer(service.state.value))
            assertTrue(service.resolvePlan(deck, fresh, true))
            assertFalse(service.resolvePlan(deck, fresh, true))
            service.clear().join()
            assertTrue(service.state.value.messages.isEmpty())
            val card = PlanCards(store(), this).shelf.value.cards.single()
            assertEquals(answer, card.body)
            assertFalse(store.fileFor("plan-shelf").readText().contains("复习计划"))
            assertTrue(service.sendPlan(card))
            service.busy.first { !it }
            val quoted = service.state.value
            assertEquals(card.quote(), quoted.messages.first().text)
            assertTrue(quoted.messages.all { it.chatOnly })
            assertNull(PlanDiscussion.nimOffer(quoted))
            assertTrue(quoted.tasks.isEmpty() && quoted.grants.isEmpty() && quoted.thoughts.isEmpty())
            assertEquals(answer, service.voiceAnswer("帮我制定复习计划", grant))
            assertNull(PlanDiscussion.nimOffer(service.state.value))
            val tasks = PlanCardTodos.extractLines(card.body, card.title)
            assertEquals(listOf("阅读第一章", "完成练习题", "检查答案"), tasks)
            assertTrue(service.tasks.saveChecklistLines(tasks))
            assertEquals(tasks.joinToString("\n"), service.state.value.tasks.single().goal)
        }
    }

    @Test fun unreadablePinsDoNotCrashOrGetOverwritten() {
        val store = store()
        val file = store.fileFor("feature-pins")
        file.writeText("[broken")
        val pins = FeaturePins(store)
        assertTrue(pins.load().isEmpty())
        assertNull(pins.toggle(Feature.PLANS))
        assertEquals("[broken", file.readText())
    }

    @Test fun searchMatchesBothLanguagesAndPinsSurviveReopeningInStableOrder() {
        val features = listOf(
            FeatureText(Feature.MAIL, "邮件", "看邮件、写回信", "Email\nRead and reply"),
            FeatureText(Feature.PLANS, "计划卡包", "引用到主页或 Nim", "Plan cards\nBrowse saved plans"),
            FeatureText(Feature.NOTES, "笔记本", "整理内容", "Notebook\nCapture and organize ideas")
        )
        fun ids(term: String, pins: Set<String> = emptySet()) = features.matching(term, pins).map { it.feature }
        assertEquals(listOf(Feature.MAIL), ids("  回信 "))
        assertEquals(listOf(Feature.NOTES), ids("笔记"))
        assertEquals(listOf(Feature.PLANS), ids("PLAN CaRdS"))
        assertEquals(listOf(Feature.NOTES), ids("Organize"))
        assertTrue(ids("missing").isEmpty())
        assertEquals(setOf(Feature.VIDEO_CALL, Feature.BRIEF, Feature.MAIL, Feature.HOME, Feature.PLANS,
            Feature.NOTES, Feature.GALLERY, Feature.VAULT, Feature.HISTORY, Feature.TEMPORARY, Feature.MARKET,
            Feature.INFO, Feature.SETTINGS, Feature.ACTIVITY, Feature.PROJECTS, Feature.GUIDE), Feature.entries.toSet())
        assertEquals(R.string.ui_vault_title, Feature.VAULT.title)
        val pins = FeaturePins(store())
        assertTrue(pins.load().isEmpty())
        assertNotNull(pins.toggle(Feature.NOTES))
        assertNotNull(pins.toggle(Feature.PLANS))
        val reopened = FeaturePins(store())
        assertEquals(listOf(Feature.PLANS, Feature.NOTES, Feature.MAIL), ids("", reopened.load()))
        assertEquals(listOf(Feature.MAIL), ids("Email", reopened.load()))
        assertNotNull(reopened.toggle(Feature.PLANS))
        assertEquals(listOf(Feature.NOTES, Feature.MAIL, Feature.PLANS), ids(" ", pins.load()))
        assertNotNull(reopened.toggle(Feature.NOTES))
        assertTrue(pins.load().isEmpty())
    }
}
