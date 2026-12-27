// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.proactive.ProactiveFollowupEngine
import io.sunaro.app.core.hub.BusySlot
import io.sunaro.app.core.hub.CalendarRead
import io.sunaro.app.core.letters.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class NimFollowupsTest {
    private val engine = ProactiveFollowupEngine()
    private val zone = ZoneId.of("Asia/Shanghai")
    private val today = LocalDate.of(2026, 3, 10)
    private fun at(hour: Int, minute: Int = 0) =
        today.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
    private val now = at(10)
    private val past = AgentTaskState("准备材料", TaskKind.REMINDER, at(9), phase = TaskPhase.DONE,
        latestReportAt = at(9))
    private val later = AgentTaskState("设计评审", TaskKind.REMINDER, at(16))
    private val box = Mailbox(tasks = listOf(past, later))

    @Test fun onlyTheHighestLevelMayOfferOneStillOpenRecentErrandWhileIdle() {
        fun automatic(items: List<AgentTaskState> = box.tasks, level: Int? = 2, time: Long = now) =
            NimFollowups.automatic(box.copy(tasks = items), level, time, zone)
        assertEquals(past, automatic()?.task)
        for (level in listOf(null, 0, 1)) assertNull(automatic(level = level))
        for (bad in listOf(past.copy(handled = true), past.copy(followupDismissed = true),
            past.copy(offline = true), past.copy(repeatDays = 7), past.copy(latestReportAt = at(9, 51)),
            past.copy(checklistCheckAt = at(11)), past.copy(latestReportAt = now - 24 * 60 * LetterPolicy.MINUTE),
            past.copy(kind = TaskKind.DRAFT), later)) assertNull(automatic(listOf(bad)))
        assertNull(automatic(time = at(22)))
        assertNull(automatic(time = at(7, 59), items = listOf(past.copy(latestReportAt = at(7)))))
        assertNull(NimFollowups.automatic(box.copy(paused = true), 2, now, zone))
        assertNotNull(automatic(time = at(8), items = listOf(past.copy(latestReportAt = at(7)))))
    }

    @Test fun ignoredHintsRemainInDirectAnswersAndChecklistOnlyShowsWhatIsLeft() {
        val list = past.copy(goal = "雨伞\n钥匙", kind = TaskKind.CHECKLIST, checked = setOf(0), followupDismissed = true)
        val items = NimFollowups.requested(engine, Mailbox(tasks = listOf(list)), at(23), zone)
        assertEquals("钥匙", items.single().title)
        assertNull(items.single().calendar())
        assertTrue(NimFollowups.requested(engine, box.copy(paused = true), now, zone).isEmpty())
    }

    @Test fun skipCalendarReadWhenEvenAnEmptyDayCouldNotYieldASafeDraft() {
        assertTrue(NimFollowups.canSuggestSlot(box, now, zone))
        assertFalse(NimFollowups.canSuggestSlot(box.copy(paused = true), now, zone))
        assertFalse(NimFollowups.canSuggestSlot(box, at(21), zone))
        for (task in listOf(past, later.copy(handled = true), later.copy(offline = true),
            later.copy(due = at(11)), later.copy(due = now + 8L * 86_400_000),
            later.copy(goal = "会面\n确认其他信息"), later.copy(goal = "长".repeat(91)))) {
            assertFalse(NimFollowups.canSuggestSlot(Mailbox(tasks = listOf(task)), now, zone))
        }
    }

    @Test fun recheckRejectsNewConflictMissingDataAndInvalidatedTask() {
        val item = NimFollowups.requested(engine, box, now, zone, emptyList(), true).first()
        val slot = requireNotNull(item.slot)
        assertTrue(item.stillFree(box, now, listOf(BusySlot(now, slot.startAt), BusySlot(slot.endAt, later.due))))
        assertFalse(item.stillFree(box, now, null))
        assertFalse(item.stillFree(box, now, listOf(BusySlot(slot.endAt - 1, later.due))))
        assertFalse(item.stillFree(box, now, listOf(BusySlot(at(8), at(7)))))
        assertFalse(item.stillFree(box, now, List(CalendarRead.MAX_SLOTS) { BusySlot(at(7), at(8)) }))
        assertFalse(item.stillFree(box.copy(paused = true), now, emptyList()))
        assertFalse(item.stillFree(box.copy(tasks = listOf(past)), now, emptyList()))
        assertFalse(item.stillFree(box, slot.startAt, emptyList()))
    }

    @Test fun suggestionsAreRankedLimitedAndNeverInferFreeTimeFromIncompleteData() {
        val extra = listOf(13, 12, 15, 14).map { AgentTaskState("待办 $it", TaskKind.REMINDER, at(it)) }
        val many = box.copy(tasks = box.tasks + extra + later.copy(id = "late", due = now + 8L * 86_400_000))
        val after = NimFollowups.requested(engine, many, now, zone)
        assertEquals(3, after.size)
        assertEquals(listOf(past, extra[1], extra[0]), after.map { it.task })
        assertTrue(after.none { it.slot != null })
        for (bad in listOf(null, listOf(BusySlot(at(10), at(10))),
            List(CalendarRead.MAX_SLOTS) { BusySlot(at(11), at(12)) })) {
            assertTrue(NimFollowups.requested(engine, many, now, zone, bad, true).none { it.slot != null })
        }
        assertTrue(NimFollowups.requested(engine, many, now, zone, emptyList()).none { it.slot != null })
        assertNull(NimFollowups.requested(engine, box.copy(tasks = listOf(later)), now, zone,
            listOf(BusySlot(at(10), at(16))), true).single().slot)
    }

    @Test fun overlappingBusyRangesAreMergedAndOnlyOneDraftBeforeTheDeadlineIsOffered() {
        val slots = listOf(BusySlot(at(11, 20), at(11, 38)), BusySlot(at(10, 4), at(11, 30)),
            BusySlot(at(12, 40), at(13)))
        val two = box.copy(tasks = box.tasks + AgentTaskState("复核", TaskKind.REMINDER, at(17)))
        val items = NimFollowups.requested(engine, two, now, zone, slots, true)
        assertEquals(1, items.count { it.slot != null })
        val next = items.first()
        assertEquals(later, next.task)
        assertEquals(at(11, 40), next.slot?.startAt)
        assertEquals(at(12, 40), next.slot?.endAt)
        assertTrue(next.current(two, now))
        assertFalse(next.current(two.copy(paused = true), now))
        assertFalse(next.current(two.copy(tasks = listOf(past)), now))
        assertFalse(next.current(two, at(11, 40)))
        assertEquals(AppStep(NimTool.CALENDAR, "", later.goal, at(11, 40)), next.calendar())
    }
}
