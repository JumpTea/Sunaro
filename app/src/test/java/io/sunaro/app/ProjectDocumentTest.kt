// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.ProjectDocument
import java.io.ByteArrayInputStream
import java.nio.charset.CharacterCodingException
import org.junit.Assert.*
import org.junit.Test

class ProjectDocumentTest {
    private fun read(text: String, original: String = "", type: String? = "text/plain") =
        ProjectDocument.read(text.byteInputStream(), type, original)

    @Test fun fileIsPreviewedAndOnlyTheExplicitExcerptIsAppendedOnce() {
        val original = "已有草稿 "
        val document = read("\uFEFF标题\r\n这里是节选\r尾注", original, "text/markdown")
        assertEquals("标题\n这里是节选\n尾注", document.sections.single())
        assertEquals("这里是节选", document.excerpt(0, 3, 8))
        assertEquals("已有草稿 \n这里是节选", document.proposal(original, 0, 3, 8))
        assertEquals("已有草稿 \n这里是节选", document.confirm(original, 0, 3, 8))
        assertNull(document.confirm(original, 0, 3, 8))
    }

    @Test fun paginationUsesParagraphBreaksAndPreservesEveryCharacter() {
        val body = "一".repeat(2400) + "\n\n" + "b".repeat(3999) + "🌧KEYword" + "长文".repeat(3200)
        val document = read(body, type = "text/x-markdown; charset=utf-8")
        assertEquals(2402, document.sections.first().length)
        assertEquals(body, document.sections.joinToString(""))
        assertEquals(1, document.find("keyword").size)
        assertEquals(document.sections.indices.toList(), document.find(""))
        assertTrue(document.find("没有匹配").isEmpty())
        for (section in document.sections) {
            assertTrue(section.length <= 4000)
            assertFalse(section.last().isHighSurrogate() || section.first().isLowSurrogate())
        }
    }

    @Test fun staleDraftAndCancellationLeaveTheExistingTextUntouched() {
        val doc = read("补充文字", "草稿")
        assertNull(doc.confirm("草稿被修改", 0, 0, 0))
        assertEquals("草稿\n补充文字", doc.proposal("草稿", 0, 0, 0))
        doc.close()
        assertNull(doc.confirm("草稿", 0, 0, 0))
        assertNull(doc.excerpt(0, 0, 1))
    }

    @Test fun malformedOrEmptyFilesAndHtmlNeverBecomeProjectText() {
        for (type in listOf(null, "text/html", "application/pdf", "application/json", "image/jpeg", "text/*"))
            assertThrows(ProjectDocument.Unsupported::class.java) { read("正文", type = type) }
        for (text in listOf("a\u0000b", "a\u007Fb", "<!doctype html>", "a <img src='x'>", "<script>alert()</script>"))
            assertThrows(ProjectDocument.Unsupported::class.java) { read(text) }
        assertThrows(CharacterCodingException::class.java) {
            ProjectDocument.read(byteArrayOf(0xc3.toByte(), 0x28).inputStream(), "text/plain", "")
        }
        assertThrows(ProjectDocument.Empty::class.java) { read("\uFEFF \r\n ") }
    }

    @Test fun crossPageMatchesCanBePreviewedAndAppendedWithoutSplittingSurrogates() {
        val before = "a".repeat(1999) + "🌧" + "x".repeat(1997) + "风力"
        val after = "发电" + "y".repeat(1997) + "🌱" + "end"
        val document = read(before + after)
        assertEquals(listOf(before, after), document.sections)
        val page = document.find("风力发电").single()
        val display = requireNotNull(document.section(page))
        assertTrue(display.length <= 4000)
        assertFalse(display.first().isLowSurrogate())
        assertFalse(display.last().isHighSurrogate())
        val start = display.indexOf("风力发电")
        assertEquals("风力发电", document.confirm("", page, start, start + 4))
    }

    @Test fun markdownAutolinksGenericsAndPlaceholdersAreLiteralText() {
        val markdown = "## 示例\nList<T> <name> <https://example.invalid/text> 2 < 3 > 1"
        assertEquals(markdown, read(markdown, type = "text/markdown").sections.single())
        assertThrows(ProjectDocument.Unsupported::class.java) { read("<BODY class='theme'>HTML</BODY>") }
    }

    @Test fun readCapIsInBytesAndClosesTheStreamOnFailure() {
        val data = "x".repeat(ProjectDocument.MAX_BYTES)
        assertEquals(data, read(data).sections.joinToString(""))
        val source = object : ByteArrayInputStream((data + "续").toByteArray()) {
            var released = false
            override fun close() { released = true; super.close() }
        }
        assertThrows(ProjectDocument.Oversize::class.java) { ProjectDocument.read(source, "text/plain", "") }
        assertTrue(source.released)
        assertTrue(source.available() > 0)
    }

    @Test fun selectionBoundariesIncludeTheSeparatorAndNeverSplitEmoji() {
        val original = "a".repeat(3997)
        val doc = read("🌱b", original)
        assertNull(doc.proposal(original, 0, 0, 0))
        assertNull(doc.proposal(original, 0, 0, 1))
        assertNull(doc.proposal(original, 0, 1, 2))
        assertNull(doc.proposal(original, 0, 2, 0))
        assertNull(doc.proposal(original, 1, 0, 2))
        assertEquals("$original\n🌱", doc.confirm(original, 0, 0, 2))
        assertEquals("a\nb", read("b", "a\n").confirm("a\n", 0, 0, 0))
        assertEquals("b", read("b").confirm("", 0, 0, 0))
    }
}
