// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.OfficeText
import io.sunaro.app.core.letters.ProjectDocument
import io.sunaro.app.core.letters.VisualMaterial
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.CharacterCodingException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class NimFilesBoundsTest {
    private fun archiveBytes(vararg entries: Pair<String, String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, value) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun archive(vararg entries: Pair<String, String>): InputStream = archiveBytes(*entries).inputStream()

    @Test fun officeLimitsEachEntryEvenWhenItIsIgnored() {
        val oversized = "x".repeat(OfficeText.MAX_ENTRY_BYTES + 1)
        assertThrows(ProjectDocument.ArchiveTooLarge::class.java) {
            OfficeText.extract(archive("word/document.xml" to oversized), OfficeText.WORD)
        }
        assertThrows(ProjectDocument.ArchiveTooLarge::class.java) {
            OfficeText.extract(archive("ignored" to oversized), OfficeText.WORD)
        }
        assertTrue(ProjectDocument.Oversize::class.java.isAssignableFrom(ProjectDocument.ArchiveTooLarge::class.java))
    }

    @Test fun officeLimitsTotalDecompressionEntryCountAndRetainedParts() {
        val chunk = "x".repeat(1_900_000)
        assertThrows(ProjectDocument.ArchiveTooLarge::class.java) {
            OfficeText.extract(archive("a" to chunk, "b" to chunk, "c" to chunk, "d" to chunk, "e" to chunk),
                OfficeText.WORD)
        }
        val selected = "<x>" + "a".repeat(1_500_000) + "</x>"
        assertThrows(ProjectDocument.ArchiveTooLarge::class.java) {
            OfficeText.extract(archive("xl/worksheets/sheet1.xml" to selected,
                "xl/worksheets/sheet2.xml" to selected, "xl/worksheets/sheet3.xml" to selected), OfficeText.SHEET)
        }
        val many = Array(OfficeText.MAX_ENTRIES + 1) { "part$it" to "" }
        assertThrows(ProjectDocument.ArchiveTooLarge::class.java) {
            OfficeText.extract(archive(*many), OfficeText.WORD)
        }
    }

    @Test fun officeOutputBudgetUsesUtf8BytesAndRejectsSharedStringAbuse() {
        val exact = "a".repeat(ProjectDocument.MAX_BYTES)
        assertEquals(exact, OfficeText.extract(archive("word/document.xml" to "<t>$exact</t>"), OfficeText.WORD))
        assertThrows(ProjectDocument.OutputTooLarge::class.java) {
            OfficeText.extract(archive("word/document.xml" to "<t>${exact}a</t>"), OfficeText.WORD)
        }
        // 50k ideographs are below 128 KiB characters but above 128 KiB UTF-8 bytes.
        assertThrows(ProjectDocument.OutputTooLarge::class.java) {
            OfficeText.extract(archive("word/document.xml" to "<t>${"中".repeat(50_000)}</t>"), OfficeText.WORD)
        }
        assertThrows(ProjectDocument.OutputTooLarge::class.java) {
            OfficeText.extract(archive("xl/sharedStrings.xml" to "<sst><si><t>${"a".repeat(ProjectDocument.MAX_BYTES + 1)}</t></si></sst>"),
                OfficeText.SHEET)
        }
        val shared = "<sst>" + "<si><t>x</t></si>".repeat(OfficeText.MAX_SHARED_STRINGS + 1) + "</sst>"
        assertThrows(ProjectDocument.OutputTooLarge::class.java) {
            OfficeText.extract(archive("xl/sharedStrings.xml" to shared), OfficeText.SHEET)
        }
        val wide = "<sst>" + ("<si><t>" + "a".repeat(ProjectDocument.MAX_BYTES) + "</t></si>").repeat(9) + "</sst>"
        assertThrows(ProjectDocument.OutputTooLarge::class.java) {
            OfficeText.extract(archive("xl/sharedStrings.xml" to wide), OfficeText.SHEET)
        }
    }

    @Test fun officeRejectsMalformedIndexesEntitiesAndInvalidXml() {
        val shared = "<sst><si><t>数量</t></si></sst>"
        for (index in listOf("9", "abc", "")) {
            val sheetXml = """<worksheet><row><c r="A1" t="s"><v>$index</v></c></row></worksheet>"""
            assertThrows(ProjectDocument.Unsupported::class.java) {
                OfficeText.extract(archive("xl/sharedStrings.xml" to shared,
                    "xl/worksheets/sheet1.xml" to sheetXml), OfficeText.SHEET)
            }
        }
        assertThrows(ProjectDocument.Unsupported::class.java) {
            OfficeText.extract(archive("word/document.xml" to "<t>a\u0000b</t>"), OfficeText.WORD)
        }
        assertThrows(ProjectDocument.Unsupported::class.java) {
            OfficeText.extract(archive("word/document.xml" to "<t>unclosed"), OfficeText.WORD)
        }
        val deep = "<a>".repeat(70) + "</a>".repeat(70)
        assertThrows(ProjectDocument.Unsupported::class.java) {
            OfficeText.extract(archive("word/document.xml" to deep), OfficeText.WORD)
        }
    }

    @Test fun projectDocumentStrictReadAndTruncatedPreviewAreDistinct() {
        val exact = "x".repeat(ProjectDocument.MAX_BYTES)
        val strict = ProjectDocument.read(exact.byteInputStream(), "text/plain", "")
        assertEquals(ProjectDocument.PreviewState.READY, strict.meta.state)
        assertFalse(strict.truncated)
        assertFalse(strict.scannedPdf)
        assertNull(strict.meta.hint)
        assertEquals(exact, strict.sections.joinToString(""))

        val error = assertThrows(ProjectDocument.InputTooLarge::class.java) {
            ProjectDocument.read((exact + "y").byteInputStream(), "text/plain", "")
        }
        assertTrue(error is ProjectDocument.Oversize)
        assertEquals(ProjectDocument.MAX_BYTES, error.limitBytes)

        val preview = ProjectDocument.preview((exact + "y").byteInputStream(), "text/plain", "")
        assertEquals(ProjectDocument.PreviewState.TRUNCATED, preview.meta.state)
        assertTrue(preview.truncated)
        assertFalse(preview.scannedPdf)
        assertFalse(preview.meta.pagePreview)
        assertEquals(exact, preview.sections.joinToString(""))
        assertEquals(ProjectDocument.MAX_BYTES, preview.meta.shownBytes)
        assertTrue(preview.meta.hint.orEmpty().contains("128 KiB"))
        assertFalse(preview.meta.hint.orEmpty().contains("扫描"))

        val readyPreview = ProjectDocument.preview(exact.byteInputStream(), "text/plain", "")
        assertEquals(ProjectDocument.PreviewState.READY, readyPreview.meta.state)
        assertFalse(readyPreview.truncated)
    }

    @Test fun previewTruncatesOnUtf8BoundaryAndKeepsMalformedInputRejected() {
        val text = "中".repeat(50_000)
        val doc = ProjectDocument.preview(text.byteInputStream(), "text/plain", "")
        assertEquals(ProjectDocument.PreviewState.TRUNCATED, doc.meta.state)
        assertEquals(43_690, doc.sections.joinToString("").length)
        assertEquals("中".repeat(43_690), doc.sections.joinToString(""))
        assertEquals(131_070, doc.meta.shownBytes)
        assertFalse('\uFFFD' in doc.sections.joinToString(""))

        val emoji = ProjectDocument.preview("abcd🌧".byteInputStream(), "text/plain", "", limitBytes = 5)
        assertEquals("abcd", emoji.sections.joinToString(""))
        assertEquals(4, emoji.meta.shownBytes)
        assertTrue(emoji.truncated)

        assertThrows(CharacterCodingException::class.java) {
            ProjectDocument.preview(byteArrayOf(0xc3.toByte(), 0x28).inputStream(), "text/plain", "")
        }
        assertThrows(ProjectDocument.Empty::class.java) {
            ProjectDocument.preview(" \r\n".byteInputStream(), "text/plain", "")
        }
        assertThrows(ProjectDocument.Unsupported::class.java) {
            ProjectDocument.preview("<script>alert()</script>".byteInputStream(), "text/plain", "")
        }
    }

    @Test fun scannedPdfMetadataIsDistinctFromTruncatedTextAndPartialPdf() {
        val scan = runCatching { VisualMaterial.readPages(3, "") { emptyList() } }.exceptionOrNull()
        assertTrue(scan is VisualMaterial.NeedsPagePreview)
        val scanMeta = (scan as VisualMaterial.NeedsPagePreview).meta
        assertEquals(ProjectDocument.PreviewState.SCANNED_PDF, scanMeta.state)
        assertTrue(scanMeta.scannedPdf)
        assertFalse(scanMeta.truncated)
        assertEquals(listOf(1, 2, 3), scanMeta.missingTextPages)
        assertTrue(scanMeta.hint.orEmpty().contains("扫描"))

        val partial = VisualMaterial.readPages(3, "") { index -> if (index == 1) listOf("正文") else emptyList() }
        assertEquals(ProjectDocument.PreviewState.READY, partial.meta.state)
        assertFalse(partial.scannedPdf)
        assertFalse(partial.truncated)
        assertEquals(listOf(1, 3), partial.missingTextPages)
        assertEquals(listOf(1, 3), partial.meta.missingTextPages)
        assertTrue(partial.meta.partialPdf)
        assertNotNull(partial.meta.hint)

        val explicit = ProjectDocument.PreviewMeta.scannedPdf(listOf(2))
        assertTrue(explicit.scannedPdf)
        assertFalse(explicit.truncated)
        assertNull(ProjectDocument.PreviewMeta.truncated(ProjectDocument.MAX_BYTES, 10, 10).hint?.let {
            if ("扫描" in it) it else null
        })
    }

    @Test fun pdfPageAndOutputLimitsUseDedicatedOversizeTypes() {
        assertThrows(ProjectDocument.TooManyPages::class.java) {
            VisualMaterial.readPages(101, "") { error("must not load") }
        }
        assertThrows(ProjectDocument.OutputTooLarge::class.java) {
            VisualMaterial.readPages(1, "") { listOf("x".repeat(ProjectDocument.MAX_BYTES)) }
        }
        assertThrows(VisualMaterial.NeedsPagePreview::class.java) {
            VisualMaterial.extractedText(" \n\t")
        }
        assertTrue(ProjectDocument.Oversize::class.java.isAssignableFrom(ProjectDocument.TooManyPages::class.java))
        assertTrue(ProjectDocument.Oversize::class.java.isAssignableFrom(ProjectDocument.OutputTooLarge::class.java))
    }

    @Test fun sourceStampDetectsChangesAndNeverReadsBeyondItsLimit() {
        val first = ProjectDocument.SourceStamp.of("alpha".toByteArray())
        val same = ProjectDocument.SourceStamp.of("alpha".byteInputStream())
        val changed = ProjectDocument.SourceStamp.of("alphb".toByteArray())
        assertEquals(first, same)
        assertNotEquals(first, changed)
        assertEquals(5L, first.size)
        assertEquals(64, first.digest.length)
        assertThrows(ProjectDocument.SourceTooLarge::class.java) {
            ProjectDocument.SourceStamp.of("123456".byteInputStream(), limit = 5)
        }
        assertThrows(ProjectDocument.SourceTooLarge::class.java) {
            ProjectDocument.SourceStamp.of(ByteArray(64) { 1 }.inputStream(), limit = 63)
        }
    }

    @Test fun visualReplyBudgetStopsAtTheLimitWithoutSplittingSurrogates() {
        assertEquals(4000, VisualMaterial.MAX_RESPONSE_CHARS)
        assertEquals(4, VisualMaterial.MAX_PAGES)
        val builder = StringBuilder()
        assertTrue(VisualMaterial.appendWithinLimit(builder, "abcd", 5))
        assertFalse(VisualMaterial.appendWithinLimit(builder, "🌧more", 5))
        assertEquals("abcd\uD83C", builder.toString())
        assertEquals("abcd", builder.toString().dropLastWhile(Char::isHighSurrogate))
        val exact = StringBuilder()
        assertFalse(VisualMaterial.appendWithinLimit(exact, "xxxxx", 5))
        assertEquals("xxxxx", exact.toString())
        val capped = VisualMaterial.cappedReply("a".repeat(3999) + "🌧tail")
        assertEquals(3999, capped.length)
        assertFalse(capped.last().isHighSurrogate())
    }
}
