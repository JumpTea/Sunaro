// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.session.*
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime
import java.time.ZoneId
import javax.crypto.KeyGenerator

class NimDeliveryTest {
    @get:Rule val temp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").generateKey()

    private class Fixture(val store: JsonStore, val scope: CoroutineScope) : BrainProvider, MailDelivery {
        val sessions = SessionRepository(store)
        val id = sessions.createSession(SessionScope.MAIN).id
        val start = LocalDateTime.of(2026, 1, 15, 10, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        var now = start
        var due = 0L
        var notices = 0
        var wake = 0L
        val config = BrainConfig("https://fixture.invalid", "test")
        val settings = CoreSettingsRepository(store)
        val grant = LetterAccess(since = start, notify = true).allowModel(LetterTarget.api(config)!!.id, start)
        val calls = mutableListOf<BrainRequest>()
        var beforeReply: suspend () -> Unit = {}
        var response = "第一件事\n第二件事\n第三件事"
        override val mode = BrainMode.CLOUD
        override fun isReady() = true
        override fun stream(request: BrainRequest) = flow {
            calls += request
            beforeReply()
            emit(BrainChunk.Token(response))
            emit(BrainChunk.Done)
        }
        override fun schedule(time: Long) { wake = time }
        override fun part(time: Long) { due = time }
        override fun dismiss() {}
        override fun notifyUser() { notices++ }

        fun open() = LetterBox(this, { "本机建议\n第二条建议" }, { arrayOf("Nim") }, settings, store,
            BrainRouter(this, MimicBrain()), sessions, scope) { now }
        val service = open()
        fun saved() = requireNotNull(store.read("letters", Mailbox.serializer()))
        suspend fun pending(reflect: Boolean = false) {
            check(settings.update { it.copy(brain = config) })
            val actual = if (reflect) grant.copy(reflectSince = start) else grant
            check(settings.update { it.copy(letters = actual) })
            val empty = Mailbox()
            val queued = if (reflect) Reflection.add(empty, "明天想学画画", id, start, actual)
                else LetterPolicy.queue(empty, "打算学画画", id, start, actual)
            check(store.write("letters", Mailbox.serializer(), queued))
            now = if (reflect) Reflection.wake(queued, start) else queued.due
            service.deliver()
            check(due > now)
        }
    }

    private fun fixture(test: suspend Fixture.() -> Unit) = runBlocking {
        Fixture(JsonStore(temp.newFolder(), HistoryCipher { key }), this).test()
    }

    @Test fun encryptedPerArrivalNoCatchUpDuplicateChargeOrStaleReadReceipt() = fixture {
        pending()
        val first = service.state.value.messages.single()
        assertEquals("第一件事", first.text)
        assertEquals(2, saved().pending!!.remaining.size)
        assertFalse(store.fileFor("letters").readText().contains("第三件事"))
        assertEquals(1, saved().attempts)
        assertEquals(1, calls.size)
        assertEquals(1, notices)
        service.read(first)
        withTimeout(5_000) { service.state.first { !it.unread } }
        now = due - 1
        assertTrue(service.deliverNext())
        assertEquals(1, saved().messages.size)
        val reopened = open()
        now += 3 * LetterPolicy.MINUTE
        coroutineScope {
            repeat(8) { launch { assertTrue(reopened.deliverNext()) } }
        }
        val second = saved()
        assertEquals(listOf("第一件事", "第二件事"), second.messages.map { it.text })
        assertTrue(second.unread)
        assertTrue(second.pending!!.due > now)
        assertEquals(now, second.messages.last().time)
        reopened.read(first)
        reopened.rememberPreference("", grant).join()
        assertTrue(saved().unread)
        now = due
        assertTrue(reopened.deliverNext())
        assertTrue(reopened.deliverNext())
        assertEquals(0L, due)
        val final = saved()
        assertEquals(3, final.messages.map { it.time }.distinct().size)
        assertEquals(1, final.messages.map { it.dispatch }.distinct().size)
        assertNull(final.pending)
        assertEquals(1, final.attempts)
        assertEquals(1, calls.size)
        assertEquals(1, notices)
        assertTrue(wake > now)
    }

    @Test fun newTurnCancelsRemainingPartsAndHistoryCannotSeeFutureContent() = fixture {
        pending()
        val late = due
        response = "好，那就先停在这里。"
        service.send("不用跟进了")
        withTimeout(5_000) { service.busy.first { !it } }
        now = late
        service.deliverNext()
        assertNull(saved().pending)
        assertEquals(0L, saved().due)
        assertEquals(listOf("第一件事", "不用跟进了", response), saved().messages.map { it.text })
        assertFalse(calls.last().turns.any { "第二件事" in it.content || "第三件事" in it.content })
        assertEquals(2, calls.size)
        assertEquals(1, notices)
    }

    @Test fun pausingAndResumingWhileThinkingCannotReleaseAnOldProactiveReply() = fixture {
        settings.update { it.copy(brain = config) }
        settings.update { it.copy(letters = grant) }
        val queued = LetterPolicy.queue(Mailbox(), "打算学画画", id, start, grant)
        check(store.write("letters", Mailbox.serializer(), queued))
        now = queued.due
        beforeReply = {
            service.pause(true).join()
            service.pause(false).join()
        }
        service.deliver()
        assertEquals(1, calls.size)
        assertEquals(1, saved().attempts)
        assertEquals(0, notices)
        assertEquals(0L, saved().received)
        assertNull(saved().pending)
        assertTrue(saved().messages.isEmpty())
    }

    @Test fun imminentHomeSuggestionAndUndeliveredPartsExpireAcrossProcessRestarts() = fixture {
        val local = LetterAccess(since = start, notify = true)
        settings.update { it.copy(letters = local) }
        val queued = LetterPolicy.queue(Mailbox(), "我马上要去机场", id, start, local)
        check(store.write("letters", Mailbox.serializer(), queued))
        now = start + 16 * LetterPolicy.MINUTE
        open().deliver()
        assertTrue(saved().messages.isEmpty())
        assertEquals(0L, saved().due)
        assertEquals(0, notices)
        check(store.write("letters", Mailbox.serializer(), queued))
        now = queued.due
        open().deliver()
        assertNotNull(saved().pending)
        now = start + 16 * LetterPolicy.MINUTE
        assertTrue(open().deliverNext())
        assertNull(saved().pending)
        assertEquals(1, saved().messages.size)
        assertEquals(1, notices)
        assertTrue(calls.isEmpty())
    }

    @Test fun restoredNonHomeSourcesCannotTriggerARequestOrReleaseRemainingLetters() = fixture {
        settings.update { it.copy(brain = config) }
        settings.update { it.copy(letters = grant) }
        for (other in SessionScope.entries.filter { it != SessionScope.MAIN }) {
            val foreign = sessions.createSession(other, cardId = if (other == SessionScope.CARD) "test-card" else "").id
            val queued = LetterPolicy.queue(Mailbox(), "打算学画画", foreign, start, grant)
            check(store.write("letters", Mailbox.serializer(), queued))
            now = queued.due
            open().deliver()
            assertTrue(calls.isEmpty())
            val pending = queued.cleared().receiveFirst(PartnerReply(listOf("已到达", "不应出现")),
                now, grant, proactive = true, sources = listOf(foreign))
            check(store.write("letters", Mailbox.serializer(), pending))
            now = pending.pending!!.due
            assertTrue(open().deliverNext())
            assertNull(saved().pending)
            assertEquals("已到达", saved().messages.single().text)
        }
        assertEquals(0, notices)
    }

    @Test fun sameProviderReauthorizedOffDeviceOrDeletedSourceDropsTail() {
        for (reason in listOf("permission", "source", "pause", "expiry", "clear", "night", "guidance", "memory")) fixture {
            pending()
            now = due
            when (reason) {
                "permission" -> settings.update { it.copy(letters = grant.copy(cloudSince = now)) }
                "source" -> sessions.deleteSession(id)
                "pause" -> { service.pause(true).join(); service.pause(false).join() }
                "expiry" -> now += 31 * LetterPolicy.MINUTE
                "clear" -> service.clear().join()
                "night" -> now += 12 * 60 * LetterPolicy.MINUTE
                "guidance" -> service.rememberPreference("更简短", grant).join()
                "memory" -> assertTrue(service.updateMemory(saved().memory, grant) { it.store("喜欢茶", now) })
            }
            assertTrue(open().deliverNext())
            assertNull(reason, saved().pending)
            assertEquals(reason, if (reason == "clear") 0 else 1, saved().messages.size)
            assertEquals(1, calls.size)
            assertEquals(1, notices)
        }
    }

    @Test fun feedbackHidesOnlyUnsentInsightAndResearchOffer() {
        for (action in listOf(Feedback.FORGET, Feedback.LESS, Feedback.CONTINUE, Feedback.SOLVED)) fixture {
            response = "RESEARCH_WIKI\n绘画\n比较两种速写练习方法\n可以先看这张表。\n我可以再查一份材料。"
            pending(reflect = true)
            val first = saved().messages.single()
            assertNull(first.offer)
            assertEquals(first.text, saved().thoughts.single().answer)
            assertNotNull(saved().pending!!.offer)
            now = due
            service.feedback(first.thread, action).join()
            service.deliverNext()
            assertNull(saved().pending)
            assertEquals(listOf(first), saved().messages)
            assertTrue(saved().tasks.isEmpty())
        }
    }

    @Test fun modelConsentAloneNeverReadsHomeEvenAfterRestart() = fixture {
        settings.update { it.copy(brain = config) }
        val only = grant.withoutHome()
        settings.update { it.copy(letters = only) }
        assertTrue(only.enabled)
        assertFalse(only.watchesHome)
        assertFalse(only.allows(id, now))
        assertTrue(only.allows("", now))
        assertEquals(0L, LetterPolicy.queue(Mailbox(), "我打算练琴", id, now, only).due)
        assertTrue(Reflection.add(Mailbox(), "我打算练琴", id, now, only.copy(reflectSince = now)).thoughts.isEmpty())
        service.observe(id, "我打算跑步", now)
        service.send("我打算画一朵花")
        withTimeout(5_000) { service.busy.first { !it } }
        assertFalse(calls.single().turns.any { "跑步" in it.content })
        assertEquals(2, saved().messages.size)
        assertTrue(saved().due > now)
        assertEquals(0, notices)
        now = due
        open().deliverNext()
        assertEquals(3, saved().messages.size)
        assertEquals(1, calls.size)
        assertEquals(0, saved().attempts)
    }

    @Test fun legacyGrantsCannotBeReinterpretedAsIndependentConsent() {
        val legacy = CoreJson.decodeFromString(LetterAccess.serializer(),
            """{"since":14,"cloudSince":15,"destination":"test","notify":true}""")
        assertFalse(legacy.independentChat)
        assertEquals(legacy.stop(), legacy.withoutHome())
        assertFalse(legacy.copy(since = 0).enabled)
        val changed = legacy.allowModel("service", 20).withoutHome()
        assertTrue(changed.enabled)
        assertTrue(changed.notify)
        assertFalse(changed.watchesHome)
        assertFalse(changed.offline().enabled)
        assertTrue(LetterPolicy.split("SILENT\n不应写出").isEmpty())
        assertEquals("人".repeat(359), LetterPolicy.split("人".repeat(359) + "🌙").single())
        assertNull(CoreJson.decodeFromString(Mailbox.serializer(), "{}").pending)
    }
}
