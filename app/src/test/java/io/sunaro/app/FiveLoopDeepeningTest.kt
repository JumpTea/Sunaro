// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.CoreLoopKind
import io.sunaro.app.core.connectors.CoreLoopStatus
import io.sunaro.app.core.connectors.FiveLoopHealth
import io.sunaro.app.core.letters.DayPart
import io.sunaro.app.core.letters.SlotParser
import io.sunaro.app.core.mail.InboxHeader
import io.sunaro.app.core.mail.InboxKey
import io.sunaro.app.core.mail.MailAccount
import io.sunaro.app.core.mail.MailCheck
import io.sunaro.app.core.mail.MeetingChangeKind
import io.sunaro.app.core.mail.MeetingChangeParser
import io.sunaro.app.core.world.NodeKind
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.WorldProtocol
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FiveLoopDeepeningTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    private fun at(y: Int, m: Int, d: Int, hh: Int, mm: Int = 0): Long =
        LocalDateTime.of(y, m, d, hh, mm).atZone(zone).toInstant().toEpochMilli()

    private fun header(uid: Long, subject: String): InboxHeader =
        InboxHeader(InboxKey("acc-1", "v1", 1), uid, subject, "team@example.org", "")

    private fun node(id: String, name: String, state: String): PhysicalNode = PhysicalNode(
        id = id,
        adapterId = "ha",
        protocol = WorldProtocol.HOME_ASSISTANT,
        kind = NodeKind.LIGHT,
        name = name,
        state = mapOf("state" to state)
    )

    @Test
    fun fiveLoopHealthEvaluatesAllStatesWithoutLeakingPii() {
        val secretEmail = "private-user@example.org"
        val healthyMail = MailAccount("m1", secretEmail, MailCheck.OK, MailCheck.OK, 100L)
        val reauthMail = MailAccount("m2", "other-secret@example.com", MailCheck.REJECTED, MailCheck.OK, 100L)

        // All healthy except calendar is read-only by design.
        val healthy = FiveLoopHealth.evaluate(
            mailAccounts = listOf(healthyMail),
            calendarGranted = true,
            noteCount = 5,
            pendingTaskCount = 3,
            worldNodes = listOf(node("l1", "客厅灯", "on")),
            paused = false
        )
        assertEquals(5, healthy.loops.size)
        assertFalse(healthy.paused)
        assertEquals(CoreLoopStatus.READY, healthy[CoreLoopKind.MAIL].status)
        assertEquals(CoreLoopStatus.READ_ONLY, healthy[CoreLoopKind.CALENDAR].status)
        assertEquals(CoreLoopStatus.READY, healthy[CoreLoopKind.NOTEBOOK].status)
        assertEquals(CoreLoopStatus.READY, healthy[CoreLoopKind.TASKS].status)
        assertEquals(CoreLoopStatus.READY, healthy[CoreLoopKind.SMART_HOME].status)
        assertEquals(4, healthy.readyCount)
        assertEquals(0, healthy.attentionCount)

        // Reauth mail + missing calendar + empty notes + partial offline smart home.
        val degraded = FiveLoopHealth.evaluate(
            mailAccounts = listOf(reauthMail),
            calendarGranted = false,
            noteCount = 0,
            pendingTaskCount = 0,
            worldNodes = listOf(
                node("l1", "客厅灯", "on"),
                node("l2", "卧室灯", "unavailable")
            ),
            paused = false
        )
        assertEquals(CoreLoopStatus.NEEDS_REAUTH, degraded[CoreLoopKind.MAIL].status)
        assertEquals(CoreLoopStatus.NEEDS_AUTH, degraded[CoreLoopKind.CALENDAR].status)
        assertEquals(CoreLoopStatus.READY, degraded[CoreLoopKind.NOTEBOOK].status)
        assertTrue(degraded[CoreLoopKind.NOTEBOOK].nextStep.contains("新建"))
        assertEquals(CoreLoopStatus.READY, degraded[CoreLoopKind.TASKS].status)
        assertEquals(CoreLoopStatus.PARTIAL_OFFLINE, degraded[CoreLoopKind.SMART_HOME].status)
        assertEquals(3, degraded.attentionCount)

        // Zero-PII check across every summary/label/nextStep.
        for (report in listOf(healthy, degraded)) {
            for (item in report.loops) {
                val combined = "${item.label} ${item.summary} ${item.nextStep}"
                assertFalse("PII leaked in $combined", combined.contains(secretEmail))
                assertFalse("PII leaked in $combined", combined.contains("other-secret@example.com"))
                assertFalse("Raw @ leaked in $combined", combined.contains("@"))
            }
        }
    }

    @Test
    fun fiveLoopHealthHandlesPausedAndUnconfiguredExplicitly() {
        val paused = FiveLoopHealth.evaluate(
            mailAccounts = listOf(MailAccount("m1", "a@b.com", MailCheck.OK, MailCheck.OK, 0L)),
            calendarGranted = true,
            noteCount = 2,
            pendingTaskCount = 4,
            worldNodes = listOf(node("l1", "书房灯", "off")),
            paused = true
        )
        assertTrue(paused.paused)
        assertEquals(0, paused.readyCount)
        assertEquals(0, paused.attentionCount)
        assertTrue(paused.loops.all { it.status == CoreLoopStatus.READ_ONLY && it.label == "已暂停" })

        val empty = FiveLoopHealth.evaluate(
            mailAccounts = emptyList(),
            calendarGranted = false,
            noteCount = -1,
            pendingTaskCount = -2,
            worldNodes = emptyList(),
            paused = false
        )
        assertEquals(CoreLoopStatus.UNCONFIGURED, empty[CoreLoopKind.MAIL].status)
        assertEquals(CoreLoopStatus.NEEDS_AUTH, empty[CoreLoopKind.CALENDAR].status)
        assertEquals(CoreLoopStatus.READY, empty[CoreLoopKind.NOTEBOOK].status)
        assertEquals(2, empty.readyCount)
        assertEquals(CoreLoopStatus.READY, empty[CoreLoopKind.TASKS].status)
        assertEquals(CoreLoopStatus.UNCONFIGURED, empty[CoreLoopKind.SMART_HOME].status)
    }

    @Test
    fun meetingRescheduleHandlesCrossYearDatesAndRejectsAmbiguousMultipleNewDates() {
        // Dec 30, 2026 (Wednesday)
        val dec30 = at(2026, 12, 30, 9, 0)

        // Single yearless date: 1月3日 15:00 must roll forward to 2027-01-03 15:00.
        val crossYear = requireNotNull(
            MeetingChangeParser.parse(
                header(1L, "【改期】季度复盘会议"),
                "季度复盘会议改至 1月3日 15:00。",
                dec30,
                zone
            )
        )
        assertEquals(MeetingChangeKind.RESCHEDULE, crossYear.kind)
        assertNull(crossYear.oldStart)
        assertEquals(at(2027, 1, 3, 15, 0), crossYear.newStart)

        // Two yearless dates spanning year boundary: 12月31日 -> 1月3日.
        val span = requireNotNull(
            MeetingChangeParser.parse(
                header(2L, "产品评审会改期"),
                "产品评审会原定 12月31日 14:00 改为 1月3日 16:00。",
                dec30,
                zone
            )
        )
        assertEquals(at(2026, 12, 31, 14, 0), span.oldStart)
        assertEquals(at(2027, 1, 3, 16, 0), span.newStart)

        // Yearless date far in the past beyond rollover window fails closed.
        assertNull(
            MeetingChangeParser.parse(
                header(3L, "周会改期"),
                "周会改到 6月1日 10:00。",
                dec30,
                zone
            )
        )

        // Ambiguous / contradictory multiple new dates must fail closed.
        val ambiguousBodies = listOf(
            "项目评审会改到 2027年1月3日 15:00，也改到 2027年1月4日 16:00。",
            "项目评审会改为 1月3日 15:00（备选 1月4日）",
            "项目评审会原定 12月31日 10:00 改到 1月3日 15:00，不是 1月5日 15:00。"
        )
        for (body in ambiguousBodies) {
            assertNull(body, MeetingChangeParser.parse(header(4L, "项目评审会"), body, dec30, zone))
        }
    }

    @Test
    fun relativeChineseWeekdayParsingWorksForMeetingUpdateAndSlotRequest() {
        // 2026-12-30 is Wednesday
        val wed = LocalDate.of(2026, 12, 30)
        val wedNow = at(2026, 12, 30, 9, 0)

        // Meeting reschedule using next Monday (2027-01-04) and this Friday (2027-01-01).
        val nextMonMeeting = requireNotNull(
            MeetingChangeParser.parse(
                header(5L, "设计评审会议"),
                "设计评审会议改到 下周一 10:00。",
                wedNow,
                zone
            )
        )
        assertEquals(at(2027, 1, 4, 10, 0), nextMonMeeting.newStart)

        val thisFriMeeting = requireNotNull(
            MeetingChangeParser.parse(
                header(6L, "项目例会"),
                "项目例会调整至 这周五 15:30。",
                wedNow,
                zone
            )
        )
        assertEquals(at(2027, 1, 1, 15, 30), thisFriMeeting.newStart)

        // Past weekday in current week (Tuesday from Wednesday) must fail closed.
        assertNull(
            MeetingChangeParser.parse(
                header(7L, "项目例会"),
                "项目例会改到 这周二 15:00。",
                wedNow,
                zone
            )
        )

        // SlotRequest weekday phrases across year boundary.
        val nextMonSlot = requireNotNull(SlotParser.parseExplicit("下周一上午一小时"))
        assertEquals(DayPart.MORNING, nextMonSlot.part)
        assertEquals(60, nextMonSlot.durationMinutes)
        val nextMonResolved = requireNotNull(nextMonSlot.resolve(wedNow, zone))
        assertEquals(at(2027, 1, 4, 8, 0), nextMonResolved.start)
        assertEquals(at(2027, 1, 4, 12, 0), nextMonResolved.end)

        val thisFriSlot = requireNotNull(SlotParser.parseExplicit("这周五下午半小时"))
        assertEquals(DayPart.AFTERNOON, thisFriSlot.part)
        assertEquals(30, thisFriSlot.durationMinutes)
        val thisFriResolved = requireNotNull(thisFriSlot.resolve(wedNow, zone))
        assertEquals(at(2027, 1, 1, 12, 0), thisFriResolved.start)
        assertEquals(at(2027, 1, 1, 18, 0), thisFriResolved.end)

        // Sanity: Wednesday's "这周一" must be rejected, not rolled forward.
        assertNotNull(wed)
        assertNull(SlotParser.parseExplicit("这周一上午一小时")?.resolve(wedNow, zone))
    }
}
