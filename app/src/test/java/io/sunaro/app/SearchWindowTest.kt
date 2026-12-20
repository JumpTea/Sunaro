// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class SearchWindowTest {
    private fun parse(line: String, total: Long = 70000): List<Long>? {
        val stream = ("* SEARCH " + line + "\r\n").byteInputStream()
        return parseSearchUids(total) { stream.read() }
    }

    @Test fun largeUnsortedResultsKeepNewestWindowAndFlag() {
        val raw = (1..65536).reversed().joinToString(" ") { (it * 64000L).toString() }
        assertEquals((65536 downTo 65436).map { it * 64000L }, parse(raw))
        assertNull(parse("$raw 2"))
        assertEquals(listOf(4294967295L, 7L, 2L), parse("7 4294967295 2"))
    }

    @Test fun malformedTailAndOldDuplicatesInvalidateEntireWindow() {
        val raw = (1..5000).joinToString(" ")
        for (tail in listOf(" 1", " 00", " 4294967296", " xxx", " ", "  9000")) assertNull(parse(raw + tail))
        assertNull(parse("2 4", 1))
        val broken = "* SEARCH 1 2\r".byteInputStream()
        assertNull(parseSearchUids(3) { broken.read() })
    }

    @Test fun bodySearchRequiresExplicitScopeAndDoesNotDownloadMessageContents() {
        fun check(includeBody: Boolean) {
            val out = ByteArrayOutputStream()
            val reply = "+ ready\r\n".repeat(if (includeBody) 3 else 2) + "* SEARCH 12\r\nQ1 OK done\r\n"
            val server = MailExchange(reply.byteInputStream(), out)
            val query = if (includeBody) InboxSearch.create("计划", true) else InboxSearch.create("计划")
            assertEquals(listOf(12L), server.searchInbox(requireNotNull(query), 20))
            val sent = out.toString("UTF-8")
            assertEquals(includeBody, sent.contains("OR BODY {6}\r\n计划 OR SUBJECT"))
            assertTrue(sent.contains("OR SUBJECT {6}\r\n计划 FROM {6}\r\n计划\r\n"))
            assertFalse(sent.contains("FETCH"))
        }
        check(false)
        check(true)
    }
}
