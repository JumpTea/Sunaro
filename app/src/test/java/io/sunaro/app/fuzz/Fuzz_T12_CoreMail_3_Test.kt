// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.NotificationFilterConfig
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.hub.BusySlot
import io.sunaro.app.core.letters.AgentTaskState
import io.sunaro.app.core.letters.Letter
import io.sunaro.app.core.letters.LetterAccess
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.NimTool
import io.sunaro.app.core.letters.TaskKind
import io.sunaro.app.core.letters.TaskPhase
import io.sunaro.app.core.mail.DayBrief
import io.sunaro.app.core.mail.Delivery
import io.sunaro.app.core.mail.DispatchRecord
import io.sunaro.app.core.mail.DraftAttachment
import io.sunaro.app.core.mail.HomeMailRequest
import io.sunaro.app.core.mail.InboxHeader
import io.sunaro.app.core.mail.InboxKey
import io.sunaro.app.core.mail.MailAccount
import io.sunaro.app.core.mail.MailBody
import io.sunaro.app.core.mail.MailCheck
import io.sunaro.app.core.mail.MailDraft
import io.sunaro.app.core.mail.MailExchange
import io.sunaro.app.core.mail.MailFollow
import io.sunaro.app.core.mail.MailIntake
import io.sunaro.app.core.mail.MailMeetings
import io.sunaro.app.core.mail.MailPart
import io.sunaro.app.core.mail.MailReply
import io.sunaro.app.core.mail.MailReplyResult
import io.sunaro.app.core.mail.MailSubmission
import io.sunaro.app.core.mail.NimConnectors
import io.sunaro.app.core.mail.NimInput
import io.sunaro.app.core.mail.NimPlan
import io.sunaro.app.core.mail.NimRegistry
import io.sunaro.app.core.mail.PhoneAction
import io.sunaro.app.core.mail.ReplyOrigin
import io.sunaro.app.core.mail.TEXT_LIMIT
import io.sunaro.app.core.mail.TemporalSemantics
import io.sunaro.app.core.mail.hasActiveArrival
import io.sunaro.app.core.mail.localResult
import io.sunaro.app.core.mail.mayNotifyMail
import io.sunaro.app.core.mail.parseParts
import io.sunaro.app.core.mail.submit
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import kotlin.random.Random

/**
 * T12_CoreMail_3 fuzz suite: MailMeetings, MailParts, MailReply, MailSubmission,
 * NimConnectors, NimMailWorker, NimRegistry and PhoneActions.
 *
 * Pure JVM/Kotlin only. No Android Context/Intent/Uri/Bitmap/Log is touched; SMTP traffic
 * goes through ByteArrayInputStream/ByteArrayOutputStream.
 */
class Fuzz_T12_CoreMail_3_Test {

    private companion object {
        const val BASE_SEED = 0x7A12C003L
        const val SEED_PARTS = BASE_SEED + 1
        const val SEED_SUBMISSION = BASE_SEED + 2
        const val SEED_CONNECTORS = BASE_SEED + 3
        const val SEED_REGISTRY = BASE_SEED + 4
        const val SEED_PHONE = BASE_SEED + 5
        const val SEED_REPLY_MEETING = BASE_SEED + 6

        val NASTY = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001B", "\u007F",
            "\u0085", "\u00A0", "\u3000", "\u202E", "\u202A\u200F", "\u2066\u2069",
            "\uFEFF", "\uFFFD", "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D",
            "\uDE00b", "..", "../", "..\\", "/", "\\", ":", ".", "＠", "ＡＢＣ",
            "验证码", "动态密码", "password: x", "token=abc", "=?UTF-8?B?",
            "<a@b.com>", "a@qq.com", "%%", "%0d%0a", "null", "NaN", "Infinity",
            "-1", "9223372036854775808", "http://[::1", "\u200B", "\u2028", "\u2029",
            "a\u0301", "()", "\"", "{10}", "NIL", "\\", "TEXT", "PLAIN"
        )
    }

    // ------------------------------------------------------------------ helpers

    private fun Random.weird(maxLen: Int): String {
        if (maxLen <= 0) return ""
        val target = nextInt(maxLen + 1)
        if (target == 0) return ""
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

    private fun makeAccount(
        id: String = "acc1",
        address: String = "sample@qq.com",
        version: String = "v1",
        paused: Boolean = false,
        alerts: Boolean = false,
        watchId: String = ""
    ) = MailAccount(
        id = id, address = address, incoming = MailCheck.OK, outgoing = MailCheck.OK,
        checkedAt = 1L, paused = paused, version = version, alerts = alerts, watchId = watchId
    )

    // ------------------------------------------------------------------ 1. MailParts

    @Test
    fun fuzzMailPartsStructureAndSectionValidation() {
        val rng = Random(SEED_PARTS)
        val violations = mutableListOf<String>()
        val account = makeAccount()
        val header = InboxHeader(InboxKey(account.id, account.version, 88L), 3L, "Example", "", "")
        val badHeaders = listOf(
            header,
            InboxHeader(header.key.copy(folder = "Other"), 3L, "", "", ""),
            InboxHeader(header.key, 4L, "", "", ""),
            InboxHeader(header.key.copy(validity = 0L), 3L, "", "", "")
        )
        val sectionRegex = Regex("""[1-9]\d?(?:\.[1-9]\d?){0,3}""")
        val typeRegex = Regex("""[a-z0-9.+_-]{1,64}/[a-z0-9.+_-]{1,96}""")
        val majors = listOf("TEXT", "text", "APPLICATION", "IMAGE", "MESSAGE", "VIDEO", "x-vnd.custom")
        val subs = listOf("PLAIN", "plain", "CSV", "HTML", "octet-stream", "png", "rfc822", "bad space", "")
        val paramsPool = listOf(
            "NIL", "(\"CHARSET\" \"UTF-8\")", "(\"NAME\" \"a,b.csv\")",
            "(\"filename*\" \"UTF-8''%E6%B5%8B%E8%AF%95.csv\")",
            "(\"NAME\" \"=?UTF-8?B?5Lit5paH?=.csv\")",
            "(\"name\" \"../x\")", "(\"x\" \"y\" \"name\" \"z\")",
            "(\"NAME\" \"\")", "(\"NAME\" \"a\u0000b\")"
        )
        val dispositions = listOf(
            "NIL", "(\"ATTACHMENT\" (\"FILENAME\" \"a,b.csv\"))", "(\"INLINE\" NIL)",
            "(\"attachment\" (\"filename*\" \"UTF-8''a%2Fb.txt\"))", "(\"\")", "(\"ATTACHMENT\")",
            "(\"inline\" (\"filename\" \"x.txt\"))"
        )
        val encodings = listOf("7BIT", "BASE64", "quoted-printable", "8bit", "binary", "x-unknown", "")
        val sizes = listOf("0", "5", "45", "65536", "65537", "-1", "+5", "abc", "999999999999999999999")

        fun leaf(): String {
            val major = majors[rng.nextInt(majors.size)]
            val sub = subs[rng.nextInt(subs.size)]
            val params = paramsPool[rng.nextInt(paramsPool.size)]
            val enc = encodings[rng.nextInt(encodings.size)]
            val size = sizes[rng.nextInt(sizes.size)]
            val disposition = dispositions[rng.nextInt(dispositions.size)]
            val base = "(\"$major\" \"$sub\" $params NIL NIL \"$enc\" $size"
            return if (major.equals("text", true)) "$base 1 NIL $disposition)"
            else "$base NIL $disposition)"
        }

        fun node(depth: Int): String {
            if (depth <= 0 || rng.nextInt(4) == 0) return leaf()
            val count = rng.nextInt(1, 4)
            val children = (1..count).joinToString(" ") { node(depth - 1) }
            val subtype = listOf("MIXED", "ALTERNATIVE", "RELATED", "mixed", "SIGNED", "")[rng.nextInt(6)]
            val extra = if (rng.nextBoolean()) " NIL (\"ATTACHMENT\" NIL)" else ""
            return "($children \"$subtype\"$extra)"
        }

        val mutationTokens = listOf(")", "(", "\"", "{10}", " trailing", " NIL", " ", "\\", "\u0000", "TEXT", ";", "()", "\r\n")
        repeat(320) { round ->
            var raw = node(3)
            repeat(rng.nextInt(0, 4)) {
                when (rng.nextInt(6)) {
                    0 -> raw += mutationTokens[rng.nextInt(mutationTokens.size)]
                    1 -> if (raw.isNotEmpty()) raw = raw.dropLast(rng.nextInt(1, minOf(3, raw.length) + 1))
                    2 -> {
                        val at = rng.nextInt(raw.length + 1)
                        raw = raw.substring(0, at) + mutationTokens[rng.nextInt(mutationTokens.size)] + raw.substring(at)
                    }
                    3 -> raw = raw.replaceFirst("\"PLAIN\"", listOf("\"plain\"", "\"\"", "\"p l a i n\"", "\"PLAIN\"").let { it[rng.nextInt(it.size)] })
                    4 -> raw = raw.replaceFirst("\"MIXED\"", listOf("\"MIXED\"", "\"mixed\"", "\"SIGNED\"", "\"\"", "\"ALTERNATIVE\"").let { it[rng.nextInt(it.size)] })
                    else -> if (raw.isNotEmpty()) {
                        val at = rng.nextInt(raw.length)
                        raw = raw.substring(0, at) + mutationTokens[rng.nextInt(mutationTokens.size)] + raw.substring(at + 1)
                    }
                }
            }
            val parts = try {
                parseParts(header, raw)
            } catch (t: Throwable) {
                violations += "parseParts threw on round $round for <${raw.take(80)}>: ${t::class.simpleName}: ${t.message}"
                null
            }
            if (parts != null) {
                if (parts.size !in 1..32) violations += "round $round returned ${parts.size} parts"
                val sections = parts.map { it.section }
                if (sections.size != sections.toSet().size) {
                    violations += "round $round duplicate sections $sections for <${raw.take(60)}>"
                }
                for (part in parts) {
                    if (part.key != header.key || part.uid != header.uid) {
                        violations += "round $round part key/uid mismatch"
                    }
                    if (!sectionRegex.matches(part.section)) {
                        violations += "round $round invalid generated section '${part.section}'"
                    }
                    if (!part.belongsTo(header)) {
                        violations += "round $round generated part '${part.section}' does not belongTo header"
                    }
                    if (!typeRegex.matches(part.type)) {
                        violations += "round $round accepted invalid media type '${part.type}'"
                    }
                    val expectedReadable = part.size in 0..TEXT_LIMIT.toLong() &&
                        part.type in setOf("text/plain", "text/csv") &&
                        part.encoding in setOf("base64", "quoted-printable", "7bit", "8bit")
                    if (part.readable != expectedReadable) {
                        violations += "round $round readable mismatch for type=${part.type} size=${part.size} enc=${part.encoding}"
                    }
                    val name = part.displayName
                    if (name != null) {
                        if (name.isEmpty() || name.length > 120 || hasUnpairedSurrogate(name)) {
                            violations += "round $round invalid displayName length=${name.length}"
                        }
                    }
                }
            }
        }

        // Direct MailPart.belongsTo fuzz with arbitrary section strings.
        repeat(220) { round ->
            val h = badHeaders[rng.nextInt(badHeaders.size)]
            val section = when (rng.nextInt(5)) {
                0 -> listOf("1", "1.1", "1.2.3.4", "32", "99.99.99.99")[rng.nextInt(5)]
                1 -> listOf("0", "01", "1.", ".1", "1..2", "1.1.1.1.1", "100", "1.a", " 1", "1 ")[rng.nextInt(10)]
                else -> rng.weird(20)
            }
            val key = if (rng.nextInt(5) == 0) h.key.copy(folder = "Other") else h.key
            val uid = if (rng.nextInt(5) == 0) h.uid + 1 else h.uid
            val part = MailPart(key, uid, section, "text/plain", 5L, false, "7bit")
            val expected = key == h.key && uid == h.uid && sectionRegex.matches(section)
            if (part.belongsTo(h) != expected) {
                violations += "round $round belongsTo mismatch for section='$section' keyMatch=${key == h.key} uidMatch=${uid == h.uid}"
            }
        }
        assertTrue(
            "MailParts fuzz violations (${violations.size}): " + violations.take(5).joinToString(" | "),
            violations.isEmpty()
        )
    }

    // ------------------------------------------------------------------ 2. MailSubmission / SMTP state machine

    @Test
    fun fuzzMailSubmissionWireAndSmtpDeliveryStateMachine() {
        val rng = Random(SEED_SUBMISSION)
        val violations = mutableListOf<String>()
        val account = makeAccount()
        val recipients = listOf(
            "team@example.org", "user.name+tag@example.co.uk", "a_b-c'd@sub.example.org",
            "first.last@abc-def.com", "x@y.io"
        )
        val bodies = listOf(
            "hello", "line1\r\nline2", "line1\nline2", "第一行\n.\n第二行", "😀 body\r\n",
            "a".repeat(500), "未发送", "   ", "验证码 123456", "", ".", "a\u0000b"
        )
        val subjects = listOf(
            "Hello", "会议确认一起讨论下周的方案🌤", "😀😀😀", "Re: test", "a".repeat(80),
            "主题 " + "😀".repeat(10), "a".repeat(12) + "😀tail", "验证码", "   ", "line\r\nbreak"
        )
        val replyIds = listOf(
            "<Parent-1@example.org>", "<a.b+c@example.com>", "<bad id@example.org>", "", "<x@y>"
        )
        val attachment = runCatching { DraftAttachment("plan.csv", "a,b\r\n1,2") }.getOrNull()
        val createdPool = listOf(0L, 1_700_000_000_000L, -1L, 253_402_300_799_999L)
        val smtpLines = listOf(
            "250 ok", "250-accepted", "250 queued", "354 start", "354-go", "550 denied",
            "450 later", "221 bye", "250", "bogus", "25", "250x", "251 ok", "* BYE gone",
            "354", "250-ok-but-500-mismatch", "421 try later"
        )

        repeat(300) { round ->
            val to = if (rng.nextInt(8) == 0) "bad" else recipients[rng.nextInt(recipients.size)]
            val draft = MailDraft(
                to = to,
                subject = subjects[rng.nextInt(subjects.size)],
                body = bodies[rng.nextInt(bodies.size)],
                extraTo = if (rng.nextInt(10) == 0) "second@example.org" else "",
                cc = if (rng.nextInt(10) == 0) "copy@example.org" else "",
                bcc = if (rng.nextInt(10) == 0) "private@example.org" else "",
                attachment = if (rng.nextInt(8) == 0) attachment else null
            )
            val operation = if (rng.nextInt(12) == 0) "not-a-uuid" else UUID.randomUUID().toString()
            val record = DispatchRecord(operation, account.version, createdPool[rng.nextInt(createdPool.size)])
            val reply = if (rng.nextInt(4) == 0) {
                ReplyOrigin(
                    account.id, account.version, 1L, 42L,
                    draft.to.ifBlank { "team@example.org" }, replyIds[rng.nextInt(replyIds.size)]
                )
            } else null
            val built = runCatching { MailSubmission(account.address, draft, record, reply) }
            if (built.isFailure) {
                if (built.exceptionOrNull() !is IllegalArgumentException) {
                    violations += "round $round constructor threw ${built.exceptionOrNull()!!::class.simpleName}"
                }
                return@repeat
            }
            val message = built.getOrThrow()
            val wire = try {
                message.wire()
            } catch (t: Throwable) {
                violations += "round $round wire() threw ${t::class.simpleName}: ${t.message}"
                return@repeat
            }
            if (!wire.endsWith("\r\n.")) violations += "round $round wire missing terminator"
            if (!wire.all { it.code < 128 }) violations += "round $round wire contains non-ASCII"
            val withoutCrlf = wire.replace("\r\n", "")
            if ('\r' in withoutCrlf || '\n' in withoutCrlf) {
                violations += "round $round wire contains lone CR/LF"
            }
            val wireLines = wire.split("\r\n")
            if (wireLines.count { it == "." } != 1) {
                violations += "round $round wire has ${wireLines.count { it == "." }} dot-terminator lines"
            }
            if (wireLines.any { it.startsWith("Bcc:", ignoreCase = true) }) {
                violations += "round $round wire leaked Bcc header"
            }
            if (draft.bcc.isNotEmpty() && draft.validTo && draft.bcc in wire) {
                violations += "round $round wire leaked blind-copy address"
            }
            val subjectStart = wire.indexOf("Subject: ")
            val subjectEnd = wire.indexOf("\r\nMIME-Version: ", subjectStart)
            if (subjectStart < 0 || subjectEnd <= subjectStart) {
                violations += "round $round missing Subject/MIME-Version boundary"
            } else {
                val encoded = wire.substring(subjectStart + "Subject: ".length, subjectEnd)
                val decoded = Regex("""=\?UTF-8\?B\?([^?]*)\?=""")
                    .findAll(encoded)
                    .joinToString("") { match ->
                        Base64.getDecoder().decode(match.groupValues[1]).toString(Charsets.UTF_8)
                    }
                if (decoded != draft.subject) {
                    violations += "round $round folded subject roundtrip mismatch: <$decoded> != <${draft.subject}>"
                }
            }
            if (reply != null && "In-Reply-To: ${reply.messageId}" !in wire) {
                violations += "round $round missing In-Reply-To for valid reply"
            }

            // SMTP challenge/response state machine with random malformed server replies.
            val lineCount = rng.nextInt(1, 30)
            val server = buildString {
                repeat(lineCount) { append(smtpLines[rng.nextInt(smtpLines.size)]).append("\r\n") }
            }
            val out = ByteArrayOutputStream()
            var transmitted = 0
            val delivery = try {
                MailExchange(ByteArrayInputStream(server.toByteArray(Charsets.US_ASCII)), out)
                    .submit(message) { transmitted++ }
            } catch (_: IOException) {
                null
            } catch (t: Throwable) {
                violations += "round $round submit threw non-IO ${t::class.simpleName}: ${t.message}"
                null
            }
            if (delivery != null) {
                val outText = out.toString("US-ASCII")
                val hasDataCommand = outText.split("\r\n").any { it == "DATA" }
                if (transmitted !in 0..1) violations += "round $round transmitted=$transmitted"
                if (transmitted == 1 && !hasDataCommand) {
                    violations += "round $round transmitted payload without DATA command"
                }
                when (delivery) {
                    Delivery.ACCEPTED -> {
                        if (transmitted != 1) violations += "round $round accepted with transmitted=$transmitted"
                        if (!outText.endsWith("\r\n.\r\n")) violations += "round $round accepted payload missing final dot"
                    }
                    Delivery.UNKNOWN -> {
                        if (transmitted != 1) violations += "round $round unknown without post-DATA transmission"
                    }
                    Delivery.NOT_SENT -> {
                        if (transmitted != 0) violations += "round $round NOT_SENT after transmitting data"
                    }
                    Delivery.REJECTED -> {
                        if (transmitted !in 0..1) violations += "round $round invalid transmitted=$transmitted for rejection"
                    }
                    else -> Unit
                }
                if (transmitted == 0 && outText.contains("\r\n.\r\n")) {
                    violations += "round $round sent terminating dot before transmitting()"
                }
            }
        }

        // Automatic contextual replies: untrusted text selects a fixed response only.
        val origin = ReplyOrigin(account.id, account.version, 1L, 42L, "team@example.org", "<p@example.org>")
        val automatic = MailSubmission(
            account.address,
            MailDraft(origin.replyTo, "收到来信", "您好，邮件已收到。这是自动回执，请勿回复。"),
            DispatchRecord(UUID.randomUUID().toString(), account.version, 1_700_000_000_000L),
            origin,
            automatic = true
        )
        repeat(120) { round ->
            val text = listOf("明天开会吗", "请问什么时候", "你好", "", "   ", "hello", "取消会议？")[rng.nextInt(7)]
            val reply = if (rng.nextInt(3) == 0) ReplyOrigin(
                account.id, account.version, 1L, 42L, "team@example.org", "<other@example.org>"
            ) else origin
            val content = when (rng.nextInt(8)) {
                0 -> null
                1 -> MailBody(MailCheck.OK, text, expired = true, reply = origin)
                2 -> MailBody(MailCheck.NETWORK, text, reply = origin)
                3 -> MailBody(MailCheck.OK, text, reply = reply)
                else -> MailBody(MailCheck.OK, text, reply = origin)
            }
            val result = try {
                automatic.contextual(content)
            } catch (t: Throwable) {
                violations += "round $round contextual threw ${t::class.simpleName}: ${t.message}"
                null
            }
            val expectOk = content != null && !content.expired && content.check == MailCheck.OK &&
                content.reply?.sameMessage(origin) == true && content.text?.isNotBlank() == true
            if (expectOk) {
                if (result == null) {
                    violations += "round $round contextual returned null for valid content"
                } else {
                    if (!result.letter.body.endsWith("这是自动回执，请勿回复。")) {
                        violations += "round $round contextual body missing fixed notice"
                    }
                    if (!result.wire().startsWith("Auto-Submitted: auto-replied\r\n")) {
                        violations += "round $round automatic wire missing Auto-Submitted"
                    }
                }
            } else if (result != null) {
                violations += "round $round contextual accepted invalid content"
            }
        }

        assertTrue(
            "MailSubmission fuzz violations (${violations.size}): " + violations.take(5).joinToString(" | "),
            violations.isEmpty()
        )
    }

    // ------------------------------------------------------------------ 3. NimConnectors / CalendarWindow / TemporalSemantics

    @Test
    fun fuzzNimConnectorsWindowDateChoiceAndTemporal() {
        val rng = Random(SEED_CONNECTORS)
        val violations = mutableListOf<String>()
        val today = LocalDate.of(2026, 12, 20)
        val zones = listOf(ZoneOffset.UTC, ZoneId.of("Asia/Shanghai"), ZoneId.of("America/New_York"))

        val days = listOf("今天", "明天", "后天")
        val parts = listOf("", "上午", "下午", "晚上", "早上", "中午")
        val times = listOf(
            "三点", "3点", "15:30", "三点半", "9点5分", "十点", "两点", "12点", "0点", "25:00",
            "3点20", "三点二十分", "三点一刻", "三点零五分", "十二点", "23:59", "九点半"
        )
        val suffixes = listOf("有空吗", "有冲突吗", "忙不忙", "有空档吗", "有没有空", "有哪些空档", "空闲吗", "有空吗？", "")
        val connectors = listOf("", "或", "到", "和", "还是", "，")
        val tzCues = listOf("北京时间", "UTC", "当地时间", "美东时间", "PST", "GMT", "JST")
        val tzPattern = Regex(
            """时区|北京时间|当地时间|美东时间|美西时间|东部时间|西部时间|太平洋时间|东京时间|伦敦时间|(?<![A-Za-z])(?:UTC|GMT|PST|EST|CST|JST|CET|BST)(?![A-Za-z])""",
            RegexOption.IGNORE_CASE
        )
        val periodWords = listOf("上午", "下午", "晚上")

        repeat(300) { round ->
            val zone = zones[rng.nextInt(zones.size)]
            val input = when (rng.nextInt(7)) {
                0 -> days[rng.nextInt(days.size)] + parts[rng.nextInt(parts.size)] + times[rng.nextInt(times.size)] + suffixes[rng.nextInt(suffixes.size)]
                1 -> days[rng.nextInt(days.size)] + periodWords[rng.nextInt(periodWords.size)] + "有空吗"
                2 -> {
                    val a = days[rng.nextInt(days.size)] + parts[rng.nextInt(parts.size)] + times[rng.nextInt(times.size)]
                    val b = if (rng.nextBoolean()) days[rng.nextInt(days.size)] + parts[rng.nextInt(parts.size)] + times[rng.nextInt(times.size)]
                    else parts[rng.nextInt(parts.size)] + times[rng.nextInt(times.size)]
                    a + connectors[rng.nextInt(connectors.size)] + b + suffixes[rng.nextInt(suffixes.size)]
                }
                3 -> days[rng.nextInt(days.size)] + parts[rng.nextInt(parts.size)] + suffixes[rng.nextInt(suffixes.size)]
                4 -> (if (rng.nextBoolean()) "请帮我" else "") +
                    days[rng.nextInt(days.size)] + (if (rng.nextBoolean()) "的" else "") + "空档" + suffixes[rng.nextInt(suffixes.size)]
                5 -> days[rng.nextInt(days.size)] + parts[rng.nextInt(parts.size)] + times[rng.nextInt(times.size)] +
                    suffixes[rng.nextInt(suffixes.size)] + " " + tzCues[rng.nextInt(tzCues.size)]
                else -> rng.weird(80)
            }
            val hasTz = tzPattern.containsMatchIn(input)
            val window = try {
                NimConnectors.window(input, today, zone)
            } catch (t: Throwable) {
                violations += "round $round window threw ${t::class.simpleName} on <${input.take(80)}>: ${t.message}"
                null
            }
            if (window != null) {
                if (hasTz) violations += "round $round accepted timezone-qualified input <${input.take(80)}>"
                if (window.zone != zone) violations += "round $round window zone mismatch"
                if (window.start >= window.end) violations += "round $round invalid window start>=end"
                if (window.gapMinutes !in setOf(0, 30, 60)) violations += "round $round gapMinutes=${window.gapMinutes}"
                if (window.label.isBlank()) violations += "round $round blank window label"
                try {
                    val unknown = window.openings(null, window.start)
                    if (unknown.isBlank()) violations += "round $round blank openings(null)"
                    val free = window.openings(emptyList(), window.start)
                    if (free.isBlank()) violations += "round $round blank openings(empty)"
                } catch (t: Throwable) {
                    violations += "round $round openings threw ${t::class.simpleName}: ${t.message}"
                }
            }

            // TemporalSemantics preservation invariants.
            val temporalText = buildString {
                repeat(rng.nextInt(0, 6)) {
                    append(listOf(
                        "明天", "下午", "三点", "不行", "改到", "之前", "截止", "三点到五点",
                        "回复", "前", " ", "，", rng.weird(8)
                    )[rng.nextInt(13)])
                }
            }
            try {
                if (!TemporalSemantics.preserves(temporalText, temporalText)) {
                    violations += "round $round preserves(text,text) was false"
                }
                val noCategory = !TemporalSemantics.negatedOrRescheduled(temporalText) &&
                    !TemporalSemantics.deadline.containsMatchIn(temporalText) &&
                    !TemporalSemantics.range.containsMatchIn(temporalText)
                if (TemporalSemantics.preserves(temporalText, "") != noCategory) {
                    violations += "round $round preserves(text,empty) inconsistency"
                }
                if (TemporalSemantics.blocksTime(temporalText) != !noCategory) {
                    violations += "round $round blocksTime inconsistency"
                }
            } catch (t: Throwable) {
                violations += "round $round TemporalSemantics threw ${t::class.simpleName}: ${t.message}"
            }
        }

        // DateChoice structural / applyTo invariants.
        val baseNow = Instant.parse("2026-12-20T00:00:00Z").toEpochMilli()
        val bodyTokens = listOf(
            "会议", "开会", "讨论", "下午三点", "3:00", "明天下午三点", "今天下午三点", "昨天下午三点",
            "周一下午三点", "礼拜四下午三点", "2020年1月1日下午三点", "2026年12月31日下午三点",
            "明天下午三点不行，改周四上午", "下午三点或四点", "2026-12-18 14:30", "2030年12月18日 14:30",
            " ", "，", "二十分", "下午三点二十分", "12:00", "03:00", "25:00"
        )
        repeat(260) { round ->
            val zone = zones[rng.nextInt(zones.size)]
            val now = baseNow + rng.nextLong(-86_400_000L * 40, 86_400_000L * 40)
            val body = buildString {
                repeat(rng.nextInt(1, 7)) { append(bodyTokens[rng.nextInt(bodyTokens.size)]) }
            }
            val draft = MailDraft("a@example.org", if (rng.nextBoolean()) "会议" else "安排", body)
            val choice = try {
                NimConnectors.dateChoice(draft, now, zone)
            } catch (t: Throwable) {
                violations += "round $round dateChoice threw ${t::class.simpleName} on <${body.take(100)}>: ${t.message}"
                null
            }
            if (choice != null) {
                val expectedDay = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
                if (choice.localDay != expectedDay) violations += "round $round localDay mismatch"
                if (choice.zone != zone) violations += "round $round choice zone mismatch"
                if (choice.start !in 0..body.length || choice.end !in choice.start..body.length) {
                    violations += "round $round choice range ${choice.start}..${choice.end} outside body ${body.length}"
                } else {
                    val applied = try {
                        choice.applyTo(body, choice.next)
                    } catch (t: Throwable) {
                        violations += "round $round applyTo threw ${t::class.simpleName}: ${t.message}"
                        null
                    }
                    if (applied != null) {
                        val replacement = choice.next.toString() + " "
                        val expected = body.substring(0, choice.start) + replacement + body.substring(choice.end)
                        if (applied != expected) {
                            violations += "round $round applyTo mismatch"
                        }
                    }
                }
            }
        }

        // Deterministic defect probes (expected to be exposed).
        val minuteExpected = Instant.parse("2026-12-21T15:20:00Z").toEpochMilli()
        for (text in listOf("明天下午3点20有空吗", "明天下午三点二十分有空吗")) {
            val parsed = NimConnectors.window(text, today, ZoneOffset.UTC)
            if (parsed != null && parsed.start != minuteExpected) {
                violations += "DEFECT window minute dropped: <$text> -> ${Instant.ofEpochMilli(parsed.start).atZone(ZoneOffset.UTC).toLocalTime()} label=${parsed.label}"
            }
        }
        val quarterExpected = Instant.parse("2026-12-21T15:15:00Z").toEpochMilli()
        NimConnectors.window("明天下午三点一刻有空吗", today, ZoneOffset.UTC)?.let { parsed ->
            if (parsed.start != quarterExpected) {
                violations += "DEFECT window quarter dropped: label=${parsed.label} start=${Instant.ofEpochMilli(parsed.start).atZone(ZoneOffset.UTC).toLocalTime()}"
            }
        }
        for (text in listOf("明天下午三点到五点有空吗", "明天下午三点或四点有空吗")) {
            val parsed = NimConnectors.window(text, today, ZoneOffset.UTC)
            if (parsed != null) {
                violations += "DEFECT ambiguous/range time accepted: <$text> -> label=${parsed.label}"
            }
        }
        NimConnectors.window("明天下午或者后天上午有空吗", today, ZoneOffset.UTC)?.let { parsed ->
            violations += "DEFECT alternative period silently selected: label=${parsed.label}"
        }
        runCatching { NimConnectors.window("明天下午三点有空吗", LocalDate.MAX, ZoneOffset.UTC) }
            .exceptionOrNull()?.let {
                violations += "DEFECT extreme LocalDate.MAX threw ${it::class.simpleName}: ${it.message}"
            }

        assertTrue(
            "NimConnectors fuzz violations (${violations.size}): " + violations.take(8).joinToString(" | "),
            violations.isEmpty()
        )
    }

    // ------------------------------------------------------------------ 4. NimRegistry / NimPlan.localResult

    @Test
    fun fuzzNimRegistryRoutingAndLocalResult() {
        val rng = Random(SEED_REGISTRY)
        val violations = mutableListOf<String>()
        val directCommands = listOf(
            "今天有什么要处理", "今日简报", "连接邮箱", "添加邮箱", "选择文件", "打开文件",
            "添加到日历", "把这封邮件加入日历", "连接邮箱。", "今日简报？？", "明天天气",
            "还剩什么", "选择照片", "查看家居设备", "本地搜索 会议", "本地搜索",
            "以后邮件简短些", "恢复默认回复风格", "写邮件", "写邮件 test@example.org 主题：问候 正文：早上好",
            "回复邮件：好的", "继续写邮件", "发送", "确认发送", "确认发送这封邮件",
            "主题改成日程", "收件人改成test@example.org", "正文改成周五见", "回复说三点可以",
            "地图搜索 西湖", "倒计时十分钟", "添加日程 明天下午三点开会"
        )
        val refs = listOf(
            "第1封", "第0封", "第5封", "第999封", "第二封", "第十一封", "这封", "那封",
            "上一封", "下一封", "最后一封", "刚才那封", "它", "第零封", "第一封邮件"
        )
        val verbs = listOf("", "回复", "回", "打开", "看看", "查看", "读", "帮我回复", "婉拒", "委婉拒绝")
        val tails = listOf("", "邮件", "，说收到", "，明天下午三点有空吗", "？", "。", " 明天", "\n")
        fun plan(text: String, selected: Int, count: Int, editing: Boolean, request: HomeMailRequest?) =
            NimRegistry.default.resolve(NimInput(text, request, selected, count, editing, ZoneOffset.UTC))

        repeat(300) { round ->
            val text = when (rng.nextInt(6)) {
                0 -> directCommands[rng.nextInt(directCommands.size)]
                1 -> {
                    val verb = verbs[rng.nextInt(verbs.size)]
                    val ref = refs[rng.nextInt(refs.size)]
                    verb + ref + tails[rng.nextInt(tails.size)]
                }
                2 -> {
                    val ref = refs[rng.nextInt(refs.size)]
                    verbs[rng.nextInt(verbs.size)] + ref + listOf("，说收到", "，帮我回复", "，明天下午三点有空吗", "").let { it[rng.nextInt(it.size)] }
                }
                3 -> "原信" + listOf("", "？", "。")[rng.nextInt(3)]
                4 -> listOf("第", "请帮我", "帮我给", "看看")[rng.nextInt(4)] + refs[rng.nextInt(refs.size)]
                else -> rng.weird(60)
            }
            val request = if (rng.nextBoolean()) runCatching { HomeMailRequest.nim(text) }.getOrNull() else null
            val selected = rng.nextInt(-2, 5)
            val count = rng.nextInt(-1, 5)
            val editing = rng.nextBoolean()
            try {
                val result = plan(text, selected, count, editing, request)
                if (result is NimPlan.Read && result.follow != null) {
                    if (result.follow.index < -1) {
                        violations += "round $round follow.index=${result.follow.index} for <${text.take(40)}>"
                    }
                }
            } catch (t: Throwable) {
                violations += "round $round registry resolve threw ${t::class.simpleName} on <${text.take(60)}>: ${t.message}"
            }
        }

        // Mailbox search/agenda projection bounds.
        repeat(240) { round ->
            val messages = List(rng.nextInt(0, 6)) {
                Letter(text = rng.weird(100), time = rng.nextLong())
            }
            val tasks = List(rng.nextInt(0, 3)) {
                AgentTaskState(
                    goal = rng.weird(120),
                    kind = TaskKind.REMINDER,
                    scheduled = 1L,
                    phase = TaskPhase.QUEUED
                )
            }
            val box = Mailbox(messages = messages, tasks = tasks, paused = rng.nextBoolean())
            val query = if (rng.nextBoolean()) "" else rng.weird(20)
            val names = List(rng.nextInt(0, 15)) { rng.weird(16) }
            val plans = listOf(
                NimPlan.Search(query), NimPlan.Agenda, NimPlan.Photo, NimPlan.Devices
            )
            for (p in plans) {
                try {
                    val out = p.localResult(box) { names }
                    if (out.isBlank()) violations += "round $round localResult blank for ${p::class.simpleName}"
                    if (p is NimPlan.Search) {
                        if (query.isBlank()) {
                            if (out != "请输入关键词，例如“本地搜索 会议”。") {
                                violations += "round $round blank search message mismatch"
                            }
                        } else if (box.paused) {
                            if (out != "本机记录暂不可用。") {
                                violations += "round $round paused search message mismatch"
                            }
                        } else if (out != "Nim 消息和任务中没有匹配内容。" && !out.startsWith("• ")) {
                            violations += "round $round search output shape invalid: <${out.take(60)}>"
                        }
                    }
                    if (p is NimPlan.Devices) {
                        if (names.isEmpty() && ("智能家居" !in out || "连接" !in out)) {
                            violations += "round $round empty devices message mismatch"
                        }
                        if (names.isNotEmpty() && !out.startsWith("上次发现 · 非实时状态")) {
                            violations += "round $round devices prefix mismatch"
                        }
                    }
                    if (p is NimPlan.Agenda && box.paused && out != "待办已暂停，请检查设置。") {
                        violations += "round $round paused agenda message mismatch"
                    }
                } catch (t: Throwable) {
                    violations += "round $round localResult threw ${t::class.simpleName}: ${t.message}"
                }
            }
        }

        // Deterministic defect probes (expected to be exposed).
        NimConnectors.follow("第0封")?.let { follow ->
            if (follow.index < 0) {
                violations += "DEFECT numeric zero ordinal accepted: ${MailFollow(follow.index, follow.reply, follow.text)}"
            }
        }
        val zero = plan("第0封", -1, 3, false, null)
        if (zero is NimPlan.Read && zero.follow != null && zero.follow.index < 0) {
            violations += "DEFECT registry routed 第0封 to Read(follow.index=${zero.follow.index})"
        }
        val over = plan("第5封", -1, 2, false, null)
        if (over is NimPlan.Read && over.follow != null && over.follow.index !in 0 until 2) {
            violations += "DEFECT registry accepted out-of-range ordinal 第5封 for count=2 -> index=${over.follow.index}"
        }
        run {
            val surrogateLetter = Letter(text = "a".repeat(119) + "😀tail", time = 1L)
            val out = NimPlan.Search("a").localResult(Mailbox(messages = listOf(surrogateLetter))) { emptyList() }
            if (hasUnpairedSurrogate(out)) {
                violations += "DEFECT localResult search take(120) split UTF-16 surrogate pair"
            }
            val surrogateTask = AgentTaskState(
                goal = "a".repeat(89) + "😀tail",
                kind = TaskKind.REMINDER,
                scheduled = 1L,
                phase = TaskPhase.QUEUED
            )
            val agendaOut = NimPlan.Agenda.localResult(Mailbox(tasks = listOf(surrogateTask))) { emptyList() }
            if (hasUnpairedSurrogate(agendaOut)) {
                violations += "DEFECT localResult agenda take(90) split UTF-16 surrogate pair"
            }
        }

        assertTrue(
            "NimRegistry fuzz violations (${violations.size}): " + violations.take(8).joinToString(" | "),
            violations.isEmpty()
        )
    }

    // ------------------------------------------------------------------ 5. PhoneActions / DayBrief / NimMailWorker helpers

    @Test
    fun fuzzPhoneActionsDayBriefAndMailWorker() {
        val rng = Random(SEED_PHONE)
        val violations = mutableListOf<String>()
        val zone = ZoneId.of("Asia/Shanghai")
        val now = Instant.parse("2026-06-08T02:00:00Z").toEpochMilli()
        val numbers = listOf("10086", "+8613800138000", "123", "123456789012345", "1234567890123456", "12", "123;456", "*#06#", "")
        val mapQueries = listOf(
            "西湖 & 附近餐厅", "中医药店", "公司怎么走", "取消订单的餐厅", "https://example.org",
            "//evil", ":x", "：x", "   ", "。.,，", "地图", "a".repeat(81), "x"
        )
        val smsBodies = listOf("查话费", "你好吗？", "明天不用来了", "取消订单", "验证码123456", "说", "", "a".repeat(501), "先问一下然后再说")
        val durations = listOf(
            "十五分钟", "两分钟", "十分钟", "半小时", "半个小时", "一刻钟", "一个半小时",
            "1.5小时", "1小时30分钟", "三十分钟", "十分钟吧", "十分钟谢谢", "0秒", "25小时",
            "999999999秒", "二十十秒", "一百百秒", "九".repeat(32) + "百百九秒", "", "十分钟吗？"
        )
        val prefixes = listOf("", "请", "帮我", "请帮我", "麻烦你", "给我", "不要", "取消", "请勿", "别")
        val eventTitles = listOf("项目会", "开会", "讨论取消订阅", "二十分开会", "明天开会", "3号会议室", "下午茶", "a".repeat(81), " ")
        val eventTimes = listOf("下午三点半", "下午三点二十分", "下午3点20", "下午三点", "上午9点", "中午十二点", "晚上12点", "明天三点", "25:00")

        repeat(320) { round ->
            val input = when (rng.nextInt(9)) {
                0 -> (if (rng.nextBoolean()) prefixes[rng.nextInt(prefixes.size)] else "") +
                    listOf("打开地图", "地图", "查一下地图", "导航到", "导航去", "带我去", "在地图上找", "搜一下附近", "打开高德地图搜")[rng.nextInt(9)] +
                    listOf(" ", "：", ":", "")[rng.nextInt(4)] + mapQueries[rng.nextInt(mapQueries.size)]
                1 -> prefixes[rng.nextInt(prefixes.size)] + listOf("拨号", "拨打", "打电话给", "拨打", "给", "打", "呼叫")[rng.nextInt(7)] +
                    " " + numbers[rng.nextInt(numbers.size)] + if (rng.nextBoolean()) "打电话" else ""
                2 -> listOf(
                    "给" + numbers[rng.nextInt(numbers.size)] + "发短信，说" + smsBodies[rng.nextInt(smsBodies.size)],
                    "发短信给" + numbers[rng.nextInt(numbers.size)] + " " + smsBodies[rng.nextInt(smsBodies.size)],
                    "发个短信给" + numbers[rng.nextInt(numbers.size)] + "内容：" + smsBodies[rng.nextInt(smsBodies.size)],
                    "给" + numbers[rng.nextInt(numbers.size)] + "写短信" + smsBodies[rng.nextInt(smsBodies.size)]
                )[rng.nextInt(4)]
                3 -> prefixes[rng.nextInt(prefixes.size)] + listOf("倒计时", "计时器", "计时", "设置", "设定", "开启", "启动", "开始", "设")[rng.nextInt(9)] +
                    listOf("", "一个", "个")[rng.nextInt(3)] + durations[rng.nextInt(durations.size)] + listOf("", "的倒计时", "的计时器", "吧")[rng.nextInt(4)]
                4 -> (if (rng.nextBoolean()) prefixes[rng.nextInt(prefixes.size)] else "") +
                    listOf("添加日程", "安排日程", "新建日程", "创建日程", "添加到日历", "安排", "预约", "约")[rng.nextInt(8)] +
                    listOf(" ", "：", "")[rng.nextInt(3)] + "明天" + eventTimes[rng.nextInt(eventTimes.size)] + eventTitles[rng.nextInt(eventTitles.size)]
                5 -> listOf("今天", "明天", "后天", " 请 ", "取消", "别拨号", "地图搜索", "发短信给10086", "倒计时")[rng.nextInt(9)] + rng.weird(60)
                6 -> (rng.weird(80))
                7 -> prefixes[rng.nextInt(prefixes.size)] + listOf("地图搜索", "拨号", "倒计时", "添加日程")[rng.nextInt(4)] + rng.weird(20)
                else -> listOf("倒计时" + durations[rng.nextInt(durations.size)], "分钟", "地图搜索 " + rng.weird(40), "发短信给10086，" + smsBodies[rng.nextInt(smsBodies.size)])[rng.nextInt(4)]
            }.let { if (it.length > 600) it.take(600) else it }
            val action = try {
                PhoneAction.parse(input, now, zone)
            } catch (t: Throwable) {
                violations += "round $round PhoneAction threw ${t::class.simpleName} on <${input.take(80)}>: ${t.message}"
                null
            }
            if (action != null) {
                if (action.label.isBlank() || action.result.isBlank()) {
                    violations += "round $round blank action label/result"
                }
                when (action) {
                    is PhoneAction.Map -> {
                        if (action.place.isBlank() || action.place.length > 80 || "://" in action.place) {
                            violations += "round $round invalid Map place=<$input>"
                        }
                    }
                    is PhoneAction.Timer -> {
                        if (action.seconds !in 1..86400) violations += "round $round Timer seconds=${action.seconds}"
                        if (action.detail.isBlank()) violations += "round $round Timer blank duration"
                    }
                    is PhoneAction.Draft -> {
                        val step = action.step
                        if (!step.valid()) violations += "round $round Draft invalid step on <${input.take(80)}>"
                        when (step.tool) {
                            NimTool.PHONE, NimTool.SMS -> Unit
                            NimTool.CALENDAR -> {
                                if (step.start == null || step.start!! <= now) {
                                    violations += "round $round Calendar Draft start=${step.start} not future"
                                }
                            }
                            else -> violations += "round $round Draft unexpected tool ${step.tool}"
                        }
                    }
                }
            }
        }

        // DayBrief.requested / calendar around realistic timestamps.
        val briefPhrases = listOf(
            "今日简报", "今天的简报", "早间简报", "今天有什么要处理", "今天要忙什么", "今天有什么安排",
            "今天有哪些安排", "看看今天的邮件和日程", "今日概览", "今天要做什么", "今日简报？", "今日简报",
            "今日简报。", " 今日简报 ", "今天天气", "", "a".repeat(50)
        )
        val zones = listOf(ZoneOffset.UTC, ZoneId.of("Asia/Shanghai"), ZoneId.of("America/New_York"))
        val dayMillis = 86_400_000L
        repeat(260) { round ->
            val req = briefPhrases[rng.nextInt(briefPhrases.size)] + if (rng.nextInt(5) == 0) rng.weird(8) else ""
            try {
                val requested = DayBrief.requested(req)
                val trimmed = req.trim().trimEnd('？', '?', '。')
                val expected = trimmed in setOf(
                    "今日简报", "今天的简报", "早间简报", "今天有什么要处理", "今天有什么要处理的", "今天要忙什么",
                    "今天有什么安排", "今天有哪些安排", "看看今天的邮件和日程", "汇总今天的邮件和待办", "今日概览", "今天要做什么"
                )
                if (requested != expected) violations += "round $round DayBrief.requested mismatch for <$req>"
            } catch (t: Throwable) {
                violations += "round $round DayBrief.requested threw ${t::class.simpleName}: ${t.message}"
            }
            val z = zones[rng.nextInt(zones.size)]
            val at = now + rng.nextLong(-3 * dayMillis, 3 * dayMillis)
            val slots = List(rng.nextInt(0, 9)) {
                val start = at + rng.nextLong(-2 * dayMillis, 2 * dayMillis)
                val end = start + rng.nextLong(-3_600_000L, 6 * 3_600_000L)
                BusySlot(start, end)
            }.takeIf { rng.nextInt(10) != 0 }
            try {
                val out = DayBrief.calendar(at, z, slots)
                if (slots == null) {
                    if (out != "日历暂时读不到") violations += "round $round null slots message mismatch"
                } else {
                    val day = Instant.ofEpochMilli(at).atZone(z).toLocalDate()
                    val end = day.plusDays(1).atStartOfDay(z).toInstant().toEpochMilli()
                    val expectedBusy = slots.filter { it.end > at && it.start < end && it.end > it.start }
                    if (expectedBusy.isEmpty()) {
                        if (out != "今天接下来没有忙碌时段") {
                            violations += "round $round empty busy message mismatch <$out>"
                        }
                    } else {
                        if (!out.startsWith("日历 · ")) violations += "round $round busy output prefix mismatch"
                        if (expectedBusy.size > 3 && !out.endsWith(" 等 ${expectedBusy.size} 项")) {
                            violations += "round $round busy suffix mismatch <$out>"
                        }
                    }
                }
            } catch (t: Throwable) {
                violations += "round $round DayBrief.calendar threw ${t::class.simpleName}: ${t.message}"
            }
        }

        // NimMailWorker pure helpers.
        val accounts = List(7) { index ->
            makeAccount(
                id = "id$index",
                address = "u$index@qq.com",
                version = "v$index",
                paused = index % 3 == 0,
                alerts = index % 2 == 0,
                watchId = if (index % 4 == 0) "" else "w$index"
            )
        }
        val levels = listOf<Int?>(null, 0, 1, 2)
        repeat(220) { round ->
            val arrivals = List(rng.nextInt(0, 5)) { accounts[rng.nextInt(accounts.size)] }
            val current = if (rng.nextBoolean()) arrivals else List(rng.nextInt(0, 6)) { accounts[rng.nextInt(accounts.size)] }
            val expected = arrivals.any { it.alerts && !it.paused && it.watchId.isNotBlank() && it in current }
            if (hasActiveArrival(arrivals, current) != expected) {
                violations += "round $round hasActiveArrival mismatch"
            }
            val access = LetterAccess(initiativeLevel = levels[rng.nextInt(levels.size)], notify = rng.nextBoolean())
            val expectedNotify = (access.initiativeLevel == null || access.initiativeLevel == 2) && access.notify
            if (mayNotifyMail(access) != expectedNotify) {
                violations += "round $round mayNotifyMail mismatch for level=${access.initiativeLevel} notify=${access.notify}"
            }
        }

        // Deterministic defect probes (expected to be exposed).
        val overflowTimer = PhoneAction.parse("倒计时" + "九".repeat(32) + "百百九秒", now, zone)
        if (overflowTimer != null) {
            val seconds = (overflowTimer as? PhoneAction.Timer)?.seconds
            violations += "DEFECT malformed/overflow Chinese numeral accepted: seconds=$seconds"
        }
        for (bad in listOf("倒计时二十十秒", "倒计时一百百秒", "倒计时二百三百秒")) {
            val parsed = PhoneAction.parse(bad, now, zone)
            if (parsed != null) {
                violations += "DEFECT malformed Chinese numeral <$bad> accepted as ${(parsed as? PhoneAction.Timer)?.seconds}"
            }
        }
        val eventMinute = PhoneAction.parse("添加日程 明天下午三点二十分开会", now, zone) as? PhoneAction.Draft
        if (eventMinute != null) {
            val expectedStart = Instant.parse("2026-06-09T07:20:00Z").toEpochMilli()
            if (eventMinute.step.start != expectedStart) {
                val actual = eventMinute.step.start?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalTime().toString() }
                violations += "DEFECT event minute moved into title: start=$actual title=<${eventMinute.step.text}>"
            }
        }
        runCatching { DayBrief.calendar(Long.MAX_VALUE, ZoneOffset.UTC, emptyList()) }
            .exceptionOrNull()?.let {
                violations += "DEFECT DayBrief.calendar(Long.MAX_VALUE) threw ${it::class.simpleName}: ${it.message}"
            }
        runCatching { PhoneAction.parse("添加日程 明天下午三点开会", Long.MAX_VALUE, ZoneOffset.UTC) }
            .exceptionOrNull()?.let {
                violations += "DEFECT PhoneAction.parse event at Long.MAX_VALUE now threw ${it::class.simpleName}: ${it.message}"
            }

        assertTrue(
            "PhoneActions/DayBrief/Worker fuzz violations (${violations.size}): " + violations.take(8).joinToString(" | "),
            violations.isEmpty()
        )
    }

    // ------------------------------------------------------------------ 6. MailReply / MailMeetings

    @Test
    fun fuzzMailReplyAndMailMeetingsStateMachines() {
        val rng = Random(SEED_REPLY_MEETING)
        val violations = mutableListOf<String>()
        val account = makeAccount(id = "id", address = "sample@qq.com", version = "v1")
        val allowed = InboxAccess(
            notifications = true,
            filter = NotificationFilterConfig(blockOtpCodes = true, collapseBurstWindowSec = 0)
        )
        val packages = listOf(
            "com.google.android.gm", "com.tencent.androidqqmail", "com.Slack",
            "com.google.android.apps.messaging", "com.android.mms", "example.org", ""
        )
        val titles = listOf("Sample", "Slack", "password", "3封新邮件", "   ", "a@b.com", "请确认")
        val bodies = listOf(
            "请确认时间。", "无需回复", "验证码 1234", "password: x", "明天下午三点有空吗",
            "   ", "Reply-To: other@example.org\n请确认", "a".repeat(12050), rng.weird(30)
        )
        val tools = listOf<Any?>(null, NimTool.SLACK, NimTool.SMS, NimTool.EMAIL)
        repeat(260) { round ->
            val item = InfoItem(
                id = "item-$round",
                kind = if (rng.nextInt(8) == 0) InfoSourceKind.CALL_LOG else InfoSourceKind.NOTIFICATION,
                sourcePkg = packages[rng.nextInt(packages.size)],
                sourceLabel = "label",
                title = titles[rng.nextInt(titles.size)],
                body = bodies[rng.nextInt(bodies.size)],
                timestamp = rng.nextLong(0, 10_000),
                handled = rng.nextBoolean()
            )
            val access = if (rng.nextInt(4) == 0) InboxAccess() else allowed
            val tool: NimTool? = tools[rng.nextInt(tools.size)] as? NimTool
            try {
                val eligible = MailReply.eligible(item, access, tool)
                if (eligible) {
                    if (tool != null) {
                        if (MailReply.channel(item) != tool) violations += "round $round tool path accepted wrong channel"
                        if (item.kind != InfoSourceKind.NOTIFICATION) violations += "round $round tool path accepted non-notification"
                        if (!access.allows(item)) violations += "round $round tool path accepted inaccessible item"
                        if (item.title.isBlank() || item.body.isBlank() || item.handled) {
                            violations += "round $round tool path accepted blank/handled item"
                        }
                        if (MailIntake.blocked(item.title) != null || MailIntake.blocked(item.body) != null) {
                            violations += "round $round tool path accepted locally blocked field"
                        }
                    }
                }
            } catch (t: Throwable) {
                violations += "round $round eligible threw ${t::class.simpleName}: ${t.message}"
            }
        }

        // MailReply.confirm single-use/live-review state machine.
        val baseItem = InfoItem(
            id = "sample", kind = InfoSourceKind.NOTIFICATION, sourcePkg = "com.google.android.gm",
            sourceLabel = "Mail", title = "Sample", body = "请确认时间。", timestamp = 1L
        )
        val draftBodies = listOf("draft", "edited", "验证码 1234", "a".repeat(2001), " ", "正常回复", "reviewed")
        repeat(240) { round ->
            var calls = 0
            val reply = MailReply(baseItem) { _ ->
                calls++
                MailReplyResult.HANDED_OFF
            }
            val reviewed = draftBodies[rng.nextInt(draftBodies.size)]
            val current = if (rng.nextInt(2) == 0) reviewed else draftBodies[rng.nextInt(draftBodies.size)] + "x"
            val visible = if (rng.nextInt(5) == 0) baseItem.copy(title = "Changed") else baseItem
            val access = if (rng.nextInt(5) == 0) InboxAccess() else allowed
            val expectedOk = reviewed == current && visible == baseItem &&
                MailReply.eligible(baseItem, access) && MailDraft("", "", reviewed).validBody
            val result = try {
                reply.confirm(visible, reviewed, current, access)
            } catch (t: Throwable) {
                violations += "round $round confirm threw ${t::class.simpleName}: ${t.message}"
                null
            }
            if (expectedOk) {
                if (result != MailReplyResult.HANDED_OFF || calls != 1) {
                    violations += "round $round eligible confirm result=$result calls=$calls"
                }
                val second = reply.confirm(visible, reviewed, current, access)
                if (second != MailReplyResult.EXPIRED || calls != 1) {
                    violations += "round $round reply confirm not single-use: second=$second calls=$calls"
                }
            } else {
                if (result != MailReplyResult.EXPIRED || calls != 0) {
                    violations += "round $round invalid confirm result=$result calls=$calls"
                }
            }
        }

        // MailMeetings preview/approve/current/retain/revoke.
        val now = Instant.parse("2026-12-16T00:00:00Z").toEpochMilli()
        val zones = listOf(ZoneOffset.UTC, ZoneId.of("Asia/Shanghai"), ZoneId.of("America/New_York"))
        val meetingSubjects = listOf("项目评审", "会议", "项目\u200B评审", "", rng.weird(30))
        val meetingBodies = listOf(
            "会议日期 2030年12月18日 14:30", "2030-12-18 14:30 开会", "2030年1月1日 09:05 评审",
            "明天 14:30", "12月18日 14:30", "取消 2030年12月18日 14:30", "验证码 2030年12月18日 14:30",
            "2030年12月18日 14:30 或 14:45", "会议日期 2030年3月10日 02:30", rng.weird(180)
        )
        repeat(260) { round ->
            val zone = zones[rng.nextInt(zones.size)]
            val validity = listOf(1L, 11L, 88L, 0L, 4_294_967_296L)[rng.nextInt(5)]
            val folder = if (rng.nextInt(6) == 0) "Other" else "INBOX"
            val uid = listOf(1L, 3L, 42L, 0L, -1L)[rng.nextInt(5)]
            val header = InboxHeader(
                InboxKey(account.id, account.version, validity, folder), uid,
                meetingSubjects[rng.nextInt(meetingSubjects.size)],
                listOf("team", "", "a\uD800b")[rng.nextInt(3)],
                listOf("", "Mon, 01 Jan 2024 00:00:00 +0000")[rng.nextInt(2)]
            )
            val body = meetingBodies[rng.nextInt(meetingBodies.size)]
            val proofs = MailMeetings()
            val preview = try {
                proofs.preview(header, body, now, zone)
            } catch (t: Throwable) {
                violations += "round $round preview threw ${t::class.simpleName}: ${t.message}"
                null
            }
            val approved = try {
                proofs.approve(account, header, body, now, zone)
            } catch (t: Throwable) {
                violations += "round $round approve threw ${t::class.simpleName}: ${t.message}"
                null
            }
            val belongs = header.key.belongsTo(account) && uid in 1..4_294_967_295L
            if (preview != null) {
                if (preview.mailVersion == null || preview.mailVersion!!.length != 44) {
                    violations += "round $round preview mailVersion malformed"
                }
                if (preview.start == null || preview.start!! <= now) {
                    violations += "round $round preview start not future"
                }
                if (!preview.valid()) violations += "round $round preview AppStep invalid"
            }
            if (!belongs) {
                if (approved != null) violations += "round $round approved non-member header"
            } else if (preview != null && approved == null) {
                violations += "round $round approve rejected valid preview"
            } else if (preview != null && approved != preview) {
                violations += "round $round approve returned different step than preview"
            } else if (preview == null && approved != null) {
                violations += "round $round approve succeeded without preview"
            }
            if (approved != null) {
                if (!proofs.current(approved, now)) violations += "round $round fresh approval not current"
                if (proofs.current(approved, now + 900_000L)) violations += "round $round approval survived 15 min"
                if (proofs.current(approved.copy(start = requireNotNull(approved.start) + 1L), now)) {
                    violations += "round $round approval accepted modified start"
                }
                proofs.retain(listOf(account))
                if (!proofs.current(approved, now)) violations += "round $round retain dropped active account grant"
                proofs.retain(listOf(account.copy(paused = true)))
                if (proofs.current(approved, now)) violations += "round $round retain kept paused account grant"
            }
        }

        // Deterministic defect probe (expected to be exposed).
        val splitSensitive = InfoItem(
            id = "split-sensitive",
            kind = InfoSourceKind.NOTIFICATION,
            sourcePkg = "com.Slack",
            sourceLabel = "Slack",
            title = "password",
            body = ": hunter2",
            timestamp = 1L
        )
        val combinedBlocked = MailIntake.blocked(splitSensitive.title + "\n" + splitSensitive.body) != null
        if (combinedBlocked && MailReply.eligible(splitSensitive, allowed, NimTool.SLACK)) {
            violations += "DEFECT MailReply tool-path eligibility bypassed combined sensitive gate " +
                "(title=<${splitSensitive.title}> body=<${splitSensitive.body}> blocked=${MailIntake.blocked(splitSensitive.title + "\n" + splitSensitive.body)})"
        }

        assertTrue(
            "MailReply/MailMeetings fuzz violations (${violations.size}): " + violations.take(8).joinToString(" | "),
            violations.isEmpty()
        )
    }
}
