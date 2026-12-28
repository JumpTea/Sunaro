// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.util.Locale

internal class MailArrivals(
    val check: MailCheck, val key: InboxKey? = null, val uids: List<Long> = emptyList(),
    val through: Long = 0L, val more: Boolean = false, val received: Map<Long, Long> = emptyMap()
)

private val searchDate = DateTimeFormatter.ofPattern("dd-MMM-uuuu", Locale.US)
private val internalDate = DateTimeFormatterBuilder().parseCaseInsensitive()
    .appendPattern("d-MMM-uuuu HH:mm:ss xx").toFormatter(Locale.US).withResolverStyle(ResolverStyle.STRICT)
private val arrival = Regex("""\* \d+ FETCH \((?:UID (\d+) )?INTERNALDATE "([^"]{24,26})"(?: UID (\d+))?\)""",
    RegexOption.IGNORE_CASE)

/** Never use UNSEEN or the sender-supplied Date header as a high-water mark. Read the oldest
 * remaining batch first. A truncated search must never jump over a UID that hasn't been checked. */
internal fun MailExchange.readArrivals(account: MailAccount, since: Long, validity: Long, after: Long): MailArrivals {
    val failed = MailArrivals(MailCheck.UNSUPPORTED)
    if (since <= 0 || after !in 0..4294967295L || validity !in 0..4294967295L) return failed
    val (key, count) = examineInbox(account) ?: return failed
    val cursor = if (key.validity == validity) after else 0L
    if (count == 0L || cursor == 4294967295L) return MailArrivals(MailCheck.OK, key, through = cursor)
    // SINCE compares local dates without offsets. Check the exact timestamp before reading a header or body.
    val date = Instant.ofEpochMilli(since).atOffset(ZoneOffset.MIN).toLocalDate().format(searchDate)
    write("Q1 UID SEARCH SINCE $date UID ${cursor + 1}:*")
    val matches = readSearchUids(count, oldestFirst = true) ?: return failed
    if (!line().startsWith("Q1 OK ", true)) return failed
    // IMAP n:* can return the final UID even when n exceeds it.
    val ids = matches.filter { it > cursor }
    if (ids.isEmpty()) return MailArrivals(MailCheck.OK, key, through = cursor)
    val batch = ids.take(10)
    val times = mutableMapOf<Long, Long>()
    if (!command("D1", "UID FETCH ${batch.joinToString(",")} (UID INTERNALDATE)") { row ->
            val match = arrival.matchEntire(row) ?: return@command row.endsWith(" EXISTS", true)
            val (first, raw, last) = match.destructured
            if (first.isEmpty() == last.isEmpty()) return failed
            val uid = (first + last).toLongOrNull() ?: return failed
            val time = runCatching { OffsetDateTime.parse(raw.trimStart(), internalDate).toInstant().toEpochMilli() }
                .getOrNull() ?: return failed
            uid in batch && times.put(uid, time) == null
        } || times.size != batch.size) return failed
    return MailArrivals(MailCheck.OK, key, batch.filter { times.getValue(it) >= since }, batch.last(),
        ids.size > batch.size, times)
}
