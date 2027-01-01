// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.evolution.LongTermFact
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import java.time.LocalDateTime
import java.time.ZoneId
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class PartnerMemoryTest {
    private val book = PartnerMemory(20, "service", learning = true)

    @Test fun oldGuidanceIsEditableOfflineAndOnlyBecomesActiveForTheReviewedGrant() {
        val grant = LetterAccess(since = 10, destination = "service", cloudSince = 20)
        val old = CoreJson.decodeFromString(Mailbox.serializer(), """{"guidance":"old"}""")
        val migrated = old.reconcileProjects(grant.offline(), 21)
        assertEquals("old", old.currentGuidance().text)
        assertEquals("old", migrated.workGuidance.text)
        assertTrue(migrated.guidance.isEmpty())
        assertFalse(migrated.workGuidance.approved(grant))
        assertEquals(migrated, migrated.reconcileProjects(grant, 22))
        val draft = requireNotNull(migrated.workGuidance.edit("local", grant.offline(), false))
        assertTrue(draft.draft)
        assertFalse(draft.approved(grant))
        assertNull(draft.edit("local", grant.offline(), true))
        assertNull(draft.edit("a".repeat(601), grant, true))
        assertNull(draft.edit("broken\uD800", grant, true))
        val confirmed = requireNotNull(draft.edit(draft.text, grant, true))
        assertTrue(confirmed.approved(grant))
        assertFalse(confirmed.approved(grant.copy(cloudSince = 21)))
        assertFalse(confirmed.approved(grant.copy(destination = "other")))
        assertFalse(confirmed.approved(grant.stop()))
        assertEquals(WorkGuidance(), confirmed.edit(" ", grant.stop(), true))
        assertNotEquals(confirmed, confirmed.edit(confirmed.text, grant, true))
        val box = migrated.copy(workGuidance = confirmed)
        assertEquals(confirmed, box.reconcileProjects(grant, 22).workGuidance)
        assertEquals(WorkGuidance(), box.reconcileProjects(grant.copy(cloudSince = 21), 22).workGuidance)
        assertEquals(box, CoreJson.decodeFromString(Mailbox.serializer(),
            CoreJson.encodeToString(Mailbox.serializer(), box)))
    }

    @Test fun replacingConflictingManualMemoryRequiresExactPreviewAndDoesNotTakeAnotherSlot() {
        var manual = requireNotNull(book.store("我喜欢骑车。", 21))
        repeat(15) { manual = requireNotNull(manual.store("独立记录 $it", 22)) }
        val conflict = manual.learn("我不喜欢骑车", 23)
        val proposed = conflict.suggestions.single()
        val preview = conflict.conflicts(proposed.text, proposed)
        assertEquals("我喜欢骑车。", preview.single().text)
        assertNull(conflict.store(proposed.text, 24, proposed))
        assertNull(conflict.store(proposed.text, 24, proposed, listOf(preview.single().copy(savedAt = 25))))
        val resolved = requireNotNull(conflict.store(proposed.text, 24, proposed, preview))
        assertEquals(16, resolved.saved.size)
        assertTrue(resolved.suggestions.isEmpty())
        assertEquals(listOf("我不喜欢骑车"), resolved.select("骑车", emptyList()))
        assertFalse(resolved.saved.first().suggested)
        assertNull(resolved.store(proposed.text, 25, proposed, preview))
    }

    @Test fun manualCorrectionsOverrideConflictingLearnedAndSharedFacts() {
        val manual = requireNotNull(book.store("请回复简短", 22)).copy(shareHome = true)
        val pending = manual.learn("我希望你回复详细", 25).learn("我希望你回答详细", 26)
        assertEquals("我希望你回答详细", pending.suggestions.single().text)
        assertEquals(pending, pending.learn("我希望你回复详细", 23))
        val shared = LongTermFact("example", "偏好", "我希望你回答详细", updatedAt = 31)
        val learned = NimMemory("请回复详细", 20, suggested = true)
        val previous = pending.copy(saved = pending.saved + learned)
        assertEquals(listOf("请回复简短"), previous.select("回答详细", listOf(shared)))
        val edited = requireNotNull(pending.store("请回答简洁", 30, pending.saved.single()))
        assertTrue(edited.suggestions.isEmpty())
        assertEquals(edited, edited.learn("我希望你回答详细", 29))
        val reaffirmed = requireNotNull(book.store("我喜欢骑车", 22))
            .learn("我不喜欢骑车", 24).learn("我喜欢骑车", 25)
        assertTrue(reaffirmed.suggestions.isEmpty())
        assertEquals(1, reaffirmed.saved.size)
        assertEquals(book.copy(since = 0), book.copy(since = 0).learn("我喜欢骑车", 25))
        assertNull(book.store("invalid\uDC00", 23))
    }

    @Test fun noLearningBeforePermissionOrFromSensitiveExamples() {
        val legacy = CoreJson.decodeFromString(Mailbox.serializer(), """{"guidance":"old"}""")
        assertFalse(legacy.memory.learning)
        assertTrue(legacy.memory.saved.isEmpty())
        assertEquals(book, book.learn("我喜欢骑车", 19))
        assertTrue(book.copy(enabled = false).learn("我喜欢骑车", 30).suggestions.isEmpty())
        for (text in listOf("我喜欢的密码是123", "我喜欢骑车吗？", "如果我喜欢骑车", "我喜欢骑车但不要记住", "我喜欢 https://example.org")) {
            assertEquals(book, book.learn(text, 35))
        }
        assertFalse(book.active(LetterAccess(since = 1, cloudSince = 21, destination = "service")))
        assertFalse(book.active(LetterAccess(since = 1, cloudSince = 20, destination = "new")))
    }

    @Test fun automaticLearningAndCorrectionsRespectManualOverrides() {
        val next = book.learn("我喜欢骑车", 21).learn("我喜欢骑车", 22)
        assertEquals(listOf("我喜欢骑车"), next.select("骑车", emptyList()))
        val saved = requireNotNull(next.store("我喜欢骑车", 24, next.saved.single()))
        assertFalse(saved.saved.single().suggested)
        val conflict = saved.learn("我不喜欢骑车", 25)
        assertEquals(saved.saved, conflict.saved)
        assertEquals("我不喜欢骑车", conflict.suggestions.single().text)
        assertEquals("我不喜欢骑车", next.learn("我不喜欢骑车", 26).saved.single().text)
        assertTrue(saved.suggestions.isEmpty())
        assertEquals(listOf("我喜欢骑车"), saved.select("骑车旅行", emptyList()))
        assertTrue(saved.select("推荐一本书", emptyList()).isEmpty())
        val corrected = requireNotNull(saved.store("我喜欢游泳", 25, saved.saved.single()))
        assertEquals(1, corrected.saved.size)
        assertTrue(corrected.select("骑车", emptyList()).isEmpty())
        assertNull(corrected.store("重复修改", 26, saved.saved.single()))
        assertTrue(corrected.copy(enabled = false).select("游泳", emptyList()).isEmpty())
    }

    @Test fun linksDoNotFollowEditedDeletedOrOtherPageContent() {
        val item = LongTermFact("i", "偏好", "喜欢骑车", updatedAt = 33)
        val following = book.copy(shareHome = true)
        assertEquals(listOf(item.summary), following.select("骑车", listOf(item)))
        assertTrue(following.select("骑车", emptyList()).isEmpty())
        assertTrue(following.select("骑车", listOf(item.copy(sourceScope = "NOTEBOOK"))).isEmpty())
        val linked = book.copy(links = listOf(MemoryLink.of(item)))
        assertEquals(listOf(item.summary), linked.select("骑车", listOf(item)))
        assertTrue(linked.linked(emptyList()).isEmpty())
        assertTrue(linked.linked(listOf(item.copy(summary = "喜欢游泳"))).isEmpty())
        assertTrue(linked.linked(listOf(item.copy(updatedAt = 34))).isEmpty())
        assertTrue(linked.linked(listOf(item.copy(sourceScope = "NOTEBOOK"))).isEmpty())
        assertFalse(CoreJson.encodeToString(PartnerMemory.serializer(), linked).contains(item.summary))
    }

    @Test fun storageAndRetrievalAreBounded() {
        var state = book
        repeat(16) { state = requireNotNull(state.store("回答偏好 $it", it.toLong())) }
        assertNull(state.store("更多内容", 20))
        assertEquals(3, state.select("回答", emptyList()).size)
        repeat(8) { state = state.learn("我喜欢旅行 $it", 30) }
        assertEquals(5, state.suggestions.size)
    }

    @Test fun revokingMainWhileNimThinksDiscardsTheReplyAndLeavesTheOriginalFact() {
        val dir = Files.createTempDirectory("nim_sharing_test").toFile()
        try {
            runBlocking {
                val store = JsonStore(dir)
                val settings = CoreSettingsRepository(store)
                val memory = MemoryStore(store) { settings.current().access }
                val sessions = SessionRepository(store)
                val session = sessions.createSession(SessionScope.MAIN).id
                val config = BrainConfig("https://fixture.invalid", "fixture")
                val time = LocalDateTime.of(2026, 1, 10, 10, 0)
                    .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                val grant = LetterAccess(since = time, cloudSince = time, notify = true,
                    destination = LetterTarget.api(config)!!.id)
                settings.update { it.copy(brain = config) }
                settings.update { it.copy(letters = grant) }
                val shared = "回答请先说结论"
                assertTrue(memory.editFact(null, shared))
                val mail = LetterPolicy.queue(Mailbox(memory = PartnerMemory(time, grant.destination, shareHome = true)),
                    "我打算练琴", session, time, grant)
                assertTrue(store.write("letters", Mailbox.serializer(), mail))
                val requests = mutableListOf<BrainRequest>()
                val cloud = object : BrainProvider {
                    override val mode = BrainMode.CLOUD
                    override fun isReady() = true
                    override fun stream(request: BrainRequest) = flow {
                        requests += request
                        settings.update { it.copy(access = it.access.copy(sharedPages = it.access.sharedPages - "MAIN")) }
                        emit(BrainChunk.Token("迟到的回复"))
                        emit(BrainChunk.Done)
                    }
                }
                val delivery = object : MailDelivery {
                    override fun schedule(time: Long) = Unit
                    override fun dismiss() = Unit
                    override fun notifyUser() = fail("应当丢弃迟到的回复")
                }
                val box = LetterBox(delivery, { "fixture" }, { arrayOf("fixture") }, settings, store,
                    BrainRouter(cloud, MimicBrain()), sessions, this, memory.profile) { mail.due }
                box.deliver()
                assertFalse(shared in requests.single().turns.last().content)
                assertTrue(box.availableFacts().isEmpty())
                assertTrue(box.state.value.messages.isEmpty())
                assertEquals(shared, memory.profile.value.facts.single().summary)
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
