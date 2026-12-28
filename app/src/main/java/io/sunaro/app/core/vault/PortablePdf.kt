// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vault

import io.sunaro.app.core.letters.ProjectDocument
import io.sunaro.app.core.letters.VisualMaterial
import java.io.ByteArrayInputStream
import java.io.InterruptedIOException
import java.util.zip.InflaterInputStream

/** Pre-35 fallback for simple PDFs. Read only referenced page contents, never metadata,
 * embedded files or arbitrary streams. Unknown encodings are reported as unreadable text. */
internal object PortablePdf {
    private val objectStart = Regex("""(?m)^[ \t]*(\d{1,9})\s+0\s+obj\b""")
    private val page = Regex("""/Type\s*/Page\b""")
    private val reference = Regex("""(\d{1,9})\s+0\s+R\b""")
    private val contents = Regex("""/Contents\s*(\[[^\]]{1,4096}]|\d{1,9}\s+0\s+R\b)""")
    private val length = Regex("""/Length\s+(\d{1,9})\b""")
    private val flate = Regex("""/Filter\s*/FlateDecode\b""")
    private const val OUTPUT = 128 * 1024
    private const val EXPANDED = 4 * 1024 * 1024

    fun read(bytes: ByteArray): ExtractedText {
        require(bytes.size <= LocalDocumentParser.DOCUMENT_BYTES)
        val raw = bytes.toString(Charsets.ISO_8859_1)
        require(raw.startsWith("%PDF-") && "%%EOF" in raw && "/Encrypt" !in raw)
        val objects = mutableMapOf<String, IntRange>()
        val pages = mutableListOf<String>()
        var pos = 0
        while (pos < raw.length) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val match = objectStart.find(raw, pos) ?: break
            val start = match.range.last + 1
            val end = raw.indexOf("endobj", start)
            require(end > start && objects.size < 4096)
            val id = match.groupValues[1]
            require(objects.put(id, start until end) == null)
            val header = raw.substring(start, minOf(start + 16384, end)).substringBefore("stream")
            if (page.containsMatchIn(header)) pages += header
            if (pages.size > VisualMaterial.MAX_PDF_PAGES) throw ProjectDocument.TooManyPages()
            pos = end + 6
        }
        require(pages.isNotEmpty())
        val out = StringBuilder()
        var remaining = EXPANDED
        val seen = mutableSetOf<String>()
        var missing = false
        for (header in pages) {
            val before = out.length
            val refs = contents.find(header)?.groupValues?.get(1).orEmpty()
            for (ref in reference.findAll(refs)) {
                val id = ref.groupValues[1]
                if (!seen.add(id)) continue
                val range = objects[id] ?: continue
                val body = raw.substring(range)
                val dictionary = body.substringBefore("stream")
                if (dictionary.length == body.length || "/Subtype" in dictionary || "/Type" in dictionary) continue
                val count = length.find(dictionary)?.groupValues?.get(1)?.toInt() ?: continue
                var begin = range.first + dictionary.length + 6
                if (raw.getOrNull(begin) == '\r') begin++
                if (raw.getOrNull(begin) == '\n') begin++
                if (count !in 1..(range.last + 1 - begin)) continue
                if (!raw.substring(begin + count, range.last + 1).trim().equals("endstream")) continue
                val stream = ByteArrayInputStream(bytes, begin, count)
                val decoded = when {
                    "/Filter" !in dictionary -> stream
                    flate.containsMatchIn(dictionary) -> InflaterInputStream(stream)
                    else -> continue
                }.use { LocalDocumentParser.readBounded(it, remaining) }
                remaining -= decoded.size
                textOperators(decoded.toString(Charsets.ISO_8859_1), out)
            }
            if (out.length == before) missing = true
        }
        return ExtractedText(out.toString().trim(), pages.size, missing)
    }

    // Only emit literal/hex strings consumed by a text-show operator inside BT … ET.
    private fun textOperators(data: String, out: StringBuilder) {
        val operand = StringBuilder()
        var active = false
        var array = false
        var i = 0
        while (i < data.length) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val c = data[i++]
            when {
                c.isWhitespace() -> continue
                c == '%' -> while (i < data.length && data[i] !in "\r\n") i++
                c == '[' -> { array = true; operand.clear() }
                c == ']' -> array = false
                c == '(' || c == '<' && data.getOrNull(i) != '<' -> {
                    if (!array) operand.clear()
                    val value = StringBuilder()
                    if (c == '(') {
                        var depth = 1
                        while (depth > 0 && i < data.length) {
                            val next = data[i++]
                            when {
                                next == '\\' && i < data.length -> {
                                    val escape = data[i++]
                                    if (escape in '0'..'7') {
                                        var code = escape - '0'
                                        repeat(2) {
                                            if (i < data.length && data[i] in '0'..'7') code = code * 8 + (data[i++] - '0')
                                        }
                                        value.append((code and 255).toChar())
                                    } else when (escape) {
                                        'n', 'r', 't' -> value.append(' ')
                                        '\n', '\r' -> Unit
                                        else -> value.append(escape)
                                    }
                                }
                                next == '(' -> { require(++depth <= 32); value.append(next) }
                                next == ')' -> if (--depth > 0) value.append(next)
                                else -> value.append(next)
                            }
                            if (value.length > OUTPUT) throw ProjectDocument.OutputTooLarge()
                        }
                        require(depth == 0)
                    } else {
                        var high = -1
                        while (i < data.length && data[i] != '>') {
                            val ch = data[i++]
                            if (ch.isWhitespace()) continue
                            val n = ch.digitToInt(16)
                            if (high == -1) high = n else {
                                value.append((16 * high + n).toChar())
                                high = -1
                            }
                            if (value.length > OUTPUT) throw ProjectDocument.OutputTooLarge()
                        }
                        require(i++ < data.length && high == -1)
                    }
                    if (active) {
                        val text = value.toString()
                        if (text.startsWith("\u00fe\u00ff"))
                            operand.append(text.toByteArray(Charsets.ISO_8859_1).toString(Charsets.UTF_16))
                        else if (text.none { it.isISOControl() && !it.isWhitespace() }) operand.append(text)
                        if (operand.length > OUTPUT) throw ProjectDocument.OutputTooLarge()
                    }
                }
                c == '<' && data.getOrNull(i) == '<' -> { i++; operand.clear() }
                else -> {
                    val start = i - 1
                    while (i < data.length && !data[i].isWhitespace() && data[i] !in "[]()<>/%") i++
                    when (data.substring(start, i)) {
                        "BI" -> return
                        "BT" -> { active = true; operand.clear() }
                        "ET" -> { active = false; operand.clear() }
                        "Tj", "TJ", "'", "\"" -> {
                            if (active && operand.isNotEmpty()) out.append(operand).append('\n')
                            if (out.length > OUTPUT) throw ProjectDocument.OutputTooLarge()
                            operand.clear()
                        }
                        else -> if (!array) operand.clear()
                    }
                }
            }
        }
    }
}
