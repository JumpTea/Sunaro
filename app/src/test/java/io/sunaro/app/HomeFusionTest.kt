// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.letters.DictationDraft
import io.sunaro.app.core.letters.Letter
import io.sunaro.app.core.session.SessionMeta
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.ui.home.Feature
import io.sunaro.app.ui.home.appendDictation
import io.sunaro.app.ui.letters.LettersPanels
import io.sunaro.app.ui.letters.NimDraft
import io.sunaro.app.ui.letters.nimHistory
import io.sunaro.app.ui.shell.*
import org.junit.Assert.*
import org.junit.Test

class HomeFusionTest {
    private val chat = ConversationScope("chat", HomePersona.DEFAULT, "")

    @Test fun pillChangesTheRoleOrOpensTheSelectedRoleButNeverBoth() {
        var role = MainTab.NIM
        var models = 0
        var activity = 0
        fun tap(next: MainTab) = MainNavigation(role, false, {}, select = { role = it })
            .tapRole(next) { if (role == MainTab.HOME) models++ else activity++ }
        tap(MainTab.HOME)
        assertEquals(MainTab.HOME, role)
        assertEquals(0, models)
        tap(MainTab.HOME)
        assertEquals(1, models)
        tap(MainTab.NIM)
        assertEquals(MainTab.NIM, role)
        assertEquals(0, activity)
        tap(MainTab.NIM)
        assertEquals(1, activity)
    }

    @Test fun threeVideoTileRequestsSurviveTheOutgoingPageAndAreAcceptedOnlyOnceByTheOrigin() {
        val requests = ConversationRequests()
        for (origin in listOf(MainTab.HOME, MainTab.NIM)) repeat(3) {
            val pending = requests.open(Feature.VIDEO_CALL.destination(origin, chat))
            assertEquals(ConversationAction.VIDEO, pending.action)
            assertNull(requests.destination(MainTab.TOOLS, chat, active = true))
            assertNull(requests.destination(origin, chat, active = false))
            assertNull(requests.destination(if (origin == MainTab.NIM) MainTab.HOME else MainTab.NIM, chat, true))
            assertSame(pending, requests.destination(origin, chat, active = true))
            var starts = 0
            assertTrue(requests.accept(pending, chat) { starts++ })
            assertFalse(requests.accept(pending, chat) { starts++ })
            assertEquals(1, starts)
            assertNull(requests.destination(origin, chat, true))
        }
    }

    @Test fun changedConversationAndSupersededCallbacksCannotStartACamera() {
        val requests = ConversationRequests()
        val old = requests.open(MainTab.HOME, chat, ConversationAction.VIDEO)
        val newer = requests.open(MainTab.HOME, chat, ConversationAction.VOICE)
        requests.cancel(old)
        assertFalse(requests.accept(old, chat) { fail() })
        assertSame(newer, requests.destination(MainTab.HOME, chat, true))
        for (other in listOf(chat.copy(session = "another"), chat.copy(persona = HomePersona.NATIVE),
            chat.copy(cardId = "other"))) {
            val pending = requests.open(MainTab.HOME, chat, ConversationAction.VIDEO)
            assertNull(requests.destination(MainTab.HOME, other, true))
            assertFalse(requests.accept(pending, other) { fail() })
            assertNull(requests.destination(MainTab.HOME, chat, true))
        }
    }

    @Test fun leavingTheDestinationOrChangingTheConversationInvalidatesAnUnstartedCall() {
        val requests = ConversationRequests()
        for (away in listOf(MainTab.NIM, MainTab.TOOLS, null)) {
            val call = requests.open(Feature.VIDEO_CALL.destination(MainTab.HOME, chat))
            requests.retainFor(MainTab.HOME, chat)
            assertSame(call, requests.pending)
            requests.retainFor(away, chat)
            assertFalse(requests.accept(call, chat) { fail() })
        }
        requests.open(MainTab.NIM, chat, ConversationAction.VOICE)
        requests.retainFor(MainTab.NIM, chat.copy(session = "another"))
        assertNull(requests.pending)
    }

    @Test fun importantIsDifferentFromUnhandledAndViewingNeverHandlesOrHidesNewItems() {
        val attention = SummaryAttention()
        val item = InfoItem("a", InfoSourceKind.NOTIFICATION, "sender", "App", "Subject", "", 4L)
        val items = listOf(item)
        val weights = mapOf("sender" to .9)
        assertFalse(attention.hasNew(items, emptyMap()))
        assertFalse(attention.hasNew(items, mapOf("sender" to .5)))
        assertFalse(attention.hasNew(listOf(item.copy(handled = true)), weights))
        assertTrue(attention.hasNew(items, weights))
        attention.viewed(items, weights)
        assertFalse(attention.hasNew(items, weights))
        assertFalse(item.handled)
        assertTrue(attention.hasNew(items + item.copy(id = "b"), weights))
        assertTrue(attention.hasNew(listOf(item.copy(id = "call", kind = InfoSourceKind.CALL_LOG, title = "未接来电")), emptyMap()))
    }

    @Test fun privateChatsCannotReachPersonalSummaryPlansOrUnrelatedHistory() {
        val main = SessionMeta("main", SessionScope.MAIN, "regular")
        val whale = main.copy(scope = SessionScope.WHALE)
        val card = main.copy(scope = SessionScope.CARD, cardId = "one")
        assertTrue(chat.shows(main))
        assertFalse(chat.shows(card))
        assertTrue(chat.allows(Feature.INFO))
        assertTrue(chat.allows(Feature.HOME))
        for (scope in listOf(chat.copy(session = "temporary-one"), chat.copy(persona = HomePersona.WHALE),
            chat.copy(persona = HomePersona.NATIVE), chat.copy(persona = HomePersona.CARD, cardId = "one"))) {
            assertFalse(scope.shows(main))
            assertFalse(scope.allows(Feature.INFO))
            assertFalse(scope.allows(Feature.HISTORY))
            assertFalse(scope.allows(Feature.PLANS))
        }
        assertTrue(chat.copy(persona = HomePersona.WHALE).shows(whale))
        val selected = chat.copy(persona = HomePersona.CARD, cardId = "one")
        assertTrue(selected.shows(card))
        assertFalse(selected.shows(card.copy(cardId = "two")))
    }

    @Test fun composingIncludingAttachmentsNeverStartsMediaEvenWithOnlyWhitespace() {
        assertTrue(canOfferLiveCalls("", attached = false, busy = false))
        assertFalse(canOfferLiveCalls("", attached = true, busy = false))
        assertFalse(canOfferLiveCalls(" ", attached = false, busy = false))
        assertFalse(canOfferLiveCalls("draft", attached = false, busy = false))
        assertFalse(canOfferLiveCalls("", attached = false, busy = true))
        assertEquals("existing\nnew", appendDictation("existing", " new "))
    }

    @Test fun nimAndChatDraftsSurviveTabChangesWithoutCrossingIntoEmbeddedMail() {
        val home = HomeDrafts { "chat" }
        val nim = NimDraft()
        val first = LettersPanels(nim)
        home.edit("chat", "Chat text")
        first.composeDraft("Nim text", skill = true)
        val embedded = LettersPanels()
        assertEquals("", embedded.draft)
        embedded.draft = "other"
        val next = LettersPanels(nim)
        assertTrue(next.skillDraft)
        assertEquals("Nim text", next.draft)
        assertEquals("Chat text", home["chat"])
        next.draft = ""
        assertEquals("", LettersPanels(nim).draft)
        assertEquals("other", embedded.draft)
    }

    @Test fun nimDestinationsOpenTheRequestedPanelOrCallWithoutSubmittingAnyText() {
        ConversationAction.entries.forEach { action ->
            val panels = LettersPanels()
            panels.draft = "retained"
            panels.openDestination(action)
            assertEquals(action == ConversationAction.ACTIVITY, panels.activity != null)
            assertEquals(action == ConversationAction.PROJECTS, panels.project != null)
            assertEquals(action == ConversationAction.DRAWER, panels.drawer)
            assertEquals(action == ConversationAction.VIDEO, panels.requestedNimVideo)
            assertEquals(action in setOf(ConversationAction.VIDEO, ConversationAction.VOICE), panels.conversation)
            assertEquals("retained", panels.draft)
        }
    }

    @Test fun nimHistoryContainsOnlyVisibleReceiptsAndFindsTheExactOccurrence() {
        val earlier = Letter("Report", 1L, mine = true)
        val placeholder = Letter("Scheduled", 2L, taskId = "task", scheduledFor = 10L)
        val report = Letter("Report", 3L, taskId = "task")
        val other = Letter("Other", 3L)
        val messages = listOf(earlier, placeholder, report, other)
        assertEquals(listOf(other, report, earlier), nimHistory(messages, ""))
        assertSame(report, nimHistory(messages, " repoRT ").first())
        assertTrue(nimHistory(messages, "scheduled").isEmpty())
    }

    @Test fun temporaryTextCanTravelBetweenTabsButNeverEntersTheSessionMap() {
        val id = "temporary-session"
        val drafts = HomeDrafts { id }
        val temporary = TemporaryInput()
        val editor = drafts.Editor(id, temporary)
        editor.edit("ephemeral")
        val fresh = drafts.Editor(id, temporary)
        assertEquals("ephemeral", fresh.text)
        fresh.edit("newer")
        editor.close()
        editor.edit("late")
        assertEquals("newer", fresh.text)
        assertEquals("", drafts[id])
        assertEquals("", drafts.Editor(id, TemporaryInput()).text)
    }

    @Test fun anOutgoingEditorCannotChangeOrSubmitAVisibleDraftDuringATransition() {
        val drafts = HomeDrafts { "chat" }
        val first = drafts.Editor("chat")
        first.edit("ready")
        first.active = false
        first.edit("stale")
        assertFalse(first.submit("ready") { fail(); true })
        val visible = drafts.Editor("chat")
        assertEquals("ready", visible.text)
        visible.edit("updated")
        first.close()
        assertFalse(first.active)
        first.active = true
        first.edit("late")
        assertEquals("updated", visible.text)
    }

    @Test fun appendingDictationKeepsAnOrdinaryDraftUsableWithAttachmentsButPreservesPrivateScope() {
        fun reviewed(text: String) = DictationDraft(text).apply {
            assertTrue(start(34, available = true, permission = true, foreground = true))
            assertEquals("extra", review("extra"))
        }
        val nim = NimDraft()
        val panels = LettersPanels(nim)
        panels.draft = "existing"
        panels.beginDictation()
        assertTrue(panels.dictate)
        assertFalse(panels.inlineDictation)
        val speech = reviewed(panels.draft)
        assertTrue(panels.confirmDictation(speech, "extra", connectorActive = false))
        assertFalse(panels.confirmDictation(speech, "extra", connectorActive = false))
        assertFalse(panels.protectedInput)
        nim.clearProtected()
        assertEquals("existing\nextra", panels.draft)
        panels.beginDictation()
        val stale = reviewed(panels.draft)
        panels.draft = "replacement"
        assertFalse(panels.confirmDictation(stale, "extra", connectorActive = true))
        assertEquals("replacement", panels.draft)
        assertTrue(panels.confirmDictation(reviewed(panels.draft), "extra", connectorActive = true))
        panels.beginDictation()
        assertTrue(panels.confirmDictation(reviewed(panels.draft), "extra", connectorActive = false))
        assertTrue(panels.protectedInput)
        nim.clearProtected()
        assertEquals("", panels.draft)
        panels.beginDictation(fromVoiceMessage = true)
        assertTrue(panels.confirmDictation(reviewed(""), "extra", connectorActive = false))
        assertTrue(panels.protectedInput)
        nim.clearProtected()
        panels.beginDictation()
        assertTrue(panels.inlineDictation)
        assertFalse(panels.dictate)
    }

    @Test fun clearingProtectedNimInputWhileAwayDoesNotEraseAnOrdinaryDraft() {
        val nim = NimDraft()
        nim.composeDraft("ordinary", skill = true)
        nim.clearProtected()
        assertEquals("ordinary", nim.draft)
        nim.protectedInput = true
        nim.clearProtected()
        assertEquals("", nim.draft)
        assertFalse(nim.skillDraft)
        assertFalse(nim.protectedInput)
    }

    @Test fun nimToolsKeepTheirOwnDestinationWhenChatIsIndependentOrTemporary() {
        for (scope in listOf(chat.copy(persona = HomePersona.NATIVE), chat.copy(session = "temporary-new"))) {
            for (feature in listOf(Feature.PLANS, Feature.ACTIVITY, Feature.PROJECTS, Feature.INFO)) {
                assertFalse(scope.allows(feature, MainTab.HOME))
                assertTrue(scope.allows(feature, MainTab.NIM))
            }
            assertTrue(scope.allows(Feature.VIDEO_CALL, MainTab.NIM))
            assertFalse(scope.allows(Feature.TEMPORARY, MainTab.NIM))
            assertFalse(scope.allows(Feature.HISTORY, MainTab.NIM))
        }
        for (feature in listOf(Feature.PROJECTS, Feature.ACTIVITY)) {
            assertEquals(MainTab.NIM, feature.destination(MainTab.HOME, chat).tab)
        }
    }
}
