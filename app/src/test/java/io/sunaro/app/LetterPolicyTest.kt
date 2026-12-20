// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.store.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime
import java.time.ZoneId
import javax.crypto.KeyGenerator

class LetterPolicyTest {
    @get:Rule val temp = TemporaryFolder()
    private val start = LocalDateTime.of(2026, 12, 10, 10, 0)
        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val grant = LetterAccess(since = start)
    private val plan = LetterPolicy.queue(Mailbox(), "我打算学画画", "fixture", start, grant)

    @Test fun consentIsProspectiveAndRevocationStopsPendingWork() {
        assertEquals(0L, LetterPolicy.queue(Mailbox(), "明天", "", start - 1, grant).due)
        assertFalse(LetterPolicy.canSend(plan, plan.due, grant.stop()))
        assertEquals(0L, grant.copy(destination = "x", cloudSince = start).stop().cloudSince)
        assertEquals("", LetterPolicy.queue(plan, "不用跟进", "", start, grant).excerpt)
        assertEquals("", LetterPolicy.queue(plan, "密码 123456", "", start, grant).excerpt)
        assertEquals("", LetterPolicy.queue(Mailbox(), "今天晴", "", start, grant).excerpt)
    }

    @Test fun quietHoursExpiryCooldownAndBudget() {
        val hour = 60 * LetterPolicy.MINUTE
        assertTrue(LetterPolicy.canSend(plan, plan.due, grant))
        assertFalse(LetterPolicy.canSend(plan, start + 12 * hour, grant))
        assertFalse(LetterPolicy.canSend(plan, start + 48 * hour, grant))
        assertEquals(start + 22 * hour + 15 * LetterPolicy.MINUTE, LetterPolicy.daytime(start + 13 * hour))
        assertFalse(LetterPolicy.canSend(plan.copy(lastAttempt = start), plan.due, grant))
        val used = plan.copy(day = LetterPolicy.day(start), attempts = 3)
        assertTrue(LetterPolicy.canSend(used, plan.due, grant))
        val cloud = grant.copy(destination = "fixture", cloudSince = start)
        assertFalse(LetterPolicy.canSend(used, plan.due, cloud))
        assertTrue(LetterPolicy.canSend(used, plan.due, cloud.copy(uncapped = true)))
        assertFalse(cloud.copy(uncapped = true).offline().uncapped)
        assertTrue(LetterPolicy.canSend(used, start + 24 * hour, grant))
    }

    @Test fun nextDayPlansNotSentOnSameDay() {
        val queued = LetterPolicy.queue(Mailbox(), "明天准备练琴", "", start, grant)
        assertEquals(LetterPolicy.day(start) + 1, LetterPolicy.day(queued.due))
    }

    @Test fun imminentPlansCannotBePostponedUntilMorningOrAfterCooldown() {
        val text = "我马上要去机场"
        val fresh = LetterPolicy.queue(Mailbox(), text, "home", start, grant)
        assertEquals(start + 2 * LetterPolicy.MINUTE, fresh.due)
        assertTrue(LetterPolicy.canSend(fresh, fresh.due, grant))
        assertEquals(0L, LetterPolicy.nextDelivery(fresh, start + 16 * LetterPolicy.MINUTE, grant))
        val night = start + (12 * 60 - 1) * LetterPolicy.MINUTE
        assertEquals(0L, LetterPolicy.queue(Mailbox(), text, "home", night, grant).due)
        assertEquals(0L, LetterPolicy.queue(Mailbox(lastAttempt = start), text, "home", start, grant).due)
        assertTrue(LetterPolicy.queue(Mailbox(), "明天出发前准备行李", "home", start, grant).due > night)
    }

    @Test fun closingAPlanOnlyDismissesTheMatchingSourceAndKeepsScheduledReminders() {
        val task = AgentTaskState("拿快递", TaskKind.REMINDER, start + 90 * LetterPolicy.MINUTE)
        val fresh = LetterPolicy.queue(Mailbox(tasks = listOf(task)), "我马上要去机场", "home", start, grant)
        for (closed in listOf("不去了", "我不去机场了", "行程取消了", "已完成", "我已到机场", "已经到机场了！", "我到了")) {
            val result = LetterPolicy.queue(fresh, closed, "home", start + 1, grant)
            assertEquals(closed, 0L, result.due)
            assertEquals(listOf(task), result.tasks)
            assertEquals(result.copy(paused = true),
                LetterPolicy.queue(fresh.copy(paused = true), closed, "home", start + 1, grant))
            assertEquals(closed, fresh, LetterPolicy.queue(fresh, closed, "other", start + 1, grant))
        }
        for (question in listOf("还没到机场", "如果不去了", "怎么取消行程？", "他到了", "到了吗？")) {
            assertTrue(question, LetterPolicy.queue(fresh, question, "home", start + 1, grant).due > 0L)
        }
    }

    @Test fun distinctBubblesSilenceAndBoundedRetention() {
        assertEquals(listOf("甲", "乙", "丙"), LetterPolicy.split("甲\n甲\n乙\n丙\n丁"))
        assertTrue(LetterPolicy.split(" SILENT ").isEmpty())
        val messages = Mailbox().append(List(90) { Letter("hi", it.toLong()) }).messages
        assertEquals(80, messages.size)
        assertEquals(10L, messages.first().time)
    }

    @Test fun storageIsEncryptedAndUnreadSurvivesReload() {
        val key = KeyGenerator.getInstance("AES").generateKey()
        val store = JsonStore(temp.root, HistoryCipher { key })
        val box = plan.copy(unread = true, messages = listOf(Letter("fixture-greeting", start)))
        assertTrue(store.write("letters", Mailbox.serializer(), box))
        val raw = store.fileFor("letters").readText()
        assertFalse(raw.contains("fixture-greeting"))
        assertFalse(raw.contains(plan.excerpt))
        assertEquals(box, store.read("letters", Mailbox.serializer()))
    }

    @Test fun targetIsBoundToExactHttpsServiceAndModel() {
        val cfg = BrainConfig("https://fixture.invalid/v1", "one")
        val id = LetterTarget.api(cfg)!!.id
        assertNotEquals(id, LetterTarget.api(cfg.copy(model = "two"))!!.id)
        assertNotEquals(id, LetterTarget.api(cfg.copy(endpoint = cfg.endpoint + "/new"))!!.id)
        assertNull(LetterTarget.api(cfg.copy(endpoint = "http://fixture.invalid")))
    }

    @Test fun nativeAndWhaleDoNotInheritCompanionInstructions() {
        val native = HomePersona.NATIVE.prompt(Ring.CORONA, "fixture")
        assertTrue("world_action" in native)
        for (text in listOf("fixture", "Solano", "mood:", "日冕", "大肥鱼")) assertFalse(text in native)
        val whale = HomePersona.WHALE.prompt(Ring.CORONA, "fixture")
        assertTrue("本鲸" in whale)
        assertFalse("Solano" in whale)
        assertTrue("Solano" in HomePersona.SOLANO.prompt(Ring.CORONA, "fixture"))
    }
}
