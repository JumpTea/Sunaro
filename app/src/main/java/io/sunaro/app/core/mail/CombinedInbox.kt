// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import kotlinx.coroutines.*
import java.time.DateTimeException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal class AccountHeader(val account: MailAccount, val header: InboxHeader, val number: Int = 0) {
    val sentAt = try {
        ZonedDateTime.parse(header.date.substringBefore(" (").trim(), DateTimeFormatter.RFC_1123_DATE_TIME)
            .toInstant().toEpochMilli()
    } catch (_: DateTimeException) {
        null
    } catch (_: ArithmeticException) {
        null
    }
}

internal enum class MailPeriod(val startAgo: Long, val endAgo: Long) {
    TODAY(0, 0), YESTERDAY(1, 1), WEEK(6, 0)
}

internal class CombinedInbox(
    val rows: List<AccountHeader>,
    val unavailable: List<MailAccount>,
    val next: Map<MailAccount, InboxCursor> = emptyMap(),
    val interrupted: Set<MailAccount> = emptySet(),
    val lastNumber: Int = 0,
    val search: InboxSearch? = null,
    val limited: Set<MailAccount> = emptySet()
) {
    fun within(period: MailPeriod, day: java.time.LocalDate, zone: java.time.ZoneId, query: String): List<AccountHeader> {
        val start = day.minusDays(period.startAgo).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = day.minusDays(period.endAgo).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return matches(query).filter { row -> row.sentAt?.let { it in start until end } == true }
    }

    fun matches(query: String) = rows.filter { it.header.matches(query) }
}

// Validate the whole returned slice, including its tail, before exposing any new row.
private fun InboxPage.validFor(account: MailAccount, cursor: InboxCursor?): Boolean {
    if (expired || check != MailCheck.OK || rows.size > 10) return false
    if (rows.isEmpty()) return cursor == null && next == null
    val key = rows.first().key
    if (rows.any { it.key != key } || next != null && (next.key != key || !next.belongsTo(account))) return false
    val window = InboxCursor(key, rows.map { it.uid } + next?.remaining.orEmpty())
    return window.belongsTo(account) && (cursor == null || cursor == window)
}

// Only on explicit request. Stop on interruption, without automatically retrying a failed page.
internal suspend fun MailAccounts.finishWindow(selected: List<MailAccount>, first: CombinedInbox): CombinedInbox {
    var snapshot = first
    repeat(9) {
        if (snapshot.next.isEmpty()) return snapshot
        snapshot = combined(selected, snapshot)
        if (snapshot.interrupted.isNotEmpty()) return snapshot
    }
    return snapshot
}

/** Each continuation consumes at most one page per unfinished account. */
internal suspend fun MailAccounts.combined(
    selected: List<MailAccount>, previous: CombinedInbox? = null, search: InboxSearch? = previous?.search,
    refresh: Boolean = false
): CombinedInbox = supervisorScope {
    require(selected.size in 1..3 && selected.distinctBy { it.id }.size == selected.size)
    require(previous == null || previous.search === search)
    require(!refresh || previous != null && search == null)
    val targets = selected.filter { refresh || previous == null || it in previous.next }
    val responses = targets.chunked(2).flatMap { pair ->
        pair.map { account ->
            async {
                if (refresh) refresh(account, requireNotNull(previous).rows.filter { it.account == account }
                    .map { it.header }.sortedByDescending { it.uid })
                else if (previous == null && search != null) this@combined.search(account, search)
                else page(account, previous?.next?.get(account))
            }
        }.map { task ->
            try {
                task.await()
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                null
            } catch (_: Exception) {
                InboxPage(MailCheck.NETWORK)
            }
        }
    }
    val active = list()
    val failures = selected.filterTo(mutableSetOf()) { it !in active || (!refresh && it in previous?.unavailable.orEmpty()) }
    val more = mutableMapOf<MailAccount, InboxCursor>()
    val interrupted = mutableSetOf<MailAccount>()
    val limited = previous?.limited.orEmpty().toMutableSet()
    val fresh = mutableListOf<AccountHeader>()
    for ((account, response) in targets.zip(responses)) {
        val cursor = if (refresh) null else previous?.next?.get(account)
        when {
            account !in active || response == null || response.expired -> failures += account
            refresh && response.check == MailCheck.NETWORK -> {
                interrupted += account
                previous?.next?.get(account)?.let { more[account] = it }
            }
            cursor != null && response.check == MailCheck.NETWORK -> {
                interrupted += account
                more[account] = cursor
            }
            !response.validFor(account, cursor) -> failures += account
            else -> {
                if (response.limited) limited += account
                fresh += response.rows.map { AccountHeader(account, it) }
                response.next?.let { more[account] = it }
            }
        }
    }
    // Never reassign a previously shown number on a partial failure or a late-dated message.
    val kept = previous?.rows.orEmpty().filter {
        it.account in selected && it.account !in failures && (!refresh || it.account in interrupted)
    }
    val offset = maxOf(previous?.lastNumber ?: 0, kept.maxOfOrNull { it.number } ?: 0)
    val added = fresh.sortedByDescending { it.sentAt }.mapIndexed { index, row ->
        AccountHeader(row.account, row.header, offset + index + 1)
    }
    CombinedInbox(kept + added, failures.toList(), more, interrupted, offset + added.size,
        search, limited.intersect(selected.toSet()) - failures)
}
