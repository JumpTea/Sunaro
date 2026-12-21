// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.NotificationFilterConfig
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.mail.AccountHeader
import io.sunaro.app.core.mail.CombinedInbox
import io.sunaro.app.core.mail.InboxCursor
import io.sunaro.app.core.mail.InboxHeader
import io.sunaro.app.core.mail.InboxKey
import io.sunaro.app.core.mail.InboxThreads
import io.sunaro.app.core.mail.MailAccount
import io.sunaro.app.core.mail.MailCheck
import io.sunaro.app.core.mail.MailCredential
import io.sunaro.app.core.mail.MailDraft
import io.sunaro.app.core.mail.MailIntake
import io.sunaro.app.core.mail.MailPeriod
import io.sunaro.app.core.mail.MailService
import io.sunaro.app.core.mail.PlainFormat
import io.sunaro.app.core.mail.TEXT_LIMIT
import io.sunaro.app.core.mail.TEXT_TRUNCATED
import io.sunaro.app.core.mail.ThreadIds
import io.sunaro.app.core.mail.attachmentName
import io.sunaro.app.core.mail.decodeHeader
import io.sunaro.app.core.mail.decodeWords
import io.sunaro.app.core.mail.htmlToPlainText
import io.sunaro.app.core.mail.mailBrief
import io.sunaro.app.core.mail.mimeAttachmentName
import io.sunaro.app.core.mail.mimeHeaders
import io.sunaro.app.core.mail.plainFormat
import io.sunaro.app.core.mail.readMailSlots
import io.sunaro.app.core.mail.validMailCode
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer
import java.util.Base64
import java.util.Locale
import kotlin.random.Random

/**
 * C2Early_T11_CoreMail_2_ReDoS_ adversarial fuzz suite.
 *
 * Focus: regex backtracking (ReDoS), very long repeated strings, UTF-16 surrogate
 * pairs (including lone surrogates), RTL/bidi controls, NUL/control-byte boundaries.
 *
 * Targets (read-only in this phase):
 *  - InboxThreads.kt, MailAccounts.kt, MailAssistantModel.kt, MailAttachmentName.kt,
 *    MailBody.kt, MailBrief.kt, MailDraft.kt, MailHeaders.kt
 *
 * Pure JVM only; no Android framework types are instantiated.
 */
class Fuzz_C2Early_T11_CoreMail_2_ReDoS__Test {

    private companion object {
        const val SEED_BASE = 0x01D00

        val BIDI_CONTROLS = listOf(
            "\u202A", "\u202B", "\u202C", "\u202D", "\u202E",
            "\u2066", "\u2067", "\u2068", "\u2069",
            "\u061C", "\u200E", "\u200F"
        )

        val FORMAT_ZERO = listOf(
            "\u200B", "\u200C", "\u200D", "\u2060", "\uFEFF", "\u00AD", "\u180E",
            "\u200E", "\u200F", "\u061C"
        )

        val CONTROLS = listOf(
            "\u0000", "\u0001", "\u0007", "\u000B", "\u000C", "\u001B",
            "\u007F", "\u0085", "\u009F", "\u2028", "\u2029"
        )

        val SURROGATE_TOKENS = listOf(
            "\uD83D", "\uDE00", "\uD800", "\uDFFF", "\uDC00",
            "\uD83D\uDE00", "\uD840\uDC00", "😀", "𠀀"
        )

        val REDOS_SHAPES = listOf(
            "(a+)+$", "^(a+)+$", "(a|aa)+$", "(a|a?)+$", "(.*a){20}",
            "a".repeat(256) + "!", "a?".repeat(60) + "a".repeat(60),
            "(\\w+\\s?)*$", "\u202E(a+)+$\u2069"
        )

        val CONTROL_OR_FORMAT = Regex("""[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]""")
        val CC_OR_CF = Regex("""[\p{Cc}\p{Cf}]""")
        val UNSAFE_ATTACHMENT = Regex("""[\p{Cc}\p{Cf}\p{Zl}\p{Zp}\uFFFD/\\:\u2215\u2044]""")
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

    private fun isValidUnicode(value: String): Boolean =
        runCatching { value.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess

    private fun escapeForMessage(s: String): String {
        val sb = StringBuilder()
        val n = minOf(s.length, 96)
        for (i in 0 until n) {
            val c = s[i]
            when {
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c.code < 0x20 || c.code == 0x7F || c.isHighSurrogate() || c.isLowSurrogate() -> {
                    sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                }
                else -> sb.append(c)
            }
        }
        if (s.length > n) sb.append("...<len=").append(s.length).append('>')
        return sb.toString()
    }

    private fun randomWeird(rng: Random, maxLen: Int): String {
        val target = rng.nextInt(0, maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard++ < target + 16) {
            when (rng.nextInt(14)) {
                0 -> sb.append(rng.nextInt(0, 0x20).toChar())
                1 -> sb.append(CONTROLS[rng.nextInt(CONTROLS.size)])
                2 -> sb.append(BIDI_CONTROLS[rng.nextInt(BIDI_CONTROLS.size)])
                3 -> sb.append(FORMAT_ZERO[rng.nextInt(FORMAT_ZERO.size)])
                4 -> sb.append(SURROGATE_TOKENS[rng.nextInt(SURROGATE_TOKENS.size)])
                5 -> sb.append(REDOS_SHAPES[rng.nextInt(REDOS_SHAPES.size)])
                6 -> sb.append("a".repeat(rng.nextInt(1, 80)))
                7 -> sb.append(" ".repeat(rng.nextInt(1, 32)))
                8 -> sb.append(rng.nextInt(0x80, 0x3000).toChar())
                9 -> sb.append(
                    listOf("验证码 ", "密码: x", "password: x", "今天 ", "周五 ", "3点", "From: ", "Subject: ", "请回复")
                        [rng.nextInt(9)]
                )
                10 -> sb.append("😀")
                11 -> sb.append(
                    listOf("=?UTF-8?B?5rWL6K-V?=", "%0d%0a", "%250D", "PEM-MARKER-BLOCK", "\r\n ")
                        [rng.nextInt(5)]
                )
                else -> sb.append(rng.nextInt(0x20, 0x7F).toChar())
            }
        }
        return if (sb.length > maxLen) sb.substring(0, maxLen) else sb.toString()
    }

    private fun assertSafeAttachmentName(name: String, context: String) {
        assertTrue("$context length=${name.length}", name.length in 1..120)
        assertEquals("$context must be NFC", Normalizer.normalize(name, Normalizer.Form.NFC), name)
        val check = Normalizer.normalize(name, Normalizer.Form.NFKC)
        assertTrue("$context normalized check blank", check.isNotBlank())
        assertEquals("$context normalized check trimmed", check.trim(), check)
        assertFalse("$context ends with dot: ${escapeForMessage(check)}", check.endsWith('.'))
        assertFalse(
            "$context unsafe chars: ${escapeForMessage(check)}",
            UNSAFE_ATTACHMENT.containsMatchIn(check)
        )
        assertFalse("$context contains encoded-word marker", "=?" in check || "?=" in check)
        assertFalse("$context unpaired surrogate: ${escapeForMessage(check)}", hasUnpairedSurrogate(check))
    }

    private fun msSince(start: Long): Double = (System.nanoTime() - start) / 1_000_000.0

    private fun fmt(ms: Double): String = String.format(Locale.ROOT, "%.1f", ms)

    private fun mailAccess() = InboxAccess(
        notifications = true,
        filter = NotificationFilterConfig(blockOtpCodes = false, collapseBurstWindowSec = 0)
    )

    // --------------------------------------------------------------------- 1. ReDoS
    @Test(timeout = 60_000)
    fun fuzzMailIntake_redosBacktrackingAndLongWhitespace() {
        val rng = Random(0x01D00 + 1)
        val access = mailAccess()

        repeat(360) { iter ->
            val raw = when (rng.nextInt(6)) {
                0 -> listOf("今天", "明天", "周三", "下午", "3点", "前", "截止")[rng.nextInt(7)] +
                    " ".repeat(rng.nextInt(0, 180)) + listOf("x", "3", "点", "")[rng.nextInt(4)]
                1 -> listOf("password", "token", "bearer", "secret", "密码", "验证码")[rng.nextInt(6)] +
                    " ".repeat(rng.nextInt(0, 180)) + listOf(":", "=", "", "x")[rng.nextInt(4)]
                2 -> "1" + " ".repeat(rng.nextInt(0, 180)) +
                    if (rng.nextBoolean()) "x" else ""
                3 -> REDOS_SHAPES[rng.nextInt(REDOS_SHAPES.size)]
                4 -> randomWeird(rng, 200)
                else -> buildString {
                    repeat(rng.nextInt(1, 4)) {
                        append(
                            listOf("From: a@qq.com\n", "Subject: hi\n", "今天", "请回复", " ", "\t", "\n")[rng.nextInt(7)]
                        )
                    }
                }
            }
            val blocked = try {
                MailIntake.blocked(raw)
            } catch (t: Throwable) {
                throw AssertionError("blocked() threw iter=$iter raw=${escapeForMessage(raw)}: $t", t)
            }
            val parsed = try {
                MailIntake.parse(raw)
            } catch (t: Throwable) {
                throw AssertionError("parse() threw iter=$iter raw=${escapeForMessage(raw)}: $t", t)
            }
            assertEquals(
                "parse nullability must follow blocked() iter=$iter raw=${escapeForMessage(raw)}",
                blocked == null, parsed != null
            )
            if (parsed != null) {
                assertTrue("sender too long iter=$iter", parsed.sender.length <= 96)
                assertTrue("subject too long iter=$iter", parsed.subject.length <= 120)
                assertTrue("highlight too long iter=$iter", parsed.highlight.length <= 190)
                assertTrue("timeCue too long iter=$iter", parsed.timeCue.length <= 120)
                assertTrue(parsed.address.isEmpty() || MailDraft.validAddress(parsed.address))
                assertFalse("noReply and needsReply both true iter=$iter", parsed.noReply && parsed.needsReply)
                assertFalse(
                    "preview emitted unpaired surrogate iter=$iter",
                    hasUnpairedSurrogate(parsed.sender + parsed.subject + parsed.highlight + parsed.timeCue + parsed.body)
                )
            }
            if (iter % 12 == 0) {
                val title = "1" + " ".repeat(rng.nextInt(0, 180)) + "x"
                val item = InfoItem(
                    id = "t11-$iter",
                    kind = InfoSourceKind.NOTIFICATION,
                    sourcePkg = "com.google.android.gm",
                    sourceLabel = "Gmail",
                    title = title,
                    body = "body $iter",
                    timestamp = iter.toLong()
                )
                val notices = try {
                    MailIntake.notifications(listOf(item), access)
                } catch (t: Throwable) {
                    throw AssertionError("notifications() threw iter=$iter: $t", t)
                }
                assertTrue(notices.size <= 40)
                for (notice in notices) {
                    assertTrue(notice.preview.sender.length <= 96)
                    assertTrue(notice.preview.subject.length <= 120)
                    assertTrue(notice.preview.highlight.length <= 190)
                    assertTrue(notice.preview.timeCue.length <= 120)
                    assertFalse(
                        "notice preview emitted unpaired surrogate iter=$iter",
                        hasUnpairedSurrogate(
                            notice.preview.sender + notice.preview.subject +
                                notice.preview.highlight + notice.preview.timeCue
                        )
                    )
                }
            }
        }

        // Warm up regex/JIT paths.
        repeat(3) {
            MailIntake.parse("今天 3点x")
            MailIntake.blocked("password: x")
            MailIntake.notifications(
                listOf(
                    InfoItem(
                        id = "warm", kind = InfoSourceKind.NOTIFICATION,
                        sourcePkg = "com.google.android.gm", sourceLabel = "Gmail",
                        title = "1 x", body = "b", timestamp = 1L
                    )
                ),
                access
            )
        }

        val failures = mutableListOf<String>()

        // grouped: "1" + many spaces + "x"; runs on unbounded title before blocked() length cap.
        val hugeTitle = "1" + " ".repeat(20_000) + "x"
        val groupedItem = InfoItem(
            id = "dos-grouped",
            kind = InfoSourceKind.NOTIFICATION,
            sourcePkg = "com.google.android.gm",
            sourceLabel = "Gmail",
            title = hugeTitle,
            body = "x",
            timestamp = 1L
        )
        val t0 = System.nanoTime()
        MailIntake.notifications(listOf(groupedItem), access)
        val groupedMs = msSince(t0)
        if (groupedMs >= 300.0) {
            failures += "MailIntake grouped regex quadratic backtracking (MailAssistantModel.kt:51-52,82): " +
                "title len=${hugeTitle.length} took=${fmt(groupedMs)}ms; expected O(n) < 300ms"
        }

        // calendar: "今天" + max spaces + "x"; \s* around optional time-of-day backtracking.
        val calendarInput = "今天" + " ".repeat(11_997) + "x"
        val t1 = System.nanoTime()
        val calendarParsed = MailIntake.parse(calendarInput)
        val calendarMs = msSince(t1)
        if (calendarParsed == null) {
            failures += "MailIntake.parse(${escapeForMessage(calendarInput)}) unexpectedly null"
        }
        if (calendarMs >= 300.0) {
            failures += "MailIntake calendar regex quadratic backtracking (MailAssistantModel.kt:59-62,100,150): " +
                "input len=${calendarInput.length} took=${fmt(calendarMs)}ms; expected O(n) < 300ms"
        }

        // sensitive: "password" + max spaces (no non-space tail); adjacent \s*[:=： ]\s*\S backtracking.
        // A bare keyword followed only by whitespace is intentionally accepted (DraftAttachment contract);
        // the match must still stay linear.
        val sensitiveInput = "password" + " ".repeat(11_992)
        val t2 = System.nanoTime()
        MailIntake.blocked(sensitiveInput)
        val sensitiveMs = msSince(t2)
        if (sensitiveMs >= 300.0) {
            failures += "MailIntake sensitive regex quadratic backtracking (MailAssistantModel.kt:38-44,71): " +
                "input len=${sensitiveInput.length} took=${fmt(sensitiveMs)}ms; expected O(n) < 300ms"
        }

        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    // --------------------------------------------------------------------- 2. Sensitive bypass via Cf
    @Test(timeout = 30_000)
    fun fuzzMailIntake_invisibleFormatControlsBypassSensitiveFilter() {
        val rng = Random(0x01D00 + 2)
        val bases = listOf(
            "验证码 123456", "安全码 654321", "动态口令 12 34 56", "密码: hunter2",
            "登录码 888888", "password: hunter2", "token=abc", "bearer xyz",
            "otp 123456", "2fa 123456", "reset password now", "password reset now",
            "PEM-MARKER-BLOCK", "api_key: abc"
        )

        repeat(360) { iter ->
            val base = bases[rng.nextInt(bases.size)]
            val sb = StringBuilder()
            for (ch in base) {
                if (rng.nextInt(4) == 0) sb.append(FORMAT_ZERO[rng.nextInt(FORMAT_ZERO.size)])
                sb.append(ch)
            }
            if (rng.nextBoolean()) sb.append(FORMAT_ZERO[rng.nextInt(FORMAT_ZERO.size)])
            val raw = sb.toString()
            val blocked = try {
                MailIntake.blocked(raw)
            } catch (t: Throwable) {
                throw AssertionError("blocked() threw iter=$iter raw=${escapeForMessage(raw)}: $t", t)
            }
            val parsed = try {
                MailIntake.parse(raw)
            } catch (t: Throwable) {
                throw AssertionError("parse() threw iter=$iter raw=${escapeForMessage(raw)}: $t", t)
            }
            assertEquals(
                "parse nullability must follow blocked() iter=$iter raw=${escapeForMessage(raw)}",
                blocked == null, parsed != null
            )
            if (parsed != null) {
                assertTrue(parsed.sender.length <= 96)
                assertTrue(parsed.subject.length <= 120)
                assertTrue(parsed.highlight.length <= 190)
                assertTrue(parsed.timeCue.length <= 120)
                assertFalse("preview emitted unpaired surrogate iter=$iter", hasUnpairedSurrogate(parsed.body))
            }
        }

        val failures = mutableListOf<String>()
        val bypassSamples = listOf(
            "验\u200B证码 123456",
            "密\u200D码: hunter2",
            "pass\uFEFFword: hunter2",
            "to\u200Bken=abc",
            "password\u200E: hunter2"
        )
        for (sample in bypassSamples) {
            val result = MailIntake.blocked(sample)
            val preview = MailIntake.parse(sample)
            if (result == null || preview != null) {
                failures += "Unicode FORMAT/zero-width char bypassed MailIntake sensitive filter " +
                    "(MailAssistantModel.kt:38-44,69-71): input=${escapeForMessage(sample)} " +
                    "blocked=$result parse=${preview != null}"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    // --------------------------------------------------------------------- 3. Bidi / separators / surrogate boundaries
    @Test(timeout = 30_000)
    fun fuzzBidiAndSurrogateBoundariesAcrossMailParsers() {
        val rng = Random(0x01D00 + 3)
        val key = InboxKey("account", "version", 7L, "INBOX")

        repeat(400) { iter ->
            val raw = randomWeird(rng, 180)
            val blocked = try {
                MailIntake.blocked(raw)
            } catch (t: Throwable) {
                throw AssertionError("blocked() threw iter=$iter raw=${escapeForMessage(raw)}: $t", t)
            }
            val parsed = try {
                MailIntake.parse(raw)
            } catch (t: Throwable) {
                throw AssertionError("parse() threw iter=$iter raw=${escapeForMessage(raw)}: $t", t)
            }
            assertEquals("parse nullability iter=$iter", blocked == null, parsed != null)
            if (parsed != null) {
                assertTrue(parsed.sender.length <= 96)
                assertTrue(parsed.subject.length <= 120)
                assertTrue(parsed.highlight.length <= 190)
                assertTrue(parsed.timeCue.length <= 120)
                assertFalse(
                    "preview emitted unpaired surrogate iter=$iter",
                    hasUnpairedSurrogate(parsed.sender + parsed.subject + parsed.highlight + parsed.timeCue + parsed.body)
                )
            }

            val subject = if (raw.length > 160) raw.substring(0, 160) else raw
            val draft = MailDraft("a@qq.com", subject, raw.take(MailDraft.BODY_LIMIT))
            val validSubject = try {
                draft.validSubject
            } catch (t: Throwable) {
                throw AssertionError("validSubject threw iter=$iter: $t", t)
            }
            if (validSubject) {
                assertTrue("validSubject length iter=$iter", draft.subject.length <= MailDraft.SUBJECT_LIMIT)
                assertTrue("validSubject blank iter=$iter", draft.subject.isNotBlank())
                assertTrue("validSubject ISO control iter=$iter", draft.subject.none(Char::isISOControl))
                assertTrue("validSubject must be blocked-clean iter=$iter", MailIntake.blocked(draft.subject) == null)
            }
            val validBody = try {
                draft.validBody
            } catch (t: Throwable) {
                throw AssertionError("validBody threw iter=$iter: $t", t)
            }
            if (validBody) {
                assertTrue("validBody length iter=$iter", draft.body.length <= MailDraft.BODY_LIMIT)
                assertTrue("validBody must be blocked-clean iter=$iter", MailIntake.blocked(draft.body) == null)
                assertFalse("validBody lone CR iter=$iter", draft.body.replace("\r\n", "").contains('\r'))
            }

            val decoded = try {
                decodeWords(raw)
            } catch (t: Throwable) {
                throw AssertionError("decodeWords threw iter=$iter raw=${escapeForMessage(raw)}: $t", t)
            }
            assertTrue("decodeWords length iter=$iter", decoded.length <= 500)
            assertFalse(
                "decodeWords left Cc/Cf/Zl/Zp iter=$iter out=${escapeForMessage(decoded)}",
                CONTROL_OR_FORMAT.containsMatchIn(decoded)
            )
            if (isValidUnicode(raw)) {
                assertFalse(
                    "decodeWords produced unpaired surrogate from valid input iter=$iter",
                    hasUnpairedSurrogate(decoded)
                )
            }

            val header = try {
                decodeHeader(
                    key, iter.toLong() + 1L,
                    ("Subject: " + raw + "\r\nFrom: a@qq.com\r\nDate: x\r\n").toByteArray(Charsets.UTF_8),
                    false
                )
            } catch (t: Throwable) {
                throw AssertionError("decodeHeader threw iter=$iter: $t", t)
            }
            assertFalse("decodeHeader subject Cc/Cf iter=$iter", CONTROL_OR_FORMAT.containsMatchIn(header.subject))
            assertFalse("decodeHeader from Cc/Cf iter=$iter", CONTROL_OR_FORMAT.containsMatchIn(header.from))
            assertFalse("decodeHeader date Cc/Cf iter=$iter", CONTROL_OR_FORMAT.containsMatchIn(header.date))
            assertFalse("decodeHeader subject unpaired iter=$iter", hasUnpairedSurrogate(header.subject))
            assertFalse("decodeHeader from unpaired iter=$iter", hasUnpairedSurrogate(header.from))

            val name = try {
                attachmentName(listOf("name", raw.take(1024)), null)
            } catch (t: Throwable) {
                throw AssertionError("attachmentName threw iter=$iter raw=${escapeForMessage(raw)}: $t", t)
            }
            if (name != null) assertSafeAttachmentName(name, "attachmentName iter=$iter")

            val mimeBytes = (
                "Content-Disposition: attachment; filename=\"" +
                    raw.replace("\"", "").replace("\r", "").replace("\n", "") + "\"\r\n"
                ).toByteArray(Charsets.UTF_8)
            val mimeName = try {
                mimeAttachmentName(mimeBytes)
            } catch (t: Throwable) {
                throw AssertionError("mimeAttachmentName threw iter=$iter: $t", t)
            }
            if (mimeName != null) assertSafeAttachmentName(mimeName, "mimeAttachmentName iter=$iter")

            val headers = try {
                mimeHeaders(("Content-Type: text/plain; charset=utf-8\r\nX-Fuzz: " +
                    raw.replace("\r", " ").replace("\n", " ") + "\r\n").toByteArray(Charsets.UTF_8))
            } catch (t: Throwable) {
                throw AssertionError("mimeHeaders threw iter=$iter: $t", t)
            }
            if (headers != null) {
                assertTrue("mimeHeaders keys lowercase iter=$iter", headers.keys.all { it == it.lowercase(Locale.ROOT) })
            }

            val addr = MailDraft.addressFrom(raw.take(300))
            assertTrue("addressFrom must be empty or valid iter=$iter", addr.isEmpty() || MailDraft.validAddress(addr))
        }

        val failures = mutableListOf<String>()
        for (mark in listOf("\u200E", "\u200F", "\u061C")) {
            val sample = "Invoice$mark.txt"
            if (MailIntake.blocked(sample) == null) {
                failures += "MailIntake.blocked missed bidi mark U+" +
                    mark[0].code.toString(16).uppercase(Locale.ROOT).padStart(4, '0') +
                    " (MailAssistantModel.kt:69): input=${escapeForMessage(sample)}"
            }
        }
        val sepSubject = "line\u2028break\u2029bcc: x"
        if (MailDraft("a@qq.com", sepSubject, "body").validSubject) {
            failures += "MailDraft.validSubject accepted U+2028/U+2029 separators " +
                "(MailAssistantModel.kt:69, MailDraft.kt:45-46): subject=${escapeForMessage(sepSubject)}"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    // --------------------------------------------------------------------- 4. MailBody html/plain
    @Test(timeout = 60_000)
    fun fuzzMailBodyHtmlAndPlain_redosSeparatorsAndBidi() {
        val rng = Random(0x01D00 + 4)
        val htmlTokens = listOf(
            "<b>", "</b>", "<script>", "</script>", "<style>", "</style>", "<p>", "</p>", "<br>",
            "<div>", "</div>", "<!--", "-->", "<!-- comment -->", "<!DOCTYPE html>", "<?xml?>",
            "<", ">", "</", "<1", "< ", "<>", "<script>SECRET</script>", "<scriptx>", "</script",
            "&amp;", "&lt;", "&gt;", "&#65;", "&#x41;", "&#x1F600;", "&#0;", "&#xD800;", "&#x110000;",
            "&nbsp;", "&unknown;", "&;", "\n", "\r\n", "  ", "\t", "\u0000", "\u202E", "\u2028",
            "\u200B", "😀", "中文", "a", "0", "visible"
        )
        val limits = listOf(
            -5, 0, 1, 2, 5, TEXT_TRUNCATED.length - 1, TEXT_TRUNCATED.length,
            TEXT_TRUNCATED.length + 1, 32, 200, 1_000, TEXT_LIMIT, Int.MAX_VALUE
        )
        val charsetChoices = listOf(
            null, "utf-8", "utf8", "us-ascii", "iso-8859-1", "gbk", "gb2312", "gb18030",
            "big5", "\"utf-8\"", "", "bogus"
        )
        val encodingChoices = listOf(null, "base64", "quoted-printable", "7bit", "8bit", "BASE64", "binary")

        repeat(400) { iter ->
            val html = buildString {
                repeat(rng.nextInt(0, 48)) {
                    if (rng.nextInt(8) == 0) append(randomWeird(rng, 12))
                    else append(htmlTokens[rng.nextInt(htmlTokens.size)])
                }
            }
            val limit = limits[rng.nextInt(limits.size)]
            val out = try {
                htmlToPlainText(html, limit)
            } catch (t: Throwable) {
                throw AssertionError("htmlToPlainText threw iter=$iter limit=$limit html=${escapeForMessage(html)}: $t", t)
            }
            if (limit <= 0) {
                assertEquals("", out)
            } else {
                assertTrue("output length ${out.length} exceeds limit $limit iter=$iter", out.length <= limit)
                if (isValidUnicode(html)) {
                    assertFalse(
                        "htmlToPlainText emitted unpaired surrogate iter=$iter limit=$limit",
                        hasUnpairedSurrogate(out)
                    )
                }
            }

            val map = mutableMapOf<String, String>()
            if (rng.nextInt(8) != 0) {
                val type = buildString {
                    append(if (rng.nextInt(5) == 0) "text/html" else "text/plain")
                    val charset = charsetChoices[rng.nextInt(charsetChoices.size)]
                    if (charset != null) append("; charset=").append(charset)
                    repeat(rng.nextInt(0, 3)) {
                        append("; ").append(listOf("name", "format", "delsp")[rng.nextInt(3)])
                            .append('=').append(randomWeird(rng, 8))
                    }
                }
                map["content-type"] = type
            }
            val enc = encodingChoices[rng.nextInt(encodingChoices.size)]
            if (enc != null) map["content-transfer-encoding"] = enc
            if (rng.nextInt(4) != 0) {
                map["content-disposition"] = listOf("inline", "attachment", "INLINE", "")[rng.nextInt(4)]
            }
            val format = try {
                plainFormat(map)
            } catch (t: Throwable) {
                throw AssertionError("plainFormat threw iter=$iter map=$map: $t", t)
            }
            if (format != null) {
                val bytes = randomWeird(rng, 96).toByteArray(Charsets.UTF_8)
                val decoded = try {
                    format.decode(bytes)
                } catch (t: Throwable) {
                    throw AssertionError("PlainFormat.decode threw iter=$iter enc=${format.encoding}: $t", t)
                }
                if (decoded != null) {
                    assertFalse("CR survived decode iter=$iter", '\r' in decoded)
                    val stripped = decoded.replace("\n", "").replace("\t", "")
                    assertFalse(
                        "Cc/Cf survived decode iter=$iter out=${escapeForMessage(decoded)}",
                        CC_OR_CF.containsMatchIn(stripped)
                    )
                }
            }

            val headerText = "Content-Type: text/plain; charset=utf-8\r\nX-Fuzz: " +
                randomWeird(rng, 60).replace("\r", " ").replace("\n", " ") + "\r\n"
            val headers = try {
                mimeHeaders(headerText.toByteArray(Charsets.UTF_8))
            } catch (t: Throwable) {
                throw AssertionError("mimeHeaders threw iter=$iter: $t", t)
            }
            if (headers != null) {
                assertTrue("mimeHeaders keys lowercase iter=$iter", headers.keys.all { it == it.lowercase(Locale.ROOT) })
                assertFalse("mimeHeaders references not skipped iter=$iter", "references" in headers)
            }
        }

        repeat(3) { htmlToPlainText("<1<1>x", 100) }

        val failures = mutableListOf<String>()

        // Quadratic scan: every '<' looks for a distant '>' before rejecting a non-letter name.
        val hugeHtml = "<1".repeat(500_000) + ">"
        val t0 = System.nanoTime()
        val hugeOut = htmlToPlainText(hugeHtml)
        val htmlMs = msSince(t0)
        if (hugeOut.length > TEXT_LIMIT) {
            failures += "htmlToPlainText output exceeded TEXT_LIMIT: ${hugeOut.length}"
        }
        if (htmlMs >= 300.0) {
            failures += "htmlToPlainText super-linear '<' scan (MailBody.kt:273 before :283): " +
                "html len=${hugeHtml.length} took=${fmt(htmlMs)}ms; expected linear < 300ms"
        }

        val sepDecoded = PlainFormat(Charsets.UTF_8, "8bit").decode("a\u2028b\u2029c".toByteArray(Charsets.UTF_8))
        if (sepDecoded != null && ('\u2028' in sepDecoded || '\u2029' in sepDecoded)) {
            failures += "PlainFormat.decode preserved Zl/Zp separators (MailBody.kt:127-128): " +
                "out=${escapeForMessage(sepDecoded)}"
        }
        val sepDraft = MailDraft("a@qq.com", "sub", "a\u2028b\u2029c")
        if (sepDraft.validBody) {
            failures += "MailDraft.validBody accepted U+2028/U+2029 separators " +
                "(MailDraft.kt:47-48, MailAssistantModel.kt:69): body=${escapeForMessage(sepDraft.body)}"
        }

        val bidiHtml = htmlToPlainText("hello\u202Eworld\u200B", 100)
        if ('\u202E' in bidiHtml || '\u200B' in bidiHtml) {
            failures += "htmlToPlainText preserved bidi/zero-width format chars (MailBody.kt:209-224): " +
                "out=${escapeForMessage(bidiHtml)}"
        }

        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    // --------------------------------------------------------------------- 5. MailHeaders + MailDraft
    @Test(timeout = 30_000)
    fun fuzzMailHeadersAndDraft_regexHardeningAndSurrogateClipping() {
        val rng = Random(0x01D00 + 5)
        val charsets = listOf(
            "UTF-8", "utf-8", "utf8", "us-ascii", "ISO-8859-1", "gbk", "gb2312",
            "gb18030", "big5", "UTF-16", "bogus", "", "a".repeat(40)
        )
        val encodings = listOf("B", "b", "Q", "q", "X", "")
        val qTexts = listOf(
            "hello", "hello_world", "=41=42", "=ZZ", "=A", "=", "abc=0D=0Adef",
            "中文", "😀", "%41", "a".repeat(700), "\u0000", "?=", "?", "a.b-c_d"
        )
        val bTexts = listOf(
            Base64.getEncoder().encodeToString("hello".toByteArray()),
            Base64.getEncoder().encodeToString("中文😀".toByteArray()),
            Base64.getEncoder().encodeToString(("a".repeat(499) + "😀").toByteArray()),
            Base64.getEncoder().encodeToString(("a".repeat(498) + "😀").toByteArray()),
            "!!!!", "====", "", "YQ", "YQ==", "a".repeat(900)
        )
        val addressInputs = listOf(
            "", " ", "@", "a@", "@qq.com", "a@@qq.com", "a b@qq.com", "a@qq",
            "a@q.c", "a..b@qq.com", ".a@qq.com", "a.@qq.com", "a@qq..com",
            "a@-qq.com", "a@qq-.com", "a@qq.com.", "Name <a@qq.com>",
            "A <a@qq.com>", "a@qq.com, b@qq.com", "<a@qq.com>", "a@qq.com>",
            "\"Name\" <a@qq.com>", "a@qq.com\r\nBcc: x@y.com", "a\u0000@qq.com",
            "a".repeat(64) + "@qq.com", "a".repeat(65) + "@qq.com",
            "a@qq.com\n", "  a@qq.com  ", "😀@qq.com", "a@😀.com",
            "a@qq.com\u202E", "a\u200E@qq.com"
        )
        val subjectPool = listOf(
            "", " ", "Hello", "Re: Hello", "re: hi", "回复：你好", "答复: ok",
            "Fwd: x", "%0d%0a", "%250D%250A", "a%0Db", "line\r\nbreak", "tab\tok",
            "a".repeat(160), "a".repeat(161), "%25".repeat(80) + "0d",
            "验证码", "\u0000", "😀 subject", "\u202Eevil", "\u200Fsneak"
        )
        val bodyPool = listOf(
            "", " ", "hello", "line1\r\nline2", "line1\nline2", "lone\rcarriage",
            "trailing\r", "\r\n", "a".repeat(2000), "a".repeat(2001),
            "验证码 123456", "\u0000", "😀 body", "%0d%0a", "a\u2028b\u2029c"
        )

        repeat(420) { iter ->
            val raw = when (rng.nextInt(6)) {
                0 -> "=?${charsets[rng.nextInt(charsets.size)]}?${encodings[rng.nextInt(encodings.size)]}?" +
                    qTexts[rng.nextInt(qTexts.size)] + "?="
                1 -> "=?${charsets[rng.nextInt(charsets.size)]}?B?" +
                    bTexts[rng.nextInt(bTexts.size)] + (if (rng.nextBoolean()) "?=" else "")
                2 -> "=?UTF-8?Q?hello?=" + listOf(" ", "   ", "=?UTF-8?B?d29ybGQ=?=", "x")[rng.nextInt(4)]
                3 -> randomWeird(rng, 220)
                4 -> "a".repeat(rng.nextInt(0, 700)) + "😀"
                else -> listOf(
                    "=?", "=??", "=?UTF-8??", "=?UTF-8?B?", "=?UTF-8?Q??=", "?=",
                    "a".repeat(2048) + "?=", "=?UTF-8?Q?" + "=".repeat(1500),
                    "=?a?Q?hello?=", "=?UTF-8?B?YQ?=", "\u202E=?UTF-8?B?YQ==?=\u2069"
                )[rng.nextInt(11)]
            }
            val decoded = try {
                decodeWords(raw)
            } catch (t: Throwable) {
                throw AssertionError("decodeWords threw iter=$iter raw=${escapeForMessage(raw)}: $t", t)
            }
            assertTrue("decodeWords length ${decoded.length} iter=$iter", decoded.length <= 500)
            assertFalse(
                "decodeWords left Cc/Cf/Zl/Zp iter=$iter out=${escapeForMessage(decoded)}",
                CONTROL_OR_FORMAT.containsMatchIn(decoded)
            )
            if (isValidUnicode(raw)) {
                assertFalse(
                    "decodeWords unpaired surrogate from valid input iter=$iter",
                    hasUnpairedSurrogate(decoded)
                )
            }

            val strict = try {
                decodeWords(raw, strict = true)
            } catch (_: IllegalArgumentException) {
                null
            } catch (t: Throwable) {
                throw AssertionError("decodeWords(strict) threw non-IAE iter=$iter: $t", t)
            }
            if (strict != null) {
                assertTrue("strict empty implies raw empty iter=$iter", strict.isNotEmpty() || raw.isEmpty())
            }

            val rawAddr = when (rng.nextInt(6)) {
                0 -> "a".repeat(rng.nextInt(0, 260)) + "@qq.com"
                1 -> "a@" + "b".repeat(rng.nextInt(0, 270)) + ".com"
                2 -> "a@" + "b".repeat(rng.nextInt(0, 64)) + ".com"
                3 -> List(rng.nextInt(1, 12)) { "u$it@qq.com" }.joinToString(if (rng.nextBoolean()) "," else "，")
                4 -> "x".repeat(rng.nextInt(0, 125)) + "<a@qq.com>"
                else -> if (rng.nextBoolean()) addressInputs[rng.nextInt(addressInputs.size)] else randomWeird(rng, 120)
            }
            val validAddr = try {
                MailDraft.validAddress(rawAddr)
            } catch (t: Throwable) {
                throw AssertionError("validAddress threw iter=$iter raw=${escapeForMessage(rawAddr)}: $t", t)
            }
            if (validAddr) {
                assertTrue("validAddress length iter=$iter", rawAddr.length <= 254)
                assertEquals("validAddress @ count iter=$iter", 1, rawAddr.count { it == '@' })
                assertFalse("validAddress '..' iter=$iter", ".." in rawAddr)
            }
            val extracted = try {
                MailDraft.addressFrom(rawAddr)
            } catch (t: Throwable) {
                throw AssertionError("addressFrom threw iter=$iter: $t", t)
            }
            assertTrue("addressFrom must be empty or valid iter=$iter", extracted.isEmpty() || MailDraft.validAddress(extracted))

            val draft = MailDraft(
                to = if (rng.nextBoolean()) "a@qq.com" else rawAddr,
                subject = if (rng.nextBoolean()) subjectPool[rng.nextInt(subjectPool.size)] else randomWeird(rng, 200),
                body = if (rng.nextBoolean()) bodyPool[rng.nextInt(bodyPool.size)] else randomWeird(rng, 2200),
                extraTo = listOf("", "b@qq.com", "b@qq.com,c@qq.com", "b@qq.com\r\nX: y", randomWeird(rng, 100))[rng.nextInt(5)],
                cc = listOf("", "c@qq.com", "c@qq.com，d@qq.com", randomWeird(rng, 80))[rng.nextInt(4)],
                bcc = listOf("", "d@qq.com", "d@qq.com,e@qq.com", randomWeird(rng, 80))[rng.nextInt(4)]
            )
            val validTo = try {
                draft.validTo
            } catch (t: Throwable) {
                throw AssertionError("validTo threw iter=$iter: $t", t)
            }
            if (validTo) {
                assertTrue("validTo to", MailDraft.validAddress(draft.to))
                assertTrue("validTo recipients size", draft.recipients.size in 1..10)
                assertTrue("validTo recipients all", draft.recipients.all { MailDraft.validAddress(it) })
                assertEquals(
                    "validTo duplicate case check iter=$iter",
                    draft.recipients.size,
                    draft.recipients.map { it.lowercase(Locale.ROOT) }.distinct().size
                )
            }
            val validSubject = try {
                draft.validSubject
            } catch (t: Throwable) {
                throw AssertionError("validSubject threw iter=$iter: $t", t)
            }
            if (validSubject) {
                assertTrue("validSubject not blank", draft.subject.isNotBlank())
                assertTrue("validSubject length", draft.subject.length <= MailDraft.SUBJECT_LIMIT)
                assertTrue("validSubject blocked", MailIntake.blocked(draft.subject) == null)
                assertTrue("validSubject ISO control", draft.subject.none(Char::isISOControl))
            }
            val validBody = try {
                draft.validBody
            } catch (t: Throwable) {
                throw AssertionError("validBody threw iter=$iter: $t", t)
            }
            if (validBody) {
                assertTrue("validBody length", draft.body.length <= MailDraft.BODY_LIMIT)
                assertTrue("validBody blocked", MailIntake.blocked(draft.body) == null)
                assertFalse("validBody lone CR", draft.body.replace("\r\n", "").contains('\r'))
            }
            val mailto = try {
                draft.mailto()
            } catch (t: Throwable) {
                throw AssertionError("mailto threw iter=$iter: $t", t)
            }
            if (mailto != null) {
                assertTrue(mailto.startsWith("mailto:"))
                assertFalse("CR in mailto: ${escapeForMessage(mailto)}", '\r' in mailto)
                assertFalse("LF in mailto: ${escapeForMessage(mailto)}", '\n' in mailto)
                assertFalse("whitespace in mailto: ${escapeForMessage(mailto)}", mailto.any(Char::isWhitespace))
            }
        }

        val failures = mutableListOf<String>()

        // Regression: the 500-char cut must not leave the high half of a valid pair.
        val highCut = decodeWords("a".repeat(499) + "😀")
        if (hasUnpairedSurrogate(highCut)) {
            failures += "decodeWords 500-char cut left trailing high surrogate (MailHeaders.kt:54-55): " +
                "len=${highCut.length}"
        }

        // Lone low surrogate at the cut is not repaired by the high-surrogate-only guard.
        val lowAtCut = decodeWords("a".repeat(499) + "\uDC00")
        if (hasUnpairedSurrogate(lowAtCut)) {
            failures += "decodeWords non-strict mode left unpaired low surrogate at 500-char cut " +
                "(MailHeaders.kt:50-56): len=${lowAtCut.length} tail=\\u" +
                lowAtCut.last().code.toString(16).padStart(4, '0')
        }
        val loneLowEarly = decodeWords("\uDC00" + "b".repeat(100))
        if (hasUnpairedSurrogate(loneLowEarly)) {
            failures += "decodeWords non-strict mode left unpaired low surrogate inside kept prefix " +
                "(MailHeaders.kt:50-56): len=${loneLowEarly.length}"
        }

        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    // --------------------------------------------------------------------- 6. InboxThreads/MailBrief/readMailSlots
    @Test(timeout = 30_000)
    fun fuzzInboxThreadsMailBriefAndReadMailSlots_longRepeatsAndControls() {
        val rng = Random(0x01D00 + 6)
        val pool = listOf(
            "", " ", "a", "b", "c", "d", "id-1", "x".repeat(300), "😀", "𠀀",
            "\uD83D", "\uDE00", "\u202E", "\u200F", "\u200E", "\u061C", "\u0000",
            "\u2028", "\u2029", "验证码", "From: a@qq.com", "r".repeat(64)
        )

        repeat(340) { iter ->
            val key0 = InboxKey("acct", "ver", 1L, if (rng.nextInt(8) == 0) "Other" else "INBOX")
            val rowCount = rng.nextInt(0, 25)
            val rows = List(rowCount) { index ->
                val key = if (rng.nextInt(8) == 0) key0.copy(folder = "Other") else key0
                val thread = if (rng.nextInt(6) == 0) null else ThreadIds(
                    pool[rng.nextInt(pool.size)],
                    List(rng.nextInt(0, 9)) {
                        if (rng.nextInt(10) == 0) "missing" else pool[rng.nextInt(pool.size)]
                    }
                )
                InboxHeader(
                    key, rng.nextLong(1, 100_000),
                    "s$index" + randomWeird(rng, 20),
                    "f$index" + randomWeird(rng, 20),
                    "d$index",
                    thread, rng.nextBoolean()
                )
            }
            val threads = try {
                InboxThreads(rows)
            } catch (t: Throwable) {
                throw AssertionError("InboxThreads threw iter=$iter: $t", t)
            }
            for (row in rows) {
                val related = try {
                    threads.related(row)
                } catch (t: Throwable) {
                    throw AssertionError("related() threw iter=$iter: $t", t)
                }
                assertFalse("related() must exclude itself iter=$iter", related.any { it === row })
                assertTrue("related() same key iter=$iter", related.all { it.key == row.key })
                assertTrue("related() size iter=$iter", related.size <= rows.size)
                for (other in related) {
                    assertTrue("related() symmetric iter=$iter", threads.related(other).any { it === row })
                }
                assertEquals(
                    "related() deterministic iter=$iter",
                    related.map { System.identityHashCode(it) },
                    threads.related(row).map { System.identityHashCode(it) }
                )
            }

            if (iter % 4 == 0) {
                val accounts = List(2) { index ->
                    MailAccount(
                        id = "a$index", address = "u$index@qq.com",
                        incoming = MailCheck.OK, outgoing = MailCheck.OK, checkedAt = 1L
                    )
                }
                val briefRows = rows.take(10).mapIndexed { index, header ->
                    AccountHeader(accounts[index % 2], header, index + 1)
                }
                val result = CombinedInbox(
                    rows = if (rng.nextInt(5) == 0) emptyList() else briefRows,
                    unavailable = accounts.filter { rng.nextBoolean() },
                    next = if (rng.nextBoolean()) {
                        mapOf(accounts[0] to InboxCursor(InboxKey("a0", "v", 1L), listOf(5L, 4L)))
                    } else emptyMap(),
                    interrupted = accounts.filter { rng.nextInt(6) == 0 }.toSet(),
                    limited = accounts.filter { rng.nextInt(7) == 0 }.toSet()
                )
                val period = listOf(null, MailPeriod.TODAY, MailPeriod.YESTERDAY, MailPeriod.WEEK)[rng.nextInt(4)]
                val brief = try {
                    mailBrief(period, briefRows, result)
                } catch (t: Throwable) {
                    throw AssertionError("mailBrief threw iter=$iter period=$period: $t", t)
                }
                val scope = when (period) {
                    MailPeriod.TODAY -> "今天"
                    MailPeriod.YESTERDAY -> "昨天"
                    MailPeriod.WEEK -> "近七天"
                    null -> "最近"
                }
                assertTrue("mailBrief scope prefix iter=$iter: ${escapeForMessage(brief)}", brief.startsWith(scope))
                assertTrue(
                    "mailBrief sentence must end with 。 iter=$iter: ${escapeForMessage(brief)}",
                    brief.substringBefore('\n').endsWith("。")
                )
                assertFalse("mailBrief emitted unpaired surrogate iter=$iter", hasUnpairedSurrogate(brief))
            }

            if (iter % 4 == 1) {
                val ids = List(rng.nextInt(0, 5)) { pool[rng.nextInt(pool.size)] }
                val payloads = ids.distinct().associateWith { id ->
                    if (rng.nextInt(4) == 0) {
                        randomWeird(rng, 80)
                    } else {
                        val hash = id.hashCode().toLong() and 0x7FFFFFFFL
                        val account = MailAccount(
                            id = id,
                            address = "u${iter}_$hash@qq.com",
                            incoming = MailCheck.OK,
                            outgoing = MailCheck.OK,
                            checkedAt = iter.toLong()
                        )
                        runCatching { Json.encodeToString(MailCredential(account, "Abcd1234")) }
                            .getOrElse { "{}" }
                    }
                }
                val snapshot = try {
                    readMailSlots(ids) { payloads[it] }
                } catch (t: Throwable) {
                    throw AssertionError("readMailSlots threw iter=$iter ids=$ids: $t", t)
                }
                assertEquals(
                    "unavailable accounting iter=$iter ids=$ids",
                    ids.size, snapshot.entries.size + snapshot.unavailable
                )
                assertTrue(snapshot.unavailable >= 0)
                assertTrue(snapshot.entries.size <= ids.size)
                val addresses = mutableSetOf<String>()
                for (entry in snapshot.entries) {
                    assertTrue("entry id not requested iter=$iter", entry.account.id in ids)
                    assertEquals(1, entry.schema)
                    assertNotNull(MailService.resolve(entry.account.address))
                    assertTrue(validMailCode(entry.code))
                    assertTrue("duplicate address escaped iter=$iter", addresses.add(entry.account.address))
                }
            }
        }
    }
}
