// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import javax.xml.parsers.DocumentBuilderFactory

class ReportFilesTest {
    private val text = "A<&>🍋\t=1+1\n第二行 [S1]"

    @Test fun officeFilesRoundTripAsInertTextWithNoOriginalAttachments() {
        for (format in listOf(ReportFormat.WORD, ReportFormat.EXCEL, ReportFormat.SLIDES)) {
            val bytes = format.encode(text)
            val read = OfficeText.extract(bytes.inputStream(), format.mime)
            assertTrue(format.name, read.contains("A<&>🍋"))
            assertTrue(format.name, read.contains("=1+1"))
            assertTrue(format.name, read.endsWith("第二行 [S1]"))
            val parser = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
            ZipInputStream(bytes.inputStream()).use { zip ->
                while (true) {
                    val part = zip.nextEntry ?: break
                    assertFalse(part.name.startsWith("docProps/"))
                    val xml = zip.readBytes()
                    parser.parse(xml.inputStream())
                    assertFalse(xml.decodeToString().contains("TargetMode=\"External\""))
                    assertFalse(xml.decodeToString().contains("<f>"))
                }
            }
        }
    }

    @Test fun slideReferencesStayCopyableAcrossVisualLineWraps() {
        val link = "https://example.com/research/article?revision=123456789"
        val format = ReportFormat.SLIDES
        val report = "正文\n".repeat(11) + "[S1] <$link>\n" + "文".repeat(455) + "🍋"
        val read = OfficeText.extract(format.encode(report).inputStream(), format.mime)
        assertTrue(read.contains(link))
        assertTrue(read.endsWith("🍋"))
    }

    @Test fun formulaAndChartValuesRemainUntrustedText() {
        val data = ByteArrayOutputStream()
        ZipOutputStream(data).use { zip ->
            zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            zip.write("""<worksheet><row><c r="B1"><f>SUM(A1:A2)</f><v>7</v></c></row>
                <mergeCell ref="C1:D1"/></worksheet>""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("xl/charts/chart1.xml"))
            zip.write("<ser><v>示例</v><v>7</v></ser>".toByteArray())
            zip.closeEntry()
        }
        val content = OfficeText.extract(data.toByteArray().inputStream(), OfficeText.SHEET)
        assertTrue("B1=7 [=SUM(A1:A2)]" in content)
        assertTrue("[merge C1:D1]" in content)
        assertTrue("示例\t7" in content)
    }

    @Test fun barsOnlyUseOneExplicitBlockAndPreserveLabelsAndExactValues() {
        val chart = ReportBars.parse("标题\n| A | 1.50 |\n| B | 3 |\n[S1]")
        assertEquals("A", chart.first().label)
        assertEquals("1.50", chart.first().value)
        assertEquals(0.5f, chart.first().fraction, 0.001f)
        assertTrue(ReportBars.parse("A|1\nA|2").isEmpty())
        assertTrue(ReportBars.parse("A|1\nB|2\n\nC|3").isEmpty())
        assertTrue(ReportBars.parse("A|1\nB|-2").isEmpty())
    }

    @Test fun jsonRetainsFullTextAndTabularCells() {
        val data = Json.parseToJsonElement(ReportFormat.JSON.encode(text).decodeToString()).jsonObject
        assertEquals(text, data.getValue("report").jsonPrimitive.content)
        assertEquals("=1+1", data.getValue("rows").jsonArray[0].jsonArray[1].jsonPrimitive.content)
    }

    @Test fun providerBytesMustMatchExactly() {
        val task = AgentTaskState("goal", TaskKind.DRAFT, 0, phase = TaskPhase.DONE,
            output = text, reviewed = true)
        for (delta in -1..1) {
            val bytes = ByteArrayOutputStream()
            val export = requireNotNull(ReportExport.preview(task))
            val status = export.saveAndVerify({ listOf(task) }, { bytes }) {
                bytes.toByteArray().copyOf(bytes.size() + delta).inputStream()
            }
            assertEquals(if (delta == 0) ReportExport.SaveResult.VERIFIED else ReportExport.SaveResult.UNVERIFIED, status)
        }
    }

    @Test fun editingPreservesReviewedSnapshotAndCitationNumbers() {
        val task = AgentTaskState("goal", TaskKind.DRAFT, 0, phase = TaskPhase.DONE,
            output = text, reviewed = true)
        val preview = requireNotNull(ReportExport.preview(task))
        assertNull(preview.edited(task, "new", ReportFormat.EXCEL))
        assertNull(preview.edited(task, "password: private [S1]", ReportFormat.WORD))
        val edit = requireNotNull(preview.edited(task, "new [S1]", ReportFormat.WORD))
        val bytes = ByteArrayOutputStream()
        assertFalse(edit.current(listOf(task.copy(version = 9))))
        assertTrue(edit.write({ listOf(task) }) { bytes })
        assertEquals("new [S1]", OfficeText.extract(bytes.toByteArray().inputStream(), OfficeText.WORD))
        assertFalse(edit.write({ listOf(task) }) { bytes })
    }
}
