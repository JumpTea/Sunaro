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
import io.sunaro.app.core.mail.MailAccounts
import io.sunaro.app.core.mail.MailChange
import io.sunaro.app.core.mail.MailCheck
import io.sunaro.app.core.mail.MailCredential
import io.sunaro.app.core.mail.MailDraft
import io.sunaro.app.core.mail.MailIntake
import io.sunaro.app.core.mail.MailPeriod
import io.sunaro.app.core.mail.MailPreview
import io.sunaro.app.core.mail.MailProvider
import io.sunaro.app.core.mail.MailService
import io.sunaro.app.core.mail.MailVault
import io.sunaro.app.core.mail.PlainFormat
import io.sunaro.app.core.mail.ReplyOrigin
import io.sunaro.app.core.mail.TEXT_LIMIT
import io.sunaro.app.core.mail.TEXT_TRUNCATED
import io.sunaro.app.core.mail.ThreadIds
import io.sunaro.app.core.mail.VaultSnapshot
import io.sunaro.app.core.mail.attachmentName
import io.sunaro.app.core.mail.decodeHeader
import io.sunaro.app.core.mail.decodeWords
import io.sunaro.app.core.mail.htmlToPlainText
import io.sunaro.app.core.mail.mailBrief
import io.sunaro.app.core.mail.mailCharset
import io.sunaro.app.core.mail.mimeAttachmentName
import io.sunaro.app.core.mail.mimeHeaders
import io.sunaro.app.core.mail.plainFormat
import io.sunaro.app.core.mail.readMailSlots
import io.sunaro.app.core.mail.validMailCode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.text.Normalizer
import java.util.Base64
import java.util.Locale
import kotlin.random.Random

/**
 * T11_CoreMail_2 fuzz suite: InboxThreads, MailAccounts, MailAssistantModel,
 * MailAttachmentName, MailBody, MailBrief, MailDraft and MailHeaders.
 *
 * Only pure JVM/Kotlin APIs are exercised. No Android Context/Bitmap/Uri/Log is touched.
 */
class Fuzz_T11_CoreMail_2_Test {

    private companion object {
        const val BASE_SEED = 0x7A11C0FFL

        val NASTY = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001B", "\u007F",
            "\u3000", "\u202E", "\u202A\u200F", "\uFEFF", "\uFFFD",
            "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
            "..", "../", "..\\", "../../etc/passwd", "/", "\\", ":", "\u2215", "\u2044", ".",
            "..txt", "验证码", "动态密码", "password: x", "token=abc", "=?UTF-8?B?",
            "<a@b.com>", "a@qq.com", "%%", "%0d%0a", "null", "NaN", "Infinity",
            "-1", "9223372036854775808", "http://[::1", "\u0000://", "\uD800", "\uDFFF",
            "\u200B", "\u2028", "\u2029", "a\u0301", "ＡＢＣ／Ｄ", "scripts"
        )

        val CONTROL_OR_FORMAT = Regex("""[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]""")
        val BAD_ATTACHMENT_NAME = Regex("""[\p{Cc}\p{Cf}\p{Zl}\p{Zp}\uFFFD/\\:\u2215\u2044]""")
    }

    // ---------------------------------------------------------------- helpers

    private fun Random.nextWeirdString(maxLen: Int): String {
        val target = if (maxLen <= 0) 0 else nextInt(maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard < target + 6) {
            guard++
            when (nextInt(16)) {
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

    private fun percentDecode(s: String): String {
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%') {
                if (i + 2 >= s.length) throw AssertionError("truncated percent escape in <$s>")
                val hex = s.substring(i + 1, i + 3)
                val value = hex.toIntOrNull(16) ?: throw AssertionError("bad percent escape %$hex in <$s>")
                out.write(value)
                i += 3
            } else {
                if (c.code > 127) throw AssertionError("raw non-ASCII char '$c' in encoded mailto part <$s>")
                out.write(c.code)
                i++
            }
        }
        return out.toByteArray().toString(Charsets.UTF_8)
    }

    private fun assertValidAttachmentName(name: String) {
        assertTrue("name length ${name.length}", name.length in 1..120)
        assertEquals("name must be NFC", Normalizer.normalize(name, Normalizer.Form.NFC), name)
        val check = Normalizer.normalize(name, Normalizer.Form.NFKC)
        assertTrue("normalized check blank: <$check>", check.isNotBlank())
        assertEquals("normalized check not trimmed: <$check>", check.trim(), check)
        assertFalse("name ends with dot: <$check>", check.endsWith('.'))
        assertFalse("unsafe name chars: <$check>", BAD_ATTACHMENT_NAME.containsMatchIn(check))
        assertFalse("encoded-word marker in name: <$check>", "=?" in check)
        assertFalse("encoded-word marker in name: <$check>", "?=" in check)
    }

    // ---------------------------------------------------------------- 1. InboxThreads

    @Test
    fun fuzzInboxThreadsGroupingInvariants() {
        val rng = Random(BASE_SEED + 1)
        val pool = listOf("a", "b", "c", "d", "e", "", " ", "id-1", "😀", "../x", "\u0000", "x".repeat(120))
        val key0 = InboxKey("account", "version", 1L, "INBOX")
        repeat(300) { round ->
            val n = rng.nextInt(0, 31)
            val rows = List(n) { index ->
                val key = if (rng.nextInt(6) == 0) key0.copy(folder = "Other") else key0
                val thread = if (rng.nextInt(6) == 0) null else ThreadIds(
                    pool[rng.nextInt(pool.size)],
                    List(rng.nextInt(0, 5)) { pool[rng.nextInt(pool.size)] }
                )
                InboxHeader(
                    key, rng.nextLong(1, 10_000), "s$index", "f$index", "d$index",
                    thread, rng.nextBoolean()
                )
            }
            val threads = try {
                InboxThreads(rows)
            } catch (t: Throwable) {
                throw AssertionError("InboxThreads threw on round $round: ${t::class.simpleName}: ${t.message}", t)
            }
            for (row in rows) {
                val related = try {
                    threads.related(row)
                } catch (t: Throwable) {
                    throw AssertionError("related() threw on round $round: $t", t)
                }
                assertFalse("related() must exclude itself on round $round", related.any { it === row })
                assertTrue("related() must stay inside the same key on round $round", related.all { it.key == row.key })
                assertTrue("related() size cannot exceed input on round $round", related.size <= rows.size)
                for (other in related) {
                    assertTrue(
                        "related() must be symmetric on round $round",
                        threads.related(other).any { it === row }
                    )
                }
                assertEquals(
                    "related() must be deterministic on round $round",
                    related.map { System.identityHashCode(it) },
                    threads.related(row).map { System.identityHashCode(it) }
                )
            }
        }
    }

    // ---------------------------------------------------------------- 2. MailAccounts

    @Test
    fun fuzzMailAccountsReadMailSlotsAndStateMachine() = runTest {
        val rng = Random(BASE_SEED + 2)
        val malformedPayloads = listOf(
            "", "null", "[]", "{}", "not json", "{\"account\":null}", "{\"schema\":1}",
            "{\"account\":", "[".repeat(200) + "]".repeat(200),
            "1e9999", "NaN", "Infinity", "-9223372036854775809",
            "{\"account\":{\"id\":\"id0\",\"address\":\"u@qq.com\",\"incoming\":\"OK\"," +
                "\"outgoing\":\"OK\",\"checkedAt\":1},\"code\":\"Abcd1234\",\"schema\":1} trailing"
        )
        val idPool = listOf(
            "id0", "id1", "id2", "id3", "", " ", " id0", "id0\n", "../id0",
            "x".repeat(200), "😀", "\u0000", "id0\u202E"
        )
        repeat(300) { round ->
            val ids = List(rng.nextInt(0, 5)) { idPool[rng.nextInt(idPool.size)] }
            var seq = 0
            val responses = ids.distinct().associateWith { id ->
                val slot = seq++
                val base = MailAccount(
                    id = id,
                    address = "u${round}_$slot@qq.com",
                    incoming = MailCheck.OK,
                    outgoing = MailCheck.OK,
                    checkedAt = round.toLong()
                )
                when (rng.nextInt(10)) {
                    0 -> null
                    1 -> malformedPayloads[rng.nextInt(malformedPayloads.size)]
                    2 -> rng.nextWeirdString(50)
                    3 -> Json.encodeToString(MailCredential(base, "Abcd1234"))
                    4 -> Json.encodeToString(MailCredential(base.copy(id = id + "x"), "Abcd1234"))
                    5 -> Json.encodeToString(MailCredential(base, "Abcd1234", schema = 2))
                    6 -> Json.encodeToString(MailCredential(base.copy(address = "BAD ADDRESS"), "Abcd1234"))
                    7 -> Json.encodeToString(MailCredential(base, "12345678"))
                    8 -> Json.encodeToString(MailCredential(base.copy(address = "same@qq.com"), "Abcd1234"))
                    else -> Json.encodeToString(MailCredential(base, "Abcd1234", schema = 1, draft = null))
                }
            }
            val snapshot = try {
                readMailSlots(ids) { responses[it] }
            } catch (t: Throwable) {
                throw AssertionError("readMailSlots threw on round $round for ids=$ids: $t", t)
            }
            assertEquals(
                "unavailable accounting broken on round $round for ids=$ids",
                ids.size, snapshot.entries.size + snapshot.unavailable
            )
            assertTrue(snapshot.unavailable >= 0)
            assertTrue(snapshot.entries.size <= ids.size)
            val addresses = mutableSetOf<String>()
            for (entry in snapshot.entries) {
                assertTrue("entry id ${entry.account.id} not requested on round $round", entry.account.id in ids)
                assertEquals(1, entry.schema)
                assertNotNull(MailService.resolve(entry.account.address))
                assertTrue(validMailCode(entry.code))
                assertTrue("duplicate address escaped on round $round", addresses.add(entry.account.address))
            }
        }

        // Minimal state-machine / malformed-draft checks on the in-memory vault.
        val stored = linkedMapOf<String, MailCredential>()
        val vault = object : MailVault {
            override fun load(): VaultSnapshot = VaultSnapshot(stored.values.toList())
            override fun write(id: String, value: MailCredential?): Boolean {
                if (value == null) stored.remove(id) else stored[id] = value
                return true
            }
        }
        val provider = object : MailProvider {
            override suspend fun check(channel: io.sunaro.app.core.mail.MailChannel, address: String, code: String): MailCheck =
                MailCheck.OK
        }
        val accounts = MailAccounts(vault, provider)
        val address = "fuzz.user@qq.com"
        val code = "Abcd1234"

        val bad = runCatching { accounts.connect("bad@example.com", code) }
        assertTrue("connect() should reject malformed address", bad.exceptionOrNull() is IllegalArgumentException)

        val saved = accounts.connect(address, code)
        assertEquals(MailChange.SAVED, saved.change)
        assertEquals(MailCheck.OK, saved.incoming)
        assertEquals(MailCheck.OK, saved.outgoing)
        assertEquals(MailChange.DUPLICATE, accounts.connect(address, code).change)
        assertEquals(1, accounts.directory().accounts.size)
        val entry = stored.values.single()

        val malformedDrafts = listOf(
            "", "null", "[]", "{}", "not json", "{\"revision\":\"r\"}",
            "{\"revision\":\"r\",\"to\":\"a@qq.com\",\"subject\":\"s\",\"body\":\"b\",\"unknown\":1}",
            "[".repeat(200) + "]".repeat(200)
        )
        for (raw in malformedDrafts) {
            stored[entry.account.id] = entry.copy(draft = raw)
            accounts.directory(retry = true)
            val slot = try {
                accounts.draft(entry.account)
            } catch (t: Throwable) {
                throw AssertionError("draft() threw for malformed draft <$raw>: $t", t)
            }
            assertNotNull("draft() returned null for live account and draft <$raw>", slot)
            assertEquals(raw, slot!!.raw)
            assertTrue("malformed draft <$raw> should be marked damaged", slot.damaged)
            assertNull("malformed draft <$raw> must not decode", slot.draft)
        }
    }

    // ---------------------------------------------------------------- 3. MailAssistantModel

    @Test
    fun fuzzMailAssistantModelIntakeAndNotifications() {
        val rng = Random(BASE_SEED + 3)
        val predefined = listOf(
            "", " ", "\n", "\t\r\n", "\u0000", "\uD800", "ok\uD83D", "\uDE00x",
            "a".repeat(MailIntake.LIMIT + 1), " ".repeat(MailIntake.LIMIT + 1),
            "验证码 123456", "password: hunter2", "PEM-MARKER-BLOCK",
            "Subject: hi", "From: a@qq.com\n周五下午三点请回复确认",
            "From: Alice <alice@qq.com>\nSubject: Meeting\n明天下午3点开会？",
            "> quoted reply", "No Reply <noreply@qq.com>\n系统自动发送",
            "3封新邮件", "收件箱(12)", "今天" + " ".repeat(500) + "3点请回复确认",
            "今天3点改到周五", "请确认今天3点前回复", "On Mon, Bob wrote:\nabc",
            "From: a@qq.com\nReply-To: b@qq.com\nSubject: hi\n请回复",
            "From: a@qq.com\nTo: b@qq.com\nSubject: hi\n请回复"
        )
        repeat(250) { round ->
            val raw = when (rng.nextInt(6)) {
                0 -> predefined[rng.nextInt(predefined.size)]
                1 -> rng.nextWeirdString(120)
                2 -> buildString {
                    repeat(rng.nextInt(1, 5)) {
                        append(listOf("From: ", "Subject: ", "To: ", "Reply-To: ", "发件人：", "主题: ")[rng.nextInt(6)])
                        append(rng.nextWeirdString(20))
                        append('\n')
                    }
                    append(rng.nextWeirdString(40))
                }
                3 -> listOf("今天", "明天", "周五", "下午", "3点", "前", "截止", " ", "\n", "。", "？")
                    .let { parts -> List(rng.nextInt(1, 8)) { parts[rng.nextInt(parts.size)] }.joinToString("") }
                4 -> listOf("验证码", "校验码", "otp", "password", "token", "密钥", "登录码")
                    .let { words ->
                        val w = words[rng.nextInt(words.size)]
                        w + listOf(": ", " ", "：", "=")[rng.nextInt(4)] + rng.nextWeirdString(12)
                    }
                else -> rng.nextWeirdString(260)
            }
            val blocked = try {
                MailIntake.blocked(raw)
            } catch (t: Throwable) {
                throw AssertionError("blocked() threw on round $round: $t", t)
            }
            val parsed = try {
                MailIntake.parse(raw)
            } catch (t: Throwable) {
                throw AssertionError("parse() threw on round $round for <${raw.take(80)}>: $t", t)
            }
            assertEquals(
                "parse() nullability must follow blocked() on round $round",
                blocked == null, parsed != null
            )
            if (parsed != null) {
                assertTrue("sender too long on round $round: ${parsed.sender.length}", parsed.sender.length <= 96)
                assertTrue("subject too long on round $round: ${parsed.subject.length}", parsed.subject.length <= 120)
                assertTrue("highlight too long on round $round: ${parsed.highlight.length}", parsed.highlight.length <= 190)
                assertTrue(parsed.address.isEmpty() || MailDraft.validAddress(parsed.address))
                assertFalse("noReply and needsReply cannot both be true", parsed.noReply && parsed.needsReply)
                if (parsed.address.isNotEmpty()) {
                    assertFalse(parsed.noReply)
                    assertFalse(parsed.ambiguousReply)
                }
                assertEquals(
                    parsed.timeCue.isNotBlank() && !parsed.timeCue.endsWith("前") &&
                        !parsed.timeCue.endsWith("截止") && !parsed.timeBlocked,
                    parsed.canConfirmTime
                )
            }
        }

        val mailApps = listOf(
            "com.google.android.gm", "com.microsoft.office.outlook", "com.tencent.androidqqmail",
            "com.netease.mail", "com.fsck.k9"
        )
        val packages = mailApps + listOf("com.tencent.mm", "com.example.app", "", "com.google.android.gm ")
        repeat(50) { round ->
            val items = List(rng.nextInt(0, 7)) { index ->
                val pkg = packages[rng.nextInt(packages.size)]
                InfoItem(
                    id = "item-$round-$index",
                    kind = if (rng.nextInt(5) == 0) InfoSourceKind.CALL_LOG else InfoSourceKind.NOTIFICATION,
                    sourcePkg = pkg,
                    sourceLabel = rng.nextWeirdString(12),
                    title = rng.nextWeirdString(40),
                    body = rng.nextWeirdString(80),
                    timestamp = rng.nextLong(-1_000, 100_000),
                    handled = rng.nextBoolean()
                )
            }
            val access = InboxAccess(
                notifications = true,
                filter = NotificationFilterConfig(blockOtpCodes = false, collapseBurstWindowSec = 0)
            )
            val notices = try {
                MailIntake.notifications(items, access)
            } catch (t: Throwable) {
                throw AssertionError("notifications() threw on batch $round: $t", t)
            }
            assertTrue(notices.size <= 40)
            assertTrue(notices.all { it.item.sourcePkg in mailApps })
            assertTrue(notices.all { it.item.kind == InfoSourceKind.NOTIFICATION })
            assertTrue(notices.all { it.item.body.isNotBlank() })
            assertTrue(notices.all { MailIntake.blocked(it.item.title + "\n" + it.item.body) == null })
            assertEquals(
                "notifications() distinctBy broken on batch $round",
                notices.size,
                notices.map {
                    listOf(it.item.sourcePkg, it.preview.sender, it.preview.subject, it.preview.body)
                }.distinct().size
            )
            val cmp = compareBy<io.sunaro.app.core.mail.MailNotice> { it.item.handled }
                .thenByDescending { it.preview.needsReply }
                .thenByDescending { it.preview.important }
                .thenByDescending { it.item.timestamp }
            for (i in 1 until notices.size) {
                assertTrue(
                    "notifications() order broken on batch $round",
                    cmp.compare(notices[i - 1], notices[i]) <= 0
                )
            }
            assertTrue(MailIntake.notifications(items, InboxAccess(notifications = false)).isEmpty())
        }

        // Explicit probe: a very long whitespace run between date and time is captured into timeCue.
        val padded = MailIntake.parse("今天" + " ".repeat(500) + "3点请回复确认")
        assertNotNull(padded)
        assertTrue(
            "timeCue must be bounded (got ${padded!!.timeCue.length} chars)",
            padded.timeCue.length <= 120
        )
    }

    // ---------------------------------------------------------------- 4. MailAttachmentName

    @Test
    fun fuzzMailAttachmentNameParsing() {
        val rng = Random(BASE_SEED + 4)
        val keys = listOf(
            "name", "filename", "name*", "filename*", "name*0", "filename*0",
            "name*1", "filename*1", "name*0*", "filename*0*", "name*1*", "filename*1*",
            "NAME", "Filename", "name*01", "name*x", "nameextra", "*", ""
        )
        val values = listOf(
            "Report.txt", "测试.txt", "a.csv",
            "UTF-8''%E6%B5%8B%E8%AF%95.txt", "utf-8''a%2Fb.txt",
            "UTF-8''%ZZ", "''", "''%", "UTF-8'en'bad",
            "=?UTF-8?B?5rWL6K-VLnR4dA==?=", "=?GBK?Q?=B2=E2=CA=D4.txt?=",
            "=?UTF-8?Q?=ZZ.txt?=", "a".repeat(1025), "", " ", ".",
            "..", "../a.txt", "a/b.txt", "a\\b.txt", "a:b.txt",
            "ＡＢＣ.txt", "ﬁle.txt", "a\u0000.txt", "a\u202E.txt",
            "=?UTF-8?B?@@@?=", "=?UNKNOWN?B?YQ==?=", "no-encoded.txt"
        )
        fun valueFor(): Any? = when (rng.nextInt(12)) {
            0 -> rng.nextWeirdString(30)
            1 -> 12345
            2 -> null
            3 -> listOf("nested")
            4 -> values[rng.nextInt(values.size)]
            5 -> values[rng.nextInt(values.size)]
            6 -> values[rng.nextInt(values.size)]
            7 -> "x".repeat(rng.nextInt(0, 40)) + ".txt"
            8 -> ""
            else -> values[rng.nextInt(values.size)]
        }
        fun pairs(): List<Any?>? = when (rng.nextInt(8)) {
            0 -> null
            1 -> emptyList<Any?>()
            else -> {
                val sb = mutableListOf<Any?>()
                val count = rng.nextInt(0, 5)
                repeat(count) {
                    sb += if (rng.nextInt(10) == 0) valueFor() else keys[rng.nextInt(keys.size)]
                    sb += valueFor()
                }
                if (rng.nextInt(9) == 0) sb += keys[rng.nextInt(keys.size)] // odd length
                sb.filterNotNull()
            }
        }

        repeat(230) { round ->
            val type = pairs()
            val disposition = pairs()
            val result = try {
                attachmentName(type, disposition)
            } catch (t: Throwable) {
                throw AssertionError("attachmentName threw on round $round type=$type disposition=$disposition: $t", t)
            }
            if (result != null) assertValidAttachmentName(result)
        }

        repeat(90) { round ->
            val sb = StringBuilder()
            repeat(rng.nextInt(0, 4)) { line ->
                val key = listOf("Content-Type", "Content-Disposition", "X-Other")[rng.nextInt(3)]
                sb.append(key)
                if (rng.nextInt(7) != 0) {
                    sb.append(": text/plain")
                    repeat(rng.nextInt(0, 5)) {
                        sb.append("; ")
                        sb.append(keys[rng.nextInt(keys.size)])
                        sb.append('=')
                        if (rng.nextBoolean()) {
                            sb.append('"')
                            sb.append(values[rng.nextInt(values.size)].replace("\"", "\\\""))
                            sb.append('"')
                        } else {
                            sb.append(values[rng.nextInt(values.size)])
                        }
                    }
                }
                if (line < 3) sb.append(if (rng.nextInt(4) == 0) "\r\n " else "\r\n")
            }
            val bytes = if (rng.nextInt(3) == 0) {
                ByteArray(rng.nextInt(0, 200)) { rng.nextInt(0, 256).toByte() }
            } else {
                rng.nextWeirdString(30) + sb.toString() + rng.nextWeirdString(20)
            }.let { if (it is ByteArray) it else it.toString().toByteArray(Charsets.UTF_8) }
            val result = try {
                mimeAttachmentName(bytes)
            } catch (t: Throwable) {
                throw AssertionError("mimeAttachmentName threw on round $round: $t", t)
            }
            if (result != null) assertValidAttachmentName(result)
        }

        assertEquals(
            "测试.txt",
            attachmentName(null, listOf("filename*", "UTF-8''%E6%B5%8B%E8%AF%95.txt"))
        )
        assertEquals(
            "测试.txt",
            attachmentName(
                null,
                listOf("filename*0*", "UTF-8''%E6%B5%8B", "filename*1*", "%E8%AF%95.txt")
            )
        )
        assertNull(attachmentName(listOf("name", "a.txt", "name", "b.txt"), null))
        assertNull(attachmentName(listOf("name", "a.txt", "b.txt"), null))
        assertNull(attachmentName(listOf("name", "../a.txt"), null))
    }

    // ---------------------------------------------------------------- 5. MailBody

    @Test
    fun fuzzMailBodyHtmlAndPlainFormats() {
        val rng = Random(BASE_SEED + 5)
        val htmlTokens = listOf(
            "<b>", "</b>", "<script>", "</script>", "<style>", "</style>", "<p>", "</p>", "<br>",
            "<div>", "</div>", "<!--", "-->", "<!-- comment -->", "<!DOCTYPE html>", "<?xml?>",
            "<", ">", "</", "<SCRIPT>SECRET</SCRIPT>", "<scriptx>", "</script",
            "&amp;", "&lt;", "&gt;", "&quot;", "&apos;", "&#65;", "&#x41;", "&#x1F600;",
            "&#0;", "&#xD800;", "&#x110000;", "&#+65;", "&nbsp;", "&unknown;", "&;", "&#;",
            "\n", "\r\n", "  ", "\t", "\u0000", "\u202E", "😀", "中文", "a", "0", "visible"
        )
        val limits = listOf(
            -5, 0, 1, 2, 5, TEXT_TRUNCATED.length - 1, TEXT_TRUNCATED.length,
            TEXT_TRUNCATED.length + 1, 32, 200, 1_000, TEXT_LIMIT, Int.MAX_VALUE
        )
        repeat(300) { round ->
            val html = buildString {
                repeat(rng.nextInt(0, 40)) {
                    if (rng.nextInt(8) == 0) append(rng.nextWeirdString(12)) else append(htmlTokens[rng.nextInt(htmlTokens.size)])
                }
            }
            val limit = limits[rng.nextInt(limits.size)]
            val out = try {
                htmlToPlainText(html, limit)
            } catch (t: Throwable) {
                throw AssertionError("htmlToPlainText threw on round $round limit=$limit: $t", t)
            }
            if (limit <= 0) {
                assertEquals("", out)
            } else {
                assertTrue("output length ${out.length} exceeds limit $limit on round $round", out.length <= limit)
                if (!hasUnpairedSurrogate(html)) {
                    assertFalse(
                        "htmlToPlainText emitted unpaired surrogate on round $round for limit=$limit",
                        hasUnpairedSurrogate(out)
                    )
                }
            }
            if (limit > 0) {
                assertTrue("cannot be longer than limit on round $round", out.length <= limit)
            }
        }
        // Hidden elements and truncation marker sanity.
        assertEquals("visible", htmlToPlainText("<script>SECRET</script>visible", 100))
        assertEquals("a\nb", htmlToPlainText("<p>a</p><p>b</p>", 100))
        assertFalse("SECRET" in htmlToPlainText("<script>SECRET</script>visible", 100))
        val huge = "a".repeat(TEXT_LIMIT + 10)
        val truncatedOut = htmlToPlainText(huge, 100)
        assertTrue(truncatedOut.length <= 100)
        assertTrue(truncatedOut.endsWith("…") || truncatedOut.endsWith("）"))

        val charsetChoices = listOf(
            null, "utf-8", "utf8", "UTF-8", "\"utf-8\"", "us-ascii", "ascii",
            "iso-8859-1", "gbk", "gb2312", "gb18030", "big5", "utf-16", "", "bogus"
        )
        val encodingChoices = listOf(null, "base64", "quoted-printable", "7bit", "8bit", "BASE64", "", "binary")
        val dispositionChoices = listOf(null, "inline", "attachment", "inline; name=x", "INLINE", "")
        repeat(100) { round ->
            val type = buildString {
                append(if (rng.nextInt(5) == 0) "text/html" else "text/plain")
                val charset = charsetChoices[rng.nextInt(charsetChoices.size)]
                if (charset != null) append("; charset=").append(if (rng.nextBoolean()) charset else rng.nextWeirdString(10))
                repeat(rng.nextInt(0, 3)) {
                    append("; ").append(listOf("name", "format", "delsp")[rng.nextInt(3)])
                        .append('=').append(rng.nextWeirdString(8))
                }
            }
            val map = mutableMapOf<String, String>()
            if (rng.nextInt(8) != 0) map["content-type"] = type
            val enc = encodingChoices[rng.nextInt(encodingChoices.size)]
            if (enc != null) map["content-transfer-encoding"] = enc
            val disp = dispositionChoices[rng.nextInt(dispositionChoices.size)]
            if (disp != null) map["content-disposition"] = disp
            val format = try {
                plainFormat(map)
            } catch (t: Throwable) {
                throw AssertionError("plainFormat threw on round $round map=$map: $t", t)
            }
            if (format != null) {
                val bytes = ByteArray(rng.nextInt(0, 80)) { rng.nextInt(0, 256).toByte() }
                val decoded = try {
                    format.decode(bytes)
                } catch (t: Throwable) {
                    throw AssertionError("PlainFormat.decode threw on round $round enc=${format.encoding}: $t", t)
                }
                if (decoded != null) {
                    assertFalse("CR survived decode on round $round", '\r' in decoded)
                    val stripped = decoded.replace("\n", "").replace("\t", "")
                    assertFalse(
                        "control or format char survived decode on round $round",
                        CONTROL_OR_FORMAT.containsMatchIn(stripped)
                    )
                }
            }
        }

        repeat(100) { round ->
            val raw = buildString {
                repeat(rng.nextInt(0, 8)) {
                    if (rng.nextInt(5) == 0) {
                        append(rng.nextWeirdString(12))
                    } else {
                        append(listOf("Content-Type", "content-type", "From", "X-A", "Subject", "References", "In-Reply-To")[rng.nextInt(7)])
                        if (rng.nextInt(7) != 0) append(": ").append(rng.nextWeirdString(20))
                    }
                    append(if (rng.nextBoolean()) "\r\n" else "\r\n ")
                }
            }
            val bytes = raw.toByteArray(Charsets.UTF_8)
            val headers = try {
                mimeHeaders(bytes)
            } catch (t: Throwable) {
                throw AssertionError("mimeHeaders threw on round $round: $t", t)
            }
            if (headers != null) {
                assertTrue(headers.keys.all { it == it.lowercase(Locale.ROOT) })
                assertTrue(headers.values.all { it == it.trim().lowercase(Locale.ROOT) })
                assertFalse("references" in headers)
                assertFalse("in-reply-to" in headers)
            }
        }
        assertNull(mimeHeaders("From: a\r\nFrom: b\r\n".toByteArray()))
        assertNull(mimeHeaders("no-colon-line\r\n".toByteArray()))
        assertNull(mimeHeaders("Bad\u0000: x\r\nnoColon\r\n".toByteArray()))
        assertNotNull(mimeHeaders("Content-Type: text/plain\r\n".toByteArray()))
    }

    // ---------------------------------------------------------------- 6. MailBrief

    @Test
    fun fuzzMailBriefRendering() {
        val rng = Random(BASE_SEED + 6)
        val accounts = List(3) { index ->
            MailAccount(
                id = "acct$index",
                address = "user$index@qq.com",
                incoming = MailCheck.OK,
                outgoing = MailCheck.OK,
                checkedAt = 1L
            )
        }
        val subjects = listOf(
            "", " ", "请回复", "请确认", "会议邀请", "明天开会？", "no-reply notice",
            "系统通知", "fuzz", "\u0000", "😀", "请回复".repeat(30), "a".repeat(500), "../x"
        )
        val dates = listOf(
            "", "not a date", "Mon, 01 Jan 2024 10:00:00 +0000", "Thu, 01 Jan 1970 00:00:00 +0000",
            "Mon, 01 Jan 2024 10:00:00 GMT (UTC)", "999999999999999999999", "\u0000",
            "Tue, 31 Feb 2024 10:00:00 +0000", "Mon, 01 Jan 2024 10:00:00 +0000"
        )
        val periods = listOf(null, MailPeriod.TODAY, MailPeriod.YESTERDAY, MailPeriod.WEEK)
        repeat(250) { round ->
            val rowCount = rng.nextInt(0, 18)
            val rows = List(rowCount) { index ->
                val account = accounts[rng.nextInt(accounts.size)]
                val header = InboxHeader(
                    InboxKey(account.id, account.version, 1L),
                    (index + 1).toLong(),
                    if (rng.nextInt(3) == 0) subjects[rng.nextInt(subjects.size)] else rng.nextWeirdString(40),
                    if (rng.nextInt(3) == 0) "no-reply@qq.com" else rng.nextWeirdString(40),
                    if (rng.nextInt(3) == 0) dates[rng.nextInt(dates.size)] else rng.nextWeirdString(30),
                    null, rng.nextBoolean()
                )
                AccountHeader(account, header, index + 1)
            }
            val result = CombinedInbox(
                rows = if (rng.nextInt(4) == 0) emptyList() else rows,
                unavailable = accounts.filter { rng.nextBoolean() },
                next = if (rng.nextBoolean()) mapOf(accounts.first() to InboxCursor(InboxKey(accounts.first().id, accounts.first().version, 1L), listOf(5L, 4L))) else emptyMap(),
                interrupted = accounts.filter { rng.nextInt(5) == 0 }.toSet(),
                limited = accounts.filter { rng.nextInt(6) == 0 }.toSet()
            )
            val period = periods[rng.nextInt(periods.size)]
            val out = try {
                mailBrief(period, rows, result)
            } catch (t: Throwable) {
                throw AssertionError("mailBrief threw on round $round period=$period: $t", t)
            }
            val scope = when (period) {
                MailPeriod.TODAY -> "今天"
                MailPeriod.YESTERDAY -> "昨天"
                MailPeriod.WEEK -> "近七天"
                null -> "最近"
            }
            assertTrue("scope prefix missing on round $round: <$out>", out.startsWith(scope))
            assertTrue("sentence must end with 。 on round $round: <$out>", out.substringBefore('\n').endsWith("。"))
            if (rows.isEmpty()) {
                assertTrue(
                    "empty rows message missing on round $round: <$out>",
                    "没有找到匹配的邮件" in out || "暂未查到匹配邮件" in out
                )
            } else {
                assertTrue("count missing on round $round: <$out>", "查到 ${rows.size} 封邮件" in out)
            }
            if (result.interrupted.isNotEmpty()) {
                assertTrue("interrupted gap missing on round $round: <$out>", "网络中断，结果不完整" in out)
            } else if (result.next.isNotEmpty() || result.limited.isNotEmpty()) {
                assertTrue("partial gap missing on round $round: <$out>", "仅部分结果" in out)
            }
            if (result.unavailable.isNotEmpty()) {
                assertTrue("unavailable gap missing on round $round: <$out>", "部分邮箱未读到" in out)
            }
            if (period != null && result.rows.any { it.sentAt == null }) {
                assertTrue("unknown date gap missing on round $round: <$out>", "已略过日期不明邮件" in out)
            }
            val focusMarker = "建议先看第"
            if (focusMarker in out) {
                val after = out.substringAfter(focusMarker).substringBefore("封")
                val indices = after.split("、").mapNotNull { it.toIntOrNull() }
                assertTrue("focus must list 1..2 valid indices on round $round: <$out>", indices.size in 1..2)
                assertTrue(indices.all { it in 1..rows.size })
            }
        }
    }

    // ---------------------------------------------------------------- 7. MailDraft

    @Test
    fun fuzzMailDraftValidationAndMailto() {
        val rng = Random(BASE_SEED + 7)
        val validAddresses = listOf(
            "a@qq.com", "user.name+tag@example.co.uk", "a_b-c'd@sub.example.org",
            "I@qq.com", "i@qq.com", "A@QQ.COM", "a@163.com", "x@y.io", "first.last@abc-def.com"
        )
        val addressInputs = validAddresses + listOf(
            "", " ", "@", "a@", "@qq.com", "a@@qq.com", "a b@qq.com", "a@qq",
            "a@q.c", "a..b@qq.com", ".a@qq.com", "a.@qq.com", "a@qq..com",
            "a@-qq.com", "a@qq-.com", "a@qq.com.", "Name <a@qq.com>",
            "A <a@qq.com>", "a@qq.com, b@qq.com", "<a@qq.com>", "a@qq.com>",
            "\"Name\" <a@qq.com>", "a@qq.com\r\nBcc: x@y.com", "a\u0000@qq.com",
            "a".repeat(250) + "@qq.com", "a@" + "b".repeat(60) + ".com",
            "a@qq.com\n", "  a@qq.com  ", "😀@qq.com", "a@😀.com"
        )
        val subjectPool = listOf(
            "", " ", "Hello", "Re: Hello", "re: hi", "回复：你好", "答复: ok",
            "Fwd: x", "%0d%0a", "%250D%250A", "a%0Db", "line\r\nbreak", "tab\tok",
            "a".repeat(160), "a".repeat(161), "验证码", "\u0000", "😀 subject", "\u202Eevil"
        )
        val bodyPool = listOf(
            "", " ", "hello", "line1\r\nline2", "line1\nline2", "lone\rcarriage",
            "trailing\r", "\r\n", "a".repeat(2000), "a".repeat(2001),
            "验证码 123456", "\u0000", "😀 body", "%0d%0a"
        )
        val replyPattern = Regex("^(?:re|回复|答复)\\s*[:：]", RegexOption.IGNORE_CASE)
        repeat(300) { round ->
            val raw = when (rng.nextInt(5)) {
                0 -> addressInputs[rng.nextInt(addressInputs.size)]
                1 -> validAddresses[rng.nextInt(validAddresses.size)]
                2 -> "Name <" + validAddresses[rng.nextInt(validAddresses.size)] + ">"
                3 -> rng.nextWeirdString(90)
                else -> {
                    val list = List(rng.nextInt(0, 4)) {
                        addressInputs[rng.nextInt(addressInputs.size)]
                    }
                    list.joinToString(if (rng.nextBoolean()) "," else "，")
                }
            }
            val valid = try {
                MailDraft.validAddress(raw)
            } catch (t: Throwable) {
                throw AssertionError("validAddress threw on round $round for <$raw>: $t", t)
            }
            if (valid) {
                assertTrue(raw.length <= 254)
                assertEquals(1, raw.count { it == '@' })
                assertFalse(".." in raw)
                val user = raw.substringBefore('@')
                assertTrue(user.isNotEmpty() && !user.startsWith('.') && !user.endsWith('.'))
                val domain = raw.substringAfter('@').split('.')
                assertTrue(domain.size >= 2 && domain.all { it.isNotEmpty() })
            }
            val extracted = try {
                MailDraft.addressFrom(raw)
            } catch (t: Throwable) {
                throw AssertionError("addressFrom threw on round $round for <$raw>: $t", t)
            }
            assertTrue(extracted.isEmpty() || MailDraft.validAddress(extracted))

            val to = when (rng.nextInt(4)) {
                0 -> validAddresses[rng.nextInt(validAddresses.size)]
                1 -> addressInputs[rng.nextInt(addressInputs.size)]
                2 -> ""
                else -> rng.nextWeirdString(40)
            }
            fun extra(): String = when (rng.nextInt(6)) {
                0 -> ""
                1 -> validAddresses[rng.nextInt(validAddresses.size)]
                2 -> validAddresses[rng.nextInt(validAddresses.size)] + "," + validAddresses[rng.nextInt(validAddresses.size)]
                3 -> validAddresses[rng.nextInt(validAddresses.size)].uppercase() + " , " + validAddresses[rng.nextInt(validAddresses.size)]
                4 -> rng.nextWeirdString(40)
                else -> List(rng.nextInt(1, 12)) { validAddresses[rng.nextInt(validAddresses.size)] }.joinToString(",")
            }
            val draft = MailDraft(
                to = to,
                subject = if (rng.nextBoolean()) subjectPool[rng.nextInt(subjectPool.size)] else rng.nextWeirdString(200),
                body = if (rng.nextBoolean()) bodyPool[rng.nextInt(bodyPool.size)] else rng.nextWeirdString(2200),
                extraTo = extra(),
                cc = extra(),
                bcc = extra()
            )
            val validTo = try {
                draft.validTo
            } catch (t: Throwable) {
                throw AssertionError("validTo threw on round $round: $t", t)
            }
            val validSubject = try {
                draft.validSubject
            } catch (t: Throwable) {
                throw AssertionError("validSubject threw on round $round subject=<${draft.subject.take(60)}>: $t", t)
            }
            val validBody = try {
                draft.validBody
            } catch (t: Throwable) {
                throw AssertionError("validBody threw on round $round: $t", t)
            }
            if (validTo) {
                assertTrue(MailDraft.validAddress(draft.to))
                assertTrue(draft.recipients.size in 1..10)
                assertTrue(draft.recipients.all { MailDraft.validAddress(it) })
                assertEquals(draft.recipients.size, draft.recipients.map { it.lowercase(Locale.ROOT) }.distinct().size)
            }
            if (validSubject) {
                assertTrue(draft.subject.isNotBlank())
                assertTrue(draft.subject.length <= MailDraft.SUBJECT_LIMIT)
                assertNull(MailIntake.blocked(draft.subject))
                assertTrue(draft.subject.none(Char::isISOControl))
            }
            if (validBody) {
                assertTrue(draft.body.length <= MailDraft.BODY_LIMIT)
                assertNull(MailIntake.blocked(draft.body))
                assertFalse(draft.body.replace("\r\n", "").contains('\r'))
            }
            val mailto = try {
                draft.mailto()
            } catch (t: Throwable) {
                throw AssertionError("mailto threw on round $round: $t", t)
            }
            if (mailto != null) {
                assertTrue(validTo && validSubject && validBody && !draft.multiple && draft.attachment == null)
                assertTrue(mailto.startsWith("mailto:"))
                assertFalse("CR in mailto", '\r' in mailto)
                assertFalse("LF in mailto", '\n' in mailto)
                assertFalse("whitespace in mailto", mailto.any(Char::isWhitespace))
                val rest = mailto.removePrefix("mailto:")
                val q = rest.indexOf('?')
                assertTrue("missing query delimiter in <$mailto>", q > 0)
                val addrPart = rest.substring(0, q)
                val query = rest.substring(q + 1)
                assertTrue(query.startsWith("subject="))
                val sep = query.indexOf("&body=")
                assertTrue("missing &body= in <$mailto>", sep >= 0)
                val subjectEnc = query.substring("subject=".length, sep)
                val bodyEnc = query.substring(sep + "&body=".length)
                assertEquals("address roundtrip", draft.to, percentDecode(addrPart))
                assertEquals("subject roundtrip", draft.subject.trim(), percentDecode(subjectEnc))
                val normalized = draft.body.trim().replace("\r\n", "\n").replace("\n", "\r\n")
                assertEquals("body roundtrip", normalized, percentDecode(bodyEnc))
            } else {
                assertTrue(
                    "mailto() null without invalid condition on round $round",
                    !validTo || !validSubject || !validBody || draft.multiple || draft.attachment != null
                )
            }

            if (rng.nextInt(3) == 0) {
                val subject = subjectPool[rng.nextInt(subjectPool.size)]
                val preview = MailPreview(
                    sender = "Sender", address = validAddresses[rng.nextInt(validAddresses.size)],
                    subject = subject, body = "body", highlight = "", timeCue = "",
                    important = false, needsReply = false
                )
                val text = rng.nextWeirdString(60)
                val from = MailDraft.from(preview, text)
                assertEquals(preview.address, from.to)
                assertEquals(text, from.body)
                val expectedSubject = if (subject.isEmpty() || replyPattern.containsMatchIn(subject)) subject else "Re: $subject"
                assertEquals(expectedSubject, from.subject)
            }
        }
    }

    // ---------------------------------------------------------------- 8. MailHeaders

    @Test
    fun fuzzMailHeadersDecodingAndEncodedWords() {
        val rng = Random(BASE_SEED + 8)
        val charsets = listOf(
            "UTF-8", "utf-8", "utf8", "us-ascii", "ascii", "iso-8859-1", "ISO-8859-1",
            "gbk", "GB2312", "gb18030", "big5", "UTF-16", "bogus", "", "utf_8"
        )
        val encodings = listOf("B", "b", "Q", "q", "X", "")
        val qTexts = listOf(
            "hello", "hello_world", "=41=42", "=ZZ", "=A", "=", "abc=0D=0Adef",
            "中文", "😀", "%41", "a".repeat(2030), "\u0000", "?=", "?", "a.b-c_d"
        )
        val bTexts = listOf(
            Base64.getEncoder().encodeToString("hello".toByteArray()),
            Base64.getEncoder().encodeToString("中文😀".toByteArray()),
            Base64.getEncoder().encodeToString(("a".repeat(499) + "😀").toByteArray()),
            "!!!!", "====", "", "YQ", "YQ==", "a".repeat(2040)
        )

        repeat(220) { round ->
            val raw = buildString {
                when (rng.nextInt(5)) {
                    0 -> append("plain ").append(rng.nextWeirdString(30))
                    1 -> append("=?${charsets[rng.nextInt(charsets.size)]}?${encodings[rng.nextInt(encodings.size)]}?")
                        .append(qTexts[rng.nextInt(qTexts.size)]).append("?=")
                    2 -> append("=?${charsets[rng.nextInt(charsets.size)]}?B?")
                        .append(bTexts[rng.nextInt(bTexts.size)]).append("?=")
                    3 -> {
                        append("=?UTF-8?Q?hello?=")
                        append(if (rng.nextBoolean()) "   " else " x ")
                        append("=?UTF-8?B?").append(Base64.getEncoder().encodeToString("world😀".toByteArray())).append("?=")
                    }
                    else -> append(rng.nextWeirdString(80))
                }
                if (rng.nextInt(4) == 0) append(rng.nextWeirdString(20))
            }
            val decoded = try {
                decodeWords(raw)
            } catch (t: Throwable) {
                throw AssertionError("decodeWords threw on round $round raw=<${raw.take(80)}>: $t", t)
            }
            assertTrue("decodeWords result length ${decoded.length} > 500 on round $round", decoded.length <= 500)
            assertFalse(
                "decodeWords left control/format chars on round $round: <${decoded.take(60)}>",
                CONTROL_OR_FORMAT.containsMatchIn(decoded)
            )
            val strict = try {
                decodeWords(raw, strict = true)
            } catch (_: IllegalArgumentException) {
                null
            } catch (t: Throwable) {
                throw AssertionError("decodeWords(strict) threw non-IllegalArgumentException on round $round: $t", t)
            }
            if (strict != null) {
                assertTrue(strict.isNotEmpty() || raw.isEmpty())
            }
        }

        val headerNames = listOf(
            "Subject", "From", "Date", "Message-ID", "References", "In-Reply-To",
            "Reply-To", "Return-Path", "X-Extra", "To", "", " subject"
        )
        val headerValues = listOf(
            "hello", "=?UTF-8?B?5rWL6K-V?=", "=?GBK?Q?=B2=E2=CA=D4?=",
            "<id@example.com>", "<a@b.com> <c@d.com>", "Mon, 01 Jan 2024 10:00:00 +0000",
            "Alice <alice@qq.com>", "alice@qq.com", "bob@qq.com", "<alice@qq.com>",
            "alice@qq.com, bob@qq.com", "\u0000", "😀", "a".repeat(600), "中文"
        )
        val validKey = InboxKey("account", "version", 7L, "INBOX")
        repeat(280) { round ->
            val key = if (rng.nextInt(8) == 0) validKey.copy(folder = "Other") else validKey
            val uid = rng.nextLong(-5, 10_000)
            val answered = rng.nextBoolean()
            val text = buildString {
                val lineCount = rng.nextInt(0, 8)
                repeat(lineCount) { index ->
                    val name = if (rng.nextInt(5) == 0) headerNames[rng.nextInt(headerNames.size)] else rng.nextWeirdString(12)
                    val value = if (rng.nextInt(5) == 0) headerValues[rng.nextInt(headerValues.size)] else rng.nextWeirdString(30)
                    if (rng.nextInt(6) != 0) {
                        append(name)
                        if (rng.nextInt(9) != 0) append(':')
                        append(' ').append(value)
                    } else {
                        append(rng.nextWeirdString(20))
                    }
                    if (index < lineCount - 1) append(if (rng.nextInt(5) == 0) "\r\n " else "\r\n")
                }
                if (rng.nextInt(3) == 0) append("\r\n\r\nBODY IGNORED")
            }
            var bytes = text.toByteArray(Charsets.UTF_8)
            if (rng.nextInt(4) == 0 && bytes.isNotEmpty()) {
                val copy = bytes.copyOf()
                copy[rng.nextInt(copy.size)] = rng.nextInt(0, 256).toByte()
                bytes = copy
            }
            val header = try {
                decodeHeader(key, uid, bytes, answered)
            } catch (t: Throwable) {
                throw AssertionError("decodeHeader threw on round $round: $t", t)
            }
            assertEquals(key, header.key)
            assertEquals(uid, header.uid)
            assertEquals(answered, header.answeredFlag)
            for (field in listOf(header.subject, header.from, header.date)) {
                assertTrue("decoded field exceeds 500 chars on round $round", field.length <= 500)
                assertFalse(
                    "decoded field kept control/format chars on round $round: <${field.take(60)}>",
                    CONTROL_OR_FORMAT.containsMatchIn(field)
                )
            }
            val origin = header.automaticOrigin
            if (origin != null) {
                assertTrue("automaticOrigin must be valid", origin.validTarget(origin.replyTo))
                assertEquals(key.accountId, origin.accountId)
                assertEquals(key.version, origin.version)
                assertEquals(key.validity, origin.validity)
                assertEquals(uid, origin.uid)
            }
        }

        assertEquals(Charsets.UTF_8, mailCharset("UTF-8"))
        assertEquals(Charsets.UTF_8, mailCharset("utf8"))
        assertEquals(Charsets.US_ASCII, mailCharset("US-ASCII"))
        assertEquals(Charsets.ISO_8859_1, mailCharset("ISO-8859-1"))
        assertEquals("GB18030", mailCharset("gbk").name())
        for (bad in listOf("UTF-16", "utf-32", "", "bogus", "x")) {
            val res = runCatching { mailCharset(bad) }
            assertTrue(
                "mailCharset($bad) should throw IllegalArgumentException, got ${res.exceptionOrNull()}",
                res.exceptionOrNull() is IllegalArgumentException
            )
        }

        // Explicit probe: non-strict decodeWords truncates with take(500), which can split a surrogate pair.
        val emojiSubject = "a".repeat(499) + "😀"
        val encoded = "=?UTF-8?B?" + Base64.getEncoder().encodeToString(emojiSubject.toByteArray()) + "?="
        val decoded = decodeWords(encoded)
        assertFalse(
            "decodeWords produced an unpaired surrogate at the 500-char cut (len=${decoded.length})",
            hasUnpairedSurrogate(decoded)
        )
    }
}
