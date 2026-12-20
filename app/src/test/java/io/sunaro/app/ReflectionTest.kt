// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.store.CoreJson
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class ReflectionTest {
    private var now = LocalDateTime.of(2026, 12, 14, 9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private var access = LetterAccess(since = now, destination = "test", cloudSince = now, reflectSince = now, notify = true)
    private var box = Mailbox()
    private var due = 0L
    private var notices = 0
    private var outcome: String? = "IDEA\n试试先练两个和弦\n每天只练十分钟"
    private val requests = mutableListOf<BrainRequest>()
    private var effect: () -> Unit = {}
    private val removed = mutableSetOf<String>()
    private val delivery = object : MailDelivery {
        override fun schedule(time: Long) { due = time }
        override fun notifyUser() { notices++ }
        override fun dismiss() = Unit
    }
    private fun engine() = Initiative(Mutex(), { box }, { box = it; true }, delivery, { now }, { access },
        { it !in removed }, { "offline" }) { req, _ -> requests.add(req); effect(); outcome }
    private fun add(text: String, source: String = "a") {
        box = Reflection.add(box, text, source, now, access)
    }
    private fun ready() { now = Reflection.wake(box, now) }
    private fun receiveNext() {
        val pending = requireNotNull(box.pending)
        assertEquals(1, box.messages.size)
        assertEquals(box.messages.single().text, box.thoughts.first { it.id == pending.thread }.answer)
        assertTrue(pending.due > now)
        now = pending.due
        assertTrue(pending.valid(box, now, access) { it !in removed })
        box = pending.advance(box, now)
    }

    @Test fun researchProposalStaysAttachedOnlyToTheLastBubbleAndRespectsFeedback() = runBlocking {
        add("比较两种太阳能板的材料")
        ready()
        outcome = "RESEARCH_WIKI\n太阳能板\n对比两种太阳能板的寿命\n先看材料差异。\n我可以补查公开证据。"
        engine().evaluate()
        receiveNext()
        assertEquals(2, box.messages.size)
        assertNull(box.messages.first().offer)
        val last = box.messages.last()
        assertTrue(box.offerAvailable(last))
        assertTrue(box.tasks.isEmpty())
        assertEquals(1, requests.size)
        assertEquals(ThoughtStage.QUIET, Reflection.decode(outcome, box).stage)
        assertFalse(Reflection.feedback(box, last.thread, Feedback.SOLVED, now).offerAvailable(last))
        assertFalse(box.copy(paused = true).offerAvailable(last))
        assertTrue(CoreJson.decodeFromString(Mailbox.serializer(),
            CoreJson.encodeToString(Mailbox.serializer(), box)).offerAvailable(last))
    }

    @Test fun malformedResearchCannotCreateAProposalOrExposeItsFields() {
        for (words in listOf("https://example.org", "j@example.org", "验证码", "one\u200btwo", "x".repeat(101))) {
            val raw = "RESEARCH_WIKI\n$words\n核实相关文献来源\n我可以进一步查。"
            assertTrue(PartnerReply.parse(raw).lines.isEmpty())
            assertNull(Reflection.decode(raw, box).offer)
        }
        assertNull(PartnerReply.parse("RESEARCH_APP\na\n未经允许的操作\n开始").offer)
        assertNull(PartnerReply.parse("RESEARCH_WIKI\none").offer)
        assertEquals(listOf("hello"), PartnerReply.parse("hello").lines)
        assertNull(CoreJson.decodeFromString(Letter.serializer(), """{"text":"hello","time":1}""").offer)
    }

    @Test fun multipleThreadsAreIsolatedAndOnlyRelatedExcerptsLeave() = runBlocking {
        add("我想学吉他和弦")
        add("我喜欢整理书架", "b")
        add("练习吉他和弦每天只有十分钟", "c")
        ready()
        val engine = engine()
        engine.evaluate()
        engine.evaluate()
        val sent = requests.single().turns.last().content
        assertTrue("我想学吉他和弦" in sent)
        assertTrue("练习吉他和弦每天只有十分钟" in sent)
        assertFalse("书架" in sent)
        assertEquals(1, notices)
        receiveNext()
        assertEquals(2, box.messages.size)
        assertEquals(1, box.messages.map { it.thread }.distinct().size)
        assertTrue(due > now)
    }

    @Test fun sameConversationConstraintCanLinkWithoutSharedNounsAndWillNotWakeTwice() = runBlocking {
        add("我想学吉他")
        now += 60000
        add("每天只有十分钟")
        ready()
        val engine = engine()
        engine.evaluate()
        val shared = box.thoughts.single { it.stage == ThoughtStage.SHARED }
        assertTrue("每天只有十分钟" in requests.single().turns.last().content)
        assertEquals(ThoughtStage.INCLUDED, box.thoughts.single { it.id != shared.id }.stage)
        box = Reflection.feedback(box, shared.id, Feedback.SOLVED, now)
        now += 7200000
        engine.evaluate()
        assertEquals(1, requests.size)
        assertNull(Reflection.next(box, now))
    }

    @Test fun unrelatedConstraintFromAnotherConversationDoesNotLeak() {
        add("我想学吉他")
        add("每天只有十分钟", "other")
        assertTrue(Reflection.related(box, box.thoughts.last()).isEmpty())
    }

    @Test fun aClosedOrExpiredImmediatePlanCannotReleaseAProactiveIdea() = runBlocking {
        add("我马上要去机场")
        add("不去了", "other")
        assertNotNull(Reflection.next(box, now))
        box = box.copy(paused = true)
        add("我打算出门")
        assertEquals(1, box.thoughts.size)
        add("已到机场")
        box = box.copy(paused = false)
        assertNull(Reflection.next(box, now))
        val engine = engine()
        add("我马上要去学校")
        ready()
        effect = { now += 16 * LetterPolicy.MINUTE }
        engine.evaluate()
        assertEquals(1, requests.size)
        assertTrue(box.messages.isEmpty())
        assertEquals(0, notices)
    }

    @Test fun noRetrospectiveCollectionOrSensitiveInputs() {
        access = access.copy(reflectSince = now + 1)
        add("想学吉他")
        now += 2
        add("验证码 123456")
        add("谢谢")
        assertTrue(box.thoughts.isEmpty())
        repeat(20) { add("我打算做第 $it 件事") }
        assertEquals(12, box.thoughts.size)
        assertFalse(CoreJson.decodeFromString(LetterAccess.serializer(), """{"since":1,"limit":8}""").reflects)
        assertTrue(CoreJson.decodeFromString(Mailbox.serializer(), "{}").thoughts.isEmpty())
    }

    @Test fun waitingIsBoundedAndSilenceIsRespected() = runBlocking {
        add("我想学弹琴")
        val engine = engine()
        outcome = "WAIT"
        repeat(2) { ready(); engine.evaluate() }
        assertEquals(2, requests.size)
        assertEquals(ThoughtStage.QUIET, box.thoughts.single().stage)
        assertEquals(0, notices)
        assertNull(Reflection.next(box, now))
        assertEquals(ThoughtStage.QUIET, Reflection.decode("SILENT\n不要发送", box).stage)
        assertEquals(ThoughtStage.INTERRUPTED, Reflection.decode("EXECUTE\nanything", box).stage)
    }

    @Test fun revokedDuringRequestAndDeletedSourceSuppressOutput() = runBlocking {
        add("计划开始学琴")
        ready()
        effect = { access = access.stop() }
        engine().evaluate()
        assertTrue(box.messages.isEmpty())
        assertEquals(0, notices)
        access = access.copy(since = now, reflectSince = now)
        removed += "a"
        engine().refreshLocked()
        assertTrue(box.thoughts.isEmpty())
    }

    @Test fun lessIsScopedRestorableAndResolvedCannotWake() {
        add("打算去散步")
        val id = box.thoughts.single().id
        box = Reflection.feedback(box, id, Feedback.LESS, now)
        add("打算开始练琴")
        assertNull(Reflection.next(box, now))
        add("纠结选哪把琴")
        val other = Reflection.next(box, now)!!
        box = Reflection.feedback(box, other.id, Feedback.SOLVED, now)
        assertNull(Reflection.next(box, now))
        box = Reflection.feedback(box, "", Feedback.RESET, now)
        add("准备写一首歌")
        assertNotNull(Reflection.next(box, now))
    }

    @Test fun budgetPauseAndInterruptedWorkNeverReplay() = runBlocking {
        add("想学新语言")
        ready()
        box = box.copy(paused = true)
        engine().evaluate()
        assertTrue(requests.isEmpty())
        box = box.copy(paused = false, day = LetterPolicy.day(now), attempts = 3)
        engine().evaluate()
        assertTrue(requests.isEmpty())
        assertTrue(due > now)
        access = access.copy(uncapped = true)
        engine().evaluate()
        assertEquals(1, requests.size)
        box = box.copy(thoughts = listOf(box.thoughts.single().copy(stage = ThoughtStage.CONSIDERING)))
        engine().evaluate()
        assertEquals(1, requests.size)
        assertEquals(ThoughtStage.INTERRUPTED, box.thoughts.single().stage)
    }

    @Test fun explicitFollowUpDoesNotRepeatTheSameAnswer() = runBlocking {
        add("想学吉他和弦")
        val engine = engine()
        ready()
        engine.evaluate()
        receiveNext()
        box = Reflection.feedback(box, box.thoughts.single().id, Feedback.CONTINUE, now)
        ready()
        engine.evaluate()
        assertEquals(2, requests.size)
        assertTrue("此前已经说过" in requests.last().turns.last().content)
        assertEquals(1, notices)
        assertEquals(ThoughtStage.QUIET, box.thoughts.single().stage)
    }
}
