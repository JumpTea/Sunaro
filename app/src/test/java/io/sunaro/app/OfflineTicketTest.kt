// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import org.junit.Assert.*
import org.junit.Test

class OfflineTicketTest {
    private val id = "020adff0-dd27-4a03-b1c4-64e838e0407f"
    private val ticket = OfflineTicket("diff", "雨🌧\r\n风\r晴", "雨🌧\n风\n晴", 5000, id)
    private val digest = "8be26528dcf2a9f32fe3664c8b0b306b4a0ceff4875c06676609f14e13e22175"
    private val output = "两份文本逐行一致（忽略换行格式）"
    private val raw = """{"protocol": 1, "id": "$id", "digest": "$digest", "output": "$output"}"""

    @Test fun preservesPythonDigestAndDoesNotNormalizeTheOriginalBytes() {
        assertEquals(ReceiptReview.Preview(output), ticket.inspect(raw, 3000))
        assertEquals(output, ticket.verify(raw, 4999))
        assertNull(ticket.copy(left = "雨🌧\n风\n晴").verify(raw, 3000))
        assertEquals(ReceiptReview.Rejected(ReceiptIssue.EXPIRED), ticket.inspect(raw, 5000))
        val quoted = """a \"q\" [S2] {k:v} https://example.invalid"""
        assertEquals("a \"q\" [S2] {k:v} https://example.invalid", ticket.verify(raw.replace(output, quoted), 3000))
    }

    @Test fun rejectsMismatchedMalformedDuplicateAndUnsupportedReceiptFields() {
        fun check(issue: ReceiptIssue, value: String) {
            assertEquals(ReceiptReview.Rejected(issue), ticket.inspect(value, 3000))
            assertNull(ticket.verify(value, 3000))
        }
        check(ReceiptIssue.VERSION, raw.replace(": 1,", ": 2,"))
        check(ReceiptIssue.VERSION, raw.replace(": 1,", ": \"1\","))
        check(ReceiptIssue.MISMATCH, raw.replace(id, "other"))
        check(ReceiptIssue.MISMATCH, raw.replace(digest, "other"))
        check(ReceiptIssue.FORMAT, raw.replaceFirst("{", """{"id":"other","""))
        check(ReceiptIssue.FORMAT, raw.replaceFirst("{", """{"extra":true,"""))
        check(ReceiptIssue.FORMAT, raw.dropLast(1))
        check(ReceiptIssue.FORMAT, "[]")
        check(ReceiptIssue.SIZE, raw.replace(output, "字".repeat(11000)))
        check(ReceiptIssue.CONTENT, raw.replace(output, "a".repeat(12001)))
        check(ReceiptIssue.CONTENT, raw.replace(output, "a\\u0000b"))
        check(ReceiptIssue.CONTENT, raw.replace(output, " "))
        assertEquals(12000, ticket.verify(raw.replace(output, "a".repeat(12000)), 3000)?.length)
    }

    @Test fun validatesIdentifiersClockAndInputLimitsBeforeExport() {
        assertTrue(ticket.copy(expires = 3000 + OfflineTicket.WINDOW).valid(3000))
        assertFalse(ticket.copy(expires = 3001 + OfflineTicket.WINDOW).valid(3000))
        assertTrue(ticket.copy(left = "🌱".repeat(2000)).valid(3000))
        for (case in listOf(ticket.copy(protocol = 0), ticket.copy(operation = "outline"),
            ticket.copy(operation = "unsupported"), ticket.copy(id = ""), ticket.copy(id = id.uppercase()),
            ticket.copy(left = "🌱".repeat(2001)), ticket.copy(right = "\t"), ticket.copy(left = "\uD800"),
            ticket.copy(left = "x\u007F"), ticket.copy(right = "x\u0000"), ticket.copy(expires = 3000))) {
            assertFalse(case.valid(3000))
        }
    }

    @Test fun onlyReviewedOfflineReceiptsCanBeSelectedAndRemainDistinctFromModelReports() {
        val rawTask = AgentTaskState("原始目标", TaskKind.CHECKLIST, 2, offline = true,
            output = "开头\n只取这里 [S1] https://example.invalid\n末尾")
        val waiting = rawTask.transition(3, TaskPhase.REVIEW, TaskEvent.READY)
        val done = waiting.transition(4, TaskPhase.DONE, TaskEvent.COMPLETED)
        assertFalse(waiting.hasReviewedReceipt(null))
        assertFalse(done.hasReviewedReceipt(done.id))
        assertFalse(done.copy(kind = TaskKind.DRAFT).hasReviewedReceipt(null))
        assertFalse(done.copy(offline = false).hasReviewedReceipt(null))
        assertFalse(done.copy(timeline = emptyList(), reviewed = true).hasReviewedReceipt(null))
        assertFalse(done.copy(output = " ").hasReviewedReceipt(null))
        assertFalse(done.hasReviewedReport(null))
        assertNull(ReviewedReport.preview(done, null, "旧引用"))
        assertTrue(done.transition(5, TaskPhase.DONE, TaskEvent.NOTE_CREATED).hasReviewedReceipt(null))
        val preview = requireNotNull(ReviewedReport.receipt(done, null, "旧引用"))
        assertTrue(preview.receipt)
        assertTrue(preview.current(listOf(done), null))
        assertFalse(preview.current(emptyList(), null))
        assertFalse(preview.current(listOf(done.copy(version = 8)), null))
        val item = requireNotNull(preview.excerpt(preview.text.indexOf("只"), preview.text.lastIndexOf('\n'), "回执节选"))
        assertEquals("只取这里 〔旧引用 1〕", item.excerpt)
        assertEquals("", item.url)
        assertFalse(item.excerpt.contains(done.goal))
        assertTrue(Research.references(item.excerpt, listOf(item)).isEmpty())
    }
}
