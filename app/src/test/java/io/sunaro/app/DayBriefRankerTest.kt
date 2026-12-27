// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class DayBriefRankerTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(y: Int, m: Int, d: Int, hh: Int, mm: Int) =
        LocalDateTime.of(y, m, d, hh, mm).atZone(zone).toInstant().toEpochMilli()
    private val now = at(2026, 12, 27, 10, 0)

    @Test fun ranksChangesDecisionsUrgentAndChecklistsAndDeduplicatesAcrossSources() {
        val monitor = PageMonitor("https://example.org", "发布公告", "旧内容", now, change = "版本已更新")
        val meeting = PendingMeeting("项目评审会", now + 3 * 3_600_000L, 15, now)
        val urgentReminder = AgentTaskState("提交周报", TaskKind.REMINDER, now + 2 * 3_600_000L, id = "u1")
        val laterChecklist = AgentTaskState(
            goal = "核对文案\n确认排期",
            kind = TaskKind.CHECKLIST,
            scheduled = now - 60_000L,
            due = 0L,
            phase = TaskPhase.DONE,
            latestReportAt = now - 30_000L,
            checked = setOf(0),
            id = "c1"
        )
        val box = Mailbox(
            meeting = meeting,
            tasks = listOf(laterChecklist, urgentReminder)
        ).withMonitors(listOf(monitor))
        val ranked = DayBriefRanker.rank(
            box, now, zone,
            mailSubjects = listOf("Re: 【改期】项目评审会", "普通通知邮件")
        )
        assertEquals(BriefCategory.CHANGED, ranked[0].category)
        assertEquals(BriefCategory.DECISION, ranked[1].category)
        assertEquals(BriefCategory.URGENT, ranked[2].category)
        assertEquals(BriefCategory.CHECKLIST, ranked[3].category)
        // "Re: 【改期】项目评审会" must be deduplicated with the pending meeting decision.
        assertEquals(1, ranked.count { DayBriefRanker.normalizedTopic(it.title) == "项目评审会" })
        assertTrue(ranked.any { it.category == BriefCategory.MAIL && it.title == "普通通知邮件" })

        val summary = DayBriefRanker.formatTasksSummary(box, now, zone, listOf("Re: 【改期】项目评审会", "普通通知邮件"))
        assertTrue(summary.contains("[有变化]"))
        assertTrue(summary.contains("[待确认]"))
        assertTrue(summary.contains("[快到期]"))
        assertFalse(summary.contains("普通通知邮件"))
    }

    @Test fun proactiveFollowupRespectsLevelsQuietHoursAndDismissedItems() {
        val recent = AgentTaskState(
            "准备材料", TaskKind.REMINDER, now - 60 * 60_000L,
            phase = TaskPhase.DONE, latestReportAt = now - 30 * 60_000L
        )
        val box = Mailbox(tasks = listOf(recent))
        assertNull(NimFollowups.automatic(box, 0, now, zone))
        assertNull(NimFollowups.automatic(box, 1, now, zone))
        assertEquals(recent, NimFollowups.automatic(box, 2, now, zone)?.task)
        assertNull(NimFollowups.automatic(box, 2, at(2026, 12, 27, 22, 0), zone))
        assertNull(NimFollowups.automatic(Mailbox(tasks = listOf(recent.copy(followupDismissed = true))), 2, now, zone))
        assertNull(NimFollowups.automatic(Mailbox(tasks = listOf(recent.copy(handled = true))), 2, now, zone))
    }

    @Test fun recurringRemindersAreStrictlyOptInOnly() {
        val oneShot = requireNotNull(NimErrand.from("明天上午九点提醒我开会", now, zone))
        assertEquals(0, oneShot.repeat)
        val daily = requireNotNull(NimErrand.from("每天上午九点提醒我吃药", now, zone))
        assertEquals(1, daily.repeat)
        assertEquals(0, PendingMeeting("周会", now + 2 * 3_600_000L, 15, now).reminder().repeatDays)
    }
}
