// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

/** One explicit search. Do not serialize or include the term in diagnostic strings. */
internal class InboxSearch private constructor(val term: String, val includeBody: Boolean) {
    companion object {
        fun create(input: String, includeBody: Boolean = false): InboxSearch? {
            val term = input.trim()
            if (term.length !in 1..100 || input.any(Char::isISOControl) || hasInvisibleMark(term) ||
                hasInvisibleMark(input) || quickBlocked(term) != null) return null
            return InboxSearch(term, includeBody)
        }
    }
}

// Synchronized literals keep UTF-8, quotes and backslashes out of the IMAP command syntax.
internal fun MailExchange.searchInbox(query: InboxSearch, total: Long): List<Long>? {
    if (total == 0L) return emptyList()
    val bytes = query.term.encodeToByteArray()
    val size = bytes.size
    fun ready(): Boolean {
        val response = line()
        return response == "+" || response.startsWith("+ ")
    }
    if (query.includeBody) {
        write("Q1 UID SEARCH CHARSET UTF-8 OR BODY {$size}")
        if (!ready()) return null
        writeLiteral(bytes, " OR SUBJECT {$size}")
    } else write("Q1 UID SEARCH CHARSET UTF-8 OR SUBJECT {$size}")
    if (!ready()) return null
    writeLiteral(bytes, " FROM {$size}")
    if (!ready()) return null
    writeLiteral(bytes, "")

    val uids = readSearchUids(total) ?: return null
    return uids.takeIf { line().startsWith("Q1 OK ", true) }
}

// Stream the single SEARCH line without constructing a large String or a set of boxed identifiers.
// Validate the complete line before retaining the newest 100 plus one truncation marker.
internal fun parseSearchUids(total: Long, next: () -> Int): List<Long>? = parseSearchUids(total, false, next)

internal fun parseSearchUids(total: Long, oldestFirst: Boolean, next: () -> Int): List<Long>? {
    for (expected in "* SEARCH") {
        if (next().toChar().uppercaseChar() != expected) return null
    }
    val limit = minOf(total, 65_536L).toInt()
    if (limit <= 0) return null
    var ids = LongArray(minOf(128, limit))
    var count = 0
    var byte = next()
    while (byte == 32) {
        byte = next()
        if (byte == 13 && count == 0) break
        if (byte !in 49..57 || count == limit) return null
        var value = 0L
        while (byte in 48..57) {
            value = value * 10 + (byte - 48)
            if (value > 4294967295L) return null
            byte = next()
        }
        if (count == ids.size) ids = ids.copyOf(minOf(limit, count * 2))
        ids[count++] = value
    }
    if (byte != 13 || next() != 10) return null
    ids.sort(0, count)
    for (i in 1 until count) if (ids[i] == ids[i - 1]) return null
    return List(minOf(count, 101)) { ids[if (oldestFirst) it else count - 1 - it] }
}
