// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class InboxPageTest {
    private val qq = MailAccount("a", "test@qq.com", MailCheck.OK, MailCheck.OK, 0)
    private val net = qq.copy(id = "b", address = "test@163.com")
    private val key = InboxKey(qq.id, qq.version, 88)
    private val output = ByteArrayOutputStream()
    @Test fun loadedPageSearchKeepsOriginalPositionsWithoutChangingPageSelection() {
        val first = InboxPage(MailCheck.OK, listOf(
            InboxHeader(key, 77, "Other", "A", ""),
            InboxHeader(key, 51, "Plan", "B", "")))
        val second = InboxPage(MailCheck.OK, listOf(InboxHeader(key, 9, "Other", "Planner", "")))
        val pages = listOf(first, second)
        assertEquals(listOf(1, 2), pages.visibleHeaders(0, " plan ").map { it.index })
        assertEquals(listOf(51L, 9L), pages.visibleHeaders(1, "PLAN").map { it.value.uid })
        assertEquals(listOf(2), pages.visibleHeaders(1, " ").map { it.index })
        assertTrue(pages.visibleHeaders(0, "missing").isEmpty())
    }

    @Test fun mixedAccountsOrExpiredWindowsNeverReturnCachedMatches() {
        fun sample(k: InboxKey) = InboxPage(MailCheck.OK, listOf(InboxHeader(k, 1, "Plan", "", "")))
        for (other in listOf(key.copy(accountId = "b"), key.copy(version = "new"), key.copy(validity = 89))) {
            assertTrue(listOf(sample(key), sample(other)).visibleHeaders(0, "Plan").isEmpty())
        }
        val expired = InboxPage(MailCheck.UNSUPPORTED, expired = true)
        assertTrue(listOf(sample(key), expired).visibleHeaders(0, "Plan").isEmpty())
    }
    private fun server(raw: String) = MailExchange(raw.replace("\n", "\r\n").byteInputStream(), output)
    private fun open(n: Int) = "* $n EXISTS\n* OK [UIDVALIDITY 88] valid\nE1 OK [READ-ONLY] ready\n"
    private fun ids(n: Int) = (1..n).joinToString("") { "* $it FETCH (UID " + (it * 3) + ")\n" } + "F1 OK done\n"
    private fun header(uid: Int, end: Boolean = false): String {
        val text = "Subject: =?UTF-8?B?5L2g?=\n =?UTF-8?Q?=E5=A5=BD?=\nFrom: 示例\nDate: Fri\n\n"
        val size = text.replace("\n", "\r\n").toByteArray().size
        val field = "BODY[HEADER.FIELDS (SUBJECT FROM DATE MESSAGE-ID REFERENCES IN-REPLY-TO)] {$size}\n$text"
        return if (end) "* 1 FETCH ($field UID $uid)\n" else "* 1 FETCH (UID $uid $field)\n"
    }

    @Test fun refreshReusesOnlySurvivorsAndRechecksFlags() {
        val cached = listOf(9L, 6L, 3L).map { InboxHeader(key, it, "old", "", "") }
        val snapshot = open(3) + "* 1 FETCH (UID 3 FLAGS ())\n* 2 FETCH (FLAGS (\\Answered) UID 9)\n" +
            "* 3 FETCH (UID 91 FLAGS ())\nF1 OK done\n"
        val page = server(snapshot + header(91) + "H1 OK done\n").readPage(qq, null, cached = cached)
        assertEquals(listOf(91L, 9L, 3L), page.rows.map { it.uid })
        assertTrue(page.rows[1].answeredFlag)
        assertTrue(output.toString().contains("UID FETCH 91 ("))
        output.reset()
        val again = server(snapshot).readPage(qq, null, cached = page.rows)
        assertEquals(page.rows.map { it.uid }, again.rows.map { it.uid })
        assertFalse(output.toString().contains("BODY"))
        assertTrue(server(snapshot.replace("UID 9)", "UID 3)")).readPage(qq, null, cached = cached).rows.isEmpty())
    }

    @Test fun changedValidityForcesFreshHeadersEvenForIdenticalUid() {
        val old = InboxHeader(key, 3, "old", "", "")
        val page = server(open(1).replace("88", "89") + ids(1) + header(3) + "H1 OK done\n")
            .readPage(qq, null, cached = listOf(old))
        assertEquals(89L, page.rows.single().key.validity)
        assertNotEquals(old.subject, page.rows.single().subject)
    }

    @Test fun answeredIsOnlyAnExactFlagAndMayFollowTheLiteral() {
        fun fetch(value: String) = server(open(1) + ids(1) + value + "H1 OK done\n").readPage(qq, null)
        val before = header(3).replace("UID 3 ", "FLAGS (\\Seen \\ANSWERED) UID 3 ")
        val after = header(3, true).replace(" UID 3)", " UID 3 FLAGS (\\Answered))")
        assertTrue(fetch(before).rows.single().answeredFlag)
        assertTrue(fetch(after).rows.single().answeredFlag)
        assertFalse(fetch(before.replace("\\ANSWERED", "\\AnsweredLater")).rows.single().answeredFlag)
        assertFalse(fetch(header(3)).rows.single().answeredFlag)
        for (extra in listOf("UID 3", "FLAGS ()", "UNKNOWN")) {
            assertEquals(MailCheck.UNSUPPORTED, fetch(before.replace("UID 3 ", "$extra UID 3 ")).check)
        }
    }

    @Test fun threadsFollowFoldedReferencesAndParentsWithinOneWindowOnly() {
        fun row(id: String, extra: String = "", scope: InboxKey = key) = decodeHeader(scope, 1,
            "Subject: Same\r\nMessage-ID: <$id@test>\r\n$extra\r\n\r\n".toByteArray())
        val root = row("root")
        val mid = row("mid", "References:\r\n <root@test>")
        val last = row("last", "In-Reply-To: <mid@test>")
        val rows = listOf(root, mid, last, row("other"), row("root", scope = key.copy(version = "v2")),
            row("root", scope = key.copy(accountId = "b")), row("root", scope = key.copy(validity = 99)))
        val groups = InboxThreads(rows)
        assertEquals(listOf(mid, last), groups.related(root))
        assertEquals(listOf(root, mid), groups.related(last))
        rows.drop(3).forEach { assertTrue(groups.related(it).isEmpty()) }
    }

    @Test fun duplicateIdsLoopsAndMalformedReferencesDoNotMerge() {
        fun row(id: String, parent: String) = decodeHeader(key, 1,
            "Message-ID: <$id@test>\r\nReferences: $parent\r\n\r\n".toByteArray())
        val rows = listOf(row("a", "<b@test>"), row("b", "<a@test>"), row("c", "<a@test>"),
            row("d", "<r@test>"), row("d", "<r@test>"), row("e", "<r@test>"),
            row("f", "<r@test> <r@test>"), row("g", "<r@test>\r\nReferences: <r@test>"),
            row("h", "<r@test> garbage"))
        val groups = InboxThreads(rows)
        rows.forEach { assertTrue(groups.related(it).isEmpty()) }
    }

    @Test fun searchUsesUtf8ByteCountsAndFetchesOnlyMatchedHeaders() {
        val query = requireNotNull(InboxSearch.create(" 会\"\\ "))
        val reply = "+ ready\n+\n* SEARCH 3 901\nQ1 OK done\n"
        val page = server(open(500) + reply + header(3) + header(901) + "H1 OK done\n")
            .readPage(qq, null, query)
        assertEquals(listOf(901L, 3L), page.rows.map { it.uid })
        val wire = output.toString("UTF-8")
        assertTrue(wire.contains("Q1 UID SEARCH CHARSET UTF-8 OR SUBJECT {5}\r\n会\"\\ FROM {5}\r\n会\"\\\r\n"))
        assertTrue(wire.contains("H1 UID FETCH 901,3 (UID FLAGS BODY.PEEK"))
        assertFalse(wire.contains("F1 FETCH"))
    }

    @Test fun searchFreezesMostRecentHundredAndNeverRepeatsTermOnContinuation() {
        val query = requireNotNull(InboxSearch.create("plan"))
        val matches = (1..101).joinToString(" ") { (it * 3).toString() }
        val first = server(open(300) + "+ ready\n+ ready\n* SEARCH $matches\nQ1 OK done\n" +
            (92..101).joinToString("") { header(it * 3) } + "H1 OK done\n").readPage(qq, null, query)
        assertTrue(first.limited)
        assertEquals(303L, first.rows.first().uid)
        val cursor = requireNotNull(first.next)
        assertEquals(90, cursor.remaining.size)
        assertEquals(6L, cursor.remaining.last())
        output.reset()
        val next = server(open(310) + (82..91).joinToString("") { header(it * 3) } + "H1 OK done\n")
            .readPage(qq, first.next)
        assertEquals(273L, next.rows.first().uid)
        assertFalse(output.toString().contains("SEARCH"))
        assertFalse(output.toString().contains("plan"))
    }

    @Test fun confirmedEmptyInboxTracksFirstArrivalWithoutRewindingOrTreatingSearchAsEmpty() {
        val a = qq.copy(watchId = "active", alerts = true)
        val empty = server(open(0)).readPage(a, null)
        val baseline = requireNotNull(WatchState().plan(a, empty, 1, emptyList()))
        assertNull(baseline.second)
        assertEquals(WatchState(88, 0), baseline.first)
        val first = InboxPage(MailCheck.OK, listOf(InboxHeader(key, 7, "Hi", "", "")))
        val seen = requireNotNull(baseline.first.plan(a, first, 2, emptyList())).first
        assertEquals(7L, seen.uid)
        assertNull(seen.plan(a, empty, 3, emptyList()))
        assertNull(seen.plan(a, first, 4, emptyList()))
        assertNull(WatchState().plan(a.copy(id = "other"), empty, 5, emptyList()))
        assertNull(WatchState().plan(a, InboxPage(MailCheck.OK), 6, emptyList()))
    }

    @Test fun emptyIsDistinctFromRefusalMalformedAndUnconfirmedResults() {
        val term = requireNotNull(InboxSearch.create("plan"))
        fun read(reply: String) = server(open(2) + reply).readPage(qq, null, term)
        val noHits = read("+ ready\n+ ready\n* SEARCH\nQ1 OK done\n")
        assertEquals(MailCheck.OK, noHits.check)
        assertNull(noHits.emptyInbox)
        for (bad in listOf("1 1", "0", "-1", "01", "4294967296", "1 2 3", "1x")) {
            assertEquals(MailCheck.UNSUPPORTED, read("+\n+\n* SEARCH $bad\nQ1 OK done\n").check)
        }
        assertEquals(MailCheck.UNSUPPORTED, read("+\n+\n* SEARCH 2\nQ1 NO bad\n").check)
        assertFalse(output.toString().contains("H1 UID"))
        output.reset()
        assertEquals(MailCheck.UNSUPPORTED, read("Q1 BAD unsupported\n").check)
        assertFalse(output.toString().contains("plan"))
    }

    @Test fun invalidSearchNeverBecomesARequest() {
        for (input in listOf(" ", "a\nb", "a\r", "\u0000", "验证码", "a".repeat(101), "\uD800")) {
            assertNull(InboxSearch.create(input))
        }
        assertFalse(InboxSearch.create("private query").toString().contains("private query"))
    }

    @Test fun qqFreezesSparseIdsAndSortsOutOfOrderLiterals() {
        val first = server(open(11) + ids(11) + (2..11).joinToString("") { header(it * 3) } + "H1 OK done\n")
            .readPage(qq, null)
        assertEquals((11 downTo 2).map { it * 3L }, first.rows.map { it.uid })
        assertEquals("你好", first.rows.first().subject)
        assertEquals("示例", first.rows.first().from)
        assertEquals(listOf(3L), first.next!!.remaining)
        output.reset()
        val last = server(open(20) + header(3, true) + "H1 OK done\n").readPage(qq, first.next)
        assertEquals(3L, last.rows.single().uid)
        assertNull(last.next)
        assertEquals("E1 EXAMINE INBOX\r\nH1 UID FETCH 3 (UID FLAGS BODY.PEEK[HEADER.FIELDS (SUBJECT FROM DATE MESSAGE-ID REFERENCES IN-REPLY-TO REPLY-TO AUTO-SUBMITTED PRECEDENCE LIST-ID LIST-UNSUBSCRIBE RETURN-PATH X-AUTO-RESPONSE-SUPPRESS)])\r\n", output.toString())
    }

    @Test fun neteaseIdentifiesAppOnlyWhenSupported() {
        val response = "* CAPABILITY IMAP4rev1 ID\nC1 OK done\n* ID NIL\nC2 OK done\n"
        val page = server(response + open(1) + ids(1) + header(3) + "H1 OK done\n").readPage(net, null)
        assertEquals(net.id, page.rows.single().key.accountId)
        assertTrue(output.toString().contains("C2 ID (\"name\" \"Sunaro\")"))
        output.reset()
        assertEquals(MailCheck.OK, server("* CAPABILITY IMAP4rev1\nC1 OK done\n" + open(0)).readPage(net, null).check)
        assertFalse(output.toString().contains("C2"))
    }

    @Test fun wrongScopeOrGenerationNeverFetchesHeaders() {
        val cursor = InboxCursor(key, listOf(3L))
        assertTrue(server("").readPage(net, cursor).expired)
        assertTrue(server("").readPage(qq.copy(version = "new"), cursor).expired)
        assertTrue(server("").readPage(qq, cursor.copy(key = key.copy(folder = "Sent"))).expired)
        assertTrue(server("").readPage(qq, cursor.copy(remaining = listOf(0L))).expired)
        assertEquals(0, output.size())
        assertTrue(server(open(1).replace("88", "89")).readPage(qq, cursor).expired)
        assertFalse(output.toString().contains("FETCH"))
    }

    @Test fun rejectsUnrequestedDuplicateDeletedOrOversizeResults() {
        val prefix = open(1) + ids(1)
        for (invalid in listOf(header(9), header(3) + header(3), header(3).replace(Regex("""\{\d+}"""), "{65536}"),
            "* 1 EXPUNGE\n", "H1 NO denied\n")) {
            assertEquals(MailCheck.UNSUPPORTED, server(prefix + invalid).readPage(qq, null).check)
        }
        assertTrue(server(prefix + "H1 OK done\n").readPage(qq, null).expired)
    }

    @Test fun charsetFallbackAndControlIsolation() {
        val bytes = "Subject: =?gb2312?B?1tDOxA==?=\r\nFrom: =?UTF-8?Q?A=0AB?=\r\nDate: =?bad?Q?x?=".toByteArray()
        val row = decodeHeader(key, 1, bytes)
        assertEquals("中文", row.subject)
        assertEquals("A B", row.from)
        assertEquals("=?bad?Q?x?=", row.date)
    }

    @Test fun multilineSmtpGreetingWithLegacyAuthExtension() {
        val reply = "220-welcome\n220 ready\n250 AUTH=LOGIN PLAIN\n334 user\n334 pass\n235 done\n"
        assertEquals(MailCheck.OK, server(reply).authenticate(MailChannel.SMTP, net.address, "fake-only"))
        assertFalse(output.toString().contains("MAIL FROM"))
    }

    private fun part(tag: String, field: String, payload: String, offset: String = ""): String {
        val length = payload.replace("\n", "\r\n").toByteArray().size
        return "* 1 FETCH (UID 3 BODY[$field]$offset {$length}\n$payload)\n$tag OK done\n"
    }

    private fun mime(content: String) =
        part("M1", "HEADER.FIELDS (CONTENT-TYPE CONTENT-TRANSFER-ENCODING CONTENT-DISPOSITION FROM REPLY-TO MESSAGE-ID REFERENCES IN-REPLY-TO)", "$content\n\n")

    private val selected = InboxHeader(key, 3, "notice", "sender", "")

    @Test fun readsOnlySelectedPlainTextAndDecodesSoftBreaks() {
        val meta = mime("Content-Type: text/plain;\n charset=\"UTF-8\"\nContent-Transfer-Encoding: quoted-printable")
        val data = part("T1", "TEXT", "=E4=BD=A0=\n=E5=A5=BD\nline_2", "<0>")
        val body = server(open(2) + meta + data).readBody(qq, selected)
        assertEquals("你好\nline_2", body.text)
        assertTrue(output.toString().contains("UID FETCH 3 (UID BODY.PEEK[TEXT]<0.65537>)"))
        assertFalse(output.toString().contains("STORE"))
    }

    @Test fun unsupportedMimeStopsBeforeBodyRequest() {
        for (meta in listOf("Content-Type: multipart/encrypted", "Content-Type: text/html",
            "Content-Disposition: attachment", "Content-Transfer-Encoding: unknown",
            "Content-Type: text/plain\nContent-Type: text/html")) {
            val body = server(open(1) + mime(meta)).readBody(qq, selected)
            assertEquals(MailCheck.UNSUPPORTED, body.check)
            assertNull(body.text)
        }
        assertFalse(output.toString().contains("PEEK[TEXT]"))
    }

    @Test fun staleOrSwitchedAccountCannotReadBody() {
        assertTrue(server("").readBody(net, selected).expired)
        assertTrue(server(open(1).replace("88", "77")).readBody(qq, selected).expired)
        assertFalse(output.toString().contains("FETCH"))
    }

    @Test fun rejectsPartialOversizedAndMalformedBodies() {
        val prefix = open(1) + mime("Content-Transfer-Encoding: base64")
        fun result(data: String) = server(prefix + part("T1", "TEXT", data, "<0>")).readBody(qq, selected)
        assertEquals("你好", result("5L2g5aW9").text)
        assertNull(result("%%%").text)
        assertNull(result("A".repeat(65537)).text)
        assertNull(server(prefix + part("T1", "TEXT", "QQ==", "<8>")).readBody(qq, selected).text)
    }

    @Test fun multipartFetchesOnlyFirstInlinePlainPart() {
        val prefix = open(1) + mime("Content-Type: multipart/alternative; boundary=sample")
        val intro = part("P1", "1.MIME", "Content-Type: text/plain; charset=utf-8\n\n")
        val result = server(prefix + intro + part("T1", "1", "plain only", "<0>")).readBody(qq, selected)
        assertEquals("plain only", result.text)
        assertTrue(result.firstPartOnly)
        assertTrue(output.toString().contains("BODY.PEEK[1]<0.65537>"))
        assertFalse(output.toString().contains("BODY.PEEK[TEXT]"))
    }

    @Test fun multipartRefusesHtmlAttachmentAndNestedPartBeforeFetchingPayload() {
        for (type in listOf("text/html", "multipart/mixed", "text/plain\nContent-Disposition: attachment",
            "text/plain; name=file.txt")) {
            val prefix = open(1) + mime("Content-Type: multipart/mixed; boundary=b")
            val intro = part("P1", "1.MIME", "Content-Type: $type\n\n")
            assertNull(server(prefix + intro).readBody(qq, selected).text)
        }
        assertFalse(output.toString().contains("T1 UID FETCH"))
    }

    @Test fun mixedAlternativeReadsOnlyNestedPlainTextAndNeverFetchesSiblings() {
        val prefix = open(1) + mime("Content-Type: multipart/mixed; boundary=outer") +
            part("P1", "1.MIME", "Content-Type: multipart/alternative; boundary=inner\n\n") +
            part("P2", "1.1.MIME", "Content-Type: text/plain; charset=utf-8\nContent-Transfer-Encoding: base64\n\n")
        val body = server(prefix + part("T1", "1.1", "5L2g5aW9", "<0>")).readBody(qq, selected)
        assertEquals("你好", body.text)
        assertTrue(body.firstPartOnly)
        val requests = output.toString()
        assertTrue(requests.contains("BODY.PEEK[1.1]<0.65537>"))
        assertFalse(requests.contains("BODY.PEEK[1]"))
        assertFalse(requests.contains("BODY.PEEK[1.2"))
        assertFalse(requests.contains("BODY.PEEK[2"))
    }

    @Test fun rejectsNestedAttachmentOrAmbiguousContainerBeforePayload() {
        val prefix = open(1) + mime("Content-Type: multipart/mixed; boundary=outer")
        for (extra in listOf("; name=file.eml", "\nContent-Disposition: attachment",
            "\nContent-Transfer-Encoding: base64", "; boundary=a; boundary=b")) {
            val nested = part("P1", "1.MIME", "Content-Type: multipart/alternative$extra\n\n")
            assertNull(server(prefix + nested).readBody(qq, selected).text)
        }
        assertFalse(output.toString().contains("P2 UID FETCH"))
        for (type in listOf("text/html", "text/plain\nContent-Disposition: attachment", "multipart/alternative")) {
            val nested = part("P1", "1.MIME", "Content-Type: multipart/alternative; boundary=b\n\n") +
                part("P2", "1.1.MIME", "Content-Type: $type\n\n")
            assertNull(server(prefix + nested).readBody(qq, selected).text)
        }
        assertFalse(output.toString().contains("T1 UID FETCH"))
    }
}
