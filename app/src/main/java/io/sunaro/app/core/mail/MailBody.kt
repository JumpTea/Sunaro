// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.Base64
import java.util.Locale

internal class MailBody(val check: MailCheck, val text: String? = null, val expired: Boolean = false, val firstPartOnly: Boolean = false,
    val reply: ReplyOrigin? = null)

private const val MIME_FIELDS = "HEADER.FIELDS (CONTENT-TYPE CONTENT-TRANSFER-ENCODING CONTENT-DISPOSITION FROM REPLY-TO MESSAGE-ID REFERENCES IN-REPLY-TO)"
internal const val TEXT_LIMIT = 65_536

internal fun MailExchange.readBody(account: MailAccount, header: InboxHeader): MailBody {
    val stale = MailBody(MailCheck.UNSUPPORTED, expired = true)
    val failed = MailBody(MailCheck.UNSUPPORTED)
    if (!InboxCursor(header.key, listOf(header.uid)).belongsTo(account)) return stale
    val (key, size) = examineInbox(account) ?: return failed
    if (key != header.key || size == 0L) return stale
    val mime = fetchPart(header.uid, MIME_FIELDS, "M1") ?: return failed
    val top = mimeHeaders(mime) ?: return failed
    // Follow only the first inline branch, at most mixed -> alternative -> plain.
    // Never ask for an enclosing multipart body, its siblings or an attachment.
    var fields = top
    var section = "TEXT"
    if (top.isContainer()) {
        if (!top.inlineContainer()) return failed
        section = "1"
        fields = mimeHeaders(fetchPart(header.uid, "1.MIME", "P1") ?: return failed) ?: return failed
        if (fields.isContainer()) {
            if (top.mediaType() != "multipart/mixed" || fields.mediaType() != "multipart/alternative" ||
                !fields.inlineContainer()) return failed
            section = "1.1"
            fields = mimeHeaders(fetchPart(header.uid, "1.1.MIME", "P2") ?: return failed) ?: return failed
        }
        if (fields.mediaType() != "text/plain") return failed
    }
    val format = plainFormat(fields) ?: return failed
    val bytes = fetchPart(header.uid, section, "T1") ?: return failed
    if (bytes.size > TEXT_LIMIT) return failed
    val text = format.decode(bytes) ?: return failed
    return MailBody(MailCheck.OK, text, firstPartOnly = section != "TEXT", reply = ReplyOrigin.parse(header, mime))
}

internal fun MailExchange.fetchPart(uid: Long, field: String, tag: String): ByteArray? {
    if (field.isEmpty() || field.any { it.code < 0x20 || it.code == 0x7F }) return null
    val text = field == "TEXT" || field.last().isDigit()
    val limit = when {
        text -> TEXT_LIMIT + 1
        field == MIME_FIELDS -> 16_384
        else -> 4096
    }
    val range = if (text) "<0.$limit>" else ""
    val offset = if (text) "<0>" else ""
    val pattern = Regex("""\* \d+ FETCH \((?:UID ($uid) )?BODY\[${Regex.escape(field)}]$offset \{(\d+)\}""",
        RegexOption.IGNORE_CASE)
    var bytes: ByteArray? = null
    if (!command(tag, "UID FETCH $uid (UID BODY.PEEK[$field]$range)") { row ->
            if (row.endsWith(" EXISTS", true)) return@command true
            val match = pattern.matchEntire(row) ?: return null
            val length = match.groupValues[2].toIntOrNull()?.takeIf { it in 0..limit } ?: return null
            if (bytes != null) return null
            bytes = literal(length)
            val expected = if (match.groupValues[1].isEmpty()) " UID $uid)" else ")"
            line().equals(expected, true)
        }) return null
    return bytes
}

internal fun mimeHeaders(bytes: ByteArray): Map<String, String>? {
    val headers = bytes.toString(Charsets.US_ASCII).replace(Regex("""\r\n[ \t]+"""), " ")
    val values = mutableMapOf<String, String>()
    for (line in headers.split("\r\n")) {
        if (line.isEmpty()) continue
        if (':' !in line) return null
        val key = line.substringBefore(':').lowercase(Locale.ROOT)
        if (key == "references" || key == "in-reply-to") continue
        if (values.put(key, line.substringAfter(':').trim().lowercase(Locale.ROOT)) != null) return null
    }
    return values
}

private fun Map<String, String>.mediaType() = get("content-type")?.substringBefore(';')?.trim()

private fun Map<String, String>.isContainer() = mediaType() in setOf("multipart/mixed", "multipart/alternative")

private fun Map<String, String>.inlineContainer(): Boolean {
    if (get("content-disposition")?.let { it != "inline" } == true ||
        get("content-transfer-encoding")?.let { it !in setOf("7bit", "8bit") } == true) return false
    val parameters = getValue("content-type").split(';').drop(1)
    return parameters.isEmpty() || parameters.size == 1 &&
        parameters.single().substringBefore('=').trim() == "boundary" &&
        parameters.single().substringAfter('=', "").trim().removeSurrounding("\"").isNotBlank()
}

internal fun plainFormat(values: Map<String, String>): PlainFormat? {
    if (values["content-disposition"]?.let { it != "inline" } == true) return null
    val type = values["content-type"] ?: "text/plain"
    val parts = type.split(';').map { it.trim() }
    if (parts.first() != "text/plain") return null
    var charset: String? = null
    for (param in parts.drop(1)) {
        if (param.substringBefore('=').trim() != "charset" || charset != null) return null
        charset = param.substringAfter('=').trim().removeSurrounding("\"")
    }
    val cs = when (charset) {
        "utf-8", "utf8", null -> Charsets.UTF_8
        "us-ascii", "ascii" -> Charsets.US_ASCII
        "iso-8859-1" -> Charsets.ISO_8859_1
        "gbk", "gb18030", "gb2312" -> if (Charset.isSupported("GB18030")) Charset.forName("GB18030") else return null
        else -> return null
    }
    val encoding = values["content-transfer-encoding"] ?: "7bit"
    if (encoding !in setOf("base64", "quoted-printable", "7bit", "8bit")) return null
    return PlainFormat(cs, encoding)
}

internal class PlainFormat(val charset: Charset, val encoding: String) {
    fun decode(bytes: ByteArray): String? = try {
        val raw = when (encoding) {
            "base64" -> Base64.getDecoder().decode(bytes.toString(Charsets.US_ASCII).filterNot { it in " \r\n\t" })
            "quoted-printable" -> quotedPrintable(bytes)
            else -> bytes
        }
        charset.newDecoder().decode(ByteBuffer.wrap(raw)).toString().replace("\r\n", "\n")
            .replace(Regex("""[\p{Cf}\p{Cc}\p{Zl}\p{Zp}&&[^\n\t]]"""), " ")
    } catch (_: CharacterCodingException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun quotedPrintable(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i++].toInt()
            if (b != 61) out.write(b)
            else {
                require(i + 1 < bytes.size)
                val a = bytes[i++].toInt().toChar()
                val c = bytes[i++].toInt().toChar()
                if (a != '\r' || c != '\n') out.write(a.digitToInt(16) * 16 + c.digitToInt(16))
            }
        }
        return out.toByteArray()
    }
}

internal const val TEXT_TRUNCATED = "\n…（内容已截断）"
private const val MAX_HTML_TAGS = 200_000
private const val HTML_SCAN_FLOOR = 1_048_576L

private val HTML_ENTITIES = mapOf(
    "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
    "nbsp" to " ", "ensp" to " ", "emsp" to " ", "thinsp" to " ", "middot" to "·",
    "copy" to "©", "reg" to "®", "hellip" to "…", "mdash" to "—", "ndash" to "–",
    "laquo" to "«", "raquo" to "»", "ldquo" to "“", "rdquo" to "”", "lsquo" to "‘",
    "rsquo" to "’", "bull" to "•", "times" to "×", "divide" to "÷"
)

private val HTML_HIDDEN_TAGS = setOf("script", "style", "head", "title", "noscript", "template")
private val HTML_LINE_TAGS = setOf(
    "br", "hr", "p", "div", "section", "article", "header", "footer", "main", "nav", "aside",
    "blockquote", "pre", "table", "tr", "td", "th", "li", "ul", "ol", "h1", "h2", "h3", "h4",
    "h5", "h6", "dd", "dt", "dl", "figure", "figcaption", "form", "fieldset", "legend", "address"
)

/**
 * Iterative, bounded HTML-to-text conversion for untrusted mail content. It never recurses into
 * tag structure, caps tag work and scanned input, and emits a visible truncation marker instead of
 * allowing an oversized body to grow the result or stall the caller.
 */
internal fun htmlToPlainText(html: String, limit: Int = TEXT_LIMIT): String {
    if (limit <= 0 || html.isEmpty()) return ""
    val out = StringBuilder(minOf(limit, 4096))
    val scanLimit = minOf(html.length.toLong(), maxOf(limit.toLong() * 32L, HTML_SCAN_FLOOR))
        .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    var i = 0
    var full = false
    var truncated = html.length > scanLimit
    var pendingBreak = 0
    var tags = 0

    fun emitRaw(ch: Char) {
        if (full) return
        if (out.length >= limit) {
            full = true
            truncated = true
            return
        }
        out.append(ch)
    }

    fun flushBreak() {
        if (out.isEmpty()) {
            pendingBreak = 0
            return
        }
        when {
            pendingBreak >= 2 -> if (out.last() != '\n') emitRaw('\n')
            pendingBreak == 1 -> if (out.last() != '\n' && out.last() != ' ') emitRaw(' ')
        }
        pendingBreak = 0
    }

    fun emitTextChar(ch: Char) {
        if (full) return
        when {
            ch == '\r' -> return
            ch == '\n' -> {
                if (pendingBreak < 2) pendingBreak = 2
            }
            Character.getType(ch) == Character.FORMAT.toInt() -> return
            Character.getType(ch) == Character.LINE_SEPARATOR.toInt() ||
                Character.getType(ch) == Character.PARAGRAPH_SEPARATOR.toInt() -> {
                if (pendingBreak < 2) pendingBreak = 2
            }
            Character.isWhitespace(ch) || Character.isSpaceChar(ch) -> {
                if (pendingBreak < 1) pendingBreak = 1
            }
            Character.isISOControl(ch) -> return
            else -> {
                flushBreak()
                if (!full) emitRaw(ch)
            }
        }
    }

    fun emitText(text: CharSequence) {
        for (ch in text) emitTextChar(ch)
    }

    fun entity(start: Int): Int {
        val max = minOf(html.length, start + 12)
        var k = start + 1
        while (k < max && html[k] != ';') k++
        if (k >= max || html[k] != ';') return -1
        val body = html.substring(start + 1, k)
        if (body.isEmpty()) return -1
        val decoded: String? = if (body[0] == '#') {
            val hex = body.length > 1 && (body[1] == 'x' || body[1] == 'X')
            val digits = if (hex) body.substring(2) else body.substring(1)
            if (digits.isEmpty() || digits.length > 8) null else {
                val cp = digits.toIntOrNull(if (hex) 16 else 10)
                if (cp == null || cp <= 0 || cp > 0x10FFFF || cp in 0xD800..0xDFFF) null
                else String(Character.toChars(cp))
            }
        } else HTML_ENTITIES[body.lowercase(Locale.ROOT)]
        if (decoded == null) return -1
        emitText(decoded)
        return k + 1
    }

    while (i < scanLimit && !full) {
        val c = html[i]
        if (c == '<') {
            if (++tags > MAX_HTML_TAGS) {
                truncated = true
                break
            }
            if (html.startsWith("<!--", i)) {
                val end = html.indexOf("-->", i + 4)
                if (end < 0) break
                i = end + 3
                continue
            }
            if (i + 1 < html.length && (html[i + 1] == '!' || html[i + 1] == '?')) {
                val end = html.indexOf('>', i + 2)
                if (end < 0 || end >= scanLimit) break
                i = end + 1
                continue
            }
            val closing = i + 1 < html.length && html[i + 1] == '/'
            val nameStart = i + if (closing) 2 else 1
            if (nameStart >= html.length || !html[nameStart].isLetter()) {
                emitTextChar('<')
                i++
                continue
            }
            val gt = html.indexOf('>', nameStart)
            if (gt < 0 || gt >= scanLimit) {
                var j = i
                while (j < scanLimit && !full) {
                    emitTextChar(html[j])
                    j++
                }
                if (j < html.length) truncated = true
                break
            }
            var nameEnd = nameStart
            while (nameEnd < html.length && nameEnd - nameStart < 12 &&
                (html[nameEnd].isLetterOrDigit() || html[nameEnd] == '-' || html[nameEnd] == ':')) nameEnd++
            val name = html.substring(nameStart, nameEnd).lowercase(Locale.ROOT)
            i = gt + 1
            if (!closing && name in HTML_HIDDEN_TAGS) {
                var close = html.indexOf("</$name", i, ignoreCase = true)
                while (close >= 0) {
                    val after = close + 2 + name.length
                    if (after >= html.length ||
                        html[after].let { it == '>' || it == '/' || it.isWhitespace() }) break
                    close = html.indexOf("</$name", close + 2, ignoreCase = true)
                }
                if (close < 0) break
                val closeEnd = html.indexOf('>', close + 2 + name.length)
                if (closeEnd < 0) break
                if (closeEnd >= scanLimit) {
                    truncated = true
                    break
                }
                i = closeEnd + 1
                continue
            }
            if (name in HTML_LINE_TAGS) pendingBreak = 2
            continue
        }
        if (c == '&') {
            val next = entity(i)
            if (next >= 0) {
                i = next
                continue
            }
            emitTextChar('&')
            i++
            continue
        }
        emitTextChar(c)
        i++
    }

    var wasTruncated = truncated || full
    if (wasTruncated) {
        if (limit <= TEXT_TRUNCATED.length) return TEXT_TRUNCATED.take(limit)
        val keep = limit - TEXT_TRUNCATED.length
        if (out.length > keep) {
            var cut = keep
            if (cut > 0 && out[cut - 1].isHighSurrogate()) cut--
            out.setLength(cut)
        }
        if (out.isNotEmpty() && out.last().isHighSurrogate()) out.setLength(out.length - 1)
        out.append(TEXT_TRUNCATED)
    } else {
        while (out.isNotEmpty() && (out.last() == '\n' || out.last() == ' ')) out.setLength(out.length - 1)
    }
    return out.toString()
}
