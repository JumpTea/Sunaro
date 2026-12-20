// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class MailPartsTest {
    private val account = MailAccount("a", "sample@qq.com", MailCheck.OK, MailCheck.OK, 1)
    private val header = InboxHeader(InboxKey(account.id, account.version, 88), 3, "Example", "", "")
    private val output = ByteArrayOutputStream()
    private val open = "* 1 EXISTS\n* OK [UIDVALIDITY 88] valid\nE1 OK ready\n"
    private fun server(text: String) = MailExchange(text.replace("\n", "\r\n").byteInputStream(), output)
    private val html = """("TEXT" "HTML" NIL NIL NIL "8BIT" 45 1)"""
    private val plain = """("TEXT" "PLAIN" ("CHARSET" "UTF-8") NIL NIL "7BIT" 5 1)"""
    private val file = """("TEXT" "CSV" ("NAME" "a,b.csv") NIL NIL "BASE64" 4 1 NIL ("ATTACHMENT" ("FILENAME" "a,b.csv")))"""
    private val tree = """(($html$plain "ALTERNATIVE")$file "MIXED")"""
    private val parts get() = requireNotNull(parseParts(header, tree))

    @Test fun structureReadsNoPayloadAndGeneratesNestedPaths() {
        val index = server(open + "* 1 FETCH (BODYSTRUCTURE $tree UID 3)\nB1 OK done\n").listParts(account, header)
        assertEquals(listOf("1.1", "1.2", "2"), index.items.map { it.section })
        assertFalse(index.items.first().readable)
        assertTrue(index.items[1].readable)
        assertTrue(index.items.last().attachment)
        assertFalse(output.toString().contains("PEEK"))
        assertEquals(MailCheck.UNSUPPORTED, server(open + "* 1 FETCH (UID 4 BODYSTRUCTURE $tree)\n")
            .listParts(account, header).check)
    }

    @Test fun namesAreDecodedWithoutLosingTheSectionNumber() {
        val word = "=?UTF-8?B?5Lit5paH?= =?UTF-8?Q?=2Ecsv?="
        val encoded = file.replace("a,b.csv", word)
        val items = parseParts(header, """($encoded$encoded "MIXED")""")!!
        assertEquals(listOf("中文.csv", "中文.csv"), items.map { it.displayName })
        assertEquals(listOf("1", "2"), items.map { it.section })
        assertEquals("中文.csv", attachmentName(listOf("name", "=?GBK?B?1tDOxA==?=.csv"), null))
        assertEquals("a,b.csv", parts.last().displayName)
        assertNull(parts[1].displayName)
    }

    @Test fun extendedAndFoldedNamesPreserveBytesAndCase() {
        val segments = """("filename*1*" "%AD%E6%96%87.CSV" "filename*0*" "UTF-8'zh'%E4%B8")"""
        val item = file.replace("""("NAME" "a,b.csv")""", "NIL")
            .replace("""("FILENAME" "a,b.csv")""", segments)
        val selected = parseParts(header, item)!!.single()
        assertEquals("中文.CSV", selected.displayName)
        val csv = "Content-Type: text/csv; name*=UTF-8''%E4%B8%AD%E6%96%87.CSV\n" +
            "Content-Disposition: attachment;\n filename*0*=UTF-8''%E4%B8;\n filename*1*=%AD%E6%96%87.CSV\n" +
            "Content-Transfer-Encoding: base64\n\n"
        val response = open + part("P1", "1.MIME", csv) + part("T1", "1", "YSxi", "<0>")
        assertEquals("a,b", server(response).readPart(account, header, selected).text)
    }

    @Test fun unsafeOrAmbiguousNamesKeepOnlyTheNumberAndMetadata() {
        for (name in listOf("../plan.csv", "D:plan.csv", "a\\\\b", "a\u202Etxt", "a\u0001", "a／b",
            "=?UTF-8?Q?=0D?=", "=?unknown?B?YQ==?=", "a".repeat(121), " ", "..")) {
            val item = parseParts(header, file.replace("a,b.csv", name))!!.single()
            assertNull(name, item.displayName)
            assertTrue(item.attachment && item.readable && item.section == "1")
        }
        assertNull(attachmentName(listOf("NAME", "A"), listOf("filename", "B")))
        assertNull(attachmentName(null, listOf("filename", "A", "FILENAME", "A")))
        assertNull(attachmentName(null, listOf("filename*1*", "utf-8''abc")))
        for (bad in listOf("%2F", "%0a", "%ff", "%2", "%GF", "%E2%80%AE")) {
            assertNull(attachmentName(null, listOf("filename*", "UTF-8''$bad")))
        }
    }

    @Test fun rawUtf8AndLiteralNamesAreRecheckedBeforeFetchingTheSelectedSection() {
        val name = "中文.CSV"
        for (value in listOf("\"$name\"", "{10}\n$name")) {
            val structure = file.replace("\"a,b.csv\"", value)
            val item = server(open + "* 1 FETCH (UID 3 BODYSTRUCTURE $structure)\nB1 OK done\n")
                .listParts(account, header).items.single()
            assertEquals(name, item.displayName)
            val mime = "Content-Type: text/csv; name=\"$name\"\nContent-Transfer-Encoding: base64\n\n"
            assertEquals("a,b", server(open + part("P1", "1.MIME", mime) + part("T1", "1", "YSxi", "<0>"))
                .readPart(account, header, item).text)
        }
    }

    @Test fun literalDelimitersStayDataAndExcessOrMultilineLiteralsFailClosed() {
        fun index(value: String): MailParts {
            val structure = file.replace("\"a,b.csv\"", value)
            return server(open + "* 1 FETCH (BODYSTRUCTURE $structure UID 3)\nB1 OK done\n")
                .listParts(account, header)
        }
        val name = "a\") UID 9 (\".csv"
        assertEquals(name, index("{"+name.length+"}\n$name").items.single().displayName)
        for (value in listOf("{1025}\n", "{4}\na\nb", "{1}\n\u0000", "{2}\n中文")) {
            assertTrue(index(value).items.isEmpty())
        }
        assertFalse(output.toString().contains("PEEK"))
    }

    @Test fun changedNameStopsBeforeReadingContent() {
        val mime = "Content-Type: text/csv\nContent-Transfer-Encoding: base64\n" +
            "Content-Disposition: attachment; filename=\"A,b.csv\"\n\n"
        assertNull(server(open + part("P1", "2.MIME", mime)).readPart(account, header, parts.last()).text)
        assertFalse(output.toString().contains("T1 UID FETCH"))
    }

    @Test fun brokenAndExcessStructuresAreNotPartialLists() {
        for (raw in listOf("", "(", "()", tree.dropLast(1), tree + " trailing", tree.replace("MIXED", "SIGNED"),
            "(".repeat(2000), "(" + plain.repeat(33) + " \"MIXED\")", file.replace(" 4 ", " -1 "))) {
            assertNull(parseParts(header, raw))
        }
        assertFalse(parseParts(header, plain.replace(" 5 ", " 65537 "))!!.single().readable)
    }

    private fun part(tag: String, name: String, value: String, range: String = ""): String {
        val size = value.replace("\n", "\r\n").toByteArray().size
        return "* 1 FETCH (UID 3 BODY[$name]$range {$size}\n$value)\n$tag OK done\n"
    }

    @Test fun onlySelectedTextOrCsvIsReadAndNeverTreatedAsComplete() {
        val csv = "Content-Type: text/csv; name=\"a,b.csv\"\nContent-Disposition: attachment; filename=\"a,b.csv\"\nContent-Transfer-Encoding: base64\n\n"
        val body = server(open + part("P1", "2.MIME", csv) + part("T1", "2", "YSxi", "<0>"))
            .readPart(account, header, parts.last())
        assertEquals("a,b", body.text)
        assertTrue(body.firstPartOnly)
        assertNull(body.reply)
        assertFalse(output.toString().contains("PEEK[1"))
        val plainResponse = open + part("P1", "1.2.MIME", "Content-Type: text/plain\n\n") +
            part("T1", "1.2", "Hello", "<0>")
        assertEquals("Hello", server(plainResponse).readPart(account, header, parts[1]).text)
        assertNull(server(plainResponse.replace("Hello", "Hi").replace("{5}", "{2}")).readPart(account, header, parts[1]).text)
    }

    @Test fun mismatchedIdentityAndDisguisedAttachmentStopBeforePayload() {
        assertTrue(server("").readPart(account.copy(version = "new"), header, parts[1]).expired)
        assertTrue(server(open.replace("88", "89")).readPart(account, header, parts[1]).expired)
        assertNull(server("").readPart(account, header, parts.first()).text)
        for (type in listOf("text/plain; name=a.txt", "text/html", "text/plain\nContent-Disposition: attachment")) {
            assertNull(server(open + part("P1", "1.2.MIME", "Content-Type: $type\n\n"))
                .readPart(account, header, parts[1]).text)
        }
        assertFalse(output.toString().contains("T1 UID FETCH"))
    }
}
