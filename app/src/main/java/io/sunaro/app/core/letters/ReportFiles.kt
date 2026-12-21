// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private fun String.withValidUtf16(): String {
    val source = this
    return buildString(length) {
        var i = 0
        while (i < source.length) {
            val c = source[i]
            if (c.isHighSurrogate() && i + 1 < source.length && source[i + 1].isLowSurrogate()) {
                append(c)
                append(source[i + 1])
                i += 2
            } else if (c.isSurrogate()) {
                append('\uFFFD')
                i++
            } else {
                append(c)
                i++
            }
        }
    }
}

internal enum class ReportFormat(val suffix: String, val mime: String) {
    MARKDOWN("md", "text/markdown"), WORD("docx", OfficeText.WORD), EXCEL("xlsx", OfficeText.SHEET),
    PDF("pdf", "application/pdf"), SLIDES("pptx", OfficeText.SLIDES), JSON("json", "application/json"),
    CHART("pdf", "application/pdf");

    fun encode(text: String): ByteArray {
        require(text.isNotBlank() && text.length <= 24000)
        val safeText = text.withValidUtf16()
        val plain = safeText.encodeToByteArray()
        return when (this) {
            MARKDOWN -> plain
            JSON -> buildJsonObject {
                put("report", safeText)
                put("rows", buildJsonArray {
                    safeText.lines().forEach { row -> add(JsonArray(row.split('\t').map(::JsonPrimitive))) }
                })
            }.toString().toByteArray()
            PDF, CHART -> pdf(safeText)
            else -> OfficePackage().encode(this, safeText)
        }
    }

    private fun pdf(text: String): ByteArray {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f }
        val bytes = ByteArrayOutputStream()
        val doc = PdfDocument()
        try {
            val lines = buildList {
                for (line in text.replace("\t", "    ").lines()) {
                    if (line.isEmpty()) add("")
                    var start = 0
                    while (start < line.length) {
                        var end = start + paint.breakText(line, start, line.length, true, 508f, null)
                        if (end < line.length && end > start && line[end].isLowSurrogate()) end--
                        if (end <= start) {
                            val width = if (line[start].isHighSurrogate() && start + 1 < line.length &&
                                line[start + 1].isLowSurrogate()) 2 else 1
                            end = minOf(line.length, start + width)
                        }
                        add(line.substring(start, end))
                        start = end
                    }
                }
            }
            lines.chunked(40).forEachIndexed { pageIndex, body ->
                val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, pageIndex + 1).create())
                try {
                    body.forEachIndexed { i, line -> page.canvas.drawText(line, 42f, 55f + i * 18f, paint) }
                    page.canvas.drawText((pageIndex + 1).toString(), 285f, 805f, paint)
                } finally { doc.finishPage(page) }
            }
            if (this == CHART) {
                val bars = ReportBars.parse(text)
                if (bars.isNotEmpty()) {
                    val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, doc.pages.size + 1).create())
                    try {
                        bars.forEachIndexed { index, bar ->
                            val y = 65f + 53f * index
                            page.canvas.drawText(bar.label + "    " + bar.value, 42f, y, paint)
                            paint.alpha = 160
                            page.canvas.drawRect(42f, y + 8f, 42f + 508f * bar.fraction, y + 21f, paint)
                            paint.alpha = 255
                        }
                    } finally { doc.finishPage(page) }
                }
            }
            doc.writeTo(bytes)
        } finally { doc.close() }
        return bytes.toByteArray()
    }
}

/** A chart is opt-in. Parse only a single consecutive block of 2–14 non-negative decimal values. */
internal object ReportBars {
    data class Bar(val label: String, val value: String, val fraction: Float)
    private val row = Regex("""([^|\t]{1,24})\s*[|\t]\s*(\d{1,12}(?:\.\d{1,6})?)""")

    fun parse(text: String): List<Bar> {
        val values = mutableListOf<Pair<String, String>>()
        var ended = false
        text.lineSequence().forEach { line ->
            val item = row.matchEntire(line.trim().trim('|').trim())
            if (item == null) {
                if (values.isNotEmpty()) ended = true
            } else {
                val label = item.groupValues[1].trim()
                if (ended || values.size >= 14 || label.isEmpty() || values.any { it.first == label }) return emptyList()
                values += label to item.groupValues[2]
            }
        }
        if (values.size < 2) return emptyList()
        val max = values.maxOf { it.second.toDouble() }
        return values.map { (label, value) ->
            Bar(label, value, if (max == 0.0) 0f else (value.toDouble() / max).toFloat())
        }
    }
}

/** All parts are generated locally. No external relationships, formulas, properties or original files. */
private class OfficePackage {
    private val ns = "http://schemas.openxmlformats.org"
    private val rel = "$ns/officeDocument/2006/relationships"
    private val files = linkedMapOf<String, String>()
    private val types = mutableMapOf<String, String>()

    private fun xml(text: String) = buildString(text.length) {
        for (ch in text) {
            when {
                ch == '&' -> append("&amp;")
                ch == '<' -> append("&lt;")
                ch == '>' -> append("&gt;")
                ch == '\t' || ch == '\n' || ch == '\r' -> append(ch)
                ch < ' ' || ch == '\uFFFE' || ch == '\uFFFF' -> Unit
                else -> append(ch)
            }
        }
    }

    private fun links(vararg targets: Pair<String, String>) =
        """<Relationships xmlns="$ns/package/2006/relationships">""" +
            targets.mapIndexed { i, (type, path) ->
                """<Relationship Id="rId${i + 1}" Type="$rel/$type" Target="$path"/>"""
            }.joinToString("") + "</Relationships>"

    private fun part(path: String, type: String, body: String) {
        files[path] = body
        types[path] = "application/vnd.openxmlformats-officedocument.$type+xml"
    }

    fun encode(format: ReportFormat, text: String): ByteArray {
        val path = when (format) {
            ReportFormat.WORD -> word(text)
            ReportFormat.EXCEL -> excel(text)
            ReportFormat.SLIDES -> slides(text)
            else -> error("format")
        }
        files["_rels/.rels"] = links("officeDocument" to path)
        files["[Content_Types].xml"] = """<Types xmlns="$ns/package/2006/content-types">
            <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
            <Default Extension="xml" ContentType="application/xml"/>""" +
            types.entries.joinToString("") { (key, value) ->
                """<Override PartName="/$key" ContentType="$value"/>"""
            } + "</Types>"
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            files.forEach { (name, body) ->
                zip.putNextEntry(ZipEntry(name).apply { time = 946684800000L })
                zip.write(body.toByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun word(text: String): String {
        val body = text.lines().joinToString("") { line ->
            val runs = line.split('\t').joinToString("<w:tab/>") { """<w:t xml:space="preserve">${xml(it)}</w:t>""" }
            "<w:p><w:r>$runs</w:r></w:p>"
        }
        part("word/document.xml", "wordprocessingml.document.main",
            """<w:document xmlns:w="$ns/wordprocessingml/2006/main"><w:body>$body</w:body></w:document>""")
        return "word/document.xml"
    }

    private fun excel(text: String): String {
        val schema = "$ns/spreadsheetml/2006/main"
        part("xl/workbook.xml", "spreadsheetml.sheet.main",
            """<workbook xmlns="$schema" xmlns:r="$rel"><sheets><sheet name="Report" sheetId="1" r:id="rId1"/></sheets></workbook>""")
        files["xl/_rels/workbook.xml.rels"] = links("worksheet" to "worksheets/sheet1.xml")
        val rows = text.lines().mapIndexed { i, line ->
            val cells = line.split('\t', limit = 128).joinToString("") {
                val value = xml(it.replace(Regex("_[xX][0-9a-fA-F]{4}_")) { m -> "_x005F_" + m.value.drop(1) })
                """<c t="inlineStr"><is><t xml:space="preserve">$value</t></is></c>"""
            }
            """<row r="${i + 1}">$cells</row>"""
        }.joinToString("")
        part("xl/worksheets/sheet1.xml", "spreadsheetml.worksheet",
            """<worksheet xmlns="$schema"><cols><col min="1" max="128" width="40" customWidth="1"/></cols><sheetData>$rows</sheetData></worksheet>""")
        return "xl/workbook.xml"
    }

    private fun theme(): String {
        val palette = listOf("dk1" to "20242C", "lt1" to "FFFFFF", "dk2" to "374151", "lt2" to "F3F4F6",
            "accent1" to "2658B3", "accent2" to "B35429", "accent3" to "147863", "accent4" to "6652A3",
            "accent5" to "9C385C", "accent6" to "15547A", "hlink" to "2550A6", "folHlink" to "604090")
        val colors = palette.joinToString("") { (name, value) ->
            """<a:$name><a:srgbClr val="$value"/></a:$name>"""
        }
        val font = """<a:latin typeface="Arial"/><a:ea typeface=""/><a:cs typeface=""/>"""
        val fill = """<a:solidFill><a:schemeClr val="phClr"/></a:solidFill>"""
        val lines = """<a:ln w="12700">$fill<a:prstDash val="solid"/></a:ln>""".repeat(3)
        val effects = "<a:effectStyle><a:effectLst/></a:effectStyle>".repeat(3)
        return """<a:theme xmlns:a="$ns/drawingml/2006/main" name="Report"><a:themeElements>
            <a:clrScheme name="Report">$colors</a:clrScheme><a:fontScheme name="Report">
            <a:majorFont>$font</a:majorFont><a:minorFont>$font</a:minorFont></a:fontScheme>
            <a:fmtScheme name="Report"><a:fillStyleLst>${fill.repeat(3)}</a:fillStyleLst>
            <a:lnStyleLst>$lines</a:lnStyleLst><a:effectStyleLst>$effects</a:effectStyleLst>
            <a:bgFillStyleLst>${fill.repeat(3)}</a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>"""
    }

    private fun slides(text: String): String {
        val attrs = """xmlns:p="$ns/presentationml/2006/main" xmlns:a="$ns/drawingml/2006/main" xmlns:r="$rel""""
        // Let the viewer wrap paragraphs so copied references retain their URLs.
        val pages = mutableListOf<MutableList<String>>()
        var remaining = 0
        for (line in text.lines()) {
            var start = 0
            do {
                var end = minOf(start + 38 * 12, line.length)
                if (end < line.length && line[end].isLowSurrogate()) end--
                val rows = ((end - start + 37) / 38).coerceAtLeast(1)
                if (rows > remaining) {
                    pages.add(mutableListOf())
                    remaining = 12
                }
                pages.last().add(line.substring(start, end))
                remaining -= rows
                start = end
            } while (start < line.length)
        }
        val group = """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>"""
        val blank = "<p:cSld><p:spTree>$group</p:spTree></p:cSld>"
        part("ppt/slideMasters/slideMaster1.xml", "presentationml.slideMaster",
            """<p:sldMaster $attrs>$blank<p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1"
            accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6"
            hlink="hlink" folHlink="folHlink"/><p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst></p:sldMaster>""")
        part("ppt/theme/theme1.xml", "theme", theme())
        files["ppt/slideMasters/_rels/slideMaster1.xml.rels"] = links("slideLayout" to "../slideLayouts/slideLayout1.xml",
            "theme" to "../theme/theme1.xml")
        part("ppt/slideLayouts/slideLayout1.xml", "presentationml.slideLayout",
            """<p:sldLayout $attrs type="blank">$blank</p:sldLayout>""")
        files["ppt/slideLayouts/_rels/slideLayout1.xml.rels"] = links("slideMaster" to "../slideMasters/slideMaster1.xml")
        val ids = pages.mapIndexed { i, lines ->
            val body = lines.joinToString("") {
                """<a:p><a:r><a:rPr sz="1800"><a:solidFill><a:srgbClr val="20242C"/></a:solidFill></a:rPr><a:t>${xml(it)}</a:t></a:r></a:p>"""
            }
            val name = "slide${i + 1}.xml"
            files["ppt/slides/_rels/$name.rels"] = links("slideLayout" to "../slideLayouts/slideLayout1.xml")
            part("ppt/slides/$name", "presentationml.slide",
                """<p:sld $attrs><p:cSld><p:spTree>$group<p:sp><p:nvSpPr><p:cNvPr id="2" name="Report"/>
                <p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr><p:spPr><a:xfrm><a:off x="635000" y="508000"/>
                <a:ext cx="10922000" cy="5842000"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr>
                <p:txBody><a:bodyPr><a:normAutofit/></a:bodyPr><a:lstStyle/>$body</p:txBody></p:sp></p:spTree></p:cSld></p:sld>""")
            """<p:sldId id="${256 + i}" r:id="rId${i + 2}"/>"""
        }.joinToString("")
        files["ppt/_rels/presentation.xml.rels"] = links("slideMaster" to "slideMasters/slideMaster1.xml",
            *pages.indices.map { "slide" to "slides/slide${it + 1}.xml" }.toTypedArray())
        part("ppt/presentation.xml", "presentationml.presentation.main",
            """<p:presentation $attrs><p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst>
            <p:sldIdLst>$ids</p:sldIdLst><p:sldSz cx="12192000" cy="6858000"/><p:notesSz cx="6858000" cy="9144000"/></p:presentation>""")
        return "ppt/presentation.xml"
    }
}
