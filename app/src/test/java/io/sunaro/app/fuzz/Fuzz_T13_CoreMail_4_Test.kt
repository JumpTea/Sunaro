// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.mail.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import kotlin.random.Random

/**
 * T13_CoreMail_4 fuzz suite: RemoteDraft, ReplyOrigin, ReplyWriter, SentEvidence, WatchState.
 *
 * Pure JVM/Kotlin only. No Android Context/Bitmap/Uri/Log is touched; all IMAP traffic goes
 * through ByteArrayInputStream/ByteArrayOutputStream.
 */
class Fuzz_T13_CoreMail_4_Test {

    private companion object {
        const val SEED_REPLY_WRITER = 0x713001L
        const val SEED_REPLY_ORIGIN = 0x713002L
        const val SEED_WATCH_PLAN = 0x713003L
        const val SEED_WATCH_BOUNDARY = 0x713004L
        const val SEED_REMOTE_DRAFT = 0x713005L
        const val SEED_SENT_EVIDENCE = 0x713006L
        const val SEED_WATCH_WINDOW = 0x713007L
        const val SEED_CLOCK = 0x713008L

        const val MAX_UID = 4_294_967_295L
        val OPERATION: String = UUID.fromString("123e4567-e89b-12d3-a456-426614174000").toString()
        const val DRAFT_CODE = "Abcdefgh123"

        fun <T> shuffleCopy(values: List<T>, rnd: Random): List<T> {
            val copy = values.toMutableList()
            for (i in copy.lastIndex downTo 1) {
                val j = rnd.nextInt(i + 1)
                val value = copy[i]
                copy[i] = copy[j]
                copy[j] = value
            }
            return copy
        }

        val NASTY = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001B", "\u007F",
            "\u3000", "\u202E", "\u202A\u200F", "\uFEFF", "\uFFFD",
            "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
            "..", "../", "..\\", "../../etc/passwd", "/", "\\", ":", ".",
            "验证码", "动态密码", "password: x", "token=abc", "=?UTF-8?B?",
            "<a@b.com>", "a@qq.com", "%%", "%0d%0a", "null", "NaN", "Infinity",
            "-1", "9223372036854775808", "http://[::1", "\u0000://", "\u200B", "\u2028",
            "a\u0301", "ＡＢＣ／Ｄ", "您好，", "谢谢！", "感谢您的理解。", "。！？!?"
        )

        val SAFE_FOLDER_CHARS = Regex("""[A-Za-z0-9_&,+./ -]{1,180}""")
        val MESSAGE_ID = Regex("""<[A-Za-z0-9._+-]{1,128}@[A-Za-z0-9.-]{1,190}>""")
        val APPOINTMENT = Regex("""^您好，.*我这边可以，谢谢您的安排。$""")
    }

    // ------------------------------------------------------------------ helpers

    private fun Random.pick(values: List<String>): String = values[nextInt(values.size)]

    private fun Random.weird(maxLen: Int): String {
        if (maxLen <= 0) return ""
        val target = nextInt(maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard < target + 8) {
            guard++
            when (nextInt(14)) {
                0 -> sb.append(nextInt(0, 0x20).toChar())
                1 -> sb.append('\u0000')
                2 -> sb.append("😀")
                3 -> sb.append(if (nextBoolean()) '\uD83D' else '\uDE00')
                4 -> sb.append('\u202E')
                5 -> sb.append('\u3000')
                6, 7 -> sb.append(NASTY[nextInt(NASTY.size)])
                8 -> sb.append(nextInt(0x7F, 0x3000).toChar())
                else -> sb.append(nextInt(0x20, 0x7F).toChar())
            }
        }
        return if (sb.length > maxLen) sb.substring(0, maxLen) else sb.toString()
    }

    private fun makeAccount(
        id: String = "acc-1",
        address: String = "user@qq.com",
        version: String = "v-1",
        incoming: MailCheck = MailCheck.OK,
        outgoing: MailCheck = MailCheck.OK,
        paused: Boolean = false,
        alerts: Boolean = false,
        autoTo: String = "",
        watchId: String = "watch-1"
    ) = MailAccount(
        id = id, address = address, incoming = incoming, outgoing = outgoing, checkedAt = 0L,
        paused = paused, version = version, alerts = alerts, autoTo = autoTo, watchId = watchId
    )

    private fun makeDraft(
        to: String = "friend@qq.com",
        subject: String = "Hello",
        body: String = "Body"
    ) = MailDraft(to, subject, body)

    private fun makeSubmission(
        account: MailAccount,
        letter: MailDraft = makeDraft(),
        operation: String = OPERATION,
        created: Long = 1_700_000_000_000L
    ) = MailSubmission(account.address, letter, DispatchRecord(operation, account.version, created))

    private fun exchange(server: ByteArray): Pair<MailExchange, ByteArrayOutputStream> {
        val out = ByteArrayOutputStream()
        return MailExchange(ByteArrayInputStream(server), out) to out
    }

    private fun exchange(server: String): Pair<MailExchange, ByteArrayOutputStream> =
        exchange(server.toByteArray(Charsets.US_ASCII))

    private fun ascii(value: String) = value.toByteArray(Charsets.US_ASCII)

    private fun origin(
        account: MailAccount,
        validity: Long,
        uid: Long,
        recipient: String,
        messageId: String,
        ancestors: List<String> = emptyList()
    ) = ReplyOrigin(account.id, account.version, validity, uid, recipient, messageId, ancestors)

    // ------------------------------------------------------------------ 1. ReplyWriter

    @Test
    fun replyWriterMalformedCommandFuzz() {
        val rnd = Random(SEED_REPLY_WRITER)
        val violations = mutableListOf<String>()
        val commands = listOf(
            "拒绝", "婉拒", "谢绝", "请礼貌一点", "客气些", "简短一点", "精简",
            "确认收到", "表达感谢", "请求改期", "稍后确认", "先不承诺",
            "明天下午三点可以", "今天上午9:30有空", "周三晚上八点方便",
            "告诉他明天下午三点可以", "回复她：请确认", "告诉他，我明天有事",
            "什么", "什么好", "怎么回", "怎么说", "告诉他", "帮我", "请帮", "再改",
            "不要", "别发", "", " ", "！", "。", "。\n"
        )
        val bodies = listOf(
            "", " ", "您好，", "谢谢！", "您好，谢谢！", "您好，明天下午三点可以。",
            "不行，谢谢！", "改到周五可以吗？", "您好，不行。", "截止周五前回复",
            "上午9点到11点可以", "Thank you!", "感谢您的理解。", "您好，x感谢您的理解。"
        )

        repeat(300) { index ->
            val command = when (rnd.nextInt(6)) {
                0 -> rnd.pick(commands)
                1 -> rnd.pick(commands) + rnd.weird(24)
                2 -> rnd.weird(80)
                3 -> rnd.pick(commands) + "\n" + rnd.weird(20)
                4 -> rnd.weird(600)
                else -> rnd.pick(commands).repeat(rnd.nextInt(1, 4))
            }
            val previous = when (rnd.nextInt(5)) {
                0 -> ""
                1 -> rnd.pick(bodies)
                2 -> rnd.pick(bodies) + rnd.weird(40)
                3 -> rnd.weird(120)
                else -> rnd.pick(bodies) + rnd.pick(bodies)
            }
            val brief = rnd.nextBoolean()
            try {
                val result = ReplyWriter.draft(command, previous, brief)
                if (result != null && result.length > 8_000 + command.length) {
                    violations += "round $index output grew: ${result.length} vs ${command.length}"
                }
                // Directive outputs must never drop a negation/reschedule/deadline/range marker.
                if (command == "短一点" || command == "简短") {
                    if (previous.isNotBlank()) {
                        if (result == null) violations += "round $index shorten returned null for non-blank previous"
                        else if (!TemporalSemantics.preserves(previous, result)) {
                            violations += "round $index shorten dropped temporal marker: ${previous.take(60)} -> ${result.take(60)}"
                        }
                    }
                }
            } catch (t: Throwable) {
                violations += "round $index threw ${t::class.java.simpleName} for command=" +
                    command.take(40) + " previous=" + previous.take(40)
            }
            // Basic truth table on a subset of fuzz rounds.
            if (index % 25 == 0) {
                val decline = ReplyWriter.draft("拒绝")
                if (decline != "您好，很抱歉这次不太方便，谢谢您的理解。") {
                    violations += "round $index decline mismatch: $decline"
                }
                if (ReplyWriter.draft("请礼貌一点") != null) {
                    violations += "round $index polite without previous must be null"
                }
                val appt = ReplyWriter.draft("明天下午三点可以")
                if (appt != "您好，明天下午三点我这边可以，谢谢您的安排。") {
                    violations += "round $index appointment mismatch: $appt"
                }
            }
        }

        // Directed variant: courtesy rewriting must preserve temporal modifiers on large bodies.
        val markers = listOf("不行，", "改到周五，", "截止周五前，", "上午9点到11点，", "")
        repeat(100) { index ->
            val marker = markers[index % markers.size]
            val previous = "您好，" + marker + rnd.weird(120) + (if (index % 3 == 0) "感谢您的理解。" else "")
            try {
                val shortened = ReplyWriter.draft("短一点", previous, brief = true)
                assertNotNull("round $index shortened unexpectedly null", shortened)
                assertTrue(
                    "round $index shortened dropped temporal marker: $previous -> $shortened",
                    TemporalSemantics.preserves(previous, shortened!!)
                )
                val polished = ReplyWriter.draft("请礼貌一点", previous, brief = false)
                assertNotNull("round $index polished unexpectedly null", polished)
                assertTrue(
                    "round $index polished dropped temporal marker: $previous -> $polished",
                    TemporalSemantics.preserves(previous, polished!!)
                )
            } catch (t: Throwable) {
                violations += "directed round $index threw ${t::class.java.simpleName}: ${t.message}"
            }
        }

        assertTrue(
            "ReplyWriter violations (${violations.size}): " + violations.take(5).joinToString(" | "),
            violations.isEmpty()
        )
    }

    // ------------------------------------------------------------------ 2. ReplyWriter clock bounds

    @Test
    fun replyWriterInvalidClockFuzz() {
        val rnd = Random(SEED_CLOCK)
        val violations = mutableListOf<String>()
        val suffixes = listOf("可以", "有空", "没问题", "方便")
        val dayParts = listOf("", "今天", "明天", "后天", "周三", "上午", "下午", "晚上")

        repeat(200) { index ->
            val bad = when (index % 3) {
                0 -> rnd.nextInt(24, 100).toString() + rnd.pick(listOf("点", "点半", "点30分"))
                1 -> rnd.nextInt(1, 13).toString() + "点" + rnd.nextInt(60, 100) + "分"
                else -> rnd.nextInt(24, 100).toString() + rnd.pick(listOf(":", "：")) + rnd.nextInt(0, 100).toString().padStart(2, '0')
            }
            val command = rnd.pick(dayParts) + bad + rnd.pick(suffixes)
            val out = try {
                ReplyWriter.draft(command)
            } catch (t: Throwable) {
                violations += "round $index threw ${t::class.java.simpleName} on $command"
                null
            }
            if (out != null && APPOINTMENT.matches(out)) {
                violations += "round $index confirmed invalid clock '$command' as '$out'"
            }
        }

        assertTrue(
            "ReplyWriter accepted invalid clock values (${violations.size}): " +
                violations.take(5).joinToString(" | "),
            violations.isEmpty()
        )
    }

    // ------------------------------------------------------------------ 3. ReplyOrigin

    @Test
    fun replyOriginHeaderFuzz() {
        val rnd = Random(SEED_REPLY_ORIGIN)
        val violations = mutableListOf<String>()
        val account = makeAccount(id = "acc-1", version = "v-1", address = "user@qq.com")
        val validIds = listOf(
            "<m1@qq.com>", "<$OPERATION@qq.com>", "<a.b+c_d-e@sub.example.com>",
            "<x@y>", "<" + "a".repeat(128) + "@" + "b".repeat(190) + ">"
        )
        val invalidIds = listOf(
            "", "plain", "<@qq.com>", "<a@>", "<a b@qq.com>", "<a@qq.com>\r\nX: y",
            "<" + "a".repeat(129) + "@qq.com>", "<a@qq.com>>", "<<" + "a@qq.com>",
            "<a\u0000@qq.com>", "<😀@qq.com>", "<a@b..c>", "<a@-.-b>"
        )
        val froms = listOf(
            "user@qq.com", "Alice <user@qq.com>", "<user@qq.com>", "user@example.com",
            "Alice <other@qq.com>", "user@qq.com <evil@qq.com>", "", "user@qq.com, other@qq.com",
            "user@qq.com\u0000", "😀 <user@qq.com>", "a".repeat(400) + "<user@qq.com>"
        )
        val weirdValues = listOf(
            "", " ", "\u0000", "\u0001", "😀", "\uD83D", "<a@qq.com> other", "NIL", "null"
        )

        repeat(350) { index ->
            val lines = mutableListOf<String>()
            val validity = listOf(0L, 1L, 2L, MAX_UID, MAX_UID + 1, -1L, Long.MIN_VALUE, Long.MAX_VALUE)
                .random(rnd)
            val uid = listOf(0L, 1L, 2L, MAX_UID, MAX_UID + 1, -1L, Long.MIN_VALUE, Long.MAX_VALUE)
                .random(rnd)
            val folder = if (rnd.nextInt(14) == 0) listOf("Sent", "inbox", "INBOX ", "")[rnd.nextInt(4)] else "INBOX"

            if (rnd.nextInt(10) < 8) {
                val id = if (rnd.nextInt(5) == 0) invalidIds.random(rnd) else validIds.random(rnd)
                lines += "Message-ID: $id"
                if (rnd.nextInt(6) == 0) lines += "message-id: ${validIds.random(rnd)}"
            }
            if (rnd.nextInt(10) < 8) {
                val from = if (rnd.nextInt(6) == 0) weirdValues.random(rnd) else froms.random(rnd)
                lines += "From: $from"
                if (rnd.nextInt(9) == 0) lines += "From: ${froms.random(rnd)}"
            }
            if (rnd.nextInt(10) < 5) {
                val reply = if (rnd.nextInt(4) == 0) invalidIds.random(rnd) else froms.random(rnd)
                lines += "Reply-To: $reply"
                if (rnd.nextInt(10) == 0) lines += "Reply-To: ${froms.random(rnd)}"
            }
            if (rnd.nextInt(10) < 6) {
                val refs = when (rnd.nextInt(6)) {
                    0 -> (1..rnd.nextInt(1, 26)).joinToString(" ") { "<r$it@qq.com>" }
                    1 -> "<same@qq.com> <same@qq.com>"
                    2 -> "<parent@qq.com> <r2@qq.com>"
                    3 -> invalidIds.random(rnd)
                    4 -> " \t "
                    else -> ""
                }
                lines += "References: $refs"
                if (rnd.nextInt(10) == 0) lines += "References: <dup@qq.com>"
            }
            if (rnd.nextInt(10) < 3) {
                lines += "In-Reply-To: " + if (rnd.nextBoolean()) validIds.random(rnd) else invalidIds.random(rnd)
            }
            if (rnd.nextInt(5) == 0) {
                lines += rnd.pick(listOf("Subject: hi", "X-Junk: " + rnd.weird(30), ": empty name", "no-colon"))
            }
            if (lines.isEmpty()) lines += "Message-ID: ${validIds.random(rnd)}"
            val shuffledLines = shuffleCopy(lines, rnd)
            lines.clear()
            lines.addAll(shuffledLines)

            val unfolded = lines.joinToString("\r\n")
            // Sometimes fold a random line at a space, otherwise inject raw tail bytes.
            val folded = if (rnd.nextInt(5) == 0 && lines.isNotEmpty()) {
                val idx = rnd.nextInt(lines.size)
                lines.toMutableList().also {
                    val value = it[idx]
                    val split = value.indexOf(' ')
                    if (split in 0 until value.length - 1) {
                        it[idx] = value.substring(0, split) + "\r\n " + value.substring(split + 1)
                    }
                }.joinToString("\r\n")
            } else unfolded
            val bytes = if (rnd.nextInt(8) == 0) {
                folded.toByteArray(Charsets.UTF_8) + ByteArray(rnd.nextInt(0, 8)) { rnd.nextInt(0, 256).toByte() }
            } else folded.toByteArray(Charsets.US_ASCII)

            val header = InboxHeader(InboxKey("acc-1", "v-1", validity, folder), uid, "s", "f", "d")
            try {
                val parsed = ReplyOrigin.parse(header, bytes)
                if (parsed != null) {
                    if (folder != "INBOX") violations += "round $index parsed from folder=$folder"
                    if (parsed.accountId != "acc-1" || parsed.version != "v-1" ||
                        parsed.validity != validity || parsed.uid != uid) {
                        violations += "round $index identity mismatch"
                    }
                    if (!parsed.validTarget(parsed.replyTo)) {
                        violations += "round $index returned origin failing validTarget: ${parsed.replyTo} ${parsed.messageId}"
                    }
                    if (parsed.references.lastOrNull() != parsed.messageId) {
                        violations += "round $index references tail mismatch"
                    }
                    if (parsed.references.size > 21 || parsed.references.distinct().size != parsed.references.size) {
                        violations += "round $index references invalid size/dup: ${parsed.references.size}"
                    }
                    if (validity in 1..MAX_UID && uid in 1..MAX_UID &&
                        !parsed.current(account, parsed.replyTo)) {
                        violations += "round $index current() rejected in-range parsed origin"
                    }
                }
                val thread = ReplyOrigin.threadIds(unfolded)
                if (thread != null) {
                    if (!MESSAGE_ID.matches(thread.id)) violations += "round $index thread id malformed: ${thread.id.take(50)}"
                    if (thread.ancestors.size > 20) violations += "round $index thread ancestors > 20"
                    if (thread.id in thread.ancestors) violations += "round $index thread parent in ancestors"
                    if (thread.ancestors.distinct().size != thread.ancestors.size) {
                        violations += "round $index thread duplicate ancestors"
                    }
                    if (thread.ancestors.any { !MESSAGE_ID.matches(it) }) {
                        violations += "round $index thread ancestor malformed"
                    }
                } else if (index % 17 == 0) {
                    // Sanity: a single canonical Message-ID header alone always parses.
                    val solo = "<solo@qq.com>"
                    val t = ReplyOrigin.threadIds("Message-ID: $solo")
                    if (t == null || t.id != solo || t.ancestors.isNotEmpty()) {
                        violations += "round $index solo message-id failed to parse"
                    }
                }
            } catch (t: Throwable) {
                violations += "round $index threw ${t::class.java.simpleName}: ${t.message}"
            }
        }

        // Direct validTarget / threadIds boundary invariants.
        val goodId = "<good@qq.com>"
        val tooMany = (1..21).map { "<a$it@qq.com>" }
        val badOrigin = origin(account, 1, 1, "friend@qq.com", goodId, tooMany)
        assertFalse("validTarget must reject >20 ancestors", badOrigin.validTarget("friend@qq.com"))
        val dupOrigin = origin(account, 1, 1, "friend@qq.com", goodId, listOf("<a@qq.com>", "<a@qq.com>"))
        assertFalse("validTarget must reject duplicate ancestors", dupOrigin.validTarget("friend@qq.com"))
        val selfOrigin = origin(account, 1, 1, "friend@qq.com", goodId, listOf(goodId))
        assertFalse("validTarget must reject self-parent chain", selfOrigin.validTarget("friend@qq.com"))
        val longRefs = (1..40).joinToString(" ") { "<r$it@qq.com>" }
        val trimmed = ReplyOrigin.threadIds("Message-ID: $goodId\r\nReferences: $longRefs")
        assertNotNull("40 ancestors must be trimmed, not rejected", trimmed)
        assertEquals(20, trimmed!!.ancestors.size)
        assertEquals("<r1@qq.com>", trimmed.ancestors.first())
        assertNull(
            "parent repeated in References must not create chain",
            ReplyOrigin.threadIds("Message-ID: $goodId\r\nReferences: $goodId <r1@qq.com>")
        )

        assertTrue(
            "ReplyOrigin violations (${violations.size}): " + violations.take(5).joinToString(" | "),
            violations.isEmpty()
        )
    }

    // ------------------------------------------------------------------ 4. WatchState.plan

    @Test
    fun watchStatePlanFuzz() {
        val rnd = Random(SEED_WATCH_PLAN)
        val violations = mutableListOf<String>()
        val autoToList = listOf(
            "", "friend@qq.com", "noreply@qq.com", "no-reply@qq.com", "mailer-daemon@qq.com",
            "postmaster@163.com", "bad@", "a..b@qq.com", "Friend@QQ.COM", "x@example.com"
        )
        val messageIdPool = (1..8).map { "<m$it@qq.com>" }

        repeat(350) { index ->
            val now = 1_700_000_000_000L + rnd.nextLong(0, 5_000_000_000L)
            val alerts = rnd.nextBoolean()
            val account = makeAccount(
                id = "acc-1", version = "v-1", address = "user@qq.com",
                incoming = if (rnd.nextInt(10) == 0) MailCheck.NETWORK else MailCheck.OK,
                outgoing = if (rnd.nextInt(10) == 0) MailCheck.REJECTED else MailCheck.OK,
                paused = rnd.nextInt(15) == 0,
                alerts = alerts,
                autoTo = autoToList.random(rnd),
                watchId = if (rnd.nextInt(15) == 0) "" else "watch-1"
            )
            val prevValidity = listOf(0L, 5L, 6L, MAX_UID)[rnd.nextInt(4)]
            val prevUid = listOf(0L, 1L, 10L, 100L, MAX_UID)[rnd.nextInt(5)]
            val lastReply = if (rnd.nextBoolean()) now - rnd.nextLong(0, 200_000_000L) else 0L
            val messages = List(rnd.nextInt(0, 3)) { messageIdPool[rnd.nextInt(messageIdPool.size)] }.distinct()
            val previous = WatchState(
                validity = prevValidity, uid = prevUid, messages = messages,
                lastReply = lastReply, uncertain = rnd.nextInt(12) == 0, notice = rnd.pick(listOf("", "n1", "n2"))
            )

            val pageCheck = if (rnd.nextInt(12) == 0) MailCheck.NETWORK else MailCheck.OK
            val expired = rnd.nextInt(14) == 0
            val keyValidity = if (rnd.nextInt(3) == 0) prevValidity else listOf(1L, 5L, 6L, MAX_UID)[rnd.nextInt(4)]
            val key = InboxKey("acc-1", "v-1", keyValidity)
            val rows = mutableListOf<InboxHeader>()
            val rowCount = if (rnd.nextInt(10) == 0) 0 else rnd.nextInt(1, 7)
            if (rowCount > 0) {
                val top = listOf(MAX_UID, MAX_UID - 1, 500L, 200L, 150L, 50L)[rnd.nextInt(6)]
                val descending = (0 until rowCount).map { top - it }.filter { it >= 1L }.distinct()
                val uids = if (rnd.nextInt(12) == 0) shuffleCopy(descending, rnd) else descending
                for ((rowIndex, uid) in uids.withIndex()) {
                    val answered = rnd.nextInt(5) == 0
                    val originRecipient = if (rnd.nextInt(4) == 0) "other@qq.com" else account.autoTo
                    val originMessage = messageIdPool[rnd.nextInt(messageIdPool.size)]
                    val ancestors = if (rnd.nextInt(5) == 0) listOf("<p@qq.com>") else emptyList()
                    val originValidity = if (rnd.nextInt(5) == 0) keyValidity + 1 else keyValidity
                    val originUid = if (rnd.nextInt(5) == 0) uid + 1 else uid
                    val automaticOrigin = if (rnd.nextInt(4) == 0) null else origin(
                        account, originValidity, originUid, originRecipient, originMessage, ancestors
                    )
                    rows += InboxHeader(
                        key = key, uid = uid, subject = "s$rowIndex", from = "f$rowIndex", date = "d",
                        answeredFlag = answered, automaticOrigin = automaticOrigin
                    )
                }
            }
            val emptyInbox = if (rows.isEmpty() && rnd.nextInt(3) != 0) {
                InboxKey("acc-1", "v-1", listOf(1L, 5L, 6L, MAX_UID)[rnd.nextInt(4)])
            } else null
            val page = InboxPage(
                check = pageCheck, rows = rows, next = null, expired = expired,
                limited = rnd.nextBoolean(), emptyInbox = emptyInbox
            )
            val own = if (rnd.nextInt(5) == 0 && account.autoTo.isNotEmpty()) {
                listOf(account.autoTo.uppercase(), "user@qq.com")
            } else {
                listOf("user@qq.com")
            }

            try {
                val result = previous.plan(account, page, now, own)
                val impossible = account.paused || account.watchId.isBlank() ||
                    account.incoming != MailCheck.OK || pageCheck != MailCheck.OK ||
                    expired || rows.size > 100
                if (impossible && result != null) {
                    violations += "round $index plan accepted disabled/invalid page"
                    return@repeat
                }
                if (result == null) return@repeat
                val (next, submission) = result
                if (rows.isEmpty()) {
                    val empty = emptyInbox ?: run {
                        violations += "round $index empty page without emptyInbox produced result"
                        return@repeat
                    }
                    if (submission != null) violations += "round $index empty baseline produced submission"
                    if (next.validity != empty.validity || next.uid != 0L || next.notice != "") {
                        violations += "round $index empty baseline state mismatch: $next"
                    }
                    return@repeat
                }
                if (next.uid != rows.first().uid) {
                    violations += "round $index cursor did not advance to newest ${rows.first().uid}: ${next.uid}"
                }
                if (!alerts && next.notice != "") {
                    violations += "round $index notice generated while alerts disabled"
                }
                if (submission != null) {
                    val matched = rows.firstNotNullOfOrNull { row ->
                        val o = row.automaticOrigin
                        if (o != null && o.messageId == next.messages.lastOrNull() &&
                            row.uid == o.uid && !row.answeredFlag && row.uid > previous.uid) o else null
                    }
                    if (matched == null) violations += "round $index submission without matching row/origin"
                    if (!next.uncertain) violations += "round $index automatic submission left uncertain=false"
                    if (next.lastReply != now) violations += "round $index automatic submission did not stamp lastReply"
                    if (previous.uncertain) violations += "round $index uncertain state still auto-replied"
                    if (account.outgoing != MailCheck.OK) violations += "round $index auto-replied with outgoing!=OK"
                    if (previous.messages.size >= 256) violations += "round $index auto-replied at message cap"
                    if (previous.messages.contains(next.messages.lastOrNull())) {
                        violations += "round $index duplicate messageId reserved"
                    }
                    if (now - previous.lastReply < 86_400_000L) {
                        violations += "round $index auto-replied inside 24h throttle"
                    }
                    if (submission.sender != account.address || submission.record.version != account.version) {
                        violations += "round $index submission identity mismatch"
                    }
                    if (submission.letter.to != account.autoTo) {
                        violations += "round $index submission recipient mismatch"
                    }
                    if (submission.letter.bcc.isNotEmpty() || submission.letter.multiple) {
                        violations += "round $index automatic reply carried extra recipients"
                    }
                    if (next.messages.size != previous.messages.size + 1) {
                        violations += "round $index message reservation not appended exactly once"
                    }
                }
            } catch (t: Throwable) {
                violations += "round $index threw ${t::class.java.simpleName}: ${t.message}"
            }
        }

        // Deterministic baseline: no new mail -> null; newer mail -> advances cursor.
        val account = makeAccount(alerts = true, autoTo = "friend@qq.com")
        val key = InboxKey(account.id, account.version, 5)
        val page = InboxPage(MailCheck.OK, listOf(InboxHeader(key, 10, "s", "f", "d")))
        assertNull(WatchState(validity = 5, uid = 10).plan(account, page, 2_000_000_000_000L, emptyList()))
        val advanced = WatchState(validity = 5, uid = 9).plan(account, page, 2_000_000_000_000L, emptyList())
        assertNotNull(advanced)
        assertEquals(10L, advanced!!.first.uid)
        assertTrue(advanced.first.notice.isNotEmpty())

        assertTrue(
            "WatchState.plan violations (${violations.size}): " + violations.take(5).joinToString(" | "),
            violations.isEmpty()
        )
    }

    // ------------------------------------------------------------------ 5. WatchState boundary / overflow

    @Test
    fun watchStateBoundaryAuditFuzz() {
        val rnd = Random(SEED_WATCH_BOUNDARY)
        val violations = mutableListOf<String>()
        val invalidSenders = listOf(
            "", "user@example.com", "USER@QQ.COM", "user@qq.com ", " user@qq.com",
            "user@qq", "a..b@qq.com", "\u0000@qq.com", "user@163.com.evil", "user@qq.com\r\n"
        )
        val validAccount = makeAccount(
            id = "acc-1", version = "v-1", address = "user@qq.com",
            autoTo = "friend@qq.com", watchId = "watch-1"
        )
        val key = InboxKey("acc-1", "v-1", 5)
        val page = InboxPage(
            MailCheck.OK,
            listOf(
                InboxHeader(
                    key = key, uid = 2, subject = "s", from = "f", date = "d",
                    answeredFlag = false,
                    automaticOrigin = origin(validAccount, 5, 2, "friend@qq.com", "<m1@qq.com>")
                )
            )
        )

        repeat(200) { index ->
            if (index % 2 == 0) {
                // Malformed account.address can still satisfy ReplyOrigin.current(), then
                // MailSubmission's require(MailService.resolve(sender) != null) throws.
                val badAddress = invalidSenders[index % invalidSenders.size]
                val badAccount = validAccount.copy(address = badAddress)
                val previous = WatchState(validity = 5, uid = 1, lastReply = 0L)
                try {
                    val result = previous.plan(badAccount, page, 2_000_000_000_000L, emptyList())
                    if (result != null) { /* returning a plan is acceptable; we only flag crashes */ }
                } catch (t: Throwable) {
                    violations += "invalid sender '$badAddress' threw ${t::class.java.simpleName}: ${t.message}"
                }
            } else {
                // lastReply is far in the future of now, but signed subtraction wraps positive.
                val k2 = 1_000_000_000L + index
                val now = Long.MIN_VALUE
                val lastReply = Long.MAX_VALUE - k2
                val previous = WatchState(validity = 5, uid = 1, lastReply = lastReply)
                try {
                    val result = previous.plan(validAccount, page, now, emptyList())
                    val submission = result?.second
                    if (submission != null) {
                        violations += "overflow throttle: lastReply=$lastReply > now=$now still auto-replied " +
                            "(${submission.letter.to})"
                    }
                } catch (t: Throwable) {
                    violations += "extreme clock round $index threw ${t::class.java.simpleName}: ${t.message}"
                }
            }
            // Also probe random extreme Long values: plan must stay total on valid account.
            val extremeNow = listOf(Long.MIN_VALUE, Long.MAX_VALUE, 0L, -1L, 86_400_000L)[rnd.nextInt(5)]
            val extremeLast = listOf(Long.MIN_VALUE, Long.MAX_VALUE, 0L, -1L, 86_400_000L)[rnd.nextInt(5)]
            try {
                WatchState(validity = 5, uid = 1, lastReply = extremeLast)
                    .plan(validAccount.copy(autoTo = ""), page, extremeNow, emptyList())
            } catch (t: Throwable) {
                violations += "valid account extreme timestamps threw ${t::class.java.simpleName}: ${t.message}"
            }
        }

        assertTrue(
            "WatchState boundary violations (${violations.size}): " +
                violations.take(4).joinToString(" | "),
            violations.isEmpty()
        )
    }

    // ------------------------------------------------------------------ 6. RemoteDraft IMAP APPEND

    @Test
    fun remoteDraftAppendProtocolFuzz() {
        val rnd = Random(SEED_REMOTE_DRAFT)
        val violations = mutableListOf<String>()
        val account = makeAccount(address = "user@qq.com", version = "v-1")
        val baseMessage = makeSubmission(account)
        val folderNames = listOf(
            "", "Drafts", "INBOX", "inbox", "My Drafts", "../Drafts", ".", "..", "a/b",
            "a\"b", "a}b", "a{b", "a\\b", "a\tb", "a\u0001b", "草稿",
            "A".repeat(180), "A".repeat(181)
        )
        val flagSets = listOf(
            "\\Drafts", "\\drafts", "\\Drafts \\Seen", "\\Seen \\Drafts", "\\Drafts \\NoSelect",
            "\\Drafts \\NonExistent", "\\Seen", "", "\\drafts  \\Seen"
        )
        val delimiters = listOf("\"/\"", "\".\"", "\"\\\\\"", "NIL", "\"x\"")
        val readyChoices = listOf("+", "+ ready", "+ready", "+ ", " +", "", "D1 OK nope", "* OK", "D1 NO nope")
        val terminals = listOf(
            "D1 OK saved", "d1 ok saved", "D1 OK ", "D1 NO refused", "D1 BAD syntax",
            "* BYE closing", "* 1 LIST (\\Drafts) \"/\" \"x}\"", "", "UNKNOWN",
            "D1 OK", "D1 NO", "* NO [UNAVAILABLE]}"
        )

        fun folderAcceptable(flags: String, raw: String): Boolean {
            val name = raw.removeSurrounding("\"")
            val validPath = ".." !in name &&
                name.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
            return !raw.endsWith('}') &&
                "\\drafts" in flags.lowercase().split(' ') &&
                "\\noselect" !in flags.lowercase().split(' ') &&
                SAFE_FOLDER_CHARS.matches(name) && name.isNotBlank() && validPath &&
                !name.equals("INBOX", true) &&
                !(raw == name && ' ' in name)
        }

        repeat(300) { index ->
            val mode = index % 3
            val folderRow: String
            val ready: String
            val terminal: String
            val duplicateDraft: Boolean
            if (mode == 0) {
                val name = if (rnd.nextInt(3) == 0) folderNames.random(rnd) else {
                    // Keep raw row free of CR/LF/NUL so framing stays one line.
                    val len = rnd.nextInt(0, 20)
                    (0 until len).map {
                        "ABCxyz012_&,+./ -\"{}[]\u0001\u007F".random(rnd)
                    }.joinToString("")
                }
                val raw = if (rnd.nextBoolean()) "\"$name\"" else name
                val flags = flagSets.random(rnd)
                folderRow = "* LIST ($flags) ${delimiters.random(rnd)} $raw"
                ready = readyChoices.random(rnd)
                terminal = terminals.random(rnd)
                duplicateDraft = rnd.nextInt(12) == 0
            } else if (mode == 1) {
                folderRow = "* LIST (\\Drafts) \"/\" \"Drafts\""
                ready = readyChoices.random(rnd)
                terminal = terminals.random(rnd)
                duplicateDraft = false
            } else {
                folderRow = "* LIST (\\Drafts) \"/\" \"Drafts\""
                ready = rnd.pick(listOf("+", "+ ready"))
                terminal = terminals.random(rnd)
                duplicateDraft = false
            }
            val second = if (duplicateDraft) "* LIST (\\Drafts) \"/\" \"AnotherDrafts\"" else null
            val midCount = rnd.nextInt(0, 4)
            val server = buildString {
                if (second != null) append(second).append("\r\n")
                append(folderRow).append("\r\n")
                append("L1 OK list\r\n")
                append(ready).append("\r\n")
                repeat(midCount) { append("* 1 EXISTS\r\n") }
                append(terminal).append("\r\n")
            }
            val (exchange, out) = exchange(server)
            try {
                val result = try {
                    exchange.appendDraft(account, baseMessage)
                } catch (_: IOException) {
                    // A truncated untagged continuation is a protocol error; provider maps it to UNKNOWN.
                    RemoteDraft.UNKNOWN
                }
                val folderFlags = folderRow.substringAfter("(").substringBefore(")")
                val afterDelimiter = folderRow.substringAfter(") ", "")
                val folderRaw = delimiters.firstOrNull { afterDelimiter.startsWith("$it ") }
                    ?.let { afterDelimiter.substring(it.length + 1) } ?: ""
                val folderHasDrafts = "\\drafts" in folderFlags.lowercase().split(' ')
                val folderRowParsed = folderRaw.isNotEmpty() && !folderRow.endsWith('}')
                val singleRowAcceptable = !duplicateDraft && folderRowParsed && folderHasDrafts &&
                    folderAcceptable(folderFlags, folderRaw)
                // The injected duplicate row is the only \Drafts row when this row has no \Drafts flag.
                val duplicateOnlyAcceptable = duplicateDraft && folderRowParsed && !folderHasDrafts
                val acceptable = singleRowAcceptable || duplicateOnlyAcceptable
                val readyOk = ready == "+" || ready.startsWith("+ ")
                val expected = if (!acceptable) {
                    RemoteDraft.REFUSED
                } else if (!readyOk) {
                    RemoteDraft.REFUSED
                } else when {
                    terminal.startsWith("D1 OK ", true) -> RemoteDraft.SAVED
                    terminal.startsWith("D1 BAD ", true) || terminal.startsWith("D1 NO ", true) -> RemoteDraft.REFUSED
                    else -> RemoteDraft.UNKNOWN
                }
                if (result != expected) {
                    violations += "round $index expected $expected got $result row=$folderRow ready=$ready term=$terminal"
                }
                if (result == RemoteDraft.SAVED) {
                    val sent = out.toString("US-ASCII")
                    val target = Regex("""D1 APPEND "([^"]*)" \(\\Draft\) \{\d+}""")
                        .find(sent)?.groupValues?.get(1)
                    if (target == null) {
                        violations += "round $index SAVED without well-formed APPEND command"
                    } else {
                        if (!SAFE_FOLDER_CHARS.matches(target) || target.equals("INBOX", true)) {
                            violations += "round $index APPEND interpolated unsafe target: $target"
                        }
                        if ("\r\n" in target) violations += "round $index CRLF injected in target"
                    }
                }
            } catch (t: Throwable) {
                violations += "round $index threw ${t::class.java.simpleName}: ${t.message} row=$folderRow"
            }
        }

        // Bcc must be refused before any network command is written.
        val bccMessage = makeSubmission(account, makeDraft().copy(bcc = "secret@qq.com"))
        val (bccExchange, bccOut) = exchange("L1 OK\r\n+\r\nD1 OK\r\n")
        assertEquals(RemoteDraft.REFUSED, bccExchange.appendDraft(account, bccMessage))
        assertEquals(0, bccOut.size())

        // Sender/version mismatch must be refused before any command.
        val wrongVersionAccount = account.copy(version = "v-2")
        val (mismatchExchange, mismatchOut) = exchange("L1 OK\r\n")
        assertEquals(RemoteDraft.REFUSED, mismatchExchange.appendDraft(wrongVersionAccount, baseMessage))
        assertEquals(0, mismatchOut.size())

        assertTrue(
            "RemoteDraft violations (${violations.size}): " + violations.take(5).joinToString(" | "),
            violations.isEmpty()
        )
    }

    // ------------------------------------------------------------------ 7. SentEvidence IMAP verification

    @Test
    fun sentEvidenceProtocolFuzz() {
        val rnd = Random(SEED_SENT_EVIDENCE)
        val violations = mutableListOf<String>()
        val recipient = "friend@qq.com"
        val account = makeAccount(address = "user@qq.com", version = "v-1")
        val expectedMessageId = "<$OPERATION@qq.com>"

        // Part A: malformed operation / recipient / sender must short-circuit with no I/O.
        val badOperations = listOf(
            "", "not-a-uuid", OPERATION.uppercase(), " $OPERATION", "$OPERATION ", OPERATION + "x",
            "1-1-1-1-1", "\u0000", "00000000-0000-0000-0000-000000000000x", "😀"
        )
        val badRecipients = listOf(
            "", "friend", "friend@", "@qq.com", "a..b@qq.com", "a@qq", "a@qq.c",
            "a b@qq.com", "friend@qq.com\u0000", "../@qq.com", "😀@qq.com", "friend@qq.com,other@qq.com"
        )
        val badAccounts = listOf(
            "user@example.com", "USER@QQ.COM", "user@qq.com ", "user@qq", "a..b@qq.com",
            "", "\u0000@qq.com", "user@163.com.evil"
        )
        repeat(200) { index ->
            val op = if (index % 3 == 0) badOperations[(index / 3) % badOperations.size] else OPERATION
            val to = if (index % 3 == 1) badRecipients[(index / 3) % badRecipients.size] else recipient
            val addr = if (index % 3 == 2) badAccounts[(index / 3) % badAccounts.size] else "user@qq.com"
            val acc = account.copy(address = addr)
            val (exchange, out) = exchange(ByteArray(0))
            try {
                val result = exchange.checkSent(acc, op, to)
                if (result != SentEvidence.UNAVAILABLE) {
                    violations += "validation round $index expected UNAVAILABLE got $result op='$op' to='$to' addr='$addr'"
                }
                if (out.size() != 0) {
                    violations += "validation round $index wrote ${out.size()} bytes before rejecting input"
                }
            } catch (t: Throwable) {
                violations += "validation round $index threw ${t::class.java.simpleName}: ${t.message}"
            }
        }

        fun fetchSegment(uid: String, raw: String, beforeUid: Boolean): String {
            val bytes = ascii(raw)
            val len = bytes.size
            val row = if (beforeUid) {
                "* 1 FETCH (UID $uid BODY[HEADER.FIELDS (MESSAGE-ID FROM TO)] {$len}"
            } else {
                "* 1 FETCH (BODY[HEADER.FIELDS (MESSAGE-ID FROM TO)] {$len}"
            }
            val close = if (beforeUid) ")" else " UID $uid)"
            return row + "\r\n" + String(bytes, Charsets.US_ASCII) + close + "\r\n"
        }

        // Part B: search classification + header verification + framing mutations.
        repeat(300) { index ->
            val mode = index % 3
            try {
                if (mode == 0) {
                    val cases = listOf(
                        "* SEARCH\r\n" to SentEvidence.ABSENT,
                        "* SEARCH   \r\n" to SentEvidence.UNAVAILABLE,
                        "* SEARCH \t\r\n" to SentEvidence.UNAVAILABLE,
                        "* SEARCH 1 2\r\n" to SentEvidence.MULTIPLE,
                        "* SEARCH 0\r\n" to SentEvidence.UNAVAILABLE,
                        "* SEARCH $MAX_UID\r\n" to null, // single, needs Q2; not used in this mode
                        "* SEARCH 4294967296\r\n" to SentEvidence.UNAVAILABLE,
                        "* SEARCH abc\r\n" to SentEvidence.UNAVAILABLE,
                        "* SEARCH -1\r\n" to SentEvidence.UNAVAILABLE,
                        "* SEARCH 1  2\r\n" to SentEvidence.UNAVAILABLE,
                        "* SEARCH 01 02\r\n" to SentEvidence.MULTIPLE,
                        "* SEARCH 1\r\n* SEARCH 2\r\n" to SentEvidence.UNAVAILABLE,
                        "* FOO\r\n" to SentEvidence.UNAVAILABLE,
                        "* BYE\r\n" to SentEvidence.UNAVAILABLE,
                        "* SEARCH 1 2 3\r\n" to SentEvidence.MULTIPLE,
                        "* SEARCH +1\r\n" to SentEvidence.UNAVAILABLE
                    ).filter { it.second != null }
                    val (searchRows, expected) = cases[index % cases.size]
                    val server = "S0 OK done\r\n" + searchRows + "Q1 OK done\r\n"
                    val (exchange, _) = exchange(server)
                    val result = exchange.checkSent(account, OPERATION, recipient)
                    if (result != expected) {
                        violations += "search round $index rows=${searchRows.trim()} expected $expected got $result"
                    }
                } else if (mode == 1) {
                    val category = (index / 3) % 11
                    val raw = when (category) {
                        0 -> "Message-ID: $expectedMessageId\r\nFrom: <user@qq.com>\r\nTo: <$recipient>\r\n"
                        1 -> "From: Alice <user@qq.com>\r\nTo: Bob <$recipient>\r\nMessage-ID: $expectedMessageId\r\n"
                        2 -> "Message-ID: $expectedMessageId\r\nFrom: Alice\r\n <user@qq.com>\r\nTo: <$recipient>\r\n"
                        3 -> "Message-ID: $expectedMessageId\r\nFrom: <other@qq.com>\r\nTo: <$recipient>\r\n"
                        4 -> "Message-ID: $expectedMessageId\r\nFrom: <user@qq.com>\r\nTo: <other@qq.com>\r\n"
                        5 -> "Message-ID: <wrong@qq.com>\r\nFrom: <user@qq.com>\r\nTo: <$recipient>\r\n"
                        6 -> "Message-ID: $expectedMessageId\r\nMessage-ID: $expectedMessageId\r\nFrom: <user@qq.com>\r\nTo: <$recipient>\r\n"
                        7 -> "Message-ID: $expectedMessageId\r\nFrom: <user@qq.com>\r\nFrom: <user@qq.com>\r\nTo: <$recipient>\r\n"
                        8 -> "Message-ID: $expectedMessageId\r\nFrom: user@qq.com <evil@qq.com>\r\nTo: <$recipient>\r\n"
                        9 -> "Message-ID: ${expectedMessageId.uppercase()}\r\nFrom: <user@qq.com>\r\nTo: <$recipient>\r\n"
                        else -> "Message-ID: $expectedMessageId\r\nFrom: <user@qq.com>\r\nTo: <$recipient>\r\nX-Extra: whatever\r\n"
                    }
                    val expected = if (category in setOf(0, 1, 2, 10)) SentEvidence.MATCH else SentEvidence.UNAVAILABLE
                    val uidStr = (1L + rnd.nextLong(0, 1_000_000L)).toString()
                    val beforeUid = rnd.nextBoolean()
                    val server = buildString {
                        append("S0 OK done\r\n")
                        append("* SEARCH $uidStr\r\n")
                        append("Q1 OK done\r\n")
                        append(fetchSegment(uidStr, raw, beforeUid))
                        append("Q2 OK done\r\n")
                    }
                    val (exchange, _) = exchange(server)
                    val result = exchange.checkSent(account, OPERATION, recipient)
                    if (result != expected) {
                        violations += "header round $index category=$category beforeUid=$beforeUid expected $expected got $result raw=${raw.take(80)}"
                    }
                } else {
                    val kind = (index / 3) % 5
                    val uidStr = "42"
                    val goodRaw = "Message-ID: $expectedMessageId\r\nFrom: <user@qq.com>\r\nTo: <$recipient>\r\n"
                    val server = when (kind) {
                        0 -> {
                            val badLens = listOf("0", "4097", "-1", "abc", "999999999999999999999")
                            val badLen = badLens[index % badLens.size]
                            "S0 OK done\r\n* SEARCH $uidStr\r\nQ1 OK done\r\n" +
                                "* 1 FETCH (UID $uidStr BODY[HEADER.FIELDS (MESSAGE-ID FROM TO)] {$badLen}\r\n" +
                                "Q2 OK done\r\n"
                        }
                        1 -> {
                            // UID before literal disagrees with the searched UID.
                            "S0 OK done\r\n* SEARCH $uidStr\r\nQ1 OK done\r\n" +
                                "* 1 FETCH (UID 43 BODY[HEADER.FIELDS (MESSAGE-ID FROM TO)] {${ascii(goodRaw).size}}\r\n" +
                                goodRaw + ")\r\nQ2 OK done\r\n"
                        }
                        2 -> {
                            // Closing line after literal is malformed/mismatched.
                            "S0 OK done\r\n* SEARCH $uidStr\r\nQ1 OK done\r\n" +
                                "* 1 FETCH (UID $uidStr BODY[HEADER.FIELDS (MESSAGE-ID FROM TO)] {${ascii(goodRaw).size}}\r\n" +
                                goodRaw + " UID 999)\r\nQ2 OK done\r\n"
                        }
                        3 -> {
                            // Wrong header field list cannot match headerLine.
                            "S0 OK done\r\n* SEARCH $uidStr\r\nQ1 OK done\r\n" +
                                "* 1 FETCH (UID $uidStr BODY[HEADER.FIELDS (FROM)] {${ascii(goodRaw).size}}\r\n" +
                                goodRaw + ")\r\nQ2 OK done\r\n"
                        }
                        else -> {
                            // Trailing folded continuation is replaced by a space, still a mismatch.
                            "S0 OK done\r\n* SEARCH $uidStr\r\nQ1 OK done\r\n" +
                                "* 1 FETCH (UID $uidStr BODY[HEADER.FIELDS (MESSAGE-ID FROM TO)] {${ascii(goodRaw).size}}\r\n" +
                                goodRaw + " \r\nQ2 OK done\r\n"
                        }
                    }
                    val (exchange, _) = exchange(server)
                    val result = exchange.checkSent(account, OPERATION, recipient)
                    if (result != SentEvidence.UNAVAILABLE) {
                        violations += "framing round $index kind=$kind expected UNAVAILABLE got $result"
                    }
                }
            } catch (t: Throwable) {
                violations += "protocol round $index (mode=$mode) threw ${t::class.java.simpleName}: ${t.message}"
            }
        }

        assertTrue(
            "SentEvidence violations (${violations.size}): " + violations.take(5).joinToString(" | "),
            violations.isEmpty()
        )
    }

    // ------------------------------------------------------------------ 8. WatchState.WatchWindow

    @Test
    fun watchWindowFuzz() = runTest {
        val rnd = Random(SEED_WATCH_WINDOW)
        val violations = mutableListOf<String>()
        val account = makeAccount(
            id = "acc-1", version = "v-1", address = "user@qq.com",
            autoTo = "friend@qq.com", watchId = "watch-1"
        )
        val vault = object : MailVault {
            override fun load(): VaultSnapshot =
                VaultSnapshot(listOf(MailCredential(account, DRAFT_CODE)))
            override fun write(id: String, value: MailCredential?): Boolean = true
        }
        var firstPage: InboxPage = InboxPage(MailCheck.OK)
        val tails = mutableMapOf<List<Long>, InboxPage>()
        var pageCalls = 0
        val provider = object : MailProvider {
            override suspend fun check(channel: MailChannel, address: String, code: String): MailCheck = MailCheck.OK
            override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?): InboxPage {
                pageCalls++
                if (pageCalls > 10_000) error("page loop detected")
                return if (cursor == null) firstPage
                else tails[cursor.remaining] ?: InboxPage(MailCheck.UNSUPPORTED)
            }
        }
        val accounts = MailAccounts(vault, provider)

        repeat(200) { index ->
            val validity = 5L
            val key = InboxKey(account.id, account.version, validity)
            val totalNew = rnd.nextInt(1, 12)
            val top = 60L + rnd.nextInt(0, 60)
            val allUids = (0 until totalNew).map { top - it }.filter { it >= 1L }
            val firstCount = rnd.nextInt(1, minOf(5, allUids.size + 1))
            val firstUids = allUids.take(firstCount)
            val remaining = allUids.drop(firstCount)
            val previousUid = rnd.nextLong(0, top + 2)
            val previous = WatchState(validity = validity, uid = previousUid)

            val firstRows = firstUids.map { InboxHeader(key, it, "s", "f", "d") }
            val firstNext = if (remaining.isNotEmpty()) InboxCursor(key, remaining) else null

            val scenario = index % 10
            val enabled = scenario != 9
            val firstCheck = if (scenario == 6) MailCheck.NETWORK else MailCheck.OK
            val firstExpired = scenario == 7
            val firstKey = if (scenario == 8) key.copy(validity = validity + 1) else key
            val firstRowsAdjusted = if (scenario == 5) emptyList() else firstRows
            val firstPageRows = if (scenario == 8) firstRows.map {
                InboxHeader(firstKey, it.uid, it.subject, it.from, it.date)
            } else firstRowsAdjusted
            firstPage = InboxPage(
                check = firstCheck, rows = firstPageRows, next = firstNext,
                expired = firstExpired, limited = rnd.nextBoolean()
            )

            // Build valid tail chain keyed by the cursor.remaining the caller will send.
            tails.clear()
            val chunks = mutableListOf<List<Long>>()
            var cursorRemaining = remaining
            while (cursorRemaining.isNotEmpty()) {
                val take = rnd.nextInt(1, minOf(4, cursorRemaining.size + 1))
                chunks += cursorRemaining.take(take)
                cursorRemaining = cursorRemaining.drop(take)
            }
            val loopEntered = firstNext != null && firstNext.remaining.isNotEmpty() &&
                firstNext.remaining.first() > previousUid
            for (chunkIndex in chunks.indices) {
                val suffix = chunks.drop(chunkIndex).flatten()
                val chunk = chunks[chunkIndex]
                val rest = chunks.drop(chunkIndex + 1).flatten()
                val rows = chunk.map { InboxHeader(key, it, "t", "f", "d") }
                var tail = InboxPage(
                    check = MailCheck.OK, rows = rows,
                    next = if (rest.isNotEmpty()) InboxCursor(key, rest) else null
                )
                if (chunkIndex == 0 && loopEntered) {
                    tail = when (scenario) {
                        1 -> InboxPage(MailCheck.NETWORK, rows)
                        2 -> InboxPage(
                            MailCheck.OK,
                            rows.map { InboxHeader(key.copy(validity = validity + 1), it.uid, "t", "f", "d") }
                        )
                        3 -> InboxPage(MailCheck.OK, emptyList())
                        4 -> InboxPage(MailCheck.OK, rows.drop(1))
                        else -> tail
                    }
                }
                tails[suffix] = tail
            }

            // Expected classification.
            val tailMutated = scenario in setOf(1, 2, 3, 4) && loopEntered
            val expectedNull = tailMutated

            pageCalls = 0
            try {
                val result = accounts.watchWindow(account, previous) { enabled }
                if (!enabled) {
                    if (result != null) violations += "round $index disabled watchWindow returned page"
                    if (pageCalls != 0) violations += "round $index disabled watchWindow called provider"
                    return@repeat
                }
                if (firstRowsAdjusted.isEmpty()) {
                    if (result == null || result.rows.isNotEmpty() || result.check != firstCheck) {
                        violations += "round $index empty first page not returned unchanged"
                    }
                    if (pageCalls != 1) violations += "round $index empty first page extra provider calls=$pageCalls"
                    return@repeat
                }
                if (firstCheck != MailCheck.OK || firstExpired || scenario == 8) {
                    if (result == null || result.check != firstCheck || result.expired != firstExpired) {
                        violations += "round $index invalid/expired first page not returned unchanged"
                    }
                    if (pageCalls != 1) violations += "round $index invalid first page fetched tails=$pageCalls"
                    return@repeat
                }
                if (expectedNull) {
                    if (result != null) violations += "round $index mutation/blocked scenario returned non-null"
                    return@repeat
                }
                if (result == null) {
                    violations += "round $index valid chain unexpectedly returned null"
                    return@repeat
                }
                if (result.check != MailCheck.OK) violations += "round $index result check=${result.check}"
                if (result.rows.any { it.key != key }) violations += "round $index mixed keys in result"
                if (result.rows.zipWithNext().any { (a, b) -> a.uid <= b.uid }) {
                    violations += "round $index result rows not strictly descending"
                }
                if (result.rows.size > 100) violations += "round $index result rows > 100"
                if (result.next != null || result.expired || result.limited) {
                    violations += "round $index result leaked cursor/expired/limited flags"
                }
                // Compute expected rows from the same chunk chain.
                val expectedRows = firstRows.toMutableList()
                if (firstNext != null && firstNext.remaining.first() > previousUid) {
                    for (chunk in chunks) {
                        if (chunk.first() <= previousUid) break
                        expectedRows += chunk.map { InboxHeader(key, it, "t", "f", "d") }
                    }
                }
                if (result.rows.map { it.uid } != expectedRows.map { it.uid }) {
                    violations += "round $index rows mismatch expected=${expectedRows.map { it.uid }} got=${result.rows.map { it.uid }}"
                }
            } catch (t: Throwable) {
                violations += "round $index threw ${t::class.java.simpleName}: ${t.message}"
            }
        }

        assertTrue(
            "WatchWindow violations (${violations.size}): " + violations.take(5).joinToString(" | "),
            violations.isEmpty()
        )
    }
}
