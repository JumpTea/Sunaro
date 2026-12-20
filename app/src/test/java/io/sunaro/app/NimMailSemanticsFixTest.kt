// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.hub.CalendarDraft
import io.sunaro.app.core.hub.DraftParser
import io.sunaro.app.core.mail.CalendarWindow
import io.sunaro.app.core.mail.MailDraft
import io.sunaro.app.core.mail.MailFollow
import io.sunaro.app.core.mail.MailIntake
import io.sunaro.app.core.mail.NimConnectors
import io.sunaro.app.core.mail.ReplyWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class NimMailSemanticsFixTest {
    private val utc = ZoneOffset.UTC
    private val now = Instant.parse("2026-12-16T12:00:00Z").toEpochMilli()

    // --- DraftParser / HubDetails ---------------------------------------------------------

    private fun notice(text: String, title: String = "评审") = DraftParser.parse(
        InfoItem("i", InfoSourceKind.NOTIFICATION, "sample", "sample", title, text, now), now, utc
    )

    @Test fun draftParserRejectsNegatedRescheduledAndDeadlineWords() {
        val unsafe = listOf(
            "12月18日 14:30 改期",
            "12月18日 14:30 改到别的日子",
            "12月18日 14:30 改为线上",
            "12月18日 14:30 推迟",
            "12月18日 14:30 延后",
            "12月18日 14:30 提前",
            "12月18日 14:30 顺延",
            "12月18日 14:30 不开了",
            "12月18日 14:30 不参加",
            "12月18日 14:30 不能参加",
            "请于12月18日 14:30截止提交",
            "12月18日 14:30 是期限",
            "12月18日 14:30 以前完成",
            "12月18日 14:30 之前完成"
        )
        for (text in unsafe) assertNull(text, notice(text))
    }

    @Test fun draftParserRejectsZeroWidthControlsAndFullWidthBypass() {
        assertNull("zero-width cancel", notice("12月18日 14:30 取\u200B消"))
        assertNull("zero-width title", notice("12月18日 14:30 开会", "评\u200B审"))
        assertNull("bidi override", notice("12月18日 14:30 取\u202E消"))
        assertNull("null control", notice("12月18日 14:30 取\u0000消"))
        // NFKC folds full-width Latin so the case-insensitive cancellation word is matched.
        assertNull("full-width cancel", notice("12月18日 14:30 ｃａｎｃｅｌ"))
        assertEquals(Instant.parse("2026-12-18T14:30:00Z").toEpochMilli(),
            notice("12月18日 14:30 开会")?.start)
    }

    @Test fun mailboxParserNormalizesAndRejectsHiddenCharacters() {
        val expected = Instant.parse("2026-12-18T14:30:00Z").toEpochMilli()
        val parsed: CalendarDraft? = DraftParser.fromMailbox("项目评审", "会议日期 2026年12月18日 14:30", now, utc)
        assertEquals(expected, parsed?.start)
        assertNull(DraftParser.fromMailbox("项目评审", "会议日期 2026年12月18日 14:30 取\u200B消", now, utc))
        assertNull(DraftParser.fromMailbox("项目\u200B评审", "会议日期 2026年12月18日 14:30", now, utc))
        assertNull(DraftParser.fromMailbox("项目评审", "会议日期 2026年12月18日 14:30 取消", now, utc))
    }

    // --- MailAssistantModel ---------------------------------------------------------------

    @Test fun mailIntakeNeverConfirmsNegatedOrRescheduledTimes() {
        for (text in listOf(
            "主题：会议\n明天下午三点不行",
            "主题：会议\n明天下午三点不可以",
            "主题：会议\n明天下午三点没空",
            "主题：会议\n明天下午三点不方便",
            "主题：会议\n明天下午三点去不了",
            "主题：会议\n明天下午三点不行，改周四上午",
            "主题：会议\n改到周五下午三点",
            "主题：会议\n会议改期，周五下午三点"
        )) {
            val mail = requireNotNull(MailIntake.parse(text))
            assertFalse(text, mail.canConfirmTime)
            assertTrue(text, mail.timeCue.isEmpty())
        }
    }

    @Test fun mailIntakeBlocksDeadlineAndRangeExpressionsButKeepsClearTimes() {
        for (text in listOf(
            "主题：会议\n明天下午四点以前回复",
            "主题：会议\n明天下午四点之后回复",
            "主题：会议\n明天下午四点以后回复",
            "主题：会议\n明天下午三点到五点开会",
            "主题：会议\n明天下午三点至五点开会",
            "主题：会议\n明天下午三点或四点开会"
        )) {
            val mail = requireNotNull(MailIntake.parse(text))
            assertFalse(text, mail.canConfirmTime)
        }
        val clear = requireNotNull(MailIntake.parse("主题：周五读书会\n周五下午三点见。"))
        assertTrue(clear.canConfirmTime)
        assertEquals("周五下午三点", clear.timeCue)
        // A subject saying "改期" with the new time on another line still confirms the new time.
        val rescheduledSubject = requireNotNull(MailIntake.parse("主题：读书会改期\n周五下午三点见。"))
        assertTrue(rescheduledSubject.canConfirmTime)
        assertEquals("周五下午三点", rescheduledSubject.timeCue)
    }

    // --- NimConnectors.window -------------------------------------------------------------

    @Test fun calendarWindowRejectsExplicitOtherTimeZones() {
        val day = LocalDate.of(2026, 12, 31)
        val zone = ZoneId.of("Asia/Shanghai")
        for (text in listOf(
            "明天下午三点（北京时间）有空吗",
            "明天下午三点当地时间有空吗",
            "明天下午三点 UTC 有空吗",
            "明天下午三点 GMT 有空吗",
            "上午9点 PST 有冲突吗",
            "下午两点 EST 有空吗",
            "下午两点 CST 有空吗",
            "下午两点 JST 有空吗",
            "明天下午有哪些空档（北京时间）"
        )) assertNull(text, NimConnectors.window(text, day, zone))
        assertNotNull(NimConnectors.window("明天下午三点有空吗", day, zone))
    }

    @Test fun calendarWindowRejectsAmbiguousNoonAndMidnightMappings() {
        val day = LocalDate.of(2026, 12, 31)
        val zone = ZoneId.of("Asia/Shanghai")
        for (text in listOf(
            "明天上午十二点有空吗",
            "明天下午十二点有空吗",
            "明天晚上十二点有空吗",
            "明天晚上12:00有空吗"
        )) assertNull(text, NimConnectors.window(text, day, zone))
    }

    @Test fun calendarWindowExpiredTracksPointAndRangeWindows() {
        val day = LocalDate.of(2026, 12, 31)
        val zone = ZoneId.of("Asia/Shanghai")
        val point = requireNotNull(NimConnectors.window("明天下午三点有空吗", day, zone))
        assertFalse(point.expired(point.start - 1))
        assertTrue(point.expired(point.start))
        assertTrue(point.expired(point.end))
        val range = requireNotNull(NimConnectors.window("明天下午找个一小时的空档", day, zone))
        assertFalse(range.expired(range.start))
        assertFalse(range.expired(range.end - 1))
        assertTrue(range.expired(range.end))
    }

    // --- NimConnectors.follow -------------------------------------------------------------

    @Test fun followSupportsMultiDigitChineseOrdinals() {
        assertEquals(MailFollow(10, true, "收到"), NimConnectors.follow("回复第十一封，说收到"))
        assertEquals(MailFollow(11, false, ""), NimConnectors.follow("查看第十二封邮件"))
        assertEquals(MailFollow(22, true, ""), NimConnectors.follow("第二十三封帮我回复，看看明天下午三点有空吗"))
        assertEquals(MailFollow(19, true, "可以"), NimConnectors.follow("回第二十封，说可以"))
    }

    // --- NimConnectors.dateChoice ---------------------------------------------------------

    @Test fun dateChoiceFlagsColonTimesWithoutHalfDay() {
        val day = Instant.parse("2026-12-20T00:00:00Z").toEpochMilli()
        fun draft(body: String) = MailDraft("a@example.org", "会议", body)
        val bare = requireNotNull(NimConnectors.dateChoice(draft("3:00开会"), day, utc))
        assertTrue(bare.unclearHalfDay)
        val afternoon = requireNotNull(NimConnectors.dateChoice(draft("下午3:00开会"), day, utc))
        assertFalse(afternoon.unclearHalfDay)
        val midnightOrNoon = requireNotNull(NimConnectors.dateChoice(draft("12:00开会"), day, utc))
        assertTrue(midnightOrNoon.unclearHalfDay)
        val evening = requireNotNull(NimConnectors.dateChoice(draft("19:00开会"), day, utc))
        assertFalse(evening.unclearHalfDay)
    }

    @Test fun dateChoiceBlocksMultipleTimesInsteadOfFailingOpen() {
        val day = Instant.parse("2026-12-20T00:00:00Z").toEpochMilli()
        for (body in listOf("下午三点或四点开会", "下午三点到五点开会", "下午三点还是四点开会")) {
            val choice = requireNotNull(NimConnectors.dateChoice(MailDraft("a@example.org", "会议", body), day, utc))
            assertTrue(body, choice.unclearHalfDay)
        }
    }

    @Test fun dateChoiceSupportsLijiAndProtectsPastExplicitDates() {
        // Sunday in UTC; Thursday of the current week is already past.
        val day = Instant.parse("2026-12-20T00:00:00Z").toEpochMilli()
        val sunday = LocalDate.of(2026, 12, 20)
        fun draft(body: String) = MailDraft("a@example.org", "会议", body)
        val weekday = requireNotNull(NimConnectors.dateChoice(draft("礼拜四下午三点开会"), day, utc))
        assertTrue(weekday.past)
        val repaired = weekday.applyTo("礼拜四下午三点开会", weekday.next)
        assertFalse(repaired.contains("礼拜四"))
        assertTrue(repaired.endsWith("下午三点开会"))
        val explicit = requireNotNull(NimConnectors.dateChoice(draft("2020年1月1日下午三点开会"), day, utc))
        assertTrue(explicit.past)
        assertFalse(explicit.applyTo("2020年1月1日下午三点开会", explicit.next).contains("2020"))
        // A future weekday or explicit future date needs no missing-day prompt.
        assertNull(NimConnectors.dateChoice(draft("礼拜日下午三点开会"), day, utc))
        assertNull(NimConnectors.dateChoice(draft("2026年12月31日下午三点开会"), day, utc))
        // A past "今天" still rolls to tomorrow via the explicit-today contract.
        val late = Instant.parse("2026-12-20T23:59:00Z").toEpochMilli()
        val today = requireNotNull(NimConnectors.dateChoice(draft("今天下午三点开会"), late, utc))
        assertTrue(today.past)
        assertEquals(sunday.plusDays(1), today.next)
        assertEquals("2026-12-21 下午三点开会", today.applyTo("今天下午三点开会", today.next))
        // Negated or rescheduled drafts never pass through as a confirmable time.
        val negated = requireNotNull(NimConnectors.dateChoice(draft("明天下午三点不行，改周四上午"), day, utc))
        assertTrue(negated.unclearHalfDay)
    }

    // --- ReplyWriter ----------------------------------------------------------------------

    @Test fun replyWriterNeverGeneratesAffirmativeTemplateForNegationOrReschedule() {
        for (text in listOf(
            "明天下午三点不行，改周四上午",
            "明天下午三点不行",
            "改到周五下午三点",
            "明天下午三点不可以",
            "明天下午三点没空"
        )) {
            val out = requireNotNull(ReplyWriter.draft(text))
            assertFalse(text, out.contains("我这边可以"))
            assertFalse(text, out == "明天下午三点可以，谢谢！")
        }
        val negated = requireNotNull(ReplyWriter.draft("明天下午三点不行，改周四上午"))
        assertTrue(negated.contains("不行"))
        assertTrue(negated.contains("改周四上午"))
        val positive = ReplyWriter.draft("明天下午三点可以")
        assertEquals("您好，明天下午三点我这边可以，谢谢您的安排。", positive)
        assertEquals("明天下午三点可以，谢谢！", ReplyWriter.draft("明天下午三点可以", brief = true))
    }

    @Test fun shorteningAndPolishingPreserveNegationAndReschedule() {
        val previous = "您好，明天下午三点不行，改周四上午。谢谢！"
        for (instruction in listOf("再简短些", "更礼貌些")) {
            val out = requireNotNull(ReplyWriter.draft(instruction, previous))
            assertTrue(instruction, out.contains("不行"))
            assertTrue(instruction, out.contains("改周四上午"))
            assertFalse(instruction, out.contains("我这边可以"))
        }
        val short = requireNotNull(ReplyWriter.draft("再简短些", previous))
        assertFalse(short.matches(Regex("""您好，.*谢谢！""")))
        val range = requireNotNull(ReplyWriter.draft("再简短些", "您好，明天下午三点到五点可以。谢谢！"))
        assertTrue(range.contains("到五点"))
    }
}
