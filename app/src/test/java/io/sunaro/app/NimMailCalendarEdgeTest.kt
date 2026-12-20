// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.core.hub.BusySlot
import io.sunaro.app.core.hub.CalendarRead
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class NimMailCalendarEdgeTest {
    @Test fun smtpMarksUncertainBeforeAnyDataBytesAndNeverTreatsFailureAsNotSent() {
        var marked = false
        val target = object : OutputStream() {
            val bytes = ByteArrayOutputStream()
            var fail = false
            override fun write(b: Int) {
                if (fail) throw IOException("network")
                bytes.write(b)
            }
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (fail) throw IOException("network")
                bytes.write(b, off, len)
            }
        }
        val watched = DataWatchOutputStream(target) { marked = true }
        watched.write("EHLO [127.0.0.1]\r\n".toByteArray())
        watched.write("MAIL FROM:<sample@qq.com>\r\n".toByteArray())
        watched.write("RCPT TO:<team@example.org>\r\n".toByteArray())
        assertFalse(marked)
        target.fail = true
        assertThrows(IOException::class.java) { watched.write("DATA\r\n".toByteArray()) }
        assertTrue(marked)
        assertFalse(target.bytes.toString().contains("DATA"))
        assertEquals(Delivery.UNKNOWN, sendFailure(true))
        assertEquals(Delivery.NOT_SENT, sendFailure(false))
    }

    @Test fun htmlConversionKeepsReadableTextAndDropsHiddenMarkup() {
        val html = "<html><head><title>ignored title</title><style>body{color:red}</style></head><body>" +
            "<!-- hidden comment --><p>你好 &amp; 世界</p><script>alert(1)</script>" +
            "<div><br>第二行 &lt;b&gt;不是标签&lt;/b&gt;&#x4E2D;&#20013;</div></body></html>"
        val text = htmlToPlainText(html)
        assertTrue(text.contains("你好 & 世界"))
        assertTrue(text.contains("第二行 <b>不是标签</b>中中"))
        assertFalse(text.contains("ignored title"))
        assertFalse(text.contains("alert"))
        assertFalse(text.contains("hidden comment"))
    }

    @Test fun oversizedHtmlIsBoundedAndIncludesVisibleTruncationMarker() {
        val limited = htmlToPlainText("<p>" + "字".repeat(1000) + "</p>", 120)
        assertTrue(limited.length <= 120)
        assertTrue(limited.endsWith(TEXT_TRUNCATED))
        assertTrue(limited.startsWith("字"))

        val huge = htmlToPlainText("<p>" + "a".repeat(500_000) + "</p>", 256)
        assertTrue(huge.length <= 256)
        assertTrue(huge.endsWith(TEXT_TRUNCATED))

        val emoji = htmlToPlainText("🌞".repeat(100), 30)
        assertTrue(emoji.length <= 30)
        assertTrue(emoji.endsWith(TEXT_TRUNCATED))
        for (index in emoji.indices) {
            val c = emoji[index]
            if (c.isHighSurrogate()) {
                assertTrue(index + 1 < emoji.length && emoji[index + 1].isLowSurrogate())
            }
            if (c.isLowSurrogate()) {
                assertTrue(index > 0 && emoji[index - 1].isHighSurrogate())
            }
        }
    }

    @Test(timeout = 5_000)
    fun deeplyNestedAndMalformedMarkupDoNotStallOrOverflow() {
        val depth = 30_000
        val deep = "<div>".repeat(depth) + "深层文本" + "</div>".repeat(depth)
        assertEquals("深层文本", htmlToPlainText(deep))

        val malformed = htmlToPlainText("<".repeat(300_000), 100)
        assertTrue(malformed.length <= 100)
        assertTrue(malformed.endsWith(TEXT_TRUNCATED))
    }

    @Test fun meetingPreviewHonorsExplicitZoneAndRejectsDstGap() {
        val account = MailAccount("id", "sample@qq.com", MailCheck.OK, MailCheck.OK, 0)
        val header = InboxHeader(InboxKey(account.id, account.version, 11), 42, "项目例会", "team", "")
        val body = "会议日期 2030年12月18日 14:30"
        val now = 1800000000000L
        val shanghai = ZoneId.of("Asia/Shanghai")
        val newYork = ZoneId.of("America/New_York")
        val proofs = MailMeetings()
        val sh = proofs.preview(header, body, now, shanghai)!!
        val ny = proofs.preview(header, body, now, newYork)!!
        assertEquals(LocalDateTime.of(2030, 12, 18, 14, 30).atZone(shanghai).toInstant().toEpochMilli(), sh.start)
        assertEquals(13 * 3_600_000L, ny.start!! - sh.start!!)
        assertNotNull(proofs.preview(header, body, now))

        val approved = proofs.approve(account, header, body, now, shanghai)!!
        assertEquals(sh, approved)
        assertTrue(proofs.current(approved, now))

        val gapZone = ZoneId.of("America/New_York")
        val gapLocal = LocalDateTime.of(2030, 3, 10, 2, 30)
        assertTrue(gapZone.rules.getValidOffsets(gapLocal).isEmpty())
        val gapBody = "会议日期 2030年3月10日 02:30"
        assertNull(proofs.preview(header, gapBody, now, gapZone))
        assertNotNull(proofs.preview(header, gapBody, now, shanghai))
    }

    @Test fun calendarReadNeverReportsFreeForUnknownRevokedEmptyVisibleOrCappedState() {
        val slots = listOf(BusySlot(100, 200))
        assertNull(CalendarRead.complete(null, true, true))
        assertNull(CalendarRead.complete(slots, false, true))
        assertNull(CalendarRead.complete(slots, true, false))
        assertEquals(emptyList<BusySlot>(), CalendarRead.complete(emptyList(), true, true))
        assertEquals(slots, CalendarRead.complete(slots, true, true))

        val capped = List(CalendarRead.MAX_SLOTS) { BusySlot(it * 10L, it * 10L + 5) }
        assertNull(CalendarRead.complete(capped, true, true))
        assertEquals(CalendarRead.MAX_SLOTS - 1, CalendarRead.complete(capped.drop(1), true, true)!!.size)

        assertFalse(CalendarRead.validRange(10, 10))
        assertFalse(CalendarRead.validRange(11, 10))
        assertTrue(CalendarRead.validRange(10, 11))
        assertTrue(CalendarRead.busy(slots, 150, 250))
        assertTrue(CalendarRead.busy(slots, 50, 150))
        assertFalse(CalendarRead.busy(slots, 200, 300))
        assertFalse(CalendarRead.busy(slots, 0, 100))
        assertFalse(CalendarRead.busy(emptyList(), 0, 100))
    }
}
