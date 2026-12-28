// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import java.io.*
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

internal object OfficeText {
    const val WORD = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    const val SHEET = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    const val SLIDES = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    val types = listOf(WORD, SHEET, SLIDES)

    const val MAX_ENTRY_BYTES = 2 * 1024 * 1024
    const val MAX_TOTAL_BYTES = 8 * 1024 * 1024
    const val MAX_RETAINED_BYTES = 4 * 1024 * 1024
    const val MAX_ENTRIES = 512
    const val MAX_SHARED_STRINGS = 32768
    const val MAX_SHARED_CHARS = 1024 * 1024
    private const val MAX_DEPTH = 64

    private val sheet = Regex("""xl/worksheets/sheet(\d{1,5})\.xml""")
    private val slide = Regex("""ppt/slides/slide(\d{1,5})\.xml""")
    private val chart = Regex("""(?:word|ppt|xl)/charts/chart\d{1,5}\.xml""")
    private val number = Regex("""\d+""")
    private val cellRef = Regex("[A-Z]{1,3}[0-9]{1,7}")
    private val mergeRef = Regex("[A-Z]{1,3}[0-9]{1,7}:[A-Z]{1,3}[0-9]{1,7}")
    private val doctype = "<!DOCTYPE".encodeToByteArray()
    private val entity = "<!ENTITY".encodeToByteArray()

    fun extract(input: InputStream, type: String, mainDocumentOnly: Boolean = false): String {
        // Only the bounded, selected XML parts are retained in memory. Ignored archive entries are
        // streamed solely to enforce the per-entry and total decompression budgets.
        val parts = mutableMapOf<String, ByteArray>()
        var retained = 0L
        ZipInputStream(input).use { zip ->
            val buffer = ByteArray(8192)
            var left = MAX_TOTAL_BYTES.toLong()
            var entries = 0
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                val key = zip.nextEntry?.name ?: break
                if (++entries > MAX_ENTRIES) throw ProjectDocument.ArchiveTooLarge()
                val selected = when (type) {
                    WORD -> key == "word/document.xml"
                    SHEET -> key == "xl/sharedStrings.xml" || sheet.matches(key)
                    SLIDES -> slide.matches(key)
                    else -> false
                }
                val isChart = !(mainDocumentOnly && type == WORD) && chart.matches(key) && key.substringBefore('/') == when (type) {
                    WORD -> "word"
                    SHEET -> "xl"
                    SLIDES -> "ppt"
                    else -> ""
                }
                val out = if (selected || isChart) ByteArrayOutputStream() else null
                var entryBytes = 0
                while (true) {
                    if (Thread.interrupted()) throw InterruptedIOException()
                    val count = zip.read(buffer)
                    if (count < 0) break
                    if (count == 0) throw IOException()
                    entryBytes += count
                    if (entryBytes > MAX_ENTRY_BYTES) throw ProjectDocument.ArchiveTooLarge()
                    left -= count
                    if (left < 0) throw ProjectDocument.ArchiveTooLarge()
                    if (out != null) {
                        if (retained + count > MAX_RETAINED_BYTES) throw ProjectDocument.ArchiveTooLarge()
                        out.write(buffer, 0, count)
                        retained += count
                    }
                }
                if (out != null && parts.put(key, out.toByteArray()) != null) {
                    throw ProjectDocument.Unsupported()
                }
            }
        }
        val shared = mutableListOf<String>()
        var sharedChars = 0L
        val text = StringBuilder()
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        secure(factory)
        val keys = parts.keys.sortedWith(compareBy<String> {
            number.find(it)?.value?.toIntOrNull() ?: 0
        }.thenBy { it })
        for (key in keys) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val data = parts.remove(key) ?: continue
            val dictionary = key == "xl/sharedStrings.xml"
            val isChart = chart.matches(key)
            if (forbidden(data)) throw ProjectDocument.Unsupported()
            if (isChart || !dictionary && type != WORD) text.append("\n[").append(key.substringAfterLast('/').removeSuffix(".xml")).append("]\n")
            val handler = object : DefaultHandler() {
                var depth = 0
                var reading = false
                var lookup = false
                var inFormula = false
                val formula = StringBuilder()
                val cell = StringBuilder()
                override fun resolveEntity(publicId: String?, systemId: String?) = throw ProjectDocument.Unsupported()
                override fun startElement(uri: String, name: String, q: String, a: Attributes) {
                    if (++depth > MAX_DEPTH) throw ProjectDocument.Unsupported()
                    when (name) {
                        "f" -> if (type == SHEET && !isChart) inFormula = true
                        "mergeCell" -> a.getValue("ref")?.takeIf { mergeRef.matches(it) }
                            ?.let { text.append("[merge ").append(it).append("]") }
                        "c" -> {
                            formula.clear()
                            lookup = a.getValue("t") == "s"
                            cell.clear()
                            a.getValue("r")?.takeIf { cellRef.matches(it) }?.let { text.append(it).append('=') }
                        }
                        "si" -> cell.clear()
                        "t", "v" -> reading = true
                        "tab" -> text.append('\t')
                        "br" -> text.append('\n')
                    }
                }
                override fun characters(chars: CharArray, start: Int, length: Int) {
                    if (inFormula) formula.append(chars, start, length)
                    if (reading) (if (type == SHEET && !isChart) cell else text).append(chars, start, length)
                    checkSize()
                }
                override fun endElement(uri: String, name: String, q: String) {
                    if (depth > 0) depth--
                    when (name) {
                        "f" -> inFormula = false
                        "t", "v" -> {
                            reading = false
                            if (isChart) text.append('\t')
                        }
                        "ser", "tr" -> text.append('\n')
                        "tc" -> {
                            if (text.lastOrNull() == '\n') text.setLength(text.length - 1)
                            text.append('\t')
                        }
                        "si" -> {
                            if (shared.size >= MAX_SHARED_STRINGS) throw ProjectDocument.OutputTooLarge()
                            val entry = cell.toString()
                            if (sharedChars + entry.length > MAX_SHARED_CHARS) throw ProjectDocument.OutputTooLarge()
                            sharedChars += entry.length
                            shared += entry
                        }
                        "c" -> {
                            if (lookup) {
                                val index = cell.toString().trim().toIntOrNull()
                                if (index == null || index !in shared.indices) throw ProjectDocument.Unsupported()
                                text.append(shared[index])
                            } else {
                                text.append(cell.toString())
                            }
                            if (formula.isNotEmpty()) text.append(" [=").append(formula).append("]")
                            text.append('\t')
                        }
                        "p", "row" -> text.append('\n')
                    }
                    checkSize()
                }
                fun checkSize() {
                    if (text.length > ProjectDocument.MAX_BYTES ||
                        cell.length > ProjectDocument.MAX_BYTES || formula.length > ProjectDocument.MAX_BYTES)
                        throw ProjectDocument.OutputTooLarge()
                }
            }
            try {
                factory.newSAXParser().parse(org.xml.sax.InputSource(ByteArrayInputStream(data)), handler)
            } catch (e: SAXException) {
                throw translate(e)
            }
        }
        val result = text.toString().trim()
        if (result.isEmpty()) throw ProjectDocument.Empty()
        if (utf8Length(result) > ProjectDocument.MAX_BYTES) throw ProjectDocument.OutputTooLarge()
        return result
    }

    private fun secure(factory: SAXParserFactory) {
        val features = listOf(
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false,
            "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false
        )
        for ((name, enabled) in features) {
            try {
                factory.setFeature(name, enabled)
            } catch (_: Exception) {
                // Older platform parsers may not support every hardening flag; the byte check and
                // resolveEntity override above still reject DTD/entity declarations.
            }
        }
    }

    private fun translate(error: SAXException): Exception {
        var cause: Throwable? = error
        while (cause != null) {
            when (cause) {
                is ProjectDocument.Oversize -> return cause
                is ProjectDocument.Unsupported -> return cause
                is InterruptedIOException -> return cause
                is ProjectDocument.Empty -> return cause
            }
            cause = cause.cause
        }
        return ProjectDocument.Unsupported()
    }

    private fun forbidden(data: ByteArray): Boolean {
        for (byte in data) if (byte == 0.toByte()) return true
        return indexOf(data, doctype) >= 0 || indexOf(data, entity) >= 0
    }

    private fun indexOf(data: ByteArray, pattern: ByteArray): Int {
        if (pattern.isEmpty() || data.size < pattern.size) return -1
        outer@ for (i in 0..data.size - pattern.size) {
            for (j in pattern.indices) if (data[i + j] != pattern[j]) continue@outer
            return i
        }
        return -1
    }

    private fun utf8Length(text: CharSequence): Long {
        var bytes = 0L
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            bytes += when {
                ch.code <= 0x7F -> 1
                ch.code <= 0x7FF -> 2
                ch.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate() -> {
                    index++
                    4
                }
                else -> 3
            }
            if (bytes > ProjectDocument.MAX_BYTES) return bytes
            index++
        }
        return bytes
    }
}
