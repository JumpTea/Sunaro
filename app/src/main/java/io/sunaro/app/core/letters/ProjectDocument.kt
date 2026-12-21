// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import java.io.InputStream
import java.security.MessageDigest

/** A bounded, memory-only text preview. No filename, URI or source metadata enters a draft. */
internal class ProjectDocument private constructor(
    private val original: String,
    val sections: List<String>,
    val missingTextPages: List<Int>,
    val meta: PreviewMeta
) {
    enum class PreviewState { READY, TRUNCATED, SCANNED_PDF, PAGE_PREVIEW }

    /**
     * Structured, in-memory preview status. It deliberately carries no URI, filename or source text.
     * Truncated text and a scanned PDF with no extractable text are distinct states so callers never
     * show the 128 KiB limit message for a page-preview file.
     */
    data class PreviewMeta(
        val state: PreviewState,
        val limitBytes: Int = MAX_BYTES,
        val shownBytes: Int = 0,
        val totalBytes: Long? = null,
        val shownChars: Int = 0,
        val totalChars: Long? = null,
        val missingTextPages: List<Int> = emptyList()
    ) {
        val truncated get() = state == PreviewState.TRUNCATED
        val scannedPdf get() = state == PreviewState.SCANNED_PDF
        val pagePreview get() = state == PreviewState.PAGE_PREVIEW
        val partialPdf get() = missingTextPages.isNotEmpty()

        val hint: String? get() = when (state) {
            PreviewState.TRUNCATED ->
                "文本超过 ${limitBytes / 1024} KiB，仅在本机保留前 ${limitBytes / 1024} KiB 预览，未上传。"
            PreviewState.SCANNED_PDF ->
                "扫描版 PDF 没有可提取文字，仅在本机逐页预览，未上传。"
            PreviewState.PAGE_PREVIEW ->
                "该 PDF 需要页面预览，仅在本机查看，未上传。"
            PreviewState.READY -> if (missingTextPages.isNotEmpty())
                "部分页面没有可提取文字；未提取页面的内容不包含在预览中，未上传。" else null
        }

        companion object {
            fun ready(shownBytes: Int, shownChars: Int, missingTextPages: List<Int> = emptyList(),
                limitBytes: Int = MAX_BYTES) = PreviewMeta(PreviewState.READY, limitBytes, shownBytes,
                shownBytes.toLong(), shownChars, shownChars.toLong(), missingTextPages.toList())

            fun truncated(limitBytes: Int, shownBytes: Int, shownChars: Int) =
                PreviewMeta(PreviewState.TRUNCATED, limitBytes, shownBytes, null, shownChars, null)

            fun scannedPdf(missingTextPages: List<Int> = emptyList()) =
                PreviewMeta(PreviewState.SCANNED_PDF, missingTextPages = missingTextPages.toList())

            fun pagePreview(missingTextPages: List<Int> = emptyList()) =
                PreviewMeta(PreviewState.PAGE_PREVIEW, missingTextPages = missingTextPages.toList())
        }
    }

    /** SHA-256 of the bounded source bytes. Kept only in memory; never persisted with text or drafts. */
    data class SourceStamp(val size: Long, val digest: String) {
        companion object {
            const val MAX_BYTES = 32L * 1024 * 1024
            fun of(bytes: ByteArray): SourceStamp {
                val md = MessageDigest.getInstance("SHA-256").apply { update(bytes) }
                return SourceStamp(bytes.size.toLong(), hex(md.digest()))
            }
            fun of(input: InputStream, limit: Long = MAX_BYTES): SourceStamp = input.use {
                val md = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(8192)
                var total = 0L
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                    val count = it.read(buffer)
                    if (count < 0) break
                    if (count == 0) throw java.io.IOException()
                    total += count
                    if (total > limit) throw SourceTooLarge()
                    md.update(buffer, 0, count)
                }
                SourceStamp(total, hex(md.digest()))
            }
            private fun hex(bytes: ByteArray): String {
                val digits = "0123456789abcdef"
                val out = CharArray(bytes.size * 2)
                bytes.forEachIndexed { index, byte ->
                    val value = byte.toInt() and 0xFF
                    out[index * 2] = digits[value ushr 4]
                    out[index * 2 + 1] = digits[value and 0x0F]
                }
                return String(out)
            }
        }
    }

    open class Oversize : Exception()
    class InputTooLarge(val limitBytes: Int = MAX_BYTES) : Oversize()
    class ArchiveTooLarge : Oversize()
    class OutputTooLarge : Oversize()
    class TooManyPages(val limit: Int = 100) : Oversize()
    class PdfTooLarge(val limitBytes: Long = 16L * 1024 * 1024) : Oversize()
    class SourceTooLarge : Oversize()
    class Unsupported : Exception()
    class Empty : Exception()
    class SourceChanged : Exception()

    private var closed = false

    val truncated get() = meta.truncated
    val scannedPdf get() = meta.scannedPdf

    fun matches(current: String) = !closed && current == original

    /** Regular pages are followed by optional boundary views. The original pages remain lossless. */
    fun section(index: Int): String? {
        if (index in sections.indices) return sections[index]
        val left = index - sections.size
        if (left !in 0 until sections.lastIndex) return null
        val before = sections[left].takeLast(LIMIT / 2).dropWhile { it.isLowSurrogate() }
        val after = sections[left + 1].take(LIMIT / 2).dropLastWhile { it.isHighSurrogate() }
        return before + after
    }

    fun find(query: String): List<Int> = buildList {
        val wanted = query.trim()
        sections.forEachIndexed { index, section ->
            if (wanted.isEmpty() || section.contains(wanted, ignoreCase = true)) add(index)
            if (wanted.length in 2..80 && index < sections.lastIndex) {
                val ends = section.takeLast(wanted.length - 1) + sections[index + 1].take(wanted.length - 1)
                if (ends.contains(wanted, ignoreCase = true)) add(sections.size + index)
            }
        }
    }

    fun excerpt(index: Int, start: Int, end: Int): String? {
        if (closed) return null
        val section = section(index) ?: return null
        if (start !in 0..section.length || end !in start..section.length) return null
        val part = if (start == end) section else section.substring(start, end)
        return part.takeIf { it.isNotBlank() && !it.first().isLowSurrogate() && !it.last().isHighSurrogate() }
    }

    fun proposal(current: String, index: Int, start: Int, end: Int): String? {
        if (!matches(current)) return null
        val selected = excerpt(index, start, end) ?: return null
        val separator = if (original.isEmpty() || original.last() in "\n\r") "" else "\n"
        return (original + separator + selected).takeIf { it.length <= LIMIT }
    }

    fun confirm(current: String, index: Int, start: Int, end: Int) =
        proposal(current, index, start, end)?.also { close() }

    fun close() {
        closed = true
    }

    companion object {
        const val MAX_BYTES = 128 * 1024
        const val LIMIT = 4000
        val mediaTypes = listOf("text/plain", "text/markdown", "text/x-markdown")
        // Keep Markdown autolinks, placeholders and generic types such as List<T> as inert text.
        private val markup = Regex(
            """<\s*(?:!doctype\b|!--|/?(?:html|body|head|title|base|meta|link|style|script|noscript|iframe|frame|form|input|textarea|button|object|embed|video|audio|source|picture|img|svg|math|canvas|div|span|section|article|header|footer|main|nav|aside|p|pre|code|blockquote|table|tr|th|td|ul|ol|li|br|hr|h[1-6]|a|strong|em|b|i|u)(?=[\s/>]))""",
            RegexOption.IGNORE_CASE
        )

        /** Strict bounded read: text above [MAX_BYTES] is rejected with [InputTooLarge]. */
        fun read(
            stream: InputStream, type: String?, original: String, missingTextPages: List<Int> = emptyList()
        ): ProjectDocument = decode(stream, type, original, missingTextPages, MAX_BYTES, truncate = false)

        /**
         * Bounded local preview that truncates text above [limitBytes] on a valid UTF-8 boundary and
         * records [PreviewMeta.PreviewState.TRUNCATED] instead of pretending it is a scanned PDF.
         */
        fun preview(
            stream: InputStream, type: String?, original: String,
            missingTextPages: List<Int> = emptyList(), limitBytes: Int = MAX_BYTES
        ): ProjectDocument {
            require(limitBytes in 1..MAX_BYTES)
            return decode(stream, type, original, missingTextPages, limitBytes, truncate = true)
        }

        private fun decode(
            stream: InputStream, type: String?, original: String, missingTextPages: List<Int>,
            limit: Int, truncate: Boolean
        ): ProjectDocument = stream.use {
            if (type?.substringBefore(';')?.trim()?.lowercase() !in mediaTypes) throw Unsupported()
            val bytes = ByteArray(limit + 1)
            var count = 0
            while (count < bytes.size) {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                val next = it.read(bytes, count, bytes.size - count)
                if (next < 0) break
                if (next == 0) throw java.io.IOException()
                count += next
            }
            var truncated = false
            if (count > limit) {
                if (!truncate) throw InputTooLarge(limit)
                truncated = true
                count = trimIncompleteUtf8(bytes, limit)
            }
            val decoded = bytes.decodeToString(0, count, throwOnInvalidSequence = true).removePrefix("\uFEFF")
                .replace("\r\n", "\n").replace('\r', '\n')
            val text = stripInvisible(decoded)
            if (text.isBlank()) throw Empty()
            if (text.any { c -> c.isISOControl() && c !in "\n\t" } || markup.containsMatchIn(text)) throw Unsupported()
            val meta = if (truncated) PreviewMeta.truncated(limit, count, text.length)
                else PreviewMeta.ready(count, text.length, missingTextPages, limit)
            ProjectDocument(original, pages(text), missingTextPages.toList(), meta)
        }

        /** Remove bidi/FORMAT and line/paragraph separators that previews must not carry. */
        private fun stripInvisible(text: String): String = buildString(text.length) {
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    c.isHighSurrogate() -> {
                        if (i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                            val type = Character.getType(Character.toCodePoint(c, text[i + 1]))
                            if (type != Character.FORMAT.toInt() && type != Character.LINE_SEPARATOR.toInt() &&
                                type != Character.PARAGRAPH_SEPARATOR.toInt()) {
                                append(c).append(text[i + 1])
                            }
                            i += 2
                        } else i++
                    }
                    c.isLowSurrogate() -> i++
                    c.category == CharCategory.FORMAT || isUnicodeSeparator(c) -> i++
                    else -> {
                        append(c)
                        i++
                    }
                }
            }
        }

        /** Drop only a trailing, incomplete UTF-8 sequence at a truncation boundary. */
        private fun trimIncompleteUtf8(bytes: ByteArray, count: Int): Int {
            if (count <= 0) return 0
            var index = count - 1
            var continuations = 0
            while (index >= 0 && continuations < 3 && (bytes[index].toInt() and 0xC0) == 0x80) {
                index--
                continuations++
            }
            if (index < 0) return count
            val lead = bytes[index].toInt() and 0xFF
            val needed = when {
                lead and 0x80 == 0 -> 1
                lead and 0xE0 == 0xC0 -> 2
                lead and 0xF0 == 0xE0 -> 3
                lead and 0xF8 == 0xF0 -> 4
                else -> return count
            }
            return if (count - index < needed) index else count
        }

        private fun pages(text: String): List<String> = buildList {
            var offset = 0
            while (offset < text.length) {
                var end = minOf(text.length, offset + LIMIT)
                if (end < text.length) {
                    val chunk = text.substring(offset, end)
                    val middle = LIMIT / 2
                    val paragraph = chunk.lastIndexOf("\n\n")
                    val line = chunk.lastIndexOf('\n')
                    end = when {
                        paragraph >= middle -> offset + paragraph + 2
                        line >= middle -> offset + line + 1
                        text[end - 1].isHighSurrogate() -> end - 1
                        else -> end
                    }
                }
                add(text.substring(offset, end))
                offset = end
            }
        }
    }
}
