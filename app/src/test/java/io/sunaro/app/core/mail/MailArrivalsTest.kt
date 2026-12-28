// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import java.io.ByteArrayOutputStream
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class MailArrivalsTest {
    private val account = MailAccount("a", "test@qq.com", MailCheck.OK, MailCheck.OK, 0)
    private val output = ByteArrayOutputStream()
    private val since = Instant.parse("2026-12-02T00:00:00Z").toEpochMilli()
    private fun server(response: String) = MailExchange(response.replace("\n", "\r\n").byteInputStream(), output)
    private fun open(n: Int) = "* $n EXISTS\n* OK [UIDVALIDITY 88] valid\nE1 OK [READ-ONLY] ready\n"
    private fun search(ids: String) = "* SEARCH $ids\nQ1 OK done\n"
    private fun row(id: Int) = "* 1 FETCH (UID $id INTERNALDATE \" 2-Dec-2026 08:00:00 +0800\")\n"
    private val end = "D1 OK done\n"

    @Test fun includesAlreadyReadArrivalsAndChecksExactCutoff() {
        val input = open(2) + search("7 5") + row(5) + "* 2 FETCH (INTERNALDATE \"01-Dec-2026 16:59:59 -0700\" UID 7)\n" + end
        val result = server(input).readArrivals(account, since, 88, 4)
        assertEquals(MailCheck.OK, result.check)
        assertEquals(listOf(5L), result.uids)
        assertEquals(since, result.received[5L])
        assertEquals(7L, result.through)
        assertTrue(output.toString().contains("UID SEARCH SINCE 01-Dec-2026 UID 5:*"))
        assertFalse(output.toString().contains("UNSEEN"))
    }

    @Test fun oldestFirstAcrossLongSearchAndRotatedValidity() {
        val ids = (150 downTo 1).joinToString(" ")
        val input = open(150) + search(ids) + (1..10).joinToString("") { row(it) } + end
        val result = server(input).readArrivals(account, since, 85, 149)
        assertEquals((1L..10L).toList(), result.uids)
        assertEquals(10L, result.through)
        assertTrue(result.more)
        assertTrue(output.toString().contains(" UID 1:*"))
        val stream = "* SEARCH $ids\r\n".byteInputStream()
        assertEquals((150L downTo 50L).toList(), parseSearchUids(150) { stream.read() })
    }

    @Test fun imapStarDoesNotReplayTheLastUid() {
        val result = server(open(2) + search("9")).readArrivals(account, since, 88, 9)
        assertEquals(MailCheck.OK, result.check)
        assertTrue(result.uids.isEmpty())
        assertEquals(9L, result.through)
        assertFalse(output.toString().contains("FETCH"))
    }

    @Test fun malformedOrIncompleteResponseCannotAdvanceCursor() {
        val valid = open(2) + search("5 7") + row(5) + row(7) + end
        for (input in listOf(valid.replace(row(7), ""), valid.replace(row(7), row(5)),
            valid.replace("5 7", "5 5"), valid.replace(" 2-Dec", "32-Dec"),
            valid.replace("UIDVALIDITY 88", "UIDVALIDITY 0"), valid.replace("D1 OK", "D1 NO"))) {
            val result = server(input).readArrivals(account, since, 88, 4)
            assertNotEquals(MailCheck.OK, result.check)
            assertEquals(0L, result.through)
        }
    }
}
