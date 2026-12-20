// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.flow
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionTitleGenerator
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.ui.shell.HomeDrafts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HomeDraftsTest {
    @get:Rule val directory = TemporaryFolder()
    private var session = "first"
    private val drafts = HomeDrafts { session }

    @Test fun draftsFollowEachSessionAndIgnoreLateEdits() {
        val first = "  一行\n再写一行 🌙  "
        drafts.edit(session, first)
        session = "second"
        assertEquals("", drafts[session])
        drafts.edit(session, "two")
        drafts.edit("first", "late IME callback")
        assertFalse(drafts.submit("first", first) { error("wrong session") })
        assertEquals("two", drafts[session])
        session = "first"
        assertEquals(first, drafts[session])
        assertEquals("two", drafts["second"])
    }

    @Test fun onlyAnAcceptedCurrentDraftIsCleared() {
        drafts.edit(session, "  hello  ")
        assertFalse(drafts.submit(session, "old text") { error("obsolete editor") })
        assertFalse(drafts.submit(session, drafts[session]) { false })
        assertEquals("  hello  ", drafts[session])
        assertTrue(drafts.submit(session, drafts[session]) { it == "hello" })
        assertEquals("", drafts[session])
        assertFalse(drafts.submit(session, "  hello  ") { error("sent twice") })
        drafts.edit(session, "  ")
        assertFalse(drafts.submit(session, drafts[session]) { error("blank") })
        drafts.edit(session, "")
        assertEquals("", drafts[session])
    }

    @Test fun deletionDropsOnlyThatSessionAndNothingSurvivesANewOwner() {
        drafts.edit(session, "one")
        session = "second"
        drafts.edit(session, "two")
        drafts.discard("first")
        drafts.edit("first", "late")
        assertEquals("", drafts["first"])
        assertEquals("two", drafts["second"])
        val reopened = HomeDrafts { session }
        assertEquals("", reopened[session])
    }

    @Test fun temporaryTextNeverEntersTheSessionMap() {
        drafts.edit(session, "normal")
        session = "temporary-demo"
        drafts.edit(session, "ephemeral")
        assertEquals("", drafts[session])
        assertFalse(drafts.submit(session, "ephemeral") { error("temporary text in normal draft") })
        assertEquals("normal", drafts["first"])
    }

    @Test fun disposedEditorStaysInvalidWhenTheSameConversationReopens() {
        val old = drafts.Editor(session)
        old.edit("remember this")
        old.close()
        session = "second"
        val other = drafts.Editor(session)
        assertEquals("", other.text)
        other.edit("second draft")
        other.close()
        session = "first"
        val reopened = drafts.Editor(session)
        assertEquals("remember this", reopened.text)
        reopened.edit("latest")
        old.edit("stale")
        assertFalse(old.submit("latest") { error("disposed keyboard sent") })
        assertEquals("latest", reopened.text)
        assertEquals("second draft", drafts["second"])
    }

    @Test fun temporaryEditorRejectsStaleSubmissionsAndReleasesTextOnClose() {
        session = "temporary-test"
        val editor = drafts.Editor(session)
        editor.edit("draft")
        editor.edit("changed")
        assertFalse(editor.submit("draft") { error("old text") })
        assertTrue(editor.submit("changed") { editor.edit("new"); true })
        assertEquals("new", editor.text)
        assertEquals("", drafts[session])
        session = "first"
        assertFalse(editor.submit("new") { error("leaked temporary message") })
        editor.close()
        assertEquals("", editor.text)
        assertEquals("", drafts[session])
    }

    @Test fun editDuringSendIsNotLostAndTemporaryDraftIsNeverRestored() {
        val regular = drafts.Editor(session)
        regular.edit("one")
        assertTrue(regular.submit("one") { regular.edit("two"); true })
        assertEquals("two", regular.text)
        session = "temporary-test"
        val first = drafts.Editor(session)
        first.edit("one")
        assertFalse(first.submit("one") { false })
        assertEquals("one", first.text)
        first.close()
        val fresh = drafts.Editor(session)
        assertEquals("", fresh.text)
        fresh.edit("other")
        assertTrue(fresh.submit("other") { true })
        assertEquals("", fresh.text)
        assertEquals("two", drafts["first"])
    }

    @Test fun homeSemanticRoutingDoesNotRequirePhrasesOrAllowLateResults() = runBlocking {
        val store = JsonStore(directory.root)
        val sessions = SessionRepository(store)
        val requests = mutableListOf<BrainRequest>()
        var choice = "WRITE"
        var during: () -> Unit = {}
        val cloud = object : BrainProvider {
            override val mode = BrainMode.CLOUD
            override fun isReady() = true
            override fun stream(request: BrainRequest) = flow {
                requests.add(request)
                during()
                emit(BrainChunk.Token(choice.take(2)))
                emit(BrainChunk.Token(choice.drop(2)))
                if (choice != "TODAY") emit(BrainChunk.Done)
            }
        }
        val router = BrainRouter(cloud, MimicBrain())
        val engine = ConversationEngine(router, SignalBus(), MemoryStore(store), sessions,
            SessionTitleGenerator(router, sessions), this)
        val session = engine.activeSessionId.value
        val text = "另起一封给 test@example.org"
        val safe = requireNotNull(AgentIntent.modelText(text, null))
        val intent = requireNotNull(engine.interpretHome(session, safe))
        assertEquals(AgentTool.WRITE, intent.tool)
        assertTrue(requests.single().turns.none { "test@example.org" in it.content })
        choice = "CHAT"
        assertEquals(AgentTool.CHAT, engine.interpretHome(session, "开灯这句话翻成英文")?.tool)
        choice = "TODAY"
        assertEquals(null, engine.interpretHome(session, "看看今天的"))
        choice = "CONTROL"
        during = { engine.newSession() }
        assertEquals(null, engine.interpretHome(session, "让屋里亮堂点"))
        assertFalse(engine.sendDraft(session, text, intent))
    }

    @Test fun conversationRejectsAnOldComposerEvenAfterTheUiChecksIt() {
        val store = JsonStore(directory.root)
        val sessions = SessionRepository(store)
        val router = BrainRouter(cloud = MimicBrain(), mimic = MimicBrain())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val engine = ConversationEngine(
                router, SignalBus(), MemoryStore(store), sessions, SessionTitleGenerator(router, sessions), scope
            )
            val first = engine.activeSessionId.value
            engine.newSession()
            val second = engine.activeSessionId.value
            val before = engine.lines.value
            assertFalse(engine.sendDraft(first, "late"))
            assertFalse(engine.sendDraft(second, " "))
            assertEquals(before, engine.lines.value)
            engine.toggleTemporary()
            assertFalse(engine.sendDraft(second, "late"))
            assertTrue(engine.lines.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }
}
