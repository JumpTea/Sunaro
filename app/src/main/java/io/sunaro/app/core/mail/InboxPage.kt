// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

private const val MAX_UID = 4294967295L
private const val WINDOW = 100
private const val PAGE = 10

internal data class InboxKey(val accountId: String, val version: String, val validity: Long, val folder: String = "INBOX") {
    fun belongsTo(account: MailAccount) =
        validity in 1..MAX_UID && this == InboxKey(account.id, account.version, validity)
}
internal data class InboxCursor(val key: InboxKey, val remaining: List<Long>) {
    fun belongsTo(account: MailAccount) = key.belongsTo(account) &&
        remaining.size in 1..WINDOW && remaining.all { it in 1..MAX_UID } &&
        remaining.zipWithNext().all { (a, b) -> a > b }
}

internal class InboxHeader(val key: InboxKey, val uid: Long, val subject: String, val from: String, val date: String,
    val thread: ThreadIds? = null, val answeredFlag: Boolean = false, val automaticOrigin: ReplyOrigin? = null)
internal class InboxPage(
    val check: MailCheck, val rows: List<InboxHeader> = emptyList(),
    val next: InboxCursor? = null, val expired: Boolean = false, val limited: Boolean = false,
    val emptyInbox: InboxKey? = null
)

internal fun InboxHeader.matches(query: String) =
    subject.contains(query.trim(), true) || from.contains(query.trim(), true)

// Keep the original position in the frozen UID window even when filtering across pages.
internal fun List<InboxPage>.visibleHeaders(index: Int, query: String): List<IndexedValue<InboxHeader>> {
    val page = getOrNull(index) ?: return emptyList()
    if (page.expired || page.check != MailCheck.OK) return emptyList()
    val key = page.rows.firstOrNull()?.key ?: return emptyList()
    val result = mutableListOf<IndexedValue<InboxHeader>>()
    var position = 0
    for ((number, loaded) in withIndex()) {
        if (loaded.expired) return emptyList()
        if (loaded.check != MailCheck.OK) break
        for (row in loaded.rows) {
            if (row.key != key) return emptyList()
            if (if (query.isBlank()) number == index else row.matches(query)) {
                result += IndexedValue(position, row)
            }
            position++
        }
    }
    return result
}

private val validityPattern = Regex("""\* OK \[UIDVALIDITY (\d+)](?: .*)?""", RegexOption.IGNORE_CASE)
private val existsPattern = Regex("""\* (\d+) EXISTS""", RegexOption.IGNORE_CASE)
private val uidPattern = Regex("""\* (\d+) FETCH \(UID (\d+)\)""", RegexOption.IGNORE_CASE)
private val flagsPattern = Regex("""\* (\d+) FETCH \((.+\))""", RegexOption.IGNORE_CASE)
private val headerPattern = Regex(
    """\* \d+ FETCH \((.*?)BODY\[HEADER\.FIELDS \(SUBJECT FROM DATE MESSAGE-ID REFERENCES IN-REPLY-TO(?: REPLY-TO AUTO-SUBMITTED PRECEDENCE LIST-ID LIST-UNSUBSCRIBE RETURN-PATH X-AUTO-RESPONSE-SUPPRESS)?\)] \{(\d+)\}""",
    RegexOption.IGNORE_CASE
)
private val attribute = Regex("""UID (\d+)|FLAGS \(([^()]*)\)""", RegexOption.IGNORE_CASE)

// UID and FLAGS may appear on either side of the literal, in either order.
private fun fetchAttributes(prefix: String, tail: String): Pair<Long, Boolean>? {
    if (!tail.endsWith(')')) return null
    val raw = (prefix.trim() + " " + tail.dropLast(1).trim()).trim()
    var uid: Long? = null
    var answered: Boolean? = null
    var offset = 0
    for (part in attribute.findAll(raw)) {
        if (part.range.first != offset) return null
        if (part.groupValues[1].isNotEmpty()) {
            if (uid != null) return null
            uid = part.groupValues[1].toLongOrNull() ?: return null
        } else {
            if (answered != null) return null
            answered = part.groupValues[2].split(' ').any { it.equals("\\Answered", true) }
        }
        offset = part.range.last + 1
        if (offset < raw.length && raw[offset++] != ' ') return null
    }
    if (offset != raw.length) return null
    return (uid ?: return null) to (answered == true)
}

internal inline fun MailExchange.command(tag: String, body: String, onData: (String) -> Boolean): Boolean {
    write("$tag $body")
    repeat(160) {
        val row = line()
        if (row.startsWith("$tag OK ", true)) return true
        if (!row.startsWith("* ") || row.startsWith("* BYE", true) ||
            row.endsWith(" EXPUNGE", true) || !onData(row)) return false
    }
    return false
}

// Freeze actual UIDs once. Neither sequence numbers nor UIDNEXT identify messages across sessions.
internal fun MailExchange.readPage(account: MailAccount, cursor: InboxCursor?, search: InboxSearch? = null,
    cached: List<InboxHeader> = emptyList()): InboxPage {
    val failed = InboxPage(MailCheck.UNSUPPORTED)
    val stale = InboxPage(MailCheck.UNSUPPORTED, expired = true)
    if (cursor != null && (search != null || !cursor.belongsTo(account))) return stale
    val (key, n) = examineInbox(account) ?: return failed
    if (cursor != null && key != cursor.key) return stale
    val reuse = cached.isNotEmpty() && cursor == null && search == null &&
        cached.all { it.key == key } && InboxCursor(key, cached.map { it.uid }).belongsTo(account)
    val flags = mutableMapOf<Long, Boolean>()
    var limited = false
    val ids = cursor?.remaining ?: if (search != null) {
        val matches = searchInbox(search, n) ?: return failed
        if (matches.isEmpty()) return InboxPage(MailCheck.OK)
        limited = matches.size > WINDOW
        matches.take(WINDOW)
    } else {
        if (n == 0L) return InboxPage(MailCheck.OK, emptyInbox = key)
        val first = maxOf(1L, n - WINDOW + 1)
        val found = sortedMapOf<Long, Long>()
        val fields = if (reuse) "UID FLAGS" else "UID"
        if (!command("F1", "FETCH $first:$n ($fields)") { row ->
                val match = (if (reuse) flagsPattern else uidPattern).matchEntire(row) ?: return@command row.endsWith(" EXISTS", true)
                val seq = match.groupValues[1].toLongOrNull() ?: return failed
                val uid = if (reuse) {
                    val (id, answered) = fetchAttributes("", match.groupValues[2]) ?: return failed
                    flags[id] = answered
                    id
                } else match.groupValues[2].toLongOrNull() ?: return failed
                seq in first..n && uid in 1..MAX_UID && found.put(seq, uid) == null
            }) return failed
        if (found.size.toLong() != n - first + 1) return stale
        found.values.reversed().also { if (!InboxCursor(key, it).belongsTo(account)) return failed }
    }
    val wanted = ids.take(PAGE)
    val headers = mutableMapOf<Long, InboxHeader>()
    if (reuse) for (old in cached) {
        if (old.uid in wanted) headers[old.uid] = InboxHeader(key, old.uid, old.subject, old.from,
            old.date, old.thread, flags.getValue(old.uid))
    }
    val missing = wanted.filterNot(headers::containsKey)
    val request = "UID FETCH ${missing.joinToString(",")} (UID FLAGS BODY.PEEK[HEADER.FIELDS (SUBJECT FROM DATE MESSAGE-ID REFERENCES IN-REPLY-TO REPLY-TO AUTO-SUBMITTED PRECEDENCE LIST-ID LIST-UNSUBSCRIBE RETURN-PATH X-AUTO-RESPONSE-SUPPRESS)])"
    if (missing.isNotEmpty() && !command("H1", request) { row ->
            val match = headerPattern.matchEntire(row) ?: return@command row.endsWith(" EXISTS", true)
            val len = match.groupValues[2].toIntOrNull()?.takeIf { it in 0..16_384 } ?: return failed
            val bytes = literal(len)
            val (uid, answered) = fetchAttributes(match.groupValues[1], line()) ?: return failed
            if (uid !in wanted || uid in headers) return failed
            headers[uid] = decodeHeader(key, uid, bytes, answered)
            true
        }) return failed
    if (headers.size != wanted.size) return stale
    return InboxPage(MailCheck.OK, wanted.map(headers::getValue),
        if (ids.size > PAGE) InboxCursor(key, ids.drop(PAGE)) else null, limited = limited)
}

internal fun MailExchange.examineInbox(account: MailAccount): Pair<InboxKey, Long>? {
    if (!prepareImap(account)) return null
    var total: Long? = null
    var validity: Long? = null
    if (!command("E1", "EXAMINE INBOX") { row ->
            existsPattern.matchEntire(row)?.let {
                if (total != null) return null
                total = it.groupValues[1].toLongOrNull() ?: return null
            }
            validityPattern.matchEntire(row)?.let {
                if (validity != null) return null
                validity = it.groupValues[1].toLongOrNull() ?: return null
            }
            !row.endsWith('}')
        }) return null
    val n = total?.takeIf { it in 0..MAX_UID } ?: return null
    val key = InboxKey(account.id, account.version, validity?.takeIf { it in 1..MAX_UID } ?: return null)
    return key to n
}

internal fun MailExchange.prepareImap(account: MailAccount): Boolean {
    startPage()
    if (account.address.endsWith("@163.com")) {
        var supportsId = false
        if (!command("C1", "CAPABILITY") {
                if (it.startsWith("* CAPABILITY ", true)) supportsId = "ID" in it.uppercase().split(' ')
                !it.endsWith('}')
            }) return false
        if (supportsId && !command("C2", """ID ("name" "Sunaro")""") { !it.endsWith('}') }) return false
    }
    return true
}
