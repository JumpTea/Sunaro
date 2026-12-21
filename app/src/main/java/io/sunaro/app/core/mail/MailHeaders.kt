// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.Base64
import java.util.Locale

private val encodedWord = Regex("""=\?([a-zA-Z0-9_-]{1,32})\?([bBqQ])\?([^?\r\n]{1,2048})\?=""")
private val controls = Regex("""[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]""")
private val folding = Regex("""\r\n[ \t]+""")

internal fun decodeHeader(key: InboxKey, uid: Long, bytes: ByteArray, answered: Boolean = false): InboxHeader {
    val raw = bytes.toString(Charsets.UTF_8).substringBefore("\r\n\r\n").replace(folding, " ")
    val fields = mutableMapOf<String, String>()
    for (line in raw.split("\r\n")) {
        val name = line.substringBefore(':').lowercase(Locale.ROOT)
        if (name in setOf("subject", "from", "date") && name !in fields) {
            fields[name] = decodeWords(line.substringAfter(':', "").trim())
        }
    }
    val base = InboxHeader(key, uid, fields["subject"].orEmpty(), fields["from"].orEmpty(), fields["date"].orEmpty(),
        ReplyOrigin.threadIds(raw), answered)
    val names = raw.split("\r\n").map { it.substringBefore(':').trim().lowercase(Locale.ROOT) }
    if (answered || names.any { it !in setOf("from", "subject", "message-id", "date", "return-path") } ||
        names.distinct().size != names.size || names.count { it == "return-path" } != 1) return base
    val reply = ReplyOrigin.parse(base, bytes) ?: return base
    val path = raw.split("\r\n").firstOrNull { it.startsWith("return-path:", true) }?.substringAfter(':')?.trim()
    if (!path.equals("<${reply.replyTo}>", true)) return base
    return InboxHeader(key, uid, base.subject, base.from, base.date, base.thread, answered, reply)
}

internal fun decodeWords(raw: String, strict: Boolean = false): String = buildString {
    var start = 0
    for (match in encodedWord.findAll(raw)) {
        val gap = raw.substring(start, match.range.first)
        if (start == 0 || gap.isNotBlank()) append(gap)
        val (charset, encoding, text) = match.destructured
        try {
            val cs = mailCharset(charset)
            if (strict) require(text.all { it in '!'..'~' })
            val data = if (encoding.equals("B", true)) Base64.getDecoder().decode(text) else decodeQ(text)
            append(data.toString(cs))
        } catch (_: IllegalArgumentException) {
            if (strict) throw IllegalArgumentException()
            append(match.value)
        }
        start = match.range.last + 1
    }
    append(raw.substring(start))
}.let { value ->
    if (strict) value
    else {
        val text = value.replace(controls, " ").trim()
        val clipped = StringBuilder(minOf(text.length, 500))
        var i = 0
        while (i < text.length && clipped.length < 500) {
            val c = text[i]
            if (c.isHighSurrogate()) {
                if (i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                    if (clipped.length + 2 <= 500) clipped.append(c).append(text[i + 1])
                    i += 2
                } else {
                    i++
                }
            } else if (c.isLowSurrogate()) {
                i++
            } else {
                clipped.append(c)
                i++
            }
        }
        clipped.toString()
    }
}

private fun decodeQ(text: String): ByteArray {
    val out = ByteArrayOutputStream()
    var i = 0
    while (i < text.length) {
        when (val c = text[i++]) {
            '_' -> out.write(32)
            '=' -> {
                require(i + 2 <= text.length)
                out.write(16 * text[i++].digitToInt(16) + text[i++].digitToInt(16))
            }
            else -> out.write(c.code)
        }
    }
    return out.toByteArray()
}

internal fun mailCharset(charset: String): Charset = when (charset.lowercase(Locale.ROOT)) {
    "utf8", "utf-8" -> Charsets.UTF_8
    "us-ascii", "ascii" -> Charsets.US_ASCII
    "iso-8859-1" -> Charsets.ISO_8859_1
    "gbk", "gb2312", "gb18030" -> Charset.forName("GB18030")
    "big5" -> Charset.forName("Big5")
    else -> throw IllegalArgumentException()
}
