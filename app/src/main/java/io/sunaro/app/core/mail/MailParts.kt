// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

/** Only an index. Paths are generated from list positions, never copied from server strings. */
internal class MailPart(
    val key: InboxKey, val uid: Long, val section: String, val type: String, val size: Long,
    val attachment: Boolean, val encoding: String, val displayName: String? = null
) {
    val readable get() = size in 0..TEXT_LIMIT.toLong() && type in setOf("text/plain", "text/csv") &&
        encoding in setOf("base64", "quoted-printable", "7bit", "8bit")
    fun belongsTo(header: InboxHeader) = key == header.key && header.uid == uid &&
        Regex("""[1-9]\d?(?:\.[1-9]\d?){0,3}""").matches(section)
}

internal class MailParts(val check: MailCheck, val items: List<MailPart> = emptyList(), val expired: Boolean = false)

// line() maps each wire byte to a Char. Consume byte counts before decoding UTF-8.
// Quote literal values so delimiters in a filename cannot create sections or change the UID.
private val literalMarker = Regex("""(?<=[ (])\{([0-9]{1,4})\}$""")

private fun MailExchange.structureRow(): String? {
    var budget = 24_576
    var count = 0
    val row = StringBuilder()
    while (budget > 0) {
        val fragment = line(budget)
        if (count > 0 && fragment.firstOrNull() !in listOf(' ', ')')) return null
        val marker = literalMarker.find(fragment)
        if (marker == null) {
            row.append(fragment)
            return row.toString().toByteArray(Charsets.ISO_8859_1).decodeToString()
        }
        val size = marker.groupValues[1].toInt()
        budget -= fragment.length + 2 + size
        if (size > 1024 || budget <= 0 || ++count > 64) return null
        val prefix = fragment.substring(0, marker.range.first)
        var quoted = false
        var escaped = false
        for (ch in prefix) {
            if (escaped) escaped = false
            else if (quoted && ch == '\\') escaped = true
            else if (ch == '"') quoted = !quoted
        }
        if (quoted) return null
        row.append(prefix).append('"')
        for (ch in literal(size).toString(Charsets.ISO_8859_1)) {
            if (ch in "\r\n\u0000") return null
            if (ch == '"' || ch == '\\') row.append('\\')
            row.append(ch)
        }
        row.append('"')
    }
    return null
}

private class Structure(private val raw: String) {
    private var at = 0
    private var tokens = 0

    fun parse(): List<*> {
        val root = group(0)
        require(at == raw.length)
        return root
    }

    private fun group(depth: Int): List<Any> {
        require(depth <= 9 && raw[at++] == '(')
        val result = mutableListOf<Any>()
        while (true) {
            while (raw[at] == ' ') at++
            require(++tokens <= 1024)
            when (raw[at]) {
                ')' -> { at++; return result }
                '(' -> result.add(group(depth + 1))
                '"' -> {
                    at++
                    result.add(buildString {
                        while (raw[at] != '"') {
                            if (raw[at] == '\\') {
                                at++
                                require(raw[at] == '\\' || raw[at] == '"')
                            }
                            append(raw[at++])
                        }
                        at++
                    })
                }
                else -> {
                    val start = at
                    while (raw[at] !in " ()") {
                        require(raw[at] !in "{\"}")
                        at++
                    }
                    result.add(raw.substring(start, at))
                }
            }
        }
    }
}

internal fun parseParts(header: InboxHeader, raw: String): List<MailPart>? {
    val parts = mutableListOf<MailPart>()
    fun visit(node: List<*>, path: String, depth: Int, enclosed: Boolean) {
        require(depth <= 4 && parts.size < 32)
        if (node.firstOrNull() is List<*>) {
            val count = node.takeWhile { it is List<*> }.size
            require(count in 1..32 && (node[count] as String).lowercase() in setOf("mixed", "alternative", "related"))
            val attached = enclosed || node.getOrNull(count + 2) is List<*>
            repeat(count) { index ->
                val prefix = if (path.isEmpty()) "" else "$path."
                visit(node[index] as List<*>, prefix + (index + 1), depth + 1, attached)
            }
        } else {
            val major = (node[0] as String).lowercase()
            val type = major + "/" + (node[1] as String).lowercase()
            require(Regex("""[a-z0-9.+_-]{1,64}/[a-z0-9.+_-]{1,96}""").matches(type))
            val size = (node[6] as String).toLong()
            require(size >= 0)
            val params = node[2] as? List<*>
            val disposition = node.getOrNull(if (major == "text") 9 else 8) as? List<*>
            val file = enclosed || (disposition != null && !"inline".equals(disposition.firstOrNull() as? String, true)) ||
                params.orEmpty().any { (it as? String)?.startsWith("name", true) == true } ||
                disposition?.getOrNull(1) is List<*>
            parts += MailPart(header.key, header.uid, path.ifEmpty { "1" }, type, size, file,
                (node[5] as String).lowercase(), if (file) attachmentName(params, disposition?.getOrNull(1) as? List<*>) else null)
        }
    }
    return try {
        visit(Structure(raw).parse(), "", 0, false)
        parts
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IndexOutOfBoundsException) {
        null
    } catch (_: ClassCastException) {
        null
    }
}

internal fun MailExchange.listParts(account: MailAccount, header: InboxHeader): MailParts {
    val failed = MailParts(MailCheck.UNSUPPORTED)
    val stale = MailParts(MailCheck.UNSUPPORTED, expired = true)
    if (!InboxCursor(header.key, listOf(header.uid)).belongsTo(account)) return stale
    val (key, n) = examineInbox(account) ?: return failed
    if (key != header.key || n == 0L) return stale
    val uid = header.uid
    write("B1 UID FETCH $uid (UID BODYSTRUCTURE)")
    val row = structureRow() ?: return failed
    val payload = Regex("""\* \d+ FETCH \((?:UID ($uid) )?BODYSTRUCTURE (\(.*\))(?: UID ($uid))?\)""",
        RegexOption.IGNORE_CASE).matchEntire(row)?.groupValues ?: return failed
    if (payload[1].isEmpty() == payload[3].isEmpty() || !line().startsWith("B1 OK ", true)) return failed
    return MailParts(MailCheck.OK, parseParts(header, payload[2]) ?: return failed)
}

internal fun MailExchange.readPart(account: MailAccount, header: InboxHeader, part: MailPart): MailBody {
    val failed = MailBody(MailCheck.UNSUPPORTED)
    val stale = MailBody(MailCheck.UNSUPPORTED, expired = true)
    if (!part.belongsTo(header) || !InboxCursor(header.key, listOf(header.uid)).belongsTo(account)) return stale
    if (!part.readable) return failed
    val (key, n) = examineInbox(account) ?: return failed
    if (key != header.key || n == 0L) return stale
    val mime = fetchPart(header.uid, part.section + ".MIME", "P1") ?: return failed
    val fields = mimeHeaders(mime) ?: return failed
    if (part.displayName != null && mimeAttachmentName(mime) != part.displayName) return failed
    val type = fields["content-type"]?.split(';')?.map(String::trim) ?: return failed
    if (type.first() != part.type || (fields["content-transfer-encoding"] ?: "7bit") != part.encoding) return failed
    val disposition = fields["content-disposition"]
    if (disposition != null && disposition.substringBefore(';').trim() !in setOf("attachment", "inline")) return failed
    if (!part.attachment && (disposition != null && disposition != "inline" ||
            type.drop(1).any { it.substringBefore('=').trim().startsWith("name") })) return failed
    val params = type.drop(1).filterNot { it.substringBefore('=').trim().let { key -> key == "name" || key.startsWith("name*") } }
    val format = plainFormat(mapOf("content-type" to (listOf("text/plain") + params).joinToString(";"),
        "content-transfer-encoding" to part.encoding)) ?: return failed
    val bytes = fetchPart(header.uid, part.section, "T1") ?: return failed
    if (bytes.size.toLong() != part.size || bytes.size > TEXT_LIMIT) return failed
    return MailBody(MailCheck.OK, format.decode(bytes) ?: return failed, firstPartOnly = true)
}
