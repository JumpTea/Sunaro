// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import io.sunaro.app.core.store.CoreJson
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class NimErrandTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val morning = LocalDateTime.of(2026, 1, 15, 10, 0)
    private val start = morning.atZone(zone).toInstant().toEpochMilli()
    private var now = start
    private var box = Mailbox()
    private var grant = LetterAccess()
    private val jobs = mutableMapOf<String, Long>()
    private var attempts = 0
    private var notices = 0
    private var writable = true
    private val delivery = object : MailDelivery {
        override fun schedule(time: Long) = Unit
        override fun task(id: String, at: Long, cloud: Boolean, replace: Boolean) {
            assertFalse(cloud)
            jobs[id] = at
        }
        override fun notifyUser() { notices++ }
        override fun dismiss() = Unit
    }

    private fun open() = TaskBoard(Mutex(), { box }, {
        if (writable) box = CoreJson.decodeFromString(Mailbox.serializer(),
            CoreJson.encodeToString(Mailbox.serializer(), it))
        writable
    }, delivery, { now }, { grant }, { null }, TaskExecutor {
        if (it.cloud) attempts++
        StepResult(TaskPhase.DONE, it.goal)
    }, { "还没勾：%1\$s" })

    private fun parse(input: String) = NimErrand.from(input, now, zone)

    @Test fun dismissingAHintSurvivesReopeningAndLeavesTheReminderActionable() = runBlocking {
        val task = AgentTaskState("取衣服", TaskKind.REMINDER, now - 12 * LetterPolicy.MINUTE,
            phase = TaskPhase.DONE, latestReportAt = now - 12 * LetterPolicy.MINUTE)
        box = box.copy(tasks = listOf(task))
        assertTrue(open().dismissFollowup(task))
        assertNull(NimFollowups.automatic(box, 2, now, zone))
        assertTrue(box.tasks.single().awaitsUser)
        assertFalse(open().dismissFollowup(task))
        assertTrue(open().act(box.tasks.single(), ErrandAction.Later))
        assertEquals(mapOf(task.id to now + 10 * LetterPolicy.MINUTE), jobs)
        assertFalse(open().act(task, ErrandAction.Later))
    }

    @Test fun advanceReminderUsesOnlyOneLocalJobAndSurvivesReopening() = runBlocking {
        val plan = requireNotNull(parse("明天 9 点出发，提前 40 分钟提醒我拿行李"))
        val due = morning.plusDays(1).withHour(8).withMinute(20).atZone(zone).toInstant().toEpochMilli()
        assertEquals(NimErrand(TaskKind.REMINDER, "拿行李", due), plan)
        assertTrue(jobs.isEmpty())
        assertTrue(open().createErrand(plan))
        val task = box.tasks.single()
        assertEquals(mapOf(task.id to due), jobs)
        now = due - 1
        open().run(task.id)
        assertEquals(1, box.messages.size)
        now++
        open().run(task.id)
        open().run(task.id)
        assertEquals(2, box.messages.size)
        assertEquals(0, attempts)
        assertTrue(open().remove(box.tasks.single()))
        assertTrue(box.messages.isEmpty())
    }

    @Test fun advanceReminderCrossesMidnightAndAcceptsSpokenDurations() {
        val due = start + 13 * 60 * LetterPolicy.MINUTE
        for (lead in listOf("一个半小时", "一小时半", "1小时30分钟", "九十分钟")) {
            assertEquals(lead, NimErrand(TaskKind.REMINDER, "拿包", due),
                parse("明天00:30出门，提前${lead}提醒我拿包"))
        }
        assertEquals(start + 30 * LetterPolicy.MINUTE, parse("今天十一点开会，提前半小时提醒我")?.whenAt)
        assertEquals(start + 30 * LetterPolicy.MINUTE, parse("提醒我今天十一点开会，提前半小时")?.whenAt)
        assertEquals(NimErrand(TaskKind.REMINDER, "01-16 00:30 登机", due),
            parse("请提前一个半小时提醒我明天00:30登机"))
        assertEquals(NimErrand(TaskKind.REMINDER, "提前交作业", start + 60 * LetterPolicy.MINUTE),
            parse("提醒我今天十一点提前交作业"))
    }

    @Test fun ambiguousAdvanceRequestsKeepTheWholeDraftWithoutChoosingATime() {
        for (input in listOf("今天11点提前1小时提醒我出发", "每天9点提前10分钟提醒我上课",
            "明天9点或10点提前5分钟提醒我出门", "提醒我明天9点出发，提前一会",
            "明天9点提前0分钟提醒我拿包", "明天9点提前1小时60分钟提醒我拿包",
            "明天9点提前10分钟提醒我拿包，提前5分钟提醒我拿伞")) {
            val draft = requireNotNull(parse(input))
            assertEquals(input, draft.text)
            assertNull(input, draft.proposal(now))
        }
        assertNull(parse("不要明天9点提前30分钟提醒我"))
        val ny = ZoneId.of("America/New_York")
        val midnight = LocalDateTime.of(2026, 11, 1, 0, 0).atZone(ny).toInstant().toEpochMilli()
        assertNull(NimErrand.from("今天02:30提前一小时提醒我出门", midnight, ny)?.whenAt)
    }

    @Test fun commonLocalPhrasingsProposeExactlyOneEditableTimeWithoutSideEffects() {
        val school = morning.plusDays(1).withHour(8).withMinute(30).atZone(zone).toInstant().toEpochMilli()
        for (text in listOf("明天早上八点半提醒我上课", "提醒我明早8:30上课", "请明天 08:30 提醒我 上课")) {
            assertEquals(text, NimErrand(TaskKind.REMINDER, "上课", school), parse(text))
        }
        for (text in listOf("半小时后提醒我喝水", "提醒我 30 分钟后喝水", "请半个小时后提醒我喝水", "三十分钟后提醒我喝水")) {
            assertEquals(text, NimErrand(TaskKind.REMINDER, "喝水", now + 30 * LetterPolicy.MINUTE), parse(text))
        }
        val daily = requireNotNull(parse("每天晚上七点提醒我散步"))
        assertEquals(1, daily.repeat)
        assertEquals(now + 9 * 60 * LetterPolicy.MINUTE, daily.whenAt)
        assertEquals(1, daily.proposal(now)?.repeatDays)
        assertTrue(box.tasks.isEmpty())
        assertTrue(jobs.isEmpty())
    }

    @Test fun negationsQuestionsAmbiguousTimesAndPastTimesNeverScheduleThemselves() {
        for (text in listOf("不要提醒我吃饭", "如果明天八点提醒我", "怎么提醒我", "取消提醒", "明天提醒我吗？",
            "她说十分钟后提醒我拿包", "休息一下", "提醒我".repeat(400))) {
            assertNull(text, parse(text))
        }
        for (text in listOf("提醒我", "凌晨九点提醒我喝水", "提醒我今天9:30喝水", "明晚24点提醒我吃饭",
            "今晚8:60提醒我散步", "提醒我稍后喝水", "明天八点或九点提醒我开会", "提醒我今天早上八点半出门")) {
            assertNull(text, parse(text)?.proposal(start))
        }
        assertNull(NimErrand(TaskKind.REMINDER, "吃饭", start - 1).proposal(start))
        assertNull(NimErrand(TaskKind.DRAFT, "云端任务", start).proposal(start))
        assertNull(NimErrand(TaskKind.CHECKLIST, "、，\n").proposal(start))
        assertTrue(jobs.isEmpty())
    }

    @Test fun nonexistentAndDoubledClockTimesRequireAnotherChoice() {
        val ny = ZoneId.of("America/New_York")
        fun due(month: Int, day: Int, text: String): Long? {
            val before = LocalDateTime.of(2026, month, day, 0, 0).atZone(ny).toInstant().toEpochMilli()
            return NimErrand.from(text, before, ny)?.whenAt
        }
        assertNull(due(3, 8, "今天02:30提醒我出门"))
        assertNull(due(11, 1, "今天01:30提醒我出门"))
        assertNotNull(due(3, 8, "今天03:30提醒我出门"))
    }

    @Test fun reminderReceiptThenIndependentDeliverySnoozeAndUndoAllStayLocal() = runBlocking {
        val board = open()
        val plan = requireNotNull(parse("10分钟后提醒我喝水"))
        assertTrue(board.createErrand(plan))
        assertFalse(board.createErrand(plan))
        val id = box.tasks.single().id
        assertEquals("喝水", box.messages.single().text)
        assertEquals(start + 10 * LetterPolicy.MINUTE, box.messages.first().scheduledFor)
        assertFalse(box.unread)
        assertEquals(0, notices)
        board.run(id)
        assertEquals(1, box.messages.size)
        now = requireNotNull(jobs[id])
        val reopened = open()
        reopened.run(id)
        reopened.run(id)
        assertEquals(2, box.messages.size)
        assertTrue(box.unread)
        assertEquals(0, notices)
        val first = box.tasks.single()
        assertTrue(reopened.act(first, ErrandAction.Later))
        assertFalse(reopened.act(first, ErrandAction.Later))
        assertEquals(now + 10 * LetterPolicy.MINUTE, jobs[id])
        assertEquals(3, box.messages.size)
        now = requireNotNull(jobs[id])
        reopened.run(id)
        assertEquals(4, box.messages.size)
        val updated = box.tasks.single()
        assertTrue(reopened.act(updated, ErrandAction.Done))
        assertTrue(box.tasks.single().handled)
        assertFalse(reopened.act(box.tasks.single(), ErrandAction.Later))
        assertTrue(reopened.act(box.tasks.single(), ErrandAction.Undo))
        assertFalse(box.tasks.single().handled)
        assertEquals(0, attempts)
        assertEquals(0, box.attempts)
        assertTrue(box.thoughts.isEmpty())
    }

    @Test fun checklistIsImmediatelyUsableAndRestoresEachCheckedItemWithoutAnAlarm() = runBlocking {
        val board = open()
        val list = requireNotNull(parse("帮我列个购物清单：牛奶、面包，苹果、面包\n[x] 梨"))
        assertEquals(TaskKind.CHECKLIST, list.kind)
        assertTrue(board.createErrand(list))
        val task = box.tasks.single()
        assertEquals("牛奶\n面包\n苹果", task.goal)
        assertEquals("□ 牛奶\n□ 面包\n□ 苹果", task.output)
        assertTrue(board.act(task, ErrandAction.Toggle(1)))
        assertFalse(board.act(task, ErrandAction.Toggle(0)))
        val reopened = open()
        assertFalse(reopened.act(box.tasks.single(), ErrandAction.Toggle(3)))
        assertTrue(reopened.act(box.tasks.single(), ErrandAction.Toggle(2)))
        assertFalse(box.tasks.single().handled)
        assertTrue(reopened.act(box.tasks.single(), ErrandAction.Toggle(0)))
        assertTrue(box.tasks.single().handled)
        assertEquals("✓ 牛奶\n✓ 面包\n✓ 苹果", box.tasks.single().output)
        assertTrue(reopened.act(box.tasks.single(), ErrandAction.Toggle(0)))
        assertFalse(box.tasks.single().handled)
        assertTrue(jobs.isEmpty())
        assertEquals(1, box.messages.size)
        assertEquals(0, attempts)
    }

    @Test fun failedWriteOrPausedOrFullMailboxLeavesNoFalseReceiptAndNoJob() = runBlocking {
        val board = open()
        val plan = requireNotNull(parse("10分钟后提醒我喝水"))
        writable = false
        assertFalse(board.createErrand(plan))
        writable = true
        box = box.copy(paused = true)
        assertFalse(board.createErrand(plan))
        box = Mailbox(tasks = List(24) { AgentTaskState("$it", TaskKind.REMINDER, now) })
        assertFalse(board.createErrand(plan))
        assertTrue(box.messages.isEmpty())
        assertTrue(jobs.isEmpty())
    }

    @Test fun pendingReviewRechecksRealItemsOnlyOnceAfterRestart() = runBlocking {
        val board = open()
        assertTrue(board.createErrand(NimErrand(TaskKind.CHECKLIST, "钥匙、手机、充电器")))
        val first = box.tasks.single()
        assertTrue(board.act(first, ErrandAction.CheckLater))
        val review = requireNotNull(jobs[first.id])
        assertEquals(start + 10 * LetterPolicy.MINUTE, review)
        assertFalse(board.act(box.tasks.single(), ErrandAction.CheckLater))
        assertTrue(board.act(box.tasks.single(), ErrandAction.Toggle(0)))
        assertEquals(1, box.messages.size)
        val reopened = open()
        now = review - 1L
        reopened.run(first.id)
        assertEquals(1, box.messages.size)
        now++
        reopened.run(first.id)
        reopened.run(first.id)
        assertEquals(2, box.messages.size)
        assertEquals("还没勾：手机、充电器", box.messages.last().text)
        assertTrue(box.messages.last().checklistCheck)
        assertEquals(0L, box.tasks.single().checklistCheckAt)
        assertEquals(0, attempts)
        assertEquals(0, notices)
        assertTrue(box.unread)
        assertTrue(reopened.remove(box.tasks.single()))
        assertTrue(box.messages.isEmpty())
    }

    @Test fun checkedDiscardedPausedOrTooLateMeansNoFollowUp() = runBlocking {
        for (reason in listOf("checked", "cancelled", "paused", "late", "removed")) {
            box = Mailbox()
            val board = open()
            assertTrue(board.createErrand(NimErrand(TaskKind.CHECKLIST, "钥匙")))
            assertTrue(board.act(box.tasks.single(), ErrandAction.CheckLater))
            val first = box.tasks.single()
            now = requireNotNull(jobs[first.id])
            when (reason) {
                "checked" -> assertTrue(board.act(first, ErrandAction.Toggle(0)))
                "cancelled" -> assertTrue(board.act(first, ErrandAction.StopCheck))
                "late" -> now += 31 * LetterPolicy.MINUTE
                "paused" -> box = box.copy(paused = true)
                "removed" -> assertTrue(board.remove(first))
            }
            board.run(first.id)
            assertTrue(box.messages.none { it.checklistCheck })
            assertFalse(box.unread)
            assertEquals(0, attempts)
        }
    }

    @Test fun pendingReminderIsCancellableAndCanBeResumedOnce() = runBlocking {
        val board = open()
        val plan = requireNotNull(parse("十分钟后提醒我拿快递"))
        assertTrue(board.createErrand(plan))
        val task = box.tasks.single()
        assertTrue(board.update(task, TaskEvent.PAUSED))
        assertEquals(0L, jobs[task.id])
        now = task.scheduled + 1
        board.run(task.id)
        assertEquals(1, box.messages.size)
        assertTrue(board.update(box.tasks.single(), TaskEvent.RESUMED))
        board.run(task.id)
        assertEquals(2, box.messages.size)
        assertEquals(TaskPhase.DONE, box.tasks.single().phase)
        assertTrue(board.remove(box.tasks.single()))
        assertTrue(box.messages.isEmpty())
        assertFalse(box.unread)
        assertEquals(0, notices)
    }
}
