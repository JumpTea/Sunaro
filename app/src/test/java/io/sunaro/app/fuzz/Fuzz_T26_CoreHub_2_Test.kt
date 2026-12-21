// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.actuator.ComfortState
import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.hub.*
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import kotlin.random.Random

/**
 * T26_CoreHub_2 fuzz suite: HubDetails/DraftParser, HubFollow/FollowLogic,
 * HubInbox/LocalSignals/NoticePrivacy, HubLearning, HubQueue and a static audit
 * marker for the Android-dependent HubNotification.
 *
 * No Android framework class is instantiated by this test.
 */
class Fuzz_T26_CoreHub_2_Test {

    private companion object {
        const val BASE_SEED = 0x7A26
        const val DAY = 86_400_000L
        val UTC: ZoneId = ZoneId.of("UTC")
        val FIXED_NOW: Long = Instant.parse("2026-12-16T12:00:00Z").toEpochMilli()

        val NASTY_TOKENS = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001b", "\u007f",
            "\u3000", "\u202E", "\u202A\u200F", "\u200B", "\uFEFF", "\uFFFD",
            "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
            "今天", "明天", "后天", "明天 18:30 开会", "12月24日 11:00",
            "2026年12月24日 11:00", "2026-12-24 08:05", "已取消", "改到明天 10:00",
            "催办", "已完成", "请回复确认", "《项目评审》", "【通知】",
            "验证码", "密码", "口令", "OTP", "token", "1234", "１２３４",
            "../../etc/passwd", "://", "http://example.invalid", "%%%",
            "NaN", "Infinity", "0", "-1", "9999999999999999999999999999999999999999"
        )
    }

    private class FuzzDevice : DevicePort {
        override var comfort = ComfortState()
        override fun swap(before: ComfortState, after: ComfortState): Boolean {
            if (comfort != before) return false
            comfort = after
            return true
        }
        override fun bluetoothPresent() = false
        override fun speaker(): Speaker? = null
        override fun change(expected: Speaker, level: Int) = false
        override fun manual(target: String) = false
        override fun conflict(target: String) = false
    }

    private fun Random.nextWeirdString(maxLen: Int): String {
        val target = if (maxLen <= 0) 0 else nextInt(maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard < target + 4) {
            guard++
            when (nextInt(16)) {
                0 -> sb.append(nextInt(0, 0x20).toChar())
                1 -> sb.append('\u0000')
                2 -> sb.append("😀")
                3 -> sb.append(if (nextBoolean()) '\uD83D' else '\uDE00')
                4 -> sb.append("\u202E")
                5 -> sb.append("\u3000")
                6, 7 -> sb.append(NASTY_TOKENS[nextInt(NASTY_TOKENS.size)])
                else -> sb.append(nextInt(0x20, 0x7F).toChar())
            }
        }
        return if (sb.length > maxLen) sb.substring(0, maxLen) else sb.toString()
    }

    // ---------------------------------------------------------------------
    // 1. DraftParser: mutation fuzz + invariants
    // ---------------------------------------------------------------------

    @Test
    fun fuzzDraftParser_parseAndFromMailbox_noCrashAndInvariants() {
        val rand = Random(BASE_SEED + 1)
        val failures = mutableListOf<String>()
        fun record(message: String) {
            if (failures.size < 12) failures += message
        }
        val dates = listOf(
            "今天", "明天", "后天", "12月24日", "2026年12月24日", "2026-12-24",
            "2026/12/24 08:05", "2月31日", "13月40日", "明天 18:30 开会",
            "明天 18:30 已取消", "明天 16:00 UTC", "下午 3:00 开会", "9点开会"
        )
        val times = listOf("08:05", "18:30", "23:59", "00:00", "48:61", "12：30", "9:05", "下午 3:05")

        repeat(350) { iter ->
            val titleLen = when (rand.nextInt(6)) {
                0 -> rand.nextInt(0, 20)
                1 -> 160
                2 -> 161
                3 -> rand.nextInt(70, 151)
                4 -> rand.nextInt(0, 90)
                else -> rand.nextInt(0, 180)
            }
            val title = when (rand.nextInt(4)) {
                0 -> rand.nextWeirdString(titleLen.coerceAtMost(220))
                1 -> "好".repeat(titleLen)
                2 -> if (titleLen == 0) "" else "标题".repeat((titleLen + 1) / 2).take(titleLen)
                else -> rand.nextWeirdString(40)
            }
            val body = when (rand.nextInt(5)) {
                0 -> rand.nextWeirdString(rand.nextInt(0, 260))
                1 -> dates[rand.nextInt(dates.size)] + " " + times[rand.nextInt(times.size)] +
                    " " + rand.nextWeirdString(rand.nextInt(0, 30))
                2 -> NASTY_TOKENS[rand.nextInt(NASTY_TOKENS.size)]
                3 -> "明天 18:30 开会 " + rand.nextWeirdString(rand.nextInt(0, 160))
                else -> rand.nextWeirdString(220 + rand.nextInt(0, 30))
            }
            val ts = when (rand.nextInt(9)) {
                0 -> Long.MAX_VALUE
                1 -> Long.MIN_VALUE
                2 -> 0L
                3 -> -1L
                4 -> FIXED_NOW
                5 -> FIXED_NOW - 2 * DAY
                else -> FIXED_NOW + rand.nextLong(-3 * DAY, 3 * DAY)
            }
            val item = InfoItem("i-$iter", InfoSourceKind.NOTIFICATION, "pkg", "label", title, body, ts)

            val parseResult = runCatching { DraftParser.parse(item, FIXED_NOW, UTC) }
            if (parseResult.isFailure) {
                record(
                    "DraftParser.parse threw ${parseResult.exceptionOrNull()} ts=$ts " +
                        "titleLen=${title.length} body='${body.take(120)}'"
                )
            } else {
                val draft = parseResult.getOrNull()
                if (draft != null) {
                    if (draft.start <= FIXED_NOW) record("draft not in future iter=$iter")
                    if (draft.start <= ts) record("draft start not after item timestamp iter=$iter ts=$ts")
                    if (draft.title.isBlank() || draft.title.length > 80) record("bad draft title len=${draft.title.length}")
                    if (Regex("[\\p{Cf}\\p{Cc}]").containsMatchIn(draft.title)) record("control in draft title")
                    if (draft.toString() != "[calendar draft]") record("CalendarDraft.toString leak")
                    val again = runCatching { DraftParser.parse(item, FIXED_NOW, UTC) }
                    if (again.getOrNull() != draft) record("parse not deterministic iter=$iter")
                }
                if (body.length >= 220 && draft != null) record("body >=220 accepted iter=$iter")
                if (title.length > 160 && draft != null) record("title >160 accepted iter=$iter titleLen=${title.length}")
            }

            val mailResult = runCatching { DraftParser.fromMailbox(title, body, FIXED_NOW, UTC) }
            if (mailResult.isFailure) {
                record(
                    "DraftParser.fromMailbox threw ${mailResult.exceptionOrNull()} titleLen=${title.length} " +
                        "body='${body.take(120)}'"
                )
            } else {
                val mail = mailResult.getOrNull()
                if (mail != null) {
                    if (mail.start <= FIXED_NOW) record("mail draft not in future iter=$iter")
                    if (mail.title.isBlank() || mail.title.length > 80) record("bad mail title len=${mail.title.length}")
                }
                if ((title.length > 160 || body.length >= 220) && mail != null) {
                    record("overlong mailbox input accepted iter=$iter titleLen=${title.length} bodyLen=${body.length}")
                }
            }
        }

        // Targeted extreme-timestamp reproduction.
        val overflowResult = runCatching {
            DraftParser.parse(
                InfoItem(
                    "ov", InfoSourceKind.NOTIFICATION, "sample", "sample",
                    "评审", "明天 18:30 开会", Long.MAX_VALUE
                ),
                FIXED_NOW, UTC
            )
        }
        if (overflowResult.isFailure) {
            record("REPRO Long.MAX_VALUE timestamp + 明天 18:30 threw ${overflowResult.exceptionOrNull()}")
        }

        // Sanity checks for normal inputs.
        val validItem = InfoItem(
            "v", InfoSourceKind.NOTIFICATION, "sample", "sample", "评审", "明天 18:30 会议", FIXED_NOW
        )
        val parsed = DraftParser.parse(validItem, FIXED_NOW, UTC)
        assertNotNull("normal draft must parse", parsed)
        assertEquals(Instant.parse("2026-12-17T18:30:00Z").toEpochMilli(), parsed!!.start)
        val mailDraft = DraftParser.fromMailbox("项目评审", "会议日期 2026年12月24日 11:00", FIXED_NOW, UTC)
        assertNotNull("normal mailbox draft must parse", mailDraft)
        assertEquals(Instant.parse("2026-12-24T11:00:00Z").toEpochMilli(), mailDraft!!.start)

        assertTrue("DraftParser fuzz failures:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 2. DraftParser: surrogate-pair truncation discovery
    // ---------------------------------------------------------------------

    @Test
    fun discover_draftParser_titleTruncationSplitsSurrogatePair() {
        val rand = Random(BASE_SEED + 2)
        // Single code-point emojis only: ZWJ sequences contain U+200D, which DraftParser
        // intentionally rejects as a formatting character.
        val emojis = listOf("😀", "𝄞", "🚀", "𠀀")
        var parseSplit = 0
        var mailSplit = 0
        val examples = mutableListOf<String>()

        repeat(200) { i ->
            val emoji = if (i % 2 == 0) "😀" else emojis[rand.nextInt(emojis.size)]
            val title = "好".repeat(79) + emoji + "会".repeat(rand.nextInt(0, 10))
            val item = InfoItem(
                "s$i", InfoSourceKind.NOTIFICATION, "sample", "sample",
                title, "明天 18:30 开会", FIXED_NOW
            )
            val draft = DraftParser.parse(item, FIXED_NOW, UTC)
            assertNotNull("expected parsed draft for iter=$i", draft)
            val parsedTitle = draft!!.title
            assertTrue(
                "title must stay within 80 UTF-16 units without dropping prefix: len=${parsedTitle.length}",
                parsedTitle.length in 79..80
            )
            if (draft.title.last().isHighSurrogate()) {
                parseSplit++
                if (examples.size < 4) {
                    examples += "iter=$i last=U+${draft.title.last().code.toString(16)}"
                }
            }
            if (i % 3 == 0) {
                val mail = DraftParser.fromMailbox(
                    title, "会议日期 2026年12月24日 11:00", FIXED_NOW, UTC
                )
                assertNotNull("expected mailbox draft for iter=$i", mail)
                if (mail!!.title.last().isHighSurrogate()) mailSplit++
            }
        }
        assertEquals(
            "title truncation must not split surrogate pairs (parse=$parseSplit mail=$mailSplit examples=$examples)",
            0, parseSplit + mailSplit
        )
    }

    // ---------------------------------------------------------------------
    // 3. FollowLogic: reference, state machine, conflict + malformed state
    // ---------------------------------------------------------------------

    @Test
    fun fuzzFollowLogic_referenceAdvanceAndConflict() {
        val rand = Random(BASE_SEED + 3)
        val failures = mutableListOf<String>()
        fun record(message: String) {
            if (failures.size < 16) failures += message
        }
        val now = FIXED_NOW
        val ids = listOf("notif:a:1", "notif:a:2", "plain-id", "notif::0", "pkg:thread:key", "notif:" + "x".repeat(200), "")
        val titles = listOf("", " ", "通知", "《项目评审》", "【项目A】", "好".repeat(180))
        val bodies = listOf(
            "", "《项目进展》 请回复确认", "【通知】明天 18:30 开会", "已完成", "已取消",
            "催办 请尽快", "普通内容", "《a》", "《abc》 和 【def】", "请回复确认"
        )
        val hints = Hint.entries
        val extremes = listOf(Long.MIN_VALUE, Long.MAX_VALUE, 0L, -1L)

        repeat(400) { iter ->
            val ts = when (rand.nextInt(8)) {
                0 -> Long.MIN_VALUE
                1 -> Long.MAX_VALUE
                2 -> 0L
                3 -> -1L
                4 -> now
                else -> now + rand.nextLong(-3 * DAY, 3 * DAY)
            }
            val rawId = ids[rand.nextInt(ids.size)]
            val id = if (rawId.isEmpty()) "id-$iter" else rawId + (if (rand.nextBoolean()) "" else ":$iter")
            val item = InfoItem(
                id = id,
                kind = InfoSourceKind.NOTIFICATION,
                sourcePkg = rand.nextWeirdString(12),
                sourceLabel = "lbl",
                title = titles[rand.nextInt(titles.size)],
                body = if (rand.nextInt(3) == 0) rand.nextWeirdString(160) else bodies[rand.nextInt(bodies.size)],
                timestamp = ts
            )
            val ref = FollowLogic.reference(item)
            if (ref != FollowLogic.reference(item)) record("reference not deterministic iter=$iter")
            if (ref.length != 43) record("reference length=${ref.length}")
            if (!ref.all { it.isLetterOrDigit() || it == '-' || it == '_' }) record("reference non-base64url")

            val previous = if (rand.nextBoolean()) null else {
                val count = rand.nextInt(1, 6)
                val base = if (ts > now - 10 * DAY && ts < now + 10 * DAY) ts - count * 1000L else now - count * 1000L
                val changes = List(count) { j ->
                    Change(
                        at = base + j * 1000L,
                        kind = UpdateKind.entries[rand.nextInt(UpdateKind.entries.size)],
                        from = if (rand.nextBoolean()) null else extremes[rand.nextInt(extremes.size)],
                        to = if (rand.nextBoolean()) null else extremes[rand.nextInt(extremes.size)]
                    )
                }
                Follow(if (rand.nextBoolean()) ref else "other-$iter", changes)
            }
            val cue = Cue(
                hint = hints[rand.nextInt(hints.size)],
                score = rand.nextInt(0, 11),
                time = if (rand.nextBoolean()) null else "12:30",
                deadline = rand.nextBoolean()
            )
            val advRes = runCatching { FollowLogic.advance(item, previous, cue, now) }
            if (advRes.isFailure) {
                record("advance threw ${advRes.exceptionOrNull()} iter=$iter prevChanges=${previous?.changes?.size} ts=$ts")
            } else {
                val out = advRes.getOrNull()
                if (out != null) {
                    if (out.reference != ref) record("output reference mismatch iter=$iter")
                    if (out.changes.isEmpty() || out.changes.size > 5) record("chain size=${out.changes.size}")
                    val latest = out.changes.lastOrNull()
                    if (latest?.at != ts) record("latest.at=${latest?.at} != item ts=$ts")
                    val expectedClosed = latest?.kind == UpdateKind.FINISHED || latest?.kind == UpdateKind.CANCELLED
                    if (out.closed != expectedClosed) record("closed mismatch iter=$iter")
                    if (out.changes.size > 1 && out.changes.zipWithNext().any { (a, b) -> b.at <= a.at }) {
                        record(
                            "non-monotonic follow chain iter=$iter ts=$ts prevLast=${previous?.changes?.lastOrNull()?.at}"
                        )
                    }
                }
            }

            // Conflict oracle with overflow-prone timestamps.
            val start = if (rand.nextInt(5) == 0) null else {
                listOf(Long.MIN_VALUE, Long.MAX_VALUE, 0L, rand.nextLong())[rand.nextInt(4)]
            }
            val starts = mutableMapOf<Long, Int>()
            repeat(rand.nextInt(0, 5)) {
                val key = listOf(Long.MIN_VALUE, Long.MAX_VALUE, 0L, rand.nextLong())[rand.nextInt(4)]
                starts[key] = rand.nextInt(0, 5)
            }
            val busy = List(rand.nextInt(0, 4)) {
                val a = rand.nextLong()
                val b = rand.nextLong()
                BusySlot(minOf(a, b), maxOf(a, b))
            }
            val expected = if (start == null) Clash.NONE else {
                val match = (starts[start] ?: 0) > 1
                val occupied = busy.any { it.contains(start) }
                when {
                    match && occupied -> Clash.BOTH
                    match -> Clash.TWO_NOTICES
                    occupied -> Clash.BUSY
                    else -> Clash.NONE
                }
            }
            val actual = FollowLogic.conflict(start, starts, busy)
            if (actual != expected) record("conflict mismatch iter=$iter start=$start expected=$expected actual=$actual")
        }

        // Malformed empty-chain Follow.
        val emptyLatest = runCatching { Follow("r", emptyList()).latest }
        if (emptyLatest.isFailure) {
            failures += "REPRO Follow(reference, emptyList()).latest threw ${emptyLatest.exceptionOrNull()}"
        }

        // Targeted timestamp subtraction overflow: MIN - MAX wraps to 1.
        val overflowItem = InfoItem(
            "notif:overflow:1", InfoSourceKind.NOTIFICATION, "org.example", "Example",
            "测试", "普通内容", Long.MIN_VALUE
        )
        val overflowRef = FollowLogic.reference(overflowItem)
        val overflowPrev = Follow(
            overflowRef,
            listOf(Change(Long.MAX_VALUE, UpdateKind.FIRST, null, null))
        )
        val overflowNext = FollowLogic.advance(overflowItem, overflowPrev, Cue(Hint.TASK, 4), now)
        if (overflowNext?.changes?.size != 1) {
            failures += "REPRO timestamp subtraction overflow paired out-of-order revision: " +
                "nextSize=${overflowNext?.changes?.size} ats=${overflowNext?.changes?.map { it.at }}"
        }

        assertTrue("FollowLogic fuzz failures:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 4. NoticePrivacy: sensitive mutation fuzz + delimiter bypass discovery
    // ---------------------------------------------------------------------

    @Test
    fun fuzzNoticePrivacy_sensitiveMutationAndDelimiterBypass() {
        val rand = Random(BASE_SEED + 4)
        val failures = mutableListOf<String>()
        fun record(message: String) {
            if (failures.size < 16) failures += message
        }
        val keywords = listOf(
            "验证码", "动态密码", "安全码", "密码", "口令", "密钥", "银行卡", "支付", "转账",
            "otp", "passcode", "password", "token", "secret", "bearer", "api-key",
            "credit card", "cvv", "2fa", "demo-token-123456", "私钥", "登录码", "校验码"
        )
        val seps = listOf(
            "", " ", "\t", "\n", "\u200B", "\u200D", "\uFEFF", "\u3000", ".", "-", "_", "·",
            "，", "。", ",", ":", "/", "😀", "《》", "（）", "\u0000"
        )

        repeat(500) { iter ->
            val kw = keywords[rand.nextInt(keywords.size)]
            val sep = seps[rand.nextInt(seps.size)]
            val digits = buildString {
                repeat(rand.nextInt(4, 9)) { append(('0' + rand.nextInt(10))) }
            }
            val mode = rand.nextInt(4)
            val body = when (mode) {
                0 -> "$kw$sep$digits"
                1 -> "$kw" + seps[rand.nextInt(seps.size)] + digits + "，请勿泄露"
                2 -> digits + seps[rand.nextInt(seps.size)] + kw
                else -> rand.nextWeirdString(80)
            }
            val safeRes = runCatching { NoticePrivacy.safe("通知", body) }
            if (safeRes.isFailure) {
                record("safe threw ${safeRes.exceptionOrNull()} iter=$iter body='${body.take(100)}'")
            } else if (mode != 3 && body.length <= 4096 && safeRes.getOrNull() != false) {
                record("sensitive keyword not blocked iter=$iter body='${body.take(100)}'")
            }

            val weirdTitle = rand.nextWeirdString(rand.nextInt(0, 180))
            val weirdBody = rand.nextWeirdString(rand.nextInt(0, 200))
            val weirdRes = runCatching { NoticePrivacy.safe(weirdTitle, weirdBody) }
            if (weirdRes.isFailure) {
                record("safe weird threw ${weirdRes.exceptionOrNull()} iter=$iter")
            } else {
                val again = NoticePrivacy.safe(weirdTitle, weirdBody)
                if (again != weirdRes.getOrNull()) record("safe not deterministic iter=$iter")
            }
        }

        // Length boundaries and conservative positive cases.
        if (NoticePrivacy.safe("好".repeat(161), "好")) record("title length 161 accepted")
        if (NoticePrivacy.safe("好", "好".repeat(4097))) record("body length 4097 accepted")
        if (!NoticePrivacy.safe("好".repeat(160), "好")) record("title length 160 rejected")
        if (!NoticePrivacy.safe("好", "好".repeat(4096))) record("body length 4096 rejected")

        // Discovery: obfuscated four-digit sequences separated by non-whitelisted punctuation/symbols.
        val plainBlocked = !NoticePrivacy.safe("通知", "1234")
        if (!plainBlocked) record("plain 1234 was not blocked")
        val obfuscated = listOf("1,2,3,4", "1/2/3/4", "1(2)3(4)", "1，2，3，4", "1😀2😀3😀4")
        for (raw in obfuscated) {
            val accepted = NoticePrivacy.safe("通知", raw)
            if (accepted) {
                failures += "REPRO obfuscated digit sequence accepted by NoticePrivacy.safe: '$raw'"
            }
        }

        assertTrue("NoticePrivacy fuzz failures:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 5. LocalSignals + HubInbox: cards/brief fuzz + malformed state
    // ---------------------------------------------------------------------

    @Test
    fun fuzzLocalSignalsAndInbox_cardsBriefAndMalformedState() {
        val rand = Random(BASE_SEED + 5)
        val failures = mutableListOf<String>()
        fun record(message: String) {
            if (failures.size < 16) failures += message
        }
        val categories = listOf(null, "missed_call", "event", "reminder", "alarm", "message", "", "随机")
        val bodies = listOf(
            "", "请回复确认", "明天 18:30 开会", "已取消", "改到明天 10:00",
            "验证码 123456", "普通内容 1234", "请尽快完成", "会议预约",
            "好".repeat(300), "😀\u202E\u0000"
        )
        val titles = listOf("", "测试", "未接来电", "会议", "😀" + "好".repeat(30), "好".repeat(200))

        repeat(400) { iter ->
            val result = runCatching {
                val cat = categories[rand.nextInt(categories.size)]
                val title = if (rand.nextInt(4) == 0) rand.nextWeirdString(rand.nextInt(0, 60))
                else titles[rand.nextInt(titles.size)]
                val body = if (rand.nextInt(4) == 0) rand.nextWeirdString(rand.nextInt(0, 320))
                else bodies[rand.nextInt(bodies.size)]
                val ts = when (rand.nextInt(7)) {
                    0 -> Long.MIN_VALUE
                    1 -> Long.MAX_VALUE
                    2 -> FIXED_NOW + rand.nextLong(1, DAY)
                    3 -> FIXED_NOW - rand.nextLong(0, 2 * DAY)
                    else -> FIXED_NOW - rand.nextLong(0, DAY / 2)
                }
                val item = InfoItem(
                    id = "notif:item$iter:$ts:$iter",
                    kind = InfoSourceKind.NOTIFICATION,
                    sourcePkg = if (rand.nextInt(6) == 0) "org.\u0000" else "org.example",
                    sourceLabel = "Example",
                    title = title,
                    body = body,
                    timestamp = ts
                )
                val cue = LocalSignals.analyze(item, cat)
                if (cue.score !in 0..10) record("analyze score out of range iter=$iter score=${cue.score}")
                if (cue.hint == Hint.CANCELLED && cue.score != 0) record("cancelled score nonzero iter=$iter")
                val base = LocalSignals.category(cat)
                if (cat == "missed_call" && (base.hint != Hint.CALL || base.score < 10)) {
                    record("missed_call category mapping broken iter=$iter")
                }
                if (cat in setOf("event", "reminder", "alarm") && base.hint != Hint.APPOINTMENT) {
                    record("appointment category mapping broken iter=$iter")
                }
                if (cat !in setOf("missed_call", "event", "reminder", "alarm") && base.hint != Hint.MESSAGE) {
                    record("message category mapping broken iter=$iter")
                }

                val grants = buildSet {
                    add(Scene.INBOX)
                    if (rand.nextBoolean()) add(Scene.CONTENT)
                    if (rand.nextBoolean()) add(Scene.FOLLOW)
                    if (rand.nextBoolean()) add(Scene.PRIORITY)
                }
                val config = HubConfig(
                    grants = grants,
                    paused = rand.nextInt(8) == 0,
                    since = 1,
                    contentSince = 1,
                    followSince = 1
                )
                val inbox = HubInbox()
                val contentAt = when (rand.nextInt(4)) {
                    0 -> ts
                    1 -> minOf(ts, FIXED_NOW)
                    2 -> ts + rand.nextLong(-1000, 1000)
                    else -> FIXED_NOW
                }
                val row = inbox.add(
                    item, cat, rand.nextBoolean(), config, FIXED_NOW, emptyList(), contentAt
                )
                if (row != null) {
                    if (ts != Long.MAX_VALUE && ts != Long.MIN_VALUE && !row.fresh(FIXED_NOW)) {
                        record("added row not fresh iter=$iter ts=$ts")
                    }
                    val card = row.card(config, mapOf("org.example" to rand.nextDouble(-1.0, 2.0)))
                    if (card.token != row.token) record("card token mismatch iter=$iter")
                    if (card.changes != (row.follow?.changes ?: emptyList<Change>())) record("card changes mismatch iter=$iter")
                    val quiet = Quiet.entries[rand.nextInt(Quiet.entries.size)]
                    val busy = List(rand.nextInt(0, 3)) {
                        val a = rand.nextLong()
                        val b = rand.nextLong()
                        BusySlot(minOf(a, b), maxOf(a, b))
                    }
                    val brief = inbox.brief(config, emptyMap(), quiet, busy, FIXED_NOW)
                    if (brief.total < 0 || brief.folded < 0) record("negative brief count iter=$iter")
                    if (brief.cards.size + brief.deferred.size != brief.total) {
                        record("brief total mismatch iter=$iter")
                    }
                    if (quiet == Quiet.NONE && (brief.deferred.isNotEmpty() || brief.cards.size != brief.total)) {
                        record("quiet NONE deferred nonempty iter=$iter")
                    }
                    if (quiet != Quiet.NONE && (
                            brief.folded != brief.deferred.size ||
                                brief.cards.any { !it.priority } ||
                                brief.deferred.any { it.priority }
                            )
                    ) {
                        record("quiet filtering mismatch iter=$iter quiet=$quiet")
                    }
                    if (brief.cards.zipWithNext().any { (a, b) -> !a.priority && b.priority }) {
                        record("brief cards not sorted by priority desc iter=$iter")
                    }
                    inbox.reconcile(
                        if (rand.nextBoolean()) emptyList() else listOf(item.copy(handled = rand.nextBoolean())),
                        FIXED_NOW
                    )
                    inbox.nextExpiration()
                }
            }
            if (result.isFailure) record("inbox fuzz threw ${result.exceptionOrNull()} iter=$iter")
        }

        // Discovery 1: malformed SavedTask with empty changes crashes HubInbox.add at line 168.
        val refConfig = HubConfig(
            grants = setOf(Scene.INBOX, Scene.CONTENT, Scene.FOLLOW),
            since = 1, contentSince = 1, followSince = 1
        )
        val malformedItem = InfoItem(
            "notif:saved:1", InfoSourceKind.NOTIFICATION, "org.example", "Example",
            "测试", "请回复确认", FIXED_NOW
        )
        val ref = FollowLogic.reference(malformedItem)
        val savedCrash = runCatching {
            HubInbox().add(
                malformedItem, null, true, refConfig, FIXED_NOW,
                listOf(SavedTask(ref, "测试", "请回复确认", emptyList())), FIXED_NOW
            )
        }
        if (savedCrash.isFailure) {
            failures += "REPRO HubInbox.add malformed SavedTask(empty changes) threw ${savedCrash.exceptionOrNull()}"
        }

        // Discovery 2: malformed restored Follow(empty changes) crashes HubInbox.brief at line 221.
        val baseRowRes = runCatching {
            HubInbox().add(malformedItem, null, true, refConfig, FIXED_NOW, emptyList(), FIXED_NOW)
        }
        val baseRow = baseRowRes.getOrNull()
        if (baseRow != null) {
            val badInbox = HubInbox()
            badInbox.restore(baseRow.copy(follow = Follow(ref, emptyList())))
            val briefCrash = runCatching {
                badInbox.brief(refConfig, emptyMap(), Quiet.NONE, emptyList(), FIXED_NOW)
            }
            if (briefCrash.isFailure) {
                failures += "REPRO HubInbox.brief malformed restored Follow(empty changes) threw ${briefCrash.exceptionOrNull()}"
            }
        } else if (baseRowRes.isFailure) {
            record("base inbox add threw ${baseRowRes.exceptionOrNull()}")
        }

        // Discovery 3: Entry.expiresAt overflow lets add() return a permanently non-fresh row.
        val ovConfig = HubConfig(grants = setOf(Scene.INBOX, Scene.CONTENT), since = 1, contentSince = 1)
        val ovInbox = HubInbox()
        val ovItem = InfoItem(
            "notif:exp:1", InfoSourceKind.NOTIFICATION, "org.example", "Example",
            "测试", "普通内容", Long.MAX_VALUE
        )
        val ovRowRes = runCatching {
            ovInbox.add(ovItem, null, true, ovConfig, Long.MAX_VALUE, emptyList(), Long.MAX_VALUE)
        }
        if (ovRowRes.isFailure) {
            record("expiresAt overflow add threw ${ovRowRes.exceptionOrNull()}")
        } else {
            val ovRow = ovRowRes.getOrNull()
            if (ovRow != null && !ovRow.fresh(Long.MAX_VALUE)) {
                failures += "REPRO HubInbox.add returned non-fresh row from expiresAt overflow " +
                    "token=${ovRow.token} expiresAt=${ovRow.expiresAt}"
            }
        }

        assertTrue("LocalSignals/HubInbox fuzz failures:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 6. HubLearning: review + feedback state machine (no Android Framework)
    // ---------------------------------------------------------------------

    @kotlin.OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun fuzzHubLearning_reviewAndFeedback_stateMachine() = runTest {
        val dir = Files.createTempDirectory("sunaro-fuzz-t26-learning").toFile()
        try {
            val rand = Random(BASE_SEED + 6)
            val base = longArrayOf(1_800_000_000_000L)
            val now = { base[0] + testScheduler.currentTime }
            val visible = mutableListOf<InfoItem>()
            val target = HubTarget.from(BrainConfig("https://example.invalid/v1", "fuzz"))!!
            val dispatcher = this.coroutineContext[kotlin.coroutines.ContinuationInterceptor] as kotlinx.coroutines.CoroutineDispatcher
            val hub = MobileHub(
                this, JsonStore(dir), FuzzDevice(), { true }, { target }, { visible.toList() }, { emptyMap() },
                NoticeModel { _, rows, valid -> if (valid()) rows.map { Cue(Hint.TASK, 7) } else emptyList() },
                { null }, now, { 0L }, dispatcher
            )
            hub.load()
            assertTrue(hub.configure(Scene.INBOX, true))
            assertTrue(hub.configure(Scene.CONTENT, true))
            assertTrue(hub.configure(Scene.PRIORITY, true))
            assertTrue(hub.configure(Scene.LEARNING, true))
            assertTrue(hub.configure(Scene.READING, true))

            repeat(300) {
                val which = if (rand.nextBoolean()) Decision.READING else Decision.PRIORITY
                val before = hub.config.study(which)
                val action = Review.entries[rand.nextInt(Review.entries.size)]
                val round = when (rand.nextInt(6)) {
                    0 -> before.round
                    1 -> Long.MIN_VALUE
                    2 -> Long.MAX_VALUE
                    3 -> 0L
                    4 -> -1L
                    else -> rand.nextLong()
                }
                val reviewRes = runCatching { hub.review(which, round, action) }
                assertTrue(
                    "review threw ${reviewRes.exceptionOrNull()} action=$action round=$round",
                    reviewRes.isSuccess
                )
                val ok = reviewRes.getOrThrow()
                val after = hub.config.study(which)
                assertTrue("config must stay valid after review", hub.config.valid())
                if (ok) {
                    assertEquals("successful review must increment round", before.round + 1, after.round)
                    assertTrue("round stays positive", after.round > 0)
                } else if (round != before.round) {
                    assertEquals("wrong round must not mutate study", before, after)
                }
                val sample = LightSample(rand.nextLong(), rand.nextInt(-100, 100), rand.nextLong())
                val sampleRes = runCatching { hub.feedback(sample, rand.nextBoolean()) }
                assertTrue("feedback(LightSample) threw ${sampleRes.exceptionOrNull()}", sampleRes.isSuccess)
                assertFalse("unknown light sample must be rejected", sampleRes.getOrThrow())
            }

            // Card feedback flow: valid local card labels once, replay rejects.
            base[0] += 1000L
            val ts = now()
            val item = InfoItem(
                "notif:learn:1", InfoSourceKind.NOTIFICATION, "org.example", "Example",
                "测试", "请回复确认", ts
            )
            visible.add(item)
            val row = hub.inbox.add(item, null, true, hub.config, ts, emptyList(), ts)
            assertNotNull("row must be accepted", row)
            val card = row!!.card(hub.config, emptyMap())
            assertTrue("local learned card should be labelable", card.canLabel)
            assertTrue("first label should persist", hub.feedback(card, true))
            assertFalse("same card must not be labelled twice", hub.feedback(card, true))
            assertEquals("one label observed", 1, hub.config.priority.labels.size)
            assertTrue("config valid after feedback", hub.config.valid())
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 7. HubQueue: lifecycle, batching error paths, invalidation fuzz
    // ---------------------------------------------------------------------

    @kotlin.OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun fuzzHubQueue_lifecycleBatchAndInvalidation() = runTest {
        val dir = Files.createTempDirectory("sunaro-fuzz-t26-queue").toFile()
        try {
            val rand = Random(BASE_SEED + 7)
            val base = longArrayOf(1_800_000_000_000L)
            val now = { base[0] + testScheduler.currentTime }
            val visible = mutableListOf<InfoItem>()
            val target = HubTarget.from(BrainConfig("https://example.invalid/v1", "fuzz"))!!
            var mode = 0
            val dispatcher = this.coroutineContext[kotlin.coroutines.ContinuationInterceptor] as kotlinx.coroutines.CoroutineDispatcher
            val hub = MobileHub(
                this, JsonStore(dir), FuzzDevice(), { true }, { target }, { visible.toList() }, { emptyMap() },
                NoticeModel { _, rows, valid ->
                    if (!valid()) {
                        emptyList()
                    } else when (mode) {
                        0 -> rows.map { Cue(Hint.TASK, 7) }
                        1 -> rows.map { Cue(Hint.TASK, 11) }
                        2 -> rows.map { Cue(Hint.CALL, 5) }
                        3 -> rows.drop(1).map { Cue(Hint.TASK, 5) }
                        else -> emptyList()
                    }
                },
                { null }, now, { 0L }, dispatcher
            )
            hub.load()
            assertTrue(hub.configure(Scene.INBOX, true))
            assertTrue(hub.configure(Scene.CONTENT, true))
            assertTrue(hub.cloud(target))
            assertNotNull(hub.config.cloud)

            fun addRow(key: String): Entry {
                base[0] += 1000L
                val ts = now()
                val item = InfoItem(
                    "notif:$key:$ts", InfoSourceKind.NOTIFICATION, "org.example", "Example",
                    "测试", "普通消息", ts
                )
                visible.add(item)
                val row = hub.inbox.add(item, null, true, hub.config, ts, emptyList(), ts)
                assertNotNull("row $key must be accepted", row)
                return row!!
            }

            fun advanceBatch() {
                val delta = HubQueue.MERGE_MS + 1
                testScheduler.advanceTimeBy(delta)
                testScheduler.runCurrent()
            }

            val firstRow = addRow("q0")
            hub.queue.enqueue(firstRow)
            assertTrue(hub.queue.pending(firstRow.token))
            assertEquals(CloudPhase.WAITING, hub.queue.phase)
            advanceBatch()
            assertEquals(CloudPhase.COMPLETE, hub.queue.phase)
            assertFalse(hub.queue.pending(firstRow.token))
            val cloudCue = hub.inbox.entry(firstRow.token)?.cloud
            assertEquals(7, cloudCue?.score)
            assertEquals(Hint.TASK, cloudCue?.hint)
            assertEquals(1, hub.config.usage.attempts)

            for (m in listOf(1, 2, 3, 4)) {
                mode = m
                val row = addRow("err$m")
                hub.queue.enqueue(row)
                assertTrue("pending err$m", hub.queue.pending(row.token))
                advanceBatch()
                assertEquals("mode=$m must produce ERROR", CloudPhase.ERROR, hub.queue.phase)
                assertFalse("pending cleared err$m", hub.queue.pending(row.token))
            }

            val phases = CloudPhase.entries
            repeat(240) { i ->
                base[0] += rand.nextLong(1L, 5000L)
                val ts = now()
                val item = InfoItem(
                    "notif:inv$i:$ts", InfoSourceKind.NOTIFICATION, "org.example", "Example",
                    "测试", "普通消息 $i", ts
                )
                visible.add(item)
                val row = hub.inbox.add(item, null, true, hub.config, ts, emptyList(), ts)
                assertNotNull("row inv$i must be accepted", row)
                val r = row!!
                hub.queue.enqueue(r)
                assertTrue("pending after enqueue iter=$i", hub.queue.pending(r.token))
                val reason = phases[rand.nextInt(phases.size)]
                val invalidateRes = runCatching { hub.queue.invalidate(reason) }
                assertTrue("invalidate threw ${invalidateRes.exceptionOrNull()} reason=$reason", invalidateRes.isSuccess)
                assertFalse("pending must clear after invalidate iter=$i", hub.queue.pending(r.token))
                val expected = if (hub.config.cloud == null || hub.config.paused) {
                    if (reason == CloudPhase.CHANGED) CloudPhase.CHANGED else CloudPhase.OFF
                } else {
                    if (reason == CloudPhase.OFF || reason == CloudPhase.CHANGED) CloudPhase.IDLE else reason
                }
                assertEquals("phase after invalidate reason=$reason", expected, hub.queue.phase)
                assertEquals("cloud cue cleared on invalidate", null, hub.inbox.entry(r.token)?.cloud)
                testScheduler.runCurrent()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 8. HubNotification: Android-dependent static audit marker
    // ---------------------------------------------------------------------

    @Test
    fun staticAuditMarker() {
        // HubNotification.kt depends on android.app.Notification and
        // androidx.core.app.NotificationCompat; no Android instance is created here.
        //
        // Static audit summary (full details in T26_CoreHub_2.md):
        //  - L9: group summary / INBOX permission gate returns before touching extras.
        //  - L10-19: extras access, EXTRA_TEXT_LINES type cast and MessagingStyle
        //    extraction are wrapped in runCatching { ... }.getOrNull(), so Android
        //    framework/type exceptions are swallowed and the post is dropped.
        //  - L16: latest.text?.toString()?.trim() is compared against untrimmed
        //    `original`; whitespace-only differences can reject a valid MessagingStyle
        //    post and drop the notification instead of falling back to item.timestamp.
        //  - L17: latest.timestamp can be 0/negative/future; downstream posted() and
        //    HubInbox.add() timestamp guards reject those silently (no crash).
        assertTrue("HubNotification static audit marker", true)
    }
}
