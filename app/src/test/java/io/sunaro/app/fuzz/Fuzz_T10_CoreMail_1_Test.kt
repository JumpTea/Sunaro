// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.mail.AccountHeader
import io.sunaro.app.core.mail.CombinedInbox
import io.sunaro.app.core.mail.DataWatchOutputStream
import io.sunaro.app.core.mail.Delivery
import io.sunaro.app.core.mail.DispatchRecord
import io.sunaro.app.core.mail.DraftAttachment
import io.sunaro.app.core.mail.DraftSlot
import io.sunaro.app.core.mail.ForwardDraft
import io.sunaro.app.core.mail.ForwardOrigin
import io.sunaro.app.core.mail.HomeMailRequest
import io.sunaro.app.core.mail.InboxCursor
import io.sunaro.app.core.mail.InboxHeader
import io.sunaro.app.core.mail.InboxKey
import io.sunaro.app.core.mail.InboxPage
import io.sunaro.app.core.mail.InboxSearch
import io.sunaro.app.core.mail.LetterWriting
import io.sunaro.app.core.mail.MailAccount
import io.sunaro.app.core.mail.MailAccounts
import io.sunaro.app.core.mail.MailBody
import io.sunaro.app.core.mail.MailChannel
import io.sunaro.app.core.mail.MailCheck
import io.sunaro.app.core.mail.MailCredential
import io.sunaro.app.core.mail.MailDraft
import io.sunaro.app.core.mail.MailExchange
import io.sunaro.app.core.mail.MailIntake
import io.sunaro.app.core.mail.MailPeriod
import io.sunaro.app.core.mail.MailProvider
import io.sunaro.app.core.mail.MailService
import io.sunaro.app.core.mail.MailVault
import io.sunaro.app.core.mail.RemoteDraft
import io.sunaro.app.core.mail.ReplyOrigin
import io.sunaro.app.core.mail.VaultSnapshot
import io.sunaro.app.core.mail.combined
import io.sunaro.app.core.mail.finishWindow
import io.sunaro.app.core.mail.parseSearchUids
import io.sunaro.app.core.mail.readPage
import io.sunaro.app.core.mail.matches
import io.sunaro.app.core.mail.validMailCode
import io.sunaro.app.core.mail.visibleHeaders
import kotlinx.coroutines.test.runTest
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64
import kotlin.random.Random

private val FUZZ_WEIRD_TOKENS = listOf(
    "", " ", "\t", "\n", "\r\n", "\r", "\u0000", "\u0001\u0007\u001b", "\u007f", "\u0085",
    "\u3000", "\u202E", "\u202A\u200F", "\u2066\u2069", "\uFEFF", "\uFFFD",
    "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
    "../", "..\\", "file:///tmp/x", "/etc/passwd", "./", "/:", "验证码", "密码: x",
    "password: secret", "token=abc", "a@qq.com", "a@163.com", "a..b@qq.com", "a.@qq.com",
    "@qq.com", "a@QQ.com", "a@qq.com.evil", "DATA\r\n", "* SEARCH ", "A1 OK ",
    "E1 OK ", "* 1 EXISTS", "UID 1 FLAGS ()", "主题：", "正文：", "主题:", "正文:",
    "查邮件", "搜索邮件", "/mail", "写邮件", "回复邮件", "今天有什么邮件",
    "昨天收到哪些邮件", "近七天新邮件", "999999999", "9999999999", "NaN", "Infinity",
    "-1", "0", "5", "今天", "昨天", "近七天"
)

private fun Random.weirdString(maxLen: Int): String {
    if (maxLen <= 0) return ""
    val target = nextInt(maxLen + 1)
    if (target == 0) return ""
    val sb = StringBuilder()
    var guard = 0
    while (sb.length < target && guard < target + 8) {
        guard++
        when (nextInt(10)) {
            0 -> sb.append(nextInt(0, 0x20).toChar())
            1 -> sb.append(FUZZ_WEIRD_TOKENS[nextInt(FUZZ_WEIRD_TOKENS.size)])
            2 -> sb.append(nextInt(0x20, 0x7F).toChar())
            3 -> sb.append(nextInt(0x4E00, 0x9FFF).toChar())
            4 -> sb.append(if (nextBoolean()) '\uD83D' else '\uDE00')
            else -> sb.append(FUZZ_WEIRD_TOKENS[nextInt(FUZZ_WEIRD_TOKENS.size)])
        }
    }
    return if (sb.length > target) sb.substring(0, target) else sb.toString()
}

private fun jsonString(value: String): String = buildString {
    append('"')
    for (ch in value) {
        when (ch) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            else -> {
                val code = ch.code
                if (code < 0x20 || code in 0x7F..0x9F || code in 0xD800..0xDFFF) {
                    append("\\u").append(code.toString(16).padStart(4, '0'))
                } else append(ch)
            }
        }
    }
    append('"')
}

private fun mkAccount(
    id: String,
    address: String = "user@qq.com",
    version: String = "v1",
    incoming: MailCheck = MailCheck.OK,
    outgoing: MailCheck = MailCheck.OK,
    paused: Boolean = false
) = MailAccount(id, address, incoming, outgoing, 0L, paused = paused, version = version)

private fun randomEmail(r: Random): String {
    val locals = listOf("a", "user", "first.last", "a_b-c", "x+1", "name123")
    val domains = listOf("qq.com", "163.com", "example.org", "sub.example.com", "a-b.co")
    val local = locals[r.nextInt(locals.size)] + r.nextInt(0, 1000)
    val domain = domains[r.nextInt(domains.size)]
    return "$local@$domain"
}

private class T10FakeVault(private val snapshot: VaultSnapshot) : MailVault {
    override fun load(): VaultSnapshot = snapshot
    override fun write(id: String, value: MailCredential?): Boolean = true
}

private data class T10PagePlan(
    val key: InboxKey,
    val ids: List<Long>,
    val pageSize: Int,
    val mode: Int,
    val mutationSeed: Int
)

private fun safeHeaderDate(uid: Long): String {
    val dates = listOf(
        "Mon, 1 Jan 2024 00:00:00 +0000",
        "1 Jan 2024 00:00:00 +0000",
        "Tue, 02 Feb 2021 12:34:56 +0800 (CST)",
        "bad-date",
        ""
    )
    return dates[(uid and 0x7fffffffL).toInt() % dates.size]
}

private fun buildValidResponse(plan: T10PagePlan, cursor: InboxCursor?): InboxPage {
    val ids = cursor?.remaining ?: plan.ids
    if (ids.isEmpty()) return InboxPage(MailCheck.OK, emptyList(), null, false, false, plan.key)
    val take = minOf(plan.pageSize, ids.size, 10)
    val rows = ids.take(take).map { uid ->
        InboxHeader(plan.key, uid, "subject-$uid", "from-$uid@example.com", safeHeaderDate(uid))
    }
    val tail = ids.drop(take)
    val next = if (tail.isNotEmpty()) InboxCursor(plan.key, tail) else null
    return InboxPage(MailCheck.OK, rows, next)
}

private fun buildMutatedResponse(plan: T10PagePlan, base: InboxPage, cursor: InboxCursor?): InboxPage {
    val r = Random(plan.mutationSeed xor (cursor?.remaining?.size ?: 0))
    val rows = base.rows
    return when (r.nextInt(6)) {
        0 -> {
            val wrongKey = InboxKey(plan.key.accountId, plan.key.version, 0)
            val changed = if (rows.isEmpty()) listOf(InboxHeader(wrongKey, 1, "s", "f", "bad")) else
                rows.mapIndexed { i, h -> if (i == 0) InboxHeader(wrongKey, h.uid, h.subject, h.from, h.date) else h }
            InboxPage(MailCheck.OK, changed, base.next)
        }
        1 -> {
            val extra = InboxHeader(plan.key, 1L, "dup", "f", "bad")
            InboxPage(MailCheck.OK, rows + extra, base.next)
        }
        2 -> InboxPage(MailCheck.OK, rows, InboxCursor(InboxKey(plan.key.accountId, plan.key.version, 0), listOf(1L)))
        3 -> {
            val badNext = base.next?.let { InboxCursor(it.key, it.remaining + listOf(0L)) }
            InboxPage(MailCheck.OK, rows, badNext)
        }
        4 -> {
            val reversed = rows.reversed().map { InboxHeader(it.key, it.uid, it.subject, it.from, it.date) }
            InboxPage(MailCheck.OK, reversed, base.next)
        }
        else -> InboxPage(MailCheck.REJECTED, rows, base.next)
    }
}

private class T10ScriptedProvider(private val plans: Map<String, T10PagePlan>) : MailProvider {
    private fun respond(plan: T10PagePlan, cursor: InboxCursor?): InboxPage {
        if (plan.mode == 5) throw IllegalStateException("provider boom")
        val base = buildValidResponse(plan, cursor)
        return when (plan.mode) {
            1 -> InboxPage(MailCheck.NETWORK)
            2 -> InboxPage(MailCheck.REJECTED, base.rows, base.next)
            3 -> InboxPage(MailCheck.OK, base.rows, base.next, expired = true)
            4 -> buildMutatedResponse(plan, base, cursor)
            else -> base
        }
    }

    override suspend fun check(channel: MailChannel, address: String, code: String): MailCheck = MailCheck.OK
    override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?): InboxPage =
        plans[account.id]?.let { respond(it, cursor) } ?: InboxPage(MailCheck.UNSUPPORTED)

    override suspend fun search(account: MailAccount, code: String, query: InboxSearch): InboxPage =
        plans[account.id]?.let { respond(it, null) } ?: InboxPage(MailCheck.UNSUPPORTED)

    override suspend fun refresh(account: MailAccount, code: String, cached: List<InboxHeader>): InboxPage =
        plans[account.id]?.let { respond(it, null) } ?: InboxPage(MailCheck.UNSUPPORTED)
}

private fun checkCombinedInvariants(
    findings: MutableList<String>,
    label: String,
    result: CombinedInbox,
    selected: List<MailAccount>,
    previous: CombinedInbox?,
    refresh: Boolean,
    expectedSearch: InboxSearch?
) {
    fun add(message: String) {
        if (findings.size < 12) findings += "$label: $message"
    }
    if (result.rows.any { it.account !in selected }) add("row account not selected")
    if (result.unavailable.any { it !in selected }) add("unavailable account not selected")
    if (result.rows.any { it.account in result.unavailable }) add("row present for unavailable account")
    if (result.rows.any { !it.header.key.belongsTo(it.account) || it.header.uid !in 1..4294967295L })
        add("row key/uid invalid")
    val numbers = result.rows.map { it.number }
    if (numbers.any { it <= 0 }) add("non-positive row number")
    if (numbers.distinct().size != numbers.size) add("duplicate row numbers")
    if (result.lastNumber < (numbers.maxOrNull() ?: 0)) add("lastNumber below max row number")
    if (result.next.any { (account, cursor) -> !cursor.belongsTo(account) }) add("invalid next cursor")
    if (result.next.keys.any { it !in selected || it in result.unavailable }) add("next for ineligible account")
    if (result.limited.any { it !in selected || it in result.unavailable }) add("limited for ineligible account")
    if (result.interrupted.any { it !in selected || it in result.unavailable }) add("interrupted for ineligible account")
    if (result.search !== expectedSearch) add("search identity changed")
    if (result.rows.any { it.number > result.lastNumber }) add("row number above lastNumber")
    if (!refresh && previous != null) {
        for (old in previous.rows) {
            if (old.account in selected && old.account !in result.unavailable) {
                if (result.rows.none { it === old }) add("previously shown row was dropped or replaced")
            }
        }
        val freshRows = result.rows.filter { row -> previous.rows.none { it === row } }
        if (freshRows.any { it.number <= previous.lastNumber })
            add("fresh row reused an old number")
    }
    if (refresh && previous != null && result.interrupted.isNotEmpty()) {
        for (old in previous.rows) {
            if (old.account in result.interrupted) {
                val kept = result.rows.firstOrNull { it.account == old.account && it.header === old.header }
                if (kept != null && kept.number != old.number)
                    add("partial refresh reassigned number ${old.number}->${kept.number}")
            }
        }
    }
}

private fun parseUidsFrom(total: Long, bytes: ByteArray): List<Long>? {
    var at = 0
    return parseSearchUids(total) { if (at < bytes.size) bytes[at++].toInt() and 0xFF else -1 }
}

private fun dateTriggerCrash(account: MailAccount, key: InboxKey, date: String): String? {
    return try {
        val header = InboxHeader(key, 1L, "s", "f", date)
        AccountHeader(account, header)
        null
    } catch (e: Exception) {
        "${e::class.qualifiedName}: ${e.message}"
    }
}

class Fuzz_T10_CoreMail_1_Test {

    @Test
    fun fuzzCombinedInboxDatesAndPeriodFiltering() {
        val rnd = Random(0xC0FFEE1)
        val account = mkAccount("a1", version = "v1")
        val key = InboxKey("a1", "v1", 7L)
        val findings = mutableListOf<String>()

        val extremeDates = listOf(
            "1 Jan 999999999 00:00:00 +0000",
            "31 Dec 999999999 23:59:59 +0000",
            "1 Jan 292278994 00:00:00 +0000"
        )
        for (d in extremeDates) {
            dateTriggerCrash(account, key, d)?.let { findings += "extreme date [$d] -> $it" }
        }

        val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        val years = listOf("1970", "2024", "9999", "10000", "99999999", "999999999", "9999999999", "-1", "0")
        val dateCorpus = listOf(
            "1 Jan 2024 00:00:00 +0000",
            "Mon, 1 Jan 2024 00:00:00 +0000",
            "Tue, 02 Feb 2021 12:34:56 +0800 (CST)",
            "Thu, 01 Jan 1970 00:00:00 +0000",
            "1 Jan 1970 00:00:00 -1200",
            "31 Dec 2024 23:59:59 +1400",
            "30 Feb 2024 00:00:00 +0000",
            "Mon, 1 Jan 2024 00:00:00 +0000 (comment (nested))",
            "  ",
            ""
        )

        fun makeDate(): String = when (rnd.nextInt(5)) {
            0 -> dateCorpus[rnd.nextInt(dateCorpus.size)]
            1 -> {
                val day = rnd.nextInt(1, 32)
                val month = months[rnd.nextInt(months.size)]
                val year = years[rnd.nextInt(years.size)]
                "$day $month $year 00:00:00 +0000"
            }
            2 -> dateCorpus[rnd.nextInt(dateCorpus.size)] + " (" + rnd.weirdString(20) + ")"
            3 -> rnd.weirdString(100)
            else -> "${rnd.nextInt(-10, 40)} ${months[rnd.nextInt(months.size)]} ${years[rnd.nextInt(years.size)]} 99:99:99 +9999"
        }

        repeat(300) { round ->
            val date = makeDate()
            dateTriggerCrash(account, key, date)?.let { msg ->
                if (findings.size < 10) findings += "round=$round date=[${date.take(80)}] -> $msg"
            }

            val rowCount = rnd.nextInt(0, 8)
            val rows = (0 until rowCount).map { i ->
                val d = if (rnd.nextInt(4) == 0) makeDate() else dateCorpus[rnd.nextInt(dateCorpus.size)]
                val header = InboxHeader(
                    key, rnd.nextLong(1L, 4294967296L), rnd.weirdString(40), rnd.weirdString(40), d
                )
                AccountHeader(account, header, i)
            }
            val inbox = CombinedInbox(rows, emptyList())
            val query = rnd.weirdString(30)
            try {
                val matched = inbox.matches(query)
                if (matched.any { !it.header.matches(query) }) findings += "round=$round match invariant broken"
                val period = MailPeriod.values()[rnd.nextInt(MailPeriod.values().size)]
                val day = LocalDate.of(2024, rnd.nextInt(1, 13), rnd.nextInt(1, 29))
                val zone = if (rnd.nextBoolean()) ZoneId.of("UTC") else ZoneId.of("Asia/Shanghai")
                val got = inbox.within(period, day, zone, query)
                val start = day.minusDays(period.startAgo).atStartOfDay(zone).toInstant().toEpochMilli()
                val end = day.minusDays(period.endAgo).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val expected = matched.filter { row -> row.sentAt?.let { it in start until end } == true }
                if (got.size != expected.size || got.any { it !in expected })
                    findings += "round=$round within filter mismatch"
            } catch (e: Exception) {
                if (findings.size < 10) findings += "round=$round combined filter threw ${e::class.qualifiedName}: ${e.message}"
            }
        }

        if (findings.isNotEmpty()) fail(findings.joinToString("\n"))
    }

    @Test
    fun fuzzCombinedInboxPagingStateMachine() = runTest {
        val rnd = Random(0xBEEF001)
        val findings = mutableListOf<String>()
        val accounts = (0 until 3).map { i -> mkAccount("acct-$i", version = "ver-$i") }

        fun randomIds(): List<Long> {
            val count = if (rnd.nextInt(10) == 0) rnd.nextInt(0, 101) else rnd.nextInt(0, 15)
            val set = mutableSetOf<Long>()
            while (set.size < count) set += rnd.nextLong(1L, 4294967296L)
            return set.sortedDescending()
        }

        fun mode(): Int = when {
            rnd.nextInt(25) == 0 -> 5
            else -> when (rnd.nextInt(10)) {
                0 -> 1
                1 -> 2
                2 -> 3
                3, 4 -> 4
                else -> 0
            }
        }

        repeat(200) { round ->
            val selected = accounts.shuffled(rnd).take(rnd.nextInt(1, 4))
            val plans = accounts.associate { acc ->
                acc.id to T10PagePlan(
                    InboxKey(acc.id, acc.version, rnd.nextLong(1L, 4294967296L)),
                    randomIds(), rnd.nextInt(1, 11), mode(), rnd.nextInt()
                )
            }
            val vaultAccounts = accounts.filter { rnd.nextInt(5) != 0 }
            val provider = T10ScriptedProvider(plans)
            val store = MailAccounts(
                T10FakeVault(VaultSnapshot(vaultAccounts.map { MailCredential(it, "Abcd1234") })),
                provider
            )
            val search = if (rnd.nextInt(4) == 0) InboxSearch.create("term-${rnd.nextInt(100)}") else null
            try {
                val first = store.combined(selected, search = search)
                checkCombinedInvariants(findings, "round=$round initial", first, selected, null, false, search)
                var previous = first
                if (rnd.nextInt(2) == 0 && previous.next.isNotEmpty()) {
                    val refresh = rnd.nextInt(4) == 0 && previous.search == null
                    val expectedSearch = if (refresh) null else previous.search
                    val next = if (refresh) store.combined(selected, previous, search = null, refresh = true)
                    else store.combined(selected, previous)
                    checkCombinedInvariants(
                        findings, "round=$round " + (if (refresh) "refresh" else "continue"),
                        next, selected, previous, refresh, expectedSearch
                    )
                    previous = next
                    if (rnd.nextInt(15) == 0 && previous.next.isNotEmpty()) {
                        val finished = store.finishWindow(selected, previous)
                        checkCombinedInvariants(
                            findings, "round=$round finishWindow", finished, selected,
                            previous, false, previous.search
                        )
                    }
                }
            } catch (e: Exception) {
                if (findings.size < 12) findings += "round=$round threw ${e::class.qualifiedName}: ${e.message}"
            }
        }

        if (findings.isNotEmpty()) fail(findings.joinToString("\n"))
    }

    @Test
    fun fuzzDirectMailValidationAndWatchStream() {
        val rnd = Random(0xD1EC7)
        val findings = mutableListOf<String>()
        val emailChars = "abcdefghijklmnopqrstuvwxyz0123456789._-@+ABCDEFGHIJKLMNOPQRSTUVWXYZ \t\n\r\u0000\u202E😀".toList()

        repeat(300) { round ->
            val email = buildString {
                val len = rnd.nextInt(0, 90)
                repeat(len) { append(emailChars[rnd.nextInt(emailChars.size)]) }
                if (rnd.nextInt(3) == 0) append(rnd.weirdString(10))
            }
            try {
                val resolved = MailService.resolve(email)
                if (resolved != null) {
                    if (!email.matches(Regex("[a-z0-9][a-z0-9._-]{0,63}@(qq|163)\\.com")))
                        findings += "round=$round resolve accepted non-matching [$email]"
                    if (".." in email || ".@" in email)
                        findings += "round=$round resolve accepted dot pattern [$email]"
                    if (!email.endsWith("@${resolved.domain}"))
                        findings += "round=$round resolve domain mismatch [$email]"
                }
            } catch (e: Exception) {
                if (findings.size < 10) findings += "round=$round resolve threw $e for [$email]"
            }

            val code = buildString {
                val len = listOf(7, 8, 16, 128, 129, rnd.nextInt(0, 140))[rnd.nextInt(6)]
                val pool = "0123456789abcXYZ!~\"\\:@ \t\n\u0000验证"
                repeat(len) { append(pool[rnd.nextInt(pool.length)]) }
            }
            try {
                val ok = validMailCode(code)
                val expected = code.length in 8..128 && code.all { it in '!'..'~' } && code.any { it !in '0'..'9' }
                if (ok != expected) findings += "round=$round validMailCode mismatch len=${code.length}"
            } catch (e: Exception) {
                if (findings.size < 10) findings += "round=$round validMailCode threw $e"
            }

            val bytes = ByteArray(rnd.nextInt(0, 64)) { rnd.nextInt(0, 256).toByte() }
            val limit = when (rnd.nextInt(5)) {
                0 -> 0
                1 -> 1
                2 -> -rnd.nextInt(1, 10)
                3 -> 4096
                else -> rnd.nextInt(1, 30)
            }
            try {
                val line = MailExchange(ByteArrayInputStream(bytes), ByteArrayOutputStream()).line(limit)
                if (line.length > limit || line.any { it == '\r' || it == '\n' || it == '\u0000' })
                    findings += "round=$round line invariant broken limit=$limit"
            } catch (_: IOException) {
            } catch (e: Exception) {
                if (findings.size < 10) findings += "round=$round line threw unchecked $e limit=$limit"
            }

            val literalSize = when (rnd.nextInt(8)) {
                0 -> -1
                1 -> 0
                2 -> 65537
                3 -> 65538
                4 -> Int.MIN_VALUE
                5 -> Int.MAX_VALUE
                6 -> bytes.size
                else -> rnd.nextInt(0, 40000)
            }
            try {
                val out = MailExchange(ByteArrayInputStream(bytes), ByteArrayOutputStream()).literal(literalSize)
                if (out.size != literalSize || literalSize !in 0..65537)
                    findings += "round=$round literal invalid result size=$literalSize"
            } catch (_: IOException) {
            } catch (e: Exception) {
                if (findings.size < 10) findings += "round=$round literal threw unchecked $e size=$literalSize"
            }

            val statusBody = buildString {
                when (rnd.nextInt(4)) {
                    0 -> append("* STATUS INBOX (MESSAGES ${rnd.nextLong(0, 5_000_000_000L)} UNSEEN ${rnd.nextInt(0, 10)} UIDVALIDITY ${rnd.nextInt(0, 5)} UIDNEXT ${rnd.nextInt(0, 5)})")
                    1 -> append(rnd.weirdString(80))
                    2 -> append("* STATUS \"INBOX\" (MESSAGES 1 UNSEEN 0 UIDVALIDITY 1 UIDNEXT 2)")
                    else -> append("* STATUS INBOX (MESSAGES ${rnd.nextInt(0, 10)} MESSAGES ${rnd.nextInt(0, 10)} UNSEEN 0 UIDVALIDITY 1 UIDNEXT 2)")
                }
            }
            val statusScript = (statusBody + "\r\nA2 OK done\r\n").toByteArray(Charsets.ISO_8859_1)
            try {
                val result = MailExchange(ByteArrayInputStream(statusScript), ByteArrayOutputStream()).status()
                if (result.check == MailCheck.OK) {
                    val c = result.count
                    if (c == null || c.total !in 0..4294967295L || c.unread !in 0..4294967295L ||
                        c.unread > c.total || c.uidValidity !in 1..4294967295L || c.uidNext !in 1..4294967295L
                    ) findings += "round=$round status OK with invalid count $c"
                }
            } catch (_: IOException) {
            } catch (e: Exception) {
                if (findings.size < 10) findings += "round=$round status threw unchecked $e"
            }
        }

        // DataWatchOutputStream must notice DATA\r\n across arbitrary write chunk boundaries.
        val splitExamples = listOf(
            listOf("DA".toByteArray(), "TA\r\n".toByteArray()),
            listOf("D".toByteArray(), "ATA\r".toByteArray(), "\n".toByteArray()),
            listOf("DATA".toByteArray(), "\r\n".toByteArray())
        )
        for ((index, chunks) in splitExamples.withIndex()) {
            var triggered = false
            val watched = DataWatchOutputStream(ByteArrayOutputStream()) { triggered = true }
            for (chunk in chunks) watched.write(chunk)
            if (!triggered) findings += "DataWatchOutputStream split chunk case#$index missed DATA\\r\\n: " +
                chunks.joinToString(" | ") { String(it, Charsets.ISO_8859_1).replace("\r", "\\r").replace("\n", "\\n") }
        }
        repeat(200) { round ->
            var triggered = false
            var atCallback = -1
            var written = 0
            val sink = object : OutputStream() {
                override fun write(b: Int) { written++ }
                override fun write(b: ByteArray, off: Int, len: Int) { written += len }
            }
            val watched = DataWatchOutputStream(sink) { triggered = true; atCallback = written }
            val all = ByteArrayOutputStream()
            val mode = rnd.nextInt(3)
            val data = when (rnd.nextInt(4)) {
                0 -> "DATA\r\n".toByteArray()
                1 -> "HELO x\r\nDATA\r\nQUIT\r\n".toByteArray()
                2 -> "MAIL FROM:<a@b.c>\r\n".toByteArray()
                else -> rnd.weirdString(20).toByteArray()
            }
            all.write(data)
            when (mode) {
                0 -> watched.write(data)
                1 -> {
                    if (data.isNotEmpty()) {
                        val cut = rnd.nextInt(1, data.size + 1)
                        watched.write(data, 0, cut)
                        watched.write(data, cut, data.size - cut)
                    }
                }
                else -> for (b in data) watched.write(b.toInt() and 0xFF)
            }
            val expected = String(all.toByteArray(), Charsets.ISO_8859_1).contains("DATA\r\n")
            if (expected != triggered && findings.size < 10) {
                findings += "round=$round DataWatch mode=$mode expected=$expected triggered=$triggered"
            }
            if (triggered && mode == 0 && atCallback != 0 && findings.size < 10) {
                findings += "round=$round DataWatch callback fired after bytes reached delegate at=$atCallback"
            }
        }

        if (findings.isNotEmpty()) fail(findings.joinToString("\n"))
    }

    @Test
    fun fuzzInboxPageWireParsingAndSearchUids() {
        val rnd = Random(0x1B0F1)
        val findings = mutableListOf<String>()
        val fields = "SUBJECT FROM DATE MESSAGE-ID REFERENCES IN-REPLY-TO REPLY-TO AUTO-SUBMITTED PRECEDENCE LIST-ID LIST-UNSUBSCRIBE RETURN-PATH X-AUTO-RESPONSE-SUPPRESS"
        val query = "BODY[HEADER.FIELDS ($fields)]"

        repeat(200) { round ->
            val uid = rnd.nextLong(1L, 4294967296L)
            val validity = rnd.nextLong(1L, 4294967296L)
            val variant = (round + rnd.nextInt(4)) % 4
            val flags = when (rnd.nextInt(4)) {
                0 -> ""
                1 -> "\\Answered"
                2 -> "\\Seen"
                else -> "\\Seen \\Answered"
            }
            val uidAttr = "UID $uid"
            val flagsAttr = "FLAGS ($flags)"
            val before: String
            val after: String
            when (variant) {
                0 -> { before = "$uidAttr $flagsAttr "; after = ")" }
                1 -> { before = ""; after = " $uidAttr $flagsAttr)" }
                2 -> { before = "$uidAttr "; after = " $flagsAttr)" }
                else -> { before = "$flagsAttr "; after = " $uidAttr)" }
            }
            val headerText = "Subject: subj-$round\r\nFrom: a@example.com\r\nDate: Mon, 1 Jan 2024 00:00:00 +0000\r\n\r\n"
            val headerBytes = headerText.toByteArray(Charsets.UTF_8)
            val script = StringBuilder()
                .append("* 1 EXISTS\r\n* OK [UIDVALIDITY $validity] ok\r\nE1 OK EXAMINE done\r\n")
                .append("* 1 FETCH (UID $uid)\r\nF1 OK FETCH done\r\n")
                .append("* 1 FETCH (${before}${query} {${headerBytes.size}}\r\n")
                .toString().toByteArray(Charsets.UTF_8) +
                headerBytes +
                (after + "\r\nH1 OK FETCH done\r\n").toByteArray(Charsets.UTF_8)
            val account = mkAccount("acct", version = "ver")
            val expectedAnswered = flags.split(' ').any { it.equals("\\Answered", true) }
            try {
                val page = MailExchange(ByteArrayInputStream(script), ByteArrayOutputStream()).readPage(account, null)
                if (page.check != MailCheck.OK || page.rows.size != 1 || page.rows[0].uid != uid ||
                    page.rows[0].answeredFlag != expectedAnswered
                ) {
                    if (findings.size < 12) {
                        findings += "round=$round header parse variant=$variant check=${page.check} " +
                            "rows=${page.rows.size} uid=${page.rows.firstOrNull()?.uid} answered=${page.rows.firstOrNull()?.answeredFlag}"
                    }
                }
            } catch (e: Exception) {
                if (findings.size < 12) findings += "round=$round readPage threw ${e::class.qualifiedName}: ${e.message}"
            }
        }

        repeat(200) { round ->
            val total = when (rnd.nextInt(8)) {
                0 -> -rnd.nextLong(0, 1000)
                1 -> 0L
                2 -> Long.MIN_VALUE
                3 -> Long.MAX_VALUE
                4 -> 65536L
                5 -> rnd.nextLong(1, 200)
                6 -> rnd.nextLong(0, 10)
                else -> rnd.nextLong(0, 100000)
            }
            val bytes = if (rnd.nextBoolean()) {
                val count = rnd.nextInt(0, 130)
                val ids = mutableSetOf<Long>()
                while (ids.size < count) ids += rnd.nextLong(1L, 4294967296L)
                val shuffled = ids.toList().shuffled(rnd)
                val head = if (rnd.nextInt(5) == 0) "* search" else "* SEARCH"
                (head + if (shuffled.isEmpty()) "" else " " + shuffled.joinToString(" ") + "\r\n").toByteArray(Charsets.ISO_8859_1)
            } else {
                ByteArray(rnd.nextInt(0, 120)) { rnd.nextInt(0, 256).toByte() }
            }
            val result = try {
                parseUidsFrom(total, bytes)
            } catch (e: Throwable) {
                if (findings.size < 12) findings += "round=$round parseSearchUids threw ${e::class.qualifiedName}: ${e.message}"
                null
            }
            if (result != null) {
                if (total <= 0) findings += "round=$round parse returned uids for total=$total"
                if (result.size > 101) findings += "round=$round parse returned >101 uids"
                if (result.size > minOf(total, 65536L)) findings += "round=$round parse exceeded total bound"
                if (result.any { it !in 1..4294967295L }) findings += "round=$round parse returned out-of-range uid"
                if (result.zipWithNext().any { (a, b) -> a <= b }) findings += "round=$round parse not strictly descending"
                if (result.distinct().size != result.size) findings += "round=$round parse returned duplicate uid"
            }
        }

        // sanity-check valid parseSearchUids output
        repeat(100) { round ->
            val count = rnd.nextInt(1, 130)
            val ids = mutableSetOf<Long>()
            while (ids.size < count) ids += rnd.nextLong(1L, 4294967296L)
            val ordered = ids.toList().shuffled(rnd)
            val total = count.toLong() + rnd.nextInt(0, 200)
            val bytes = ("* SEARCH " + ordered.joinToString(" ") + "\r\n").toByteArray(Charsets.ISO_8859_1)
            val result = parseUidsFrom(total, bytes)
            val expected = ids.toList().sortedDescending().take(101)
            if (result != expected) {
                if (findings.size < 12) findings += "round=$round valid parse mismatch count=$count total=$total"
            }
        }

        repeat(200) { round ->
            val validity = rnd.nextLong()
            val key = InboxKey(rnd.weirdString(10), rnd.weirdString(10), validity, rnd.weirdString(6))
            val account = mkAccount(rnd.weirdString(10), version = rnd.weirdString(10))
            val cursor = InboxCursor(key, List(rnd.nextInt(0, 105)) { rnd.nextLong() })
            val belongsKey = try { key.belongsTo(account) } catch (e: Exception) {
                findings += "round=$round InboxKey.belongsTo threw $e"; false
            }
            if (belongsKey && (validity !in 1..4294967295L || key != InboxKey(account.id, account.version, validity)))
                findings += "round=$round InboxKey.belongsTo invariant broken"
            val belongsCursor = try { cursor.belongsTo(account) } catch (e: Exception) {
                findings += "round=$round InboxCursor.belongsTo threw $e"; false
            }
            if (belongsCursor) {
                val r = cursor.remaining
                if (r.size !in 1..100 || r.any { it !in 1..4294967295L } ||
                    r.zipWithNext().any { (a, b) -> a <= b } || !key.belongsTo(account)
                ) findings += "round=$round InboxCursor.belongsTo invariant broken"
            }
            val pages = List(rnd.nextInt(0, 5)) {
                val pKey = if (rnd.nextInt(3) == 0) InboxKey(account.id, account.version, rnd.nextLong(1, 4294967296L)) else key
                val pRows = List(rnd.nextInt(0, 4)) {
                    InboxHeader(pKey, rnd.nextLong(1, 4294967296L), rnd.weirdString(20), rnd.weirdString(20), "x")
                }
                InboxPage(
                    MailCheck.values()[rnd.nextInt(MailCheck.values().size)], pRows,
                    expired = rnd.nextInt(8) == 0
                )
            }
            val q = rnd.weirdString(20)
            try {
                val visible = pages.visibleHeaders(rnd.nextInt(-2, 8), q)
                if (visible.zipWithNext().any { (a, b) -> a.index >= b.index })
                    findings += "round=$round visibleHeaders positions not increasing"
            } catch (e: Exception) {
                findings += "round=$round visibleHeaders threw $e"
            }
        }

        if (findings.isNotEmpty()) fail(findings.joinToString("\n"))
    }

    @Test
    fun fuzzDraftAttachmentAndRoundTrip() {
        val rnd = Random(0xA770C4)
        val findings = mutableListOf<String>()
        val namePool = listOf(
            "note.txt", "data.csv", "报告.txt", "A.B.TXT", "a b.txt", "a (1).txt",
            "../../evil.txt", "..\\evil.txt", "/etc/passwd.txt", "a/b.txt", "a\\b.txt", "a:b.txt",
            ".txt", ".hidden.txt", "a\u0000.txt", "a\nb.txt", "a\u202Etxt.txt", "a😀.txt",
            "\uD83D.txt", "a.txt ", " a.txt", "a..txt", "验证码.txt", "password x.txt",
            "CON.txt", "a.csv.exe", "a.txt.pdf", "a" + "b".repeat(70) + ".txt", "a.txt",
            "x.csv", "x.CSV", "x.TxT", "x.txt\u0000", "x.txt\n", "x.txt\uFEFF"
        )
        val textPool = listOf(
            "hello", "", " ", "line1\r\nline2", "line1\nline2", "line1\rline2",
            "\uFEFFhello", "\uFEFF\uFEFFhello", "\uFEFF", "a\u202Etxt", "验证码 1234",
            "password: secret", "a".repeat(8192), "a".repeat(8193), "你".repeat(3000),
            "😀".repeat(4096), "\uD83D", "abc\uFFFD", "abc\tdef", "a\u0000b", "../etc/passwd",
            "a\r\nb\rc", "a\u0085b", "a\u2066b"
        )

        repeat(300) { round ->
            val name = if (rnd.nextInt(3) == 0) rnd.weirdString(50) + (if (rnd.nextBoolean()) ".txt" else "")
            else namePool[rnd.nextInt(namePool.size)]
            val text = if (rnd.nextInt(3) == 0) rnd.weirdString(rnd.nextInt(0, 80))
            else textPool[rnd.nextInt(textPool.size)]
            val attachment = try {
                DraftAttachment(name, text)
            } catch (_: IllegalArgumentException) {
                null
            } catch (e: Exception) {
                if (findings.size < 10) findings += "round=$round DraftAttachment threw unchecked $e name=[${name.take(40)}]"
                null
            } catch (t: Throwable) {
                if (findings.size < 10) findings += "round=$round DraftAttachment threw ${t::class.simpleName}"
                null
            }
            if (attachment != null) {
                if (attachment.name != name || attachment.text != text) findings += "round=$round attachment changed input"
                if (attachment.name.length !in 5..64 || attachment.name.startsWith("."))
                    findings += "round=$round accepted bad name length/prefix"
                if (attachment.name.any { it == '/' || it == '\\' || it == ':' || it.isISOControl() })
                    findings += "round=$round accepted unsafe name char"
                if (attachment.size > DraftAttachment.LIMIT || attachment.text.length > DraftAttachment.LIMIT)
                    findings += "round=$round accepted oversized attachment"
                val content = attachment.text.removePrefix("\uFEFF")
                if ('\r' in content.replace("\r\n", "") && findings.size < 10)
                    findings += "round=$round accepted lone CR in attachment"
                try {
                    val part = attachment.mimePart()
                    val split = part.indexOf("\r\n\r\n")
                    if (split < 0) findings += "round=$round mimePart missing header separator"
                    else {
                        val body = part.substring(split + 4)
                        val decoded = try { Base64.getMimeDecoder().decode(body) } catch (e: Exception) { null }
                        if (decoded == null || !decoded.contentEquals(attachment.text.toByteArray()))
                            findings += "round=$round mimePart base64 roundtrip failed"
                    }
                    val marker = "filename*=UTF-8''"
                    val fi = part.indexOf(marker)
                    val end = if (fi >= 0) part.indexOf("\r\n", fi) else -1
                    if (fi < 0 || end < 0) findings += "round=$round mimePart missing filename*"
                    else {
                        val seg = part.substring(fi + marker.length, end)
                        val pct = Regex("%([0-9A-F]{2})").findAll(seg).toList()
                        val bytes = ByteArray(pct.size) { pct[it].groupValues[1].toInt(16).toByte() }
                        if (pct.size * 3 != seg.length || !bytes.contentEquals(attachment.name.toByteArray()))
                            findings += "round=$round mimePart filename percent encoding mismatch"
                    }
                    if ('\u0000' in part) findings += "round=$round mimePart contains NUL"
                } catch (e: Exception) {
                    if (findings.size < 10) findings += "round=$round mimePart threw $e"
                }
            }

            if (round % 3 == 0) {
                val readBytes = ByteArray(rnd.nextInt(0, 9000)) { rnd.nextInt(0, 256).toByte() }
                val readName = namePool[rnd.nextInt(namePool.size)]
                try {
                    val readBack = DraftAttachment.read(readName, ByteArrayInputStream(readBytes))
                    if (readBack.text != String(readBytes, Charsets.UTF_8))
                        findings += "round=$round DraftAttachment.read text mismatch"
                } catch (_: IllegalArgumentException) {
                } catch (e: Exception) {
                    val simple = e::class.simpleName ?: ""
                    if (!simple.contains("CharacterCoding") && findings.size < 10)
                        findings += "round=$round DraftAttachment.read threw unexpected $e"
                } catch (t: Throwable) {
                    if (findings.size < 10) findings += "round=$round DraftAttachment.read threw ${t::class.simpleName}"
                }
            }

            if (round % 2 == 0) {
                val to = randomEmail(rnd)
                val subject = listOf("Hello", "你好", "Re: test", "😀 hi", "Fwd: x", "a b c")[rnd.nextInt(6)] + "-" + rnd.nextInt(1000)
                val body = listOf("Body", "你好，世界", "line1\nline2", "line1\r\nline2", "😀 done")[rnd.nextInt(5)] + "-" + rnd.nextInt(1000)
                val draft = MailDraft(to, subject, body)
                val raw = DraftSlot.encode(draft)
                val slot = DraftSlot.read(raw)
                if (slot.raw != raw || slot.damaged || slot.draft != draft)
                    findings += "round=$round DraftSlot roundtrip failed"
                if (slot.dispatch != null || slot.reply != null || slot.forward != null || slot.remote != null)
                    findings += "round=$round DraftSlot roundtrip invented metadata"
                if (!slot.canSubmit || !slot.canUpload)
                    findings += "round=$round plain draft capabilities wrong"
            }
        }

        if (findings.isNotEmpty()) fail(findings.joinToString("\n"))
    }

    @Test
    fun fuzzDraftSlotDamagedMetadataInvariants() {
        val rnd = Random(0xDA0C5)
        val findings = mutableListOf<String>()
        fun add(msg: String) { if (findings.size < 12) findings += msg }

        fun check(label: String, raw: String) {
            val slot = try {
                DraftSlot.read(raw)
            } catch (t: Throwable) {
                add("$label: DraftSlot.read threw ${t::class.qualifiedName}: ${t.message}")
                return
            }
            if (slot.raw != raw) add("$label: raw not preserved")
            if (slot.damaged) {
                if (slot.dispatch != null || slot.remote != null || slot.reply != null || slot.forward != null) {
                    add("$label: damaged slot retained metadata dispatch=${slot.dispatch?.result} remote=${slot.remote}")
                }
            }
            if (!slot.damaged && slot.draft == null) add("$label: neither damaged nor draft")
            if (slot.damaged && (slot.canUpload || slot.canSubmit)) add("$label: damaged slot exposes capability")
            val draft = slot.draft
            if (draft != null) {
                if (slot.damaged) add("$label: non-null draft marked damaged")
                if (slot.reply != null && slot.forward != null) add("$label: reply and forward both present")
                if (draft.multiple && slot.reply != null) add("$label: reply draft is multiple")
                if (draft.attachment != null && (slot.reply != null || slot.forward != null))
                    add("$label: attachment combined with reply/forward")
                val reply = slot.reply
                if (reply != null && !reply.validTarget(draft.to))
                    add("$label: accepted reply not valid for draft.to (${draft.to})")
            }
        }

        // Deterministic invariant probes through the public encode path.
        val invalidDraft = MailDraft("bad", "", "")
        val unknownRecord = DispatchRecord("not-a-uuid", "v1", Long.MIN_VALUE, Delivery.UNKNOWN)
        check(
            "encoded-invalid-draft-with-unknown",
            DraftSlot.encode(invalidDraft, unknownRecord, remote = RemoteDraft.UNKNOWN)
        )
        val validMail = MailDraft("other@qq.com", "Hi", "Body")
        check(
            "encoded-reply-and-forward",
            DraftSlot.encode(
                validMail,
                reply = ReplyOrigin("a1", "v1", 7L, 1L, "other@qq.com", "<m1@example.com>"),
                forward = ForwardOrigin("a1", "v1", 7L, 1L)
            )
        )
        check(
            "encoded-mismatched-reply",
            DraftSlot.encode(
                validMail,
                reply = ReplyOrigin("a1", "v1", 7L, 1L, "victim@qq.com", "<m1@example.com>")
            )
        )

        val dispatchResults = Delivery.values()
        repeat(250) { round ->
            val to = if (rnd.nextInt(3) == 0) rnd.weirdString(30) else randomEmail(rnd)
            val subject = if (rnd.nextInt(3) == 0) rnd.weirdString(25) else "Subject $round"
            val body = if (rnd.nextInt(3) == 0) rnd.weirdString(40) else "Body $round"
            val sb = StringBuilder()
            sb.append("{\"revision\":").append(jsonString("rev-$round"))
            sb.append(",\"to\":").append(jsonString(to))
            sb.append(",\"subject\":").append(jsonString(subject))
            sb.append(",\"body\":").append(jsonString(body))
            if (rnd.nextBoolean()) {
                val op = if (rnd.nextBoolean()) "00000000-0000-0000-0000-000000000000" else rnd.weirdString(20)
                val ver = rnd.weirdString(12)
                val created = listOf(Long.MIN_VALUE, -1L, 0L, 1L, Long.MAX_VALUE, rnd.nextLong())[rnd.nextInt(6)]
                val result = dispatchResults[rnd.nextInt(dispatchResults.size)]
                sb.append(",\"dispatch\":{\"operation\":").append(jsonString(op))
                    .append(",\"version\":").append(jsonString(ver))
                    .append(",\"created\":").append(created)
                    .append(",\"result\":\"").append(result.name).append("\"}")
            }
            if (rnd.nextInt(3) == 0) {
                sb.append(",\"remote\":\"${RemoteDraft.values()[rnd.nextInt(RemoteDraft.values().size)].name}\"")
            }
            if (rnd.nextInt(5) == 0) {
                sb.append(",\"extraTo\":").append(jsonString(if (rnd.nextBoolean()) "" else rnd.weirdString(15)))
                sb.append(",\"cc\":").append(jsonString(if (rnd.nextBoolean()) "" else rnd.weirdString(15)))
                sb.append(",\"bcc\":").append(jsonString(if (rnd.nextBoolean()) "" else rnd.weirdString(15)))
            }
            if (rnd.nextInt(4) == 0) {
                sb.append(",\"reply\":{\"accountId\":").append(jsonString(rnd.weirdString(8)))
                    .append(",\"version\":").append(jsonString("v1"))
                    .append(",\"validity\":").append(rnd.nextLong(-5L, 10L))
                    .append(",\"uid\":").append(rnd.nextLong(-5L, 10L))
                    .append(",\"replyTo\":").append(jsonString(if (rnd.nextBoolean()) to else rnd.weirdString(20)))
                    .append(",\"messageId\":").append(jsonString(if (rnd.nextBoolean()) "<m@d>" else rnd.weirdString(20)))
                    .append("}")
            }
            if (rnd.nextInt(5) == 0) {
                sb.append(",\"forward\":{\"accountId\":").append(jsonString(rnd.weirdString(8)))
                    .append(",\"version\":").append(jsonString("v1"))
                    .append(",\"validity\":").append(rnd.nextLong(-5L, 10L))
                    .append(",\"uid\":").append(rnd.nextLong(-5L, 10L))
                    .append("}")
            }
            if (rnd.nextInt(8) == 0) {
                sb.append(",\"attachment\":{\"name\":").append(jsonString("note.txt"))
                    .append(",\"text\":").append(jsonString(rnd.weirdString(20))).append("}")
            }
            sb.append("}")
            check("round=$round", sb.toString())
        }

        // Malformed JSON shapes should always be swallowed as damaged, never crash.
        val malformed = listOf(
            "", " ", "null", "[]", "\"str\"", "123", "{}", "{\"revision\":\"r\",\"to\":1}",
            "{\"revision\":\"r\",\"to\":\"a\",\"subject\":\"s\",\"body\":\"b\",\"dispatch\":{\"operation\":\"x\",\"version\":\"v\",\"created\":1e999,\"result\":\"UNKNOWN\"}}",
            "{\"revision\":\"r\",\"to\":\"a\",\"subject\":\"s\",\"body\":\"b\",\"remote\":\"NOPE\"}",
            "{" + "[".repeat(40) + "]".repeat(40) + "}",
            "{\"revision\":\"r\",\"to\":\"a\",\"subject\":\"s\",\"body\":\"b\"}\u0000",
            "{\"revision\":\"r\",\"to\":\"a\",\"subject\":\"s\",\"body\":\"b\",\"unknown\":1}"
        )
        for ((i, raw) in malformed.withIndex()) check("malformed#$i", raw)

        if (findings.isNotEmpty()) fail(findings.joinToString("\n"))
    }

    @Test
    fun fuzzForwardOriginAndForwardDraft() {
        val rnd = Random(0xF04A2D)
        val findings = mutableListOf<String>()
        fun add(msg: String) { if (findings.size < 12) findings += msg }
        val statuses = MailCheck.values()

        repeat(300) { round ->
            val forceValid = round % 25 == 0
            val version = if (forceValid) "v1" else rnd.weirdString(12)
            val validity = if (forceValid) 7L else
                listOf(0L, 1L, 7L, 4294967295L, 4294967296L, -1L, Long.MIN_VALUE, Long.MAX_VALUE)[rnd.nextInt(8)]
            val uid = if (forceValid) 1L else
                listOf(0L, 1L, 10L, 4294967295L, 4294967296L, -1L, Long.MAX_VALUE)[rnd.nextInt(7)]
            val account = mkAccount(
                rnd.weirdString(8), version = version,
                incoming = if (forceValid) MailCheck.OK else statuses[rnd.nextInt(statuses.size)],
                outgoing = if (forceValid) MailCheck.OK else statuses[rnd.nextInt(statuses.size)],
                paused = if (forceValid) false else rnd.nextInt(4) == 0
            )
            val origin = ForwardOrigin(account.id, version, validity, uid)
            try {
                val current = origin.current(account)
                if (current) {
                    if (!InboxCursor(InboxKey(account.id, account.version, validity), listOf(uid)).belongsTo(account) ||
                        account.paused || account.incoming != MailCheck.OK || account.outgoing != MailCheck.OK
                    ) add("round=$round ForwardOrigin.current true with invalid state")
                }
                val expected = InboxCursor(InboxKey(account.id, version, validity), listOf(uid)).belongsTo(account) &&
                    !account.paused && account.incoming == MailCheck.OK && account.outgoing == MailCheck.OK
                if (current != expected) add("round=$round ForwardOrigin.current formula mismatch")
            } catch (e: Exception) {
                add("round=$round ForwardOrigin.current threw $e")
            }

            val key = if (forceValid || rnd.nextInt(3) != 0) {
                InboxKey(account.id, account.version, validity.takeIf { it in 1..4294967295L } ?: 7L, "INBOX")
            } else {
                InboxKey(
                    rnd.weirdString(8), rnd.weirdString(8),
                    listOf(0L, -1L, 1L, 4294967296L, validity)[rnd.nextInt(5)],
                    listOf("INBOX", "inbox", "Sent", "", "INBOX ")[rnd.nextInt(5)]
                )
            }
            val headerUid = if (forceValid) 1L else listOf(0L, 1L, 2L, 4294967295L, 4294967296L, -1L)[rnd.nextInt(6)]
            val subject = if (forceValid) "Hello $round" else when (rnd.nextInt(7)) {
                0 -> ""
                1 -> "   "
                2 -> "Fwd: already"
                3 -> "fwd: lower"
                4 -> "Subject " + "x".repeat(170)
                5 -> rnd.weirdString(80)
                else -> "正常主题 $round"
            }
            val bodyText: String? = if (forceValid) "Valid body $round" else when (rnd.nextInt(6)) {
                0 -> null
                1 -> ""
                2 -> "   "
                3 -> rnd.weirdString(30)
                4 -> "x".repeat(2100)
                else -> "body-$round"
            }
            val header = InboxHeader(key, headerUid, subject, "from@example.com", "Mon, 1 Jan 2024 00:00:00 +0000")
            val body = MailBody(
                check = if (forceValid) MailCheck.OK else statuses[rnd.nextInt(statuses.size)],
                text = bodyText,
                expired = if (forceValid) false else rnd.nextInt(5) == 0,
                firstPartOnly = if (forceValid) false else rnd.nextInt(5) == 0
            )
            try {
                val draft = ForwardDraft.prepare(account, header, body)
                if (forceValid && draft == null) add("round=$round ForwardDraft.prepare rejected valid input")
                if (draft != null) {
                    if (!draft.source.current(account)) add("round=$round ForwardDraft source not current")
                    if (draft.draft.to.isNotEmpty()) add("round=$round ForwardDraft recipient not empty")
                    if (draft.draft.body != bodyText) add("round=$round ForwardDraft body changed")
                    val expectedSubject = if (subject.startsWith("Fwd:", true)) subject else "Fwd: $subject"
                    if (draft.draft.subject != expectedSubject) add("round=$round ForwardDraft subject mismatch")
                    if (!draft.draft.validSubject || !draft.draft.validBody) add("round=$round ForwardDraft invalid draft")
                    if (header.key.folder != "INBOX" || body.expired || body.check != MailCheck.OK ||
                        body.firstPartOnly || bodyText == null || subject.isBlank()
                    ) add("round=$round ForwardDraft accepted precondition violation")
                }
            } catch (e: Exception) {
                add("round=$round ForwardDraft.prepare threw $e")
            }
        }

        if (findings.isNotEmpty()) fail(findings.joinToString("\n"))
    }

    @Test
    fun fuzzHomeMailRequestParsingAndGeneration() {
        val rnd = Random(0x40AE1)
        val findings = mutableListOf<String>()
        fun add(msg: String) { if (findings.size < 12) findings += msg }

        val prefixes = listOf(
            "查邮件", "搜索邮件", "/mail", "写邮件", "撰写邮件", "发邮件", "发送邮件",
            "回复邮件", "回邮件", "给张三写邮件", "给a@qq.com写邮件", "给 a@qq.com 发邮件",
            "今天有什么邮件", "昨天收到哪些邮件", "近七天新邮件", "看看邮箱", "查信", "",
            "给写邮件", "回复邮件\t", "给abc@ 写邮件", "  /mail ", "查邮件\n", "搜索邮件？"
        )
        val payloads = listOf(
            "", "你好", "a b c", "搜索邮件 \u0000x", "搜索邮件 \u202Ex", "搜索邮件 " + "a".repeat(101),
            "搜索邮件 " + "a".repeat(100), "/mail?x=1", "a@qq.com", "a..b@qq.com",
            "张三 主题：x 正文：y", "a@qq.com 主题：x 正文：y", "a@qq.com, 你好",
            "主题：x 正文：", "内容：你好", "就说 你好", "给我写一封", "a@qq.com 内容：hi",
            "a@b.c\ncc: evil@x.com", "a@qq.com\u0000", "abc, 你好", "abc 主题:x 正文:y",
            "../etc/passwd", "😀 你好", "\uD83D", "验证码 1234", "密码: x", "12345678",
            "自由发挥", "代写一封", "写邮件 " + "a".repeat(3000)
        )
        val base = MailDraft("a@qq.com", "Base", "Base body")

        fun buildInput(): String = when (rnd.nextInt(6)) {
            0, 1, 2 -> {
                val p = prefixes[rnd.nextInt(prefixes.size)]
                val sep = listOf("", " ", "：", ":", "\t", "\n", ",", "，", "？")[rnd.nextInt(9)]
                val payload = payloads[rnd.nextInt(payloads.size)]
                val s = p + sep + payload
                if (rnd.nextInt(4) == 0 && s.isNotEmpty()) {
                    val at = rnd.nextInt(0, s.length + 1)
                    s.substring(0, at) + rnd.weirdString(3) + s.substring(at)
                } else s
            }
            3 -> rnd.weirdString(120)
            4 -> "写邮件 " + rnd.weirdString(60)
            else -> "搜索邮件：" + rnd.weirdString(110)
        }

        repeat(350) { round ->
            val input = buildInput()
            val req = try {
                HomeMailRequest.nim(input)
            } catch (e: Exception) {
                add("round=$round nim threw ${e::class.qualifiedName}: ${e.message} input=[${input.take(60)}]")
                null
            }
            if (req != null) {
                if (req.invalid) {
                    if (req.filter.isNotEmpty() || req.compose != null || req.replyText != null)
                        add("round=$round invalid request exposed payload input=[${input.take(60)}]")
                } else {
                    if (req.filter.isNotEmpty()) {
                        if (req.filter.length !in 1..100 || req.filter.any(Char::isISOControl) ||
                            MailIntake.blocked(req.filter) != null || req.filter != req.filter.trim()
                        ) add("round=$round invalid filter invariant input=[${input.take(60)}]")
                    }
                    val compose = req.compose
                    if (compose != null) {
                        if (compose.to.isNotEmpty() && !MailDraft.validAddress(compose.to))
                            add("round=$round compose invalid to [${compose.to.take(40)}]")
                        if (compose.subject.isNotEmpty() && !compose.validSubject)
                            add("round=$round compose invalid subject")
                        if (compose.body.isNotEmpty() && !compose.validBody)
                            add("round=$round compose invalid body")
                    }
                    val replyText = req.replyText
                    if (replyText != null && replyText.isNotEmpty() && !MailDraft("", "", replyText).validBody)
                        add("round=$round invalid replyText")
                    if (req.period != null) {
                        if (req.filter.isNotEmpty() || compose != null || replyText != null)
                            add("round=$round period mixed with payload")
                    }
                }
            }

            val parsed = try {
                HomeMailRequest.parse(input)
            } catch (e: Exception) {
                add("round=$round parse threw ${e::class.qualifiedName}: ${e.message} input=[${input.take(60)}]")
                null
            }
            if (parsed != null) {
                if (parsed.invalid) {
                    if (parsed.filter.isNotEmpty() || parsed.compose != null || parsed.replyText != null)
                        add("round=$round invalid parse exposed payload")
                } else if (parsed.filter.isNotEmpty()) {
                    if (parsed.filter.length !in 1..100 || parsed.filter.any(Char::isISOControl) ||
                        MailIntake.blocked(parsed.filter) != null || parsed.filter != parsed.filter.trim()
                    ) add("round=$round parse filter invariant broken")
                }
            }

            try {
                val content = LetterWriting.content(input)
                if (content != content.trim()) add("round=$round LetterWriting.content untrimmed")
                LetterWriting.requested(input)
                if (LetterWriting.safe(input)) {
                    if (input.length !in 1..600 || MailIntake.blocked(input) != null ||
                        '@' in input || Regex("[0-9]{7,}").containsMatchIn(input)
                    ) add("round=$round LetterWriting.safe invariant broken")
                }
            } catch (e: Exception) {
                add("round=$round LetterWriting threw ${e::class.qualifiedName}: ${e.message}")
            }

            val generatedRaw = when (rnd.nextInt(5)) {
                0 -> null
                1 -> rnd.weirdString(80)
                2 -> "主题：Hi$round\n正文：Hello$round"
                3 -> "主题:Hi$round\n正文:Hello$round"
                else -> "Subject $round\nBody $round"
            }
            try {
                val generated = LetterWriting.generated(generatedRaw, base)
                if (generated != null) {
                    if (generated.to != base.to || !generated.validSubject || !generated.validBody ||
                        generated.body.isBlank()
                    ) add("round=$round generated draft invariant broken")
                }
            } catch (e: Exception) {
                add("round=$round LetterWriting.generated threw ${e::class.qualifiedName}: ${e.message}")
            }
        }

        // Deterministic specification probes.
        val fullWidth = LetterWriting.generated("主题：Hi\n正文：Hello", base)
        if (fullWidth?.subject != "Hi" || fullWidth?.body != "Hello")
            add("generated full-width prefix regression: subject=${fullWidth?.subject} body=${fullWidth?.body}")
        val halfWidth = LetterWriting.generated("主题:Hi\n正文:Hello", base)
        if (halfWidth?.subject != "Hi" || halfWidth?.body != "Hello")
            add("generated ASCII-colon body prefix not stripped: subject=${halfWidth?.subject} body=${halfWidth?.body}")

        val exactInbox = HomeMailRequest.parse("查邮件")
        if (exactInbox == null || exactInbox.invalid || exactInbox.filter.isNotEmpty())
            add("parse(查邮件) regression: $exactInbox")
        val badSearch = HomeMailRequest.parse("搜索邮件 " + "a".repeat(101))
        if (badSearch == null || !badSearch.invalid) add("parse oversize search not invalid")
        val goodSearch = HomeMailRequest.parse("搜索邮件 hello world")
        if (goodSearch == null || goodSearch.invalid || goodSearch.filter != "hello world")
            add("parse valid search regression: $goodSearch")
        val dailyToday = HomeMailRequest.nim("今天有什么邮件？")
        if (dailyToday == null || dailyToday.period != MailPeriod.TODAY) add("daily TODAY regression: $dailyToday")
        val dailyYesterday = HomeMailRequest.nim("昨天收到哪些邮件")
        if (dailyYesterday == null || dailyYesterday.period != MailPeriod.YESTERDAY) add("daily YESTERDAY regression")
        val dailyWeek = HomeMailRequest.nim("近七天新邮件")
        if (dailyWeek == null || dailyWeek.period != MailPeriod.WEEK) add("daily WEEK regression")
        val longWrite = HomeMailRequest.nim("写邮件 " + "a".repeat(3000))
        if (longWrite == null || !longWrite.invalid || longWrite.compose != null) add("long write not rejected")
        val controlSearch = HomeMailRequest.parse("搜索邮件 a\u0000b")
        if (controlSearch == null || !controlSearch.invalid) add("control search not invalid")

        if (findings.isNotEmpty()) fail(findings.joinToString("\n"))
    }
}
