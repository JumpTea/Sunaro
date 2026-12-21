// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.util.Locale

// Display only. Never use the name as a path, section identifier or media type.
private val unsafeName = Regex("""[\p{Cc}\p{Cf}\p{Zl}\p{Zp}\uFFFD/\\:\u2215\u2044]""")
private val continuation = Regex("""\*(0|[1-9]\d?)(\*?)""")

internal fun attachmentName(type: List<*>?, disposition: List<*>?): String? = try {
    val names = listOfNotNull(parameter(type, "name"), parameter(disposition, "filename"))
    names.distinct().singleOrNull()
} catch (_: IllegalArgumentException) {
    null
}

private fun parameter(pairs: List<*>?, key: String): String? {
    if (pairs == null) return null
    require(pairs.size % 2 == 0)
    val values = mutableMapOf<String, String>()
    for (i in pairs.indices step 2) {
        val field = (pairs[i] as? String)?.lowercase(Locale.ROOT) ?: throw IllegalArgumentException()
        if (field != key && !field.startsWith("$key*")) continue
        val value = pairs[i + 1] as? String ?: throw IllegalArgumentException()
        require(value.length in 1..1024 && values.put(field.removePrefix(key), value) == null)
    }
    if (values.isEmpty()) return null
    val decoded = when {
        values.keys == setOf("") -> decodeWords(values.getValue(""), strict = true)
        values.keys == setOf("*") -> extendedName(values.getValue("*"))
        else -> {
            val segments = values.map { (suffix, value) ->
                val match = requireNotNull(continuation.matchEntire(suffix))
                Triple(match.groupValues[1].toInt(), match.groupValues[2] == "*", value)
            }.sortedBy { it.first }
            require(segments.size <= 16 && segments.withIndex().all { (i, s) -> s.first == i })
            require(segments.all { it.second == segments.first().second })
            val joined = segments.joinToString("") { it.third }
            if (segments.first().second) extendedName(joined) else decodeWords(joined, strict = true)
        }
    }
    val name = Normalizer.normalize(decoded, Normalizer.Form.NFC)
    val check = Normalizer.normalize(name, Normalizer.Form.NFKC)
    require(name.length in 1..120 && check.isNotBlank() && check == check.trim() && !check.endsWith('.'))
    require(!unsafeName.containsMatchIn(check) && !hasUnpairedSurrogate(check) && "=?" !in check && "?=" !in check)
    return name
}

private fun hasUnpairedSurrogate(value: String): Boolean {
    var i = 0
    while (i < value.length) {
        val c = value[i]
        if (c.isHighSurrogate()) {
            if (i + 1 >= value.length || !value[i + 1].isLowSurrogate()) return true
            i += 2
        } else if (c.isLowSurrogate()) {
            return true
        } else {
            i++
        }
    }
    return false
}

private fun extendedName(value: String): String {
    val fields = value.split('\'', limit = 3)
    require(fields.size == 3 && fields[1].matches(Regex("[a-zA-Z0-9-]{0,32}")))
    val bytes = ByteArrayOutputStream()
    val text = fields[2]
    var i = 0
    while (i < text.length) {
        val ch = text[i++]
        require(ch in '!'..'~')
        if (ch == '%') {
            require(i + 2 <= text.length)
            bytes.write(text[i++].digitToInt(16) * 16 + text[i++].digitToInt(16))
        } else bytes.write(ch.code)
    }
    return bytes.toByteArray().toString(mailCharset(fields[0]))
}

// Preserve case in parameter values, unlike the normalized media type used for decoding.
private val mimeParameter = Regex(""";\s*([\w*-]+)\s*=\s*(?:"((?:[^"\\]++|\\.)*+)"|([^;\s"]+))\s*""")

internal fun mimeAttachmentName(bytes: ByteArray): String? {
    val headers = bytes.decodeToString().replace(Regex("""\r\n[ \t]+"""), " ").split("\r\n")
    fun pairs(key: String): List<String> {
        val line = headers.firstOrNull { it.substringBefore(':').equals(key, true) } ?: return emptyList()
        var at = line.indexOf(';')
        val result = mutableListOf<String>()
        while (at in line.indices) {
            val match = mimeParameter.matchAt(line, at) ?: return listOf("invalid")
            result += match.groupValues[1]
            result += match.groups[2]?.value?.replace(Regex("""\\(.)"""), "$1") ?: match.groupValues[3]
            at = match.range.last + 1
        }
        return result
    }
    return attachmentName(pairs("content-type"), pairs("content-disposition"))
}
