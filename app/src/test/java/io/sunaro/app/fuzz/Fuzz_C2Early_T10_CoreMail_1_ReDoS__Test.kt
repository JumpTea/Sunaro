// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.mail.AccountHeader
import io.sunaro.app.core.mail.CombinedInbox
import io.sunaro.app.core.mail.DataWatchOutputStream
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
import io.sunaro.app.core.mail.MailBody
import io.sunaro.app.core.mail.MailCheck
import io.sunaro.app.core.mail.MailDraft
import io.sunaro.app.core.mail.MailExchange
import io.sunaro.app.core.mail.MailIntake
import io.sunaro.app.core.mail.MailPeriod
import io.sunaro.app.core.mail.MailService
import io.sunaro.app.core.mail.matches
import io.sunaro.app.core.mail.parseSearchUids
import io.sunaro.app.core.mail.searchInbox
import io.sunaro.app.core.mail.validMailCode
import io.sunaro.app.core.mail.visibleHeaders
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

/**
 * Cycle 1 / C2Early_T10_CoreMail_1_ReDoS_
 *
 * Focus: regex backtracking (ReDoS), superlong repeats, Unicode surrogate pairs,
 * RTL/bidi format controls, and NUL/control-byte boundaries.
 *
 * Pure-JVM internal APIs only. No Android framework objects are instantiated.
 */
class Fuzz_C2Early_T10_CoreMail_1_ReDoS__Test {

    private companion object {
        val BIDI_FORMAT_MARKS = listOf(
            "\u200B", "\u200C", "\u200D", "\u200E", "\u200F",
            "\u202A", "\u202B", "\u202C", "\u202D", "\u202E",
            "\u2066", "\u2067", "\u2068", "\u2069",
            "\u061C", "\uFEFF", "\u2060", "\u2028", "\u2029"
        )

        val EDGE_CONTROLS = listOf(
            "\u000B", "\u000C", "\u001C", "\u001D", "\u001E", "\u001F",
            "\t", "\n", "\r"
        )

        fun mkAccount(
            id: String,
            version: String = "v1",
            incoming: MailCheck = MailCheck.OK,
            outgoing: MailCheck = MailCheck.OK,
            paused: Boolean = false
        ) = MailAccount(
            id = id,
            address = "user@qq.com",
            incoming = incoming,
            outgoing = outgoing,
            checkedAt = 0L,
            paused = paused,
            version = version
        )

        fun escaped(value: String): String = buildString {
            append('"')
            for (ch in value) {
                if (ch.code in 0x20..0x7E) append(ch)
                else append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                if (length > 180) {
                    append("...")
                    break
                }
            }
            append('"')
        }

        fun isWellFormedUtf16(value: String): Boolean =
            runCatching { value.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess

        fun isFormatOrSeparator(ch: Char): Boolean =
            ch.category == CharCategory.FORMAT ||
                ch.category == CharCategory.LINE_SEPARATOR ||
                ch.category == CharCategory.PARAGRAPH_SEPARATOR

        fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
            if (needle.isEmpty()) return true
            if (needle.size > haystack.size) return false
            var start = 0
            while (start <= haystack.size - needle.size) {
                var ok = true
                for (i in needle.indices) {
                    if (haystack[start + i] != needle[i]) {
                        ok = false
                        break
                    }
                }
                if (ok) return true
                start++
            }
            return false
        }

        fun randomBoundaryString(rnd: Random, maxLen: Int = 80): String {
            val tokens = listOf(
                "", "a", " ", "\t", "\n", "\r", "\u0000", "\u0001", "\u0007",
                "\u000B", "\u000C", "\u007F", "\u0085", "\u200B", "\u200E", "\u200F",
                "\u202A", "\u202E", "\u2066", "\u2069", "\u061C", "\uFEFF",
                "\u2028", "\u2029", "\uFFFD", "😀", "𠀀", "\uD83D", "\uDE00",
                ";", ",", "，", "@", ".", "主题", "正文", "邮件", "验证码", "password"
            )
            val target = rnd.nextInt(0, maxLen + 1)
            val sb = StringBuilder()
            var guard = 0
            while (sb.length < target && guard < target + 8) {
                guard++
                if (rnd.nextInt(5) == 0) sb.append(tokens[rnd.nextInt(tokens.size)])
                else sb.append(rnd.nextInt(0x20, 0x7F).toChar())
            }
            return if (sb.length > maxLen) sb.substring(0, maxLen) else sb.toString()
        }
    }

    // ------------------------------------------------------------------
    // 1. Regex backtracking / superlong repeated near-matches
    // ------------------------------------------------------------------
    @Test(timeout = 60_000)
    fun fuzzRegexBacktrackingAndSuperLongRepeats() {
        val rnd = Random(0x01D00 + 1)
        val findings = mutableListOf<String>()
        fun add(message: String) {
            if (findings.size < 20) findings += message
        }

        val lengths = intArrayOf(1, 2, 7, 16, 63, 64, 65, 100, 127, 255, 511, 1023, 2048, 4096)
        val suffixes = listOf(
            "", "@qq.com", "@163.com", ".txt", ".csv", "了", "。", "!", "\u0000",
            "\u202E", "正文：x", " 正文：", "邮件", "新邮件", "？", "\uD800"
        )
        val units = listOf("a", "写", "查", " ", "，", "主题", "给", "今天", "😀", "\u200B", "\uD800")
        val baseDraft = MailDraft("user@qq.com", "Base", "Base body")

        repeat(360) { round ->
            val n = lengths[rnd.nextInt(lengths.size)]
            val suffix = suffixes[rnd.nextInt(suffixes.size)]
            val unit = units[rnd.nextInt(units.size)]
            val repeated = unit.repeat(maxOf(1, n / unit.length)) + suffix

            when (round % 12) {
                0 -> {
                    val local = "a".repeat(n)
                    val candidates = listOf(
                        local + suffix,
                        local + "@qq.com" + suffix,
                        "user" + suffix + "@qq.com",
                        "@" + local + "@163.com",
                        "a" + ".".repeat(n) + ".b@qq.com"
                    )
                    for (candidate in candidates) {
                        val resolved = try {
                            MailService.resolve(candidate)
                        } catch (t: Throwable) {
                            add("round=$round resolve threw ${t::class.java.name}: ${t.message}")
                            null
                        }
                        if (resolved != null) {
                            if (!candidate.endsWith("@${resolved.domain}") ||
                                candidate.length !in 8..72 ||
                                candidate.startsWith('.') || ".." in candidate || ".@" in candidate
                            ) add("round=$round resolve accepted malformed candidate=${escaped(candidate.take(80))}")
                        }
                    }
                }

                1 -> {
                    val inputs = listOf(
                        "请帮我看看" + "今天".repeat(minOf(n, 2000)) + suffix,
                        "写邮件 a 主题" + " ".repeat(minOf(n, 2400)) + suffix,
                        "写邮件 给" + " ".repeat(minOf(n, 2400)) + "x写邮件" + suffix,
                        "搜索邮件" + ":".repeat(minOf(n, 1000)) + repeated,
                        "/mail " + repeated,
                        "查邮件 " + repeated,
                        "给张三写邮件 " + "主题".repeat(minOf(n, 600)) + suffix
                    )
                    for (input in inputs) {
                        try {
                            val nim = HomeMailRequest.nim(input)
                            if (nim != null && nim.filter.isNotEmpty()) {
                                if (nim.filter.length !in 1..100 || nim.filter.any(Char::isISOControl))
                                    add("round=$round nim produced bad filter")
                            }
                        } catch (t: Throwable) {
                            add("round=$round nim threw ${t::class.java.name}: ${t.message}")
                        }
                        try {
                            val parsed = HomeMailRequest.parse(input)
                            if (parsed != null && parsed.filter.isNotEmpty()) {
                                if (parsed.filter.length !in 1..100 || parsed.filter.any(Char::isISOControl))
                                    add("round=$round parse produced bad filter")
                            }
                        } catch (t: Throwable) {
                            add("round=$round parse threw ${t::class.java.name}: ${t.message}")
                        }
                    }
                }

                2 -> {
                    val input = when (rnd.nextInt(4)) {
                        0 -> "内容：" + " ".repeat(minOf(n, 2048)) + repeated
                        1 -> "正文:" + "，".repeat(minOf(n, 2048)) + repeated
                        2 -> "自由发".repeat(minOf(n, 1024)) + suffix
                        else -> "请帮我写一封新电子邮件" + " ".repeat(minOf(n, 2048)) + repeated
                    }
                    try {
                        val content = LetterWriting.content(input)
                        if (content != content.trim()) add("round=$round LetterWriting.content untrimmed")
                        LetterWriting.requested(content)
                        LetterWriting.safe(input)
                        val generated = LetterWriting.generated(
                            "主题：" + input.take(80) + "\n正文：" + input.take(2048),
                            baseDraft
                        )
                        if (generated != null && (!generated.validSubject || !generated.validBody))
                            add("round=$round LetterWriting.generated violated draft validity")
                    } catch (t: Throwable) {
                        add("round=$round LetterWriting threw ${t::class.java.name}: ${t.message}")
                    }
                }

                3 -> {
                    val name = if (n <= 64) {
                        "a".repeat(maxOf(1, n - 4)) + ".txt"
                    } else {
                        "a".repeat(n) + ".txt"
                    }
                    val text = if (n <= DraftAttachment.LIMIT) "a".repeat(n) else "a".repeat(DraftAttachment.LIMIT + 1)
                    val built = runCatching { DraftAttachment(name, text) }
                    val error = built.exceptionOrNull()
                    if (error != null && error !is IllegalArgumentException)
                        add("round=$round DraftAttachment threw unchecked ${error::class.java.name}")
                    val attachment = built.getOrNull()
                    if (attachment != null) {
                        if (attachment.size > DraftAttachment.LIMIT || attachment.text.length > DraftAttachment.LIMIT)
                            add("round=$round DraftAttachment accepted oversized content")
                        if (!attachment.name.endsWith(".txt", true)) add("round=$round attachment name mismatch")
                        if (round % 30 == 0) {
                            val part = runCatching { attachment.mimePart() }
                            val mime = part.getOrNull()
                            if (mime == null) add("round=$round mimePart threw ${part.exceptionOrNull()?.javaClass?.name}")
                            else if (mime.contains('\u0000') || !mime.all { it.code < 128 })
                                add("round=$round mimePart emitted non-ASCII/NUL")
                        }
                    }
                }

                4 -> {
                    val json = "{\"revision\":\"" + "a".repeat(n) + "\"}"
                    val slot = try {
                        DraftSlot.read(json)
                    } catch (t: Throwable) {
                        add("round=$round DraftSlot.read threw ${t::class.java.name}: ${t.message}")
                        null
                    }
                    if (slot != null && !slot.damaged) add("round=$round DraftSlot accepted truncated JSON")
                    val body = "b".repeat(minOf(n, 2000))
                    val draft = MailDraft("user@qq.com", "Subject", body)
                    try {
                        val restored = DraftSlot.read(DraftSlot.encode(draft))
                        if (restored.damaged || restored.draft != draft)
                            add("round=$round DraftSlot roundtrip failed for body len=${body.length}")
                    } catch (t: Throwable) {
                        add("round=$round DraftSlot roundtrip threw ${t::class.java.name}: ${t.message}")
                    }
                }

                5 -> {
                    val total = listOf(0L, -1L, 1L, 2L, 65536L, Long.MIN_VALUE, Long.MAX_VALUE,
                        rnd.nextLong(1L, 500L))[rnd.nextInt(8)]
                    val bytes = when (rnd.nextInt(4)) {
                        0 -> ("* SEARCH " + " ".repeat(minOf(n, 4096)) + "1\r\n").toByteArray(Charsets.ISO_8859_1)
                        1 -> {
                            val ids = (1..minOf(n, 130)).joinToString(" ")
                            ("* SEARCH $ids\r\n").toByteArray(Charsets.ISO_8859_1)
                        }
                        2 -> ("* SEARCH " + "9".repeat(minOf(n, 4096)) + "\r\n").toByteArray(Charsets.ISO_8859_1)
                        else -> randomBoundaryString(rnd, 64).toByteArray(Charsets.ISO_8859_1)
                    }
                    val result = try {
                        var at = 0
                        parseSearchUids(total) { if (at < bytes.size) bytes[at++].toInt() and 0xFF else -1 }
                    } catch (t: Throwable) {
                        add("round=$round parseSearchUids threw ${t::class.java.name}: ${t.message}")
                        null
                    }
                    if (result != null) {
                        if (total <= 0L) add("round=$round parseSearchUids returned result for total=$total")
                        if (result.size > 101) add("round=$round parseSearchUids returned >101 ids")
                        if (result.size.toLong() > minOf(total.coerceAtLeast(0L), 65_536L))
                            add("round=$round parseSearchUids exceeded total=$total size=${result.size}")
                        if (result.any { it !in 1L..4294967295L })
                            add("round=$round parseSearchUids returned out-of-range id")
                        if (result.zipWithNext().any { (a, b) -> a <= b } ||
                            result.distinct().size != result.size
                        ) add("round=$round parseSearchUids result not strictly descending")
                    }
                }

                6 -> {
                    val key = InboxKey("a1", "v1", 7L)
                    val pageCount = rnd.nextInt(0, 4)
                    val pages = List(pageCount) { pageIndex ->
                        val pageKey = if (rnd.nextInt(4) == 0) InboxKey("a1", "v1", 8L) else key
                        val rows = List(rnd.nextInt(0, 4)) { rowIndex ->
                            InboxHeader(
                                pageKey, (rowIndex + 1).toLong(),
                                "Subject" + repeated.take(100),
                                "from" + repeated.take(100), "date"
                            )
                        }
                        InboxPage(
                            if (rnd.nextInt(5) == 0) MailCheck.NETWORK else MailCheck.OK,
                            rows,
                            expired = rnd.nextInt(8) == 0
                        )
                    }
                    val query = repeated.take(100)
                    try {
                        val visible = pages.visibleHeaders(rnd.nextInt(-2, 8), query)
                        if (visible.zipWithNext().any { (a, b) -> a.index >= b.index })
                            add("round=$round visibleHeaders indexes not increasing")
                        if (visible.any { it.value !in pages.flatMap { p -> p.rows } })
                            add("round=$round visibleHeaders returned foreign row")
                    } catch (t: Throwable) {
                        add("round=$round visibleHeaders threw ${t::class.java.name}: ${t.message}")
                    }
                }

                7 -> {
                    val code = buildString {
                        val len = listOf(7, 8, 16, 128, 129)[rnd.nextInt(5)]
                        repeat(len) { append(repeated.getOrElse(it) { 'a' }) }
                    }
                    try {
                        val valid = validMailCode(code)
                        val expected = code.length in 8..128 &&
                            code.all { it in '!'..'~' } && code.any { it !in '0'..'9' }
                        if (valid != expected) add("round=$round validMailCode mismatch")
                    } catch (t: Throwable) {
                        add("round=$round validMailCode threw ${t::class.java.name}")
                    }
                }

                8 -> {
                    val query = try {
                        InboxSearch.create(repeated.take(100), rnd.nextBoolean())
                    } catch (t: Throwable) {
                        add("round=$round InboxSearch.create threw ${t::class.java.name}")
                        null
                    }
                    if (query != null) {
                        if (query.term.length !in 1..100 || query.term.any(Char::isISOControl))
                            add("round=$round InboxSearch.accepted invalid term")
                        if (query.toString().contains(query.term))
                            add("round=$round InboxSearch.toString leaked term")
                    }
                }

                9 -> {
                    val account = mkAccount("a1")
                    val header = InboxHeader(InboxKey("a1", "v1", 7L), 3L, repeated.take(200), "from", repeated.take(512))
                    val first = AccountHeader(account, header)
                    if (first.sentAt != null) add("round=$round invalid date parsed as ${first.sentAt}")
                    val inbox = CombinedInbox(listOf(first), emptyList())
                    try {
                        inbox.matches(repeated.take(100))
                        inbox.within(MailPeriod.values()[rnd.nextInt(MailPeriod.values().size)],
                            LocalDate.of(2024, 1, 15), ZoneId.of("UTC"), repeated.take(100))
                    } catch (t: Throwable) {
                        add("round=$round CombinedInbox threw ${t::class.java.name}: ${t.message}")
                    }
                }

                10 -> {
                    val watchedData = repeated.toByteArray(Charsets.ISO_8859_1)
                    var fired = false
                    val sink = ByteArrayOutputStream()
                    val watched = DataWatchOutputStream(sink) { fired = true }
                    try {
                        when (rnd.nextInt(3)) {
                            0 -> watched.write(watchedData)
                            1 -> {
                                if (watchedData.isNotEmpty()) {
                                    val cut = rnd.nextInt(1, watchedData.size + 1)
                                    watched.write(watchedData, 0, cut)
                                    watched.write(watchedData, cut, watchedData.size - cut)
                                }
                            }
                            else -> for (b in watchedData) watched.write(b.toInt() and 0xFF)
                        }
                        val expected = String(watchedData, Charsets.ISO_8859_1).contains("DATA\r\n")
                        if (fired != expected) add("round=$round DataWatchOutputStream mismatch expected=$expected actual=$fired")
                        if (!sink.toByteArray().contentEquals(watchedData))
                            add("round=$round DataWatchOutputStream corrupted bytes")
                    } catch (t: Throwable) {
                        add("round=$round DataWatchOutputStream threw ${t::class.java.name}: ${t.message}")
                    }
                }

                else -> {
                    val term = when (rnd.nextInt(4)) {
                        0 -> "a".repeat(minOf(n, 100))
                        1 -> "主题\"\\}" + repeated.take(60)
                        2 -> "hello world"
                        else -> repeated.take(100)
                    }
                    val query = InboxSearch.create(term, rnd.nextBoolean()) ?: return@repeat
                    val readyCount = if (query.includeBody) 3 else 2
                    val script = (
                        "+\r\n".repeat(readyCount) +
                            "* SEARCH 2 1\r\nQ1 OK done\r\n"
                        ).toByteArray(Charsets.ISO_8859_1)
                    val out = ByteArrayOutputStream()
                    try {
                        val exchange = MailExchange(ByteArrayInputStream(script), out)
                        val ids = exchange.searchInbox(query, 10L)
                        if (ids != listOf(2L, 1L))
                            add("round=$round searchInbox returned ${ids} for term=${escaped(query.term.take(40))}")
                        val outputBytes = out.toByteArray()
                        val termBytes = query.term.encodeToByteArray()
                        if (!containsBytes(outputBytes, termBytes))
                            add("round=$round searchInbox did not emit UTF-8 literal")
                        val sizeTag = "{${termBytes.size}}"
                        if (!outputBytes.toString(Charsets.ISO_8859_1).contains(sizeTag))
                            add("round=$round searchInbox literal size tag missing")
                    } catch (t: Throwable) {
                        add("round=$round searchInbox threw ${t::class.java.name}: ${t.message}")
                    }
                }
            }
        }

        if (findings.isNotEmpty()) fail(findings.joinToString("\n"))
    }

    // ------------------------------------------------------------------
    // 2. Unicode surrogate pairs / isolated surrogates
    // ------------------------------------------------------------------
    @Test(timeout = 60_000)
    fun fuzzUnicodeSurrogatePairsAndStrictUtf8() {
        val rnd = Random(0x01D00 + 2)
        val findings = mutableListOf<String>()
        fun add(message: String) {
            if (findings.size < 20) findings += message
        }

        val validPairs = listOf("😀", "🙂", "𠀀", "𪚥", "𐐀", "👨‍👩‍👧‍👦")
        val isolatedHigh = listOf("\uD800", "\uD801", "\uD83D", "\uDBFF")
        val isolatedLow = listOf("\uDC00", "\uDC01", "\uDE00", "\uDFFF")
        val namePool = listOf(
            "note.txt", "计划.csv", "a b (1).txt", "A.B.TXT",
            "a😀.txt", "\uD83D.txt", "\uDE00.txt", "a\uD83D\uDE00.txt",
            "𐐀.txt", "\uD801\uDC00.csv", "a\uD800b.txt", "a\uDE00b.txt"
        )
        val textPool = listOf(
            "", "hello", "😀", "a\uD83D\uDE00b", "a\uD83Db", "a\uDE00b",
            "\uFEFFhello", "\uFEFF😀", "😀\uD83D", "\uDE00😀",
            "a".repeat(DraftAttachment.LIMIT), "你".repeat(3000)
        )

        repeat(400) { round ->
            val pair = validPairs[rnd.nextInt(validPairs.size)]
            val high = isolatedHigh[rnd.nextInt(isolatedHigh.size)]
            val low = isolatedLow[rnd.nextInt(isolatedLow.size)]
            val weird = when (rnd.nextInt(7)) {
                0 -> pair
                1 -> high
                2 -> low
                3 -> high + low
                4 -> "a" + high + "😀" + low
                5 -> arrayOf(pair, high, low, "主题", "x", "\uFEFF").joinToString("") {
                    if (rnd.nextBoolean()) it else ""
                }
                else -> randomBoundaryString(rnd, 40) + high + pair + low
            }

            val name = if (rnd.nextInt(2) == 0) namePool[rnd.nextInt(namePool.size)]
            else "note" + weird.take(40) + ".txt"
            val text = if (rnd.nextInt(2) == 0) textPool[rnd.nextInt(textPool.size)]
            else weird

            val built = runCatching { DraftAttachment(name, text) }
            val error = built.exceptionOrNull()
            if (error != null && error !is IllegalArgumentException)
                add("round=$round DraftAttachment threw unchecked ${error?.javaClass?.name}: ${error?.message}")
            val attachment = built.getOrNull()
            if (attachment != null) {
                if (!isWellFormedUtf16(attachment.name) || !isWellFormedUtf16(attachment.text))
                    add("round=$round DraftAttachment accepted malformed UTF-16 name=${escaped(attachment.name)}")
                if (attachment.name != name || attachment.text != text)
                    add("round=$round DraftAttachment mutated input")
                if (attachment.size > DraftAttachment.LIMIT)
                    add("round=$round DraftAttachment size ${attachment.size} > LIMIT")
                if (round % 20 == 0) {
                    val partResult = runCatching { attachment.mimePart() }
                    val part = partResult.getOrNull()
                    if (part == null) {
                        add("round=$round mimePart threw ${partResult.exceptionOrNull()?.javaClass?.name}")
                    } else {
                        if (!part.all { it.code in 0..127 }) add("round=$round mimePart non-ASCII output")
                        val split = part.indexOf("\r\n\r\n")
                        if (split < 0) add("round=$round mimePart missing separator")
                        else {
                            val decoded = runCatching {
                                Base64.getMimeDecoder().decode(part.substring(split + 4))
                            }.getOrNull()
                            if (decoded == null || !decoded.contentEquals(attachment.text.toByteArray()))
                                add("round=$round mimePart base64 roundtrip mismatch")
                        }
                    }
                }
            }

            // DraftAttachment.read with malformed UTF-8 / surrogate encodings / NUL
            val readBytes = when (rnd.nextInt(5)) {
                0 -> byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte())
                1 -> byteArrayOf(0xED.toByte(), 0xB0.toByte(), 0x80.toByte())
                2 -> byteArrayOf(0x00, 0x01, 0x7F, 0xFF.toByte())
                3 -> weird.toByteArray()
                else -> ByteArray(rnd.nextInt(0, 64)) { rnd.nextInt(0, 256).toByte() }
            }
            try {
                val read = DraftAttachment.read(if (name.startsWith('.') || name.isEmpty()) "note.txt" else name, ByteArrayInputStream(readBytes))
                if (!isWellFormedUtf16(read.text) || !isWellFormedUtf16(read.name))
                    add("round=$round DraftAttachment.read produced malformed UTF-16")
            } catch (_: IllegalArgumentException) {
            } catch (_: IOException) {
            } catch (t: Throwable) {
                add("round=$round DraftAttachment.read threw unchecked ${t::class.java.name}: ${t.message}")
            }

            // DraftSlot.encode/read with surrogate strings
            val draft = MailDraft("user@qq.com", "Subj$weird", "Body$weird")
            val encoded = runCatching { DraftSlot.encode(draft) }
            val encodeError = encoded.exceptionOrNull()
            if (encodeError != null && encodeError !is IllegalArgumentException) {
                add("round=$round DraftSlot.encode threw ${encodeError.javaClass.name}")
            }
            encoded.getOrNull()?.let { raw ->
                val slot = try {
                    DraftSlot.read(raw)
                } catch (t: Throwable) {
                    add("round=$round DraftSlot.read(encoded) threw ${t::class.java.name}: ${t.message}")
                    null
                }
                if (slot != null) {
                    if (!slot.damaged) {
                        val restored = slot.draft
                        if (restored == null) add("round=$round DraftSlot not damaged but draft null")
                        else if (!isWellFormedUtf16(restored.subject) || !isWellFormedUtf16(restored.body))
                            add("round=$round DraftSlot accepted malformed UTF-16 draft")
                    } else if (slot.draft != null) {
                        add("round=$round DraftSlot damaged but exposed draft")
                    }
                }
            }

            // Hand-crafted JSON surrogate escapes
            val escapedJson = listOf(
                "{\"revision\":\"r\",\"to\":\"user@qq.com\",\"subject\":\"A\\uD800B\",\"body\":\"Body\"}",
                "{\"revision\":\"r\",\"to\":\"user@qq.com\",\"subject\":\"A\\uDE00B\",\"body\":\"Body\"}",
                "{\"revision\":\"r\",\"to\":\"user@qq.com\",\"subject\":\"Hi\",\"body\":\"Body\"," +
                    "\"attachment\":{\"name\":\"note.txt\",\"text\":\"A\\uD800B\"}}"
            )
            val rawJson = escapedJson[rnd.nextInt(escapedJson.size)]
            try {
                val slot = DraftSlot.read(rawJson)
                if (!slot.damaged && slot.draft != null) {
                    if (!isWellFormedUtf16(slot.draft!!.subject) || !isWellFormedUtf16(slot.draft!!.body))
                        add("round=$round DraftSlot accepted JSON surrogate draft")
                }
            } catch (t: Throwable) {
                add("round=$round DraftSlot.read(json) threw ${t::class.java.name}: ${t.message}")
            }

            // MailService.resolve / validMailCode with surrogates
            val email = listOf(
                weird + "@qq.com", "user" + weird + "@163.com", weird + "@163.com",
                "user@qq.com" + weird, pair + "@qq.com"
            )[rnd.nextInt(5)]
            try {
                val service = MailService.resolve(email)
                if (service != null && (!isWellFormedUtf16(email) || !email.endsWith("@${service.domain}")))
                    add("round=$round MailService.resolve accepted malformed $email")
            } catch (t: Throwable) {
                add("round=$round MailService.resolve threw ${t::class.java.name}: ${t.message}")
            }
            val code = weird + "Ab1!xyz"
            try {
                val ok = validMailCode(code)
                if (ok && (!isWellFormedUtf16(code) || code.length !in 8..128))
                    add("round=$round validMailCode accepted malformed code")
            } catch (t: Throwable) {
                add("round=$round validMailCode threw ${t::class.java.name}: ${t.message}")
            }

            // InboxSearch / HomeMailRequest with surrogates
            val search = try {
                InboxSearch.create(weird, includeBody = rnd.nextBoolean())
            } catch (t: Throwable) {
                add("round=$round InboxSearch.create threw ${t::class.java.name}: ${t.message}")
                null
            }
            if (search != null && !isWellFormedUtf16(search.term)) {
                add("round=$round InboxSearch.create accepted malformed UTF-16 ${escaped(search.term)}")
            }
            if (InboxSearch.create("a\uD800b") != null || InboxSearch.create("a\uDE00b") != null) {
                add("round=$round InboxSearch.create accepted isolated surrogate")
            }
            try {
                val parsed = HomeMailRequest.parse("搜索邮件 $weird")
                if (parsed != null && !parsed.invalid && !isWellFormedUtf16(parsed.filter))
                    add("round=$round HomeMailRequest.parse accepted malformed filter")
                val nim = HomeMailRequest.nim("写邮件 $weird")
                val compose = nim?.compose
                if (compose != null) {
                    if (!isWellFormedUtf16(compose.subject) || !isWellFormedUtf16(compose.body) ||
                        !isWellFormedUtf16(compose.to)
                    ) add("round=$round HomeMailRequest.nim accepted malformed draft")
                }
            } catch (t: Throwable) {
                add("round=$round HomeMailRequest threw ${t::class.java.name}: ${t.message}")
            }

            // AccountHeader date parsing with surrogate noise must never escape unchecked
            val account = mkAccount("a1")
            val dateHeader = InboxHeader(
                InboxKey("a1", "v1", 7L), 1L, "s", "f",
                "1 Jan 2024 00:00:00 +0000 $weird"
            )
            try {
                AccountHeader(account, dateHeader)
            } catch (t: Throwable) {
                add("round=$round AccountHeader threw unchecked ${t::class.java.name}: ${t.message}")
            }
        }

        if (findings.isNotEmpty()) fail(findings.joinToString("\n"))
    }

    // ------------------------------------------------------------------
    // 3. RTL / bidi / invisible format controls
    // ------------------------------------------------------------------
    @Test(timeout = 60_000)
    fun fuzzRtlBidiFormatControlsAndInvisibleBypass() {
        val rnd = Random(0x01D00 + 3)
        val findings = mutableListOf<String>()
        val acceptedSafe = mutableSetOf<String>()
        val acceptedParse = mutableSetOf<String>()
        val acceptedSearch = mutableSetOf<String>()
        val acceptedGenerated = mutableSetOf<String>()
        val acceptedForward = mutableSetOf<String>()
        val acceptedSlot = mutableSetOf<String>()
        val acceptedAttachment = mutableSetOf<String>()

        val sensitiveBases = listOf(
            "验证码", "密码", "授权码", "收件人", "发件人", "转发", "原信",
            "刚才的邮件", "12345678"
        )
        val baseAccount = mkAccount("a1")
        val baseDraft = MailDraft("user@qq.com", "Base", "Base body")

        repeat(420) { round ->
            val mark = BIDI_FORMAT_MARKS[round % BIDI_FORMAT_MARKS.size]
            val base = sensitiveBases[rnd.nextInt(sensitiveBases.size)]
            val split = if (base.length <= 2) 1 else rnd.nextInt(1, base.length)
            val injected = base.substring(0, split) + mark + base.substring(split)
            val pair = mark + mark

            val safeBase = LetterWriting.safe(base)
            if (!safeBase) {
                val safeInjected = try {
                    LetterWriting.safe(injected)
                } catch (t: Throwable) {
                    findings += "round=$round LetterWriting.safe threw ${t::class.java.name}"
                    false
                }
                if (safeInjected && MailIntake.blocked(injected) == null) acceptedSafe += mark
                val safePair = try { LetterWriting.safe(pair + base + pair) } catch (_: Throwable) { false }
                if (safePair && MailIntake.blocked(pair + base + pair) == null) acceptedSafe += mark
            }

            val parsed = try {
                HomeMailRequest.parse("搜索邮件 $injected")
            } catch (t: Throwable) {
                findings += "round=$round HomeMailRequest.parse threw ${t::class.java.name}"
                null
            }
            if (parsed != null && !parsed.invalid && mark in parsed.filter) acceptedParse += mark

            val search = try {
                InboxSearch.create(injected, rnd.nextBoolean())
            } catch (t: Throwable) {
                findings += "round=$round InboxSearch.create threw ${t::class.java.name}"
                null
            }
            if (search != null && mark in search.term) acceptedSearch += mark

            val attachment = runCatching { DraftAttachment("note.txt", "a${mark}b") }.getOrNull()
            if (attachment != null) acceptedAttachment += mark
            val attachmentName = runCatching { DraftAttachment("a${mark}b.txt", "hello") }.getOrNull()
            if (attachmentName != null) acceptedAttachment += mark

            val generated = try {
                LetterWriting.generated("主题：Hi\n正文：$injected", baseDraft)
            } catch (t: Throwable) {
                findings += "round=$round LetterWriting.generated threw ${t::class.java.name}"
                null
            }
            if (generated != null && (mark in generated.subject || mark in generated.body)) {
                acceptedGenerated += mark
            }

            val forward = try {
                val header = InboxHeader(InboxKey("a1", "v1", 7L), 3L, "Subj$injected", "from", "date")
                val body = MailBody(MailCheck.OK, "Body$injected")
                ForwardDraft.prepare(baseAccount, header, body)
            } catch (t: Throwable) {
                findings += "round=$round ForwardDraft.prepare threw ${t::class.java.name}"
                null
            }
            if (forward != null &&
                (mark in forward.draft.subject || mark in forward.draft.body)
            ) acceptedForward += mark

            val slot = try {
                val draft = MailDraft("user@qq.com", "Subj$injected", "Body$injected")
                DraftSlot.read(DraftSlot.encode(draft))
            } catch (t: Throwable) {
                findings += "round=$round DraftSlot read/encode threw ${t::class.java.name}"
                null
            }
            val slotDraft = slot?.draft
            if (slot != null && slotDraft != null &&
                (mark in slotDraft.subject || mark in slotDraft.body)
            ) acceptedSlot += mark
        }

        fun marks(set: Set<String>) = set.sortedBy { it[0].code }.joinToString(",") { "\\u%04X".format(it[0].code) }

        if (acceptedSafe.isNotEmpty()) {
            findings += "LetterWriting.safe (HomeMailRequest.kt:100-101) accepts sensitive tokens split by invisible FORMAT/separator marks " +
                "masks=[${marks(acceptedSafe)}]; repro: LetterWriting.safe(\"验证\\u200B码\")==true, " +
                "LetterWriting.safe(\"1234\\u200E5678\")==true"
        }
        if (acceptedParse.isNotEmpty()) {
            findings += "HomeMailRequest.parse (HomeMailRequest.kt:87-90) accepts search filters containing FORMAT/separator marks " +
                "masks=[${marks(acceptedParse)}]; repro: HomeMailRequest.parse(\"搜索邮件 验证\\u200B码\")!.filter contains U+200B"
        }
        if (acceptedSearch.isNotEmpty()) {
            findings += "InboxSearch.create (InboxSearch.kt:6-9) accepts terms containing FORMAT/separator marks " +
                "masks=[${marks(acceptedSearch)}]; repro: InboxSearch.create(\"a\\u200Eb\") != null"
        }
        if (acceptedGenerated.isNotEmpty()) {
            findings += "LetterWriting.generated (HomeMailRequest.kt:103-108) returns drafts containing FORMAT/separator marks " +
                "masks=[${marks(acceptedGenerated)}]"
        }
        if (acceptedForward.isNotEmpty()) {
            findings += "ForwardDraft.prepare (ForwardOrigin.kt:23-27) returns drafts containing FORMAT/separator marks " +
                "masks=[${marks(acceptedForward)}]"
        }
        if (acceptedSlot.isNotEmpty()) {
            findings += "DraftSlot.read (DraftSlot.kt:40-42) accepts drafts containing FORMAT/separator marks " +
                "masks=[${marks(acceptedSlot)}]"
        }
        if (acceptedAttachment.isNotEmpty()) {
            findings += "DraftAttachment (DraftAttachment.kt:14,20,39) accepted FORMAT/separator marks " +
                "masks=[${marks(acceptedAttachment)}]"
        }

        if (findings.isNotEmpty()) fail(findings.joinToString("\n"))
    }

    // ------------------------------------------------------------------
    // 4. NUL / control bytes, line boundaries, parser streaming
    // ------------------------------------------------------------------
    @Test(timeout = 60_000)
    fun fuzzNulControlBytesAndLineBoundaries() {
        val rnd = Random(0x01D00 + 4)
        val findings = mutableListOf<String>()
        fun add(message: String) {
            if (findings.size < 20) findings += message
        }

        // Deterministic boundary probe: a line whose length equals `limit` must be readable.
        var exactLimitRejected = false
        for (limit in 1..8) {
            val bytes = ("x".repeat(limit) + "\r\n").toByteArray(Charsets.ISO_8859_1)
            val result = runCatching {
                MailExchange(ByteArrayInputStream(bytes), ByteArrayOutputStream()).line(limit)
            }
            if (result.isSuccess) {
                if (result.getOrThrow() != "x".repeat(limit))
                    add("line(limit=$limit) returned wrong value")
            } else {
                val error = result.exceptionOrNull()
                if (error is IOException) exactLimitRejected = true
                else add("line(limit=$limit) threw unchecked ${error?.javaClass?.name}: ${error?.message}")
            }
        }
        if (exactLimitRejected) {
            add("MailExchange.line (DirectMailProvider.kt:227-239) rejects a CRLF-terminated line whose content length " +
                "exactly equals limit (off-by-one: requires length < limit); repro: line(4) on \"abcd\\r\\n\" throws IOException")
        }

        val acceptedEdgeControls = mutableSetOf<String>()
        val byteTokens = listOf(
            "\u0000", "\r\n", "\n", "\r", " ", "1", "A", "a", "x", "\u007F", "\u0085",
            "\u00FF", "DATA\r\n", "* SEARCH 1 2\r\n"
        )
        val limits = intArrayOf(0, 1, 2, 3, 4, 5, 8, 32, 4096, -1)

        repeat(420) { round ->
            val content = randomBoundaryString(rnd, 120)
            val ctrl = EDGE_CONTROLS[rnd.nextInt(EDGE_CONTROLS.size)]

            // 4a. HomeMailRequest.parse trims edge controls before checking isISOControl
            val raw = when (rnd.nextInt(3)) {
                0 -> "搜索邮件 hello$ctrl"
                1 -> "${ctrl}搜索邮件 hello"
                else -> "写邮件 hi$ctrl"
            }
            try {
                val parsed = HomeMailRequest.parse(raw)
                if (parsed != null && !parsed.invalid && raw.any { it.isISOControl() }) {
                    acceptedEdgeControls += "\\u%04X".format(ctrl[0].code)
                }
            } catch (t: Throwable) {
                add("round=$round HomeMailRequest.parse(control) threw ${t::class.java.name}: ${t.message}")
            }
            try {
                val search = InboxSearch.create("plan$ctrl")
                if (search != null) add("round=$round InboxSearch.create accepted trailing ISO control")
            } catch (t: Throwable) {
                add("round=$round InboxSearch.create(control) threw ${t::class.java.name}: ${t.message}")
            }
            if (HomeMailRequest.parse("搜索邮件 hello\u0000")?.invalid != true) {
                add("round=$round HomeMailRequest.parse(NUL) did not reject NUL")
            }

            // 4b. MailExchange.line random bytes / NUL / CR / LF / high bytes
            val bytes = buildString {
                val count = rnd.nextInt(0, 24)
                repeat(count) { append(byteTokens[rnd.nextInt(byteTokens.size)]) }
                if (rnd.nextBoolean()) append(content.take(40))
            }.toByteArray(Charsets.ISO_8859_1)
            val limit = limits[rnd.nextInt(limits.size)]
            try {
                val line = MailExchange(ByteArrayInputStream(bytes), ByteArrayOutputStream()).line(limit)
                if (line.length > maxOf(0, limit))
                    add("round=$round line exceeded limit=$limit len=${line.length}")
                if (line.any { it == '\r' || it == '\n' || it == '\u0000' })
                    add("round=$round line returned CR/LF/NUL")
            } catch (_: IOException) {
            } catch (t: Throwable) {
                add("round=$round line threw unchecked ${t::class.java.name}: ${t.message}")
            }

            // 4c. parseSearchUids byte-level state machine
            val total = listOf(
                0L, -1L, 1L, 2L, 3L, 65536L, Long.MIN_VALUE, Long.MAX_VALUE, rnd.nextLong(1L, 200L)
            )[rnd.nextInt(9)]
            val searchBytes = when (rnd.nextInt(6)) {
                0 -> ("* SEARCH\r\n").toByteArray(Charsets.ISO_8859_1)
                1 -> ("* SEARCH 3 1 2\r\n").toByteArray(Charsets.ISO_8859_1)
                2 -> ("* SEARCH 1\u00002\r\n").toByteArray(Charsets.ISO_8859_1)
                3 -> ("* SEARCH 1 \t2\r\n").toByteArray(Charsets.ISO_8859_1)
                4 -> ("* SEARCH " + "1".repeat(rnd.nextInt(1, 40)) + "\r\n").toByteArray(Charsets.ISO_8859_1)
                else -> ByteArray(rnd.nextInt(0, 48)) { rnd.nextInt(0, 256).toByte() }
            }
            val parsed = try {
                var at = 0
                parseSearchUids(total) { if (at < searchBytes.size) searchBytes[at++].toInt() and 0xFF else -1 }
            } catch (t: Throwable) {
                add("round=$round parseSearchUids threw unchecked ${t::class.java.name}: ${t.message}")
                null
            }
            if (parsed != null) {
                if (total <= 0L) add("round=$round parseSearchUids returned ids for total=$total")
                if (parsed.size > 101) add("round=$round parseSearchUids returned >101 ids")
                if (parsed.size.toLong() > minOf(total.coerceAtLeast(0L), 65_536L))
                    add("round=$round parseSearchUids exceeded total=$total")
                if (parsed.any { it !in 1L..4294967295L })
                    add("round=$round parseSearchUids returned invalid uid")
                if (parsed.zipWithNext().any { (a, b) -> a <= b } || parsed.distinct().size != parsed.size)
                    add("round=$round parseSearchUids not strictly descending")
            }

            // 4d. searchInbox literal framing with arbitrary UTF-8 terms (no CR/LF injection)
            if (round % 14 == 0) {
                val term = listOf(
                    "验证\u200B码", "主题\"\\}", "a".repeat(100), "你好", "x\u2028y"
                )[rnd.nextInt(5)]
                val query = InboxSearch.create(term, rnd.nextBoolean()) ?: return@repeat
                val readyCount = if (query.includeBody) 3 else 2
                val script = (
                    "+\r\n".repeat(readyCount) +
                        "* SEARCH 7 3\r\nQ1 OK done\r\n"
                    ).toByteArray(Charsets.ISO_8859_1)
                val out = ByteArrayOutputStream()
                try {
                    val ids = MailExchange(ByteArrayInputStream(script), out).searchInbox(query, 10L)
                    if (ids != listOf(7L, 3L))
                        add("round=$round searchInbox ids=$ids for term=${escaped(query.term)}")
                    val termBytes = query.term.encodeToByteArray()
                    val outputBytes = out.toByteArray()
                    if (!containsBytes(outputBytes, termBytes))
                        add("round=$round searchInbox missing literal term bytes")
                    if (!outputBytes.toString(Charsets.ISO_8859_1).contains("{${termBytes.size}}"))
                        add("round=$round searchInbox wrong literal size")
                } catch (t: Throwable) {
                    add("round=$round searchInbox threw unchecked ${t::class.java.name}: ${t.message}")
                }
            }

            // 4e. DraftAttachment NUL/control rejection and DataWatchOutputStream control bytes
            val badAttachment = runCatching { DraftAttachment("note.txt", "a\u0000b" + content.take(20)) }
            if (badAttachment.isSuccess) add("round=$round DraftAttachment accepted NUL")
            val badControlAttachment = runCatching { DraftAttachment("note.txt", "a\u001Bb" + ctrl) }
            if (badControlAttachment.isSuccess) add("round=$round DraftAttachment accepted ESC/control")

            if (round % 2 == 0) {
                val data = buildString {
                    val tokens = listOf("DATA", "\r", "\n", "D", "A", "T", "\u0000", "x", "DATA\r\n")
                    repeat(rnd.nextInt(1, 12)) { append(tokens[rnd.nextInt(tokens.size)]) }
                }.toByteArray(Charsets.ISO_8859_1)
                var fired = false
                var written = 0
                val sink = object : OutputStream() {
                    override fun write(b: Int) { written++ }
                    override fun write(b: ByteArray, off: Int, len: Int) { written += len }
                }
                val watched = DataWatchOutputStream(sink) { fired = true }
                try {
                    when (rnd.nextInt(3)) {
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
                    val expected = String(data, Charsets.ISO_8859_1).contains("DATA\r\n")
                    if (fired != expected)
                        add("round=$round DataWatchOutputStream expected=$expected actual=$fired")
                    if (written != data.size)
                        add("round=$round DataWatchOutputStream wrote $written != ${data.size}")
                } catch (t: Throwable) {
                    add("round=$round DataWatchOutputStream threw unchecked ${t::class.java.name}: ${t.message}")
                }
            }
        }

        if (acceptedEdgeControls.isNotEmpty()) {
            add("HomeMailRequest.parse/nim (HomeMailRequest.kt:17,43,83-90) trims leading/trailing Unicode ISO controls " +
                "before validation; controls=${acceptedEdgeControls.sorted()}; repro: " +
                "HomeMailRequest.parse(\"搜索邮件 hello\\u000B\") returns valid filter \"hello\" instead of invalid")
        }

        if (findings.isNotEmpty()) fail(findings.joinToString("\n"))
    }

    // ------------------------------------------------------------------
    // 5. Combined inbox / cursor / forward origin / draft slot structural fuzz
    // ------------------------------------------------------------------
    @Test(timeout = 60_000)
    fun fuzzCombinedInboxForwardOriginAndDraftSlotBoundaries() {
        val rnd = Random(0x01D00 + 5)
        val findings = mutableListOf<String>()
        fun add(message: String) {
            if (findings.size < 20) findings += message
        }

        val dates = listOf(
            "", " ", "1 Jan 2024 00:00:00 +0000", "Mon, 15 Jan 2024 12:34:56 +0800",
            "1 Jan 999999999 00:00:00 +0000", "31 Dec 999999999 23:59:59 +0000",
            "1 Jan -999999999 00:00:00 +0000", "x".repeat(512), "\u0000", "\u202E",
            "1 Jan 2024 00:00:00 +0000 (comment)"
        )
        val checks = MailCheck.values()
        val periods = MailPeriod.values()
        val folders = listOf("INBOX", "inbox", "Archive", "", "INBOX\u0000")

        repeat(350) { round ->
            val accountId = if (rnd.nextBoolean()) "a1" else randomBoundaryString(rnd, 12)
            val version = if (rnd.nextBoolean()) "v1" else randomBoundaryString(rnd, 12)
            val account = mkAccount(
                accountId, version,
                incoming = checks[rnd.nextInt(checks.size)],
                outgoing = checks[rnd.nextInt(checks.size)],
                paused = rnd.nextBoolean()
            )
            val validity = listOf(
                0L, 1L, 7L, 4294967295L, 4294967296L, -1L,
                Long.MIN_VALUE, Long.MAX_VALUE, rnd.nextLong()
            )[rnd.nextInt(9)]
            val uid = listOf(
                0L, 1L, 7L, 4294967295L, 4294967296L, -1L,
                Long.MIN_VALUE, Long.MAX_VALUE, rnd.nextLong()
            )[rnd.nextInt(9)]
            val folder = folders[rnd.nextInt(folders.size)]
            val key = InboxKey(accountId, version, validity, folder)

            // AccountHeader / CombinedInbox date + query handling
            val date = if (rnd.nextInt(3) == 0) dates[rnd.nextInt(dates.size)]
            else randomBoundaryString(rnd, 120) + dates[rnd.nextInt(dates.size)]
            val header = InboxHeader(
                key, uid,
                randomBoundaryString(rnd, 80),
                randomBoundaryString(rnd, 80),
                date
            )
            val row = try {
                AccountHeader(account, header, round)
            } catch (t: Throwable) {
                add("round=$round AccountHeader threw unchecked ${t::class.java.name}: ${t.message}")
                null
            }
            if (row != null) {
                val rows = List(rnd.nextInt(1, 4)) { index ->
                    if (index == 0) row else AccountHeader(
                        account,
                        InboxHeader(
                            key, uid + index,
                            randomBoundaryString(rnd, 80),
                            randomBoundaryString(rnd, 80),
                            dates[rnd.nextInt(dates.size)]
                        ),
                        index + 1
                    )
                }
                val inbox = CombinedInbox(rows, emptyList())
                val query = when (rnd.nextInt(4)) {
                    0 -> ""
                    1 -> " ".repeat(rnd.nextInt(1, 4))
                    2 -> "a".repeat(rnd.nextInt(1, 300))
                    else -> randomBoundaryString(rnd, 80)
                }
                try {
                    val matched = inbox.matches(query)
                    if (matched.size > rows.size || !rows.containsAll(matched))
                        add("round=$round CombinedInbox.matches returned foreign rows")
                    val filtered = inbox.within(
                        periods[rnd.nextInt(periods.size)],
                        LocalDate.of(2024, 1, 15),
                        ZoneId.of("UTC"),
                        query
                    )
                    if (filtered.size > rows.size || !rows.containsAll(filtered))
                        add("round=$round CombinedInbox.within returned foreign rows")
                } catch (t: Throwable) {
                    add("round=$round CombinedInbox threw unchecked ${t::class.java.name}: ${t.message}")
                }
            }

            // InboxKey / InboxCursor belongTo invariants
            val keyBelongs = try {
                key.belongsTo(account)
            } catch (t: Throwable) {
                add("round=$round InboxKey.belongsTo threw ${t::class.java.name}")
                false
            }
            if (keyBelongs && (validity !in 1L..4294967295L ||
                    key != InboxKey(account.id, account.version, validity))
            ) add("round=$round InboxKey.belongsTo invariant broken key=$key")

            val remainingCount = rnd.nextInt(0, 105)
            val remaining = List(remainingCount) { rnd.nextLong(-2L, 4_294_967_300L) }
                .let { if (rnd.nextBoolean()) it.sortedDescending() else it }
            val cursor = InboxCursor(key, remaining)
            val cursorBelongs = try {
                cursor.belongsTo(account)
            } catch (t: Throwable) {
                add("round=$round InboxCursor.belongsTo threw ${t::class.java.name}")
                false
            }
            if (cursorBelongs) {
                if (remaining.size !in 1..100 ||
                    remaining.any { it !in 1L..4294967295L } ||
                    remaining.zipWithNext().any { (a, b) -> a <= b } ||
                    !keyBelongs
                ) add("round=$round InboxCursor.belongsTo invariant broken")
            }

            // visibleHeaders over weird page chains
            val pages = List(rnd.nextInt(0, 5)) {
                val pageKey = if (rnd.nextInt(3) == 0)
                    InboxKey(accountId, version, validity, folders[rnd.nextInt(folders.size)])
                else key
                val pageRows = List(rnd.nextInt(0, 4)) { rowIndex ->
                    InboxHeader(
                        pageKey, uid + rowIndex,
                        randomBoundaryString(rnd, 60),
                        randomBoundaryString(rnd, 60),
                        dates[rnd.nextInt(dates.size)]
                    )
                }
                InboxPage(checks[rnd.nextInt(checks.size)], pageRows, expired = rnd.nextInt(8) == 0)
            }
            try {
                val visible = pages.visibleHeaders(rnd.nextInt(-2, 8), randomBoundaryString(rnd, 60))
                if (visible.zipWithNext().any { (a, b) -> a.index >= b.index })
                    add("round=$round visibleHeaders order broken")
            } catch (t: Throwable) {
                add("round=$round visibleHeaders threw unchecked ${t::class.java.name}")
            }

            // ForwardOrigin.current
            try {
                val originId = if (rnd.nextBoolean()) accountId else randomBoundaryString(rnd, 12)
                val originVersion = if (rnd.nextBoolean()) version else randomBoundaryString(rnd, 12)
                val originValidity = if (rnd.nextBoolean()) validity else rnd.nextLong()
                val originUid = if (rnd.nextBoolean()) uid else rnd.nextLong()
                val origin = ForwardOrigin(originId, originVersion, originValidity, originUid)
                val actual = origin.current(account)
                val expected = InboxCursor(
                    InboxKey(originId, originVersion, originValidity), listOf(originUid)
                ).belongsTo(account) &&
                    !account.paused &&
                    account.incoming == MailCheck.OK &&
                    account.outgoing == MailCheck.OK
                if (actual != expected)
                    add("round=$round ForwardOrigin.current mismatch actual=$actual expected=$expected")
            } catch (t: Throwable) {
                add("round=$round ForwardOrigin.current threw unchecked ${t::class.java.name}: ${t.message}")
            }

            // ForwardDraft.prepare
            try {
                val body = MailBody(
                    checks[rnd.nextInt(checks.size)],
                    if (rnd.nextInt(4) == 0) null else randomBoundaryString(rnd, 120),
                    expired = rnd.nextInt(8) == 0,
                    firstPartOnly = rnd.nextInt(8) == 0
                )
                val preparedSubject = if (rnd.nextInt(6) == 0) "" else randomBoundaryString(rnd, 120)
                val preparedHeader = InboxHeader(key, uid, preparedSubject, header.from, header.date)
                val prepared = ForwardDraft.prepare(account, preparedHeader, body)
                if (prepared != null) {
                    val d = prepared.draft
                    if (!prepared.source.current(account) ||
                        !d.validSubject || !d.validBody || d.to.isNotEmpty() ||
                        body.check != MailCheck.OK || body.expired || body.firstPartOnly ||
                        body.text == null || key.folder != "INBOX" ||
                        preparedSubject.isBlank()
                    ) add("round=$round ForwardDraft.prepare accepted invalid precondition")
                }
            } catch (t: Throwable) {
                add("round=$round ForwardDraft.prepare threw unchecked ${t::class.java.name}: ${t.message}")
            }

            // DraftSlot encode/read roundtrip and invalid-draft rejection
            val to = listOf(
                "user@qq.com", "user@163.com", "a@b.c", "", "bad", "a..b@qq.com",
                "x".repeat(260), randomBoundaryString(rnd, 40)
            )[rnd.nextInt(8)]
            val subject = if (rnd.nextInt(4) == 0) "a".repeat(rnd.nextInt(0, 180))
            else randomBoundaryString(rnd, 170)
            val body = if (rnd.nextInt(4) == 0) "a".repeat(rnd.nextInt(0, 2050))
            else randomBoundaryString(rnd, 400)
            val attachment = if (rnd.nextInt(5) == 0) DraftAttachment("note.txt", "hello") else null
            val draft = MailDraft(to, subject, body, attachment = attachment)
            val clean = listOf(draft.to, draft.subject, draft.body, draft.extraTo, draft.cc, draft.bcc)
                .none { value -> value.any { isFormatOrSeparator(it) } }
            val expectedValid = try {
                clean && draft.validTo && draft.validSubject && draft.validBody
            } catch (t: Throwable) {
                add("round=$round MailDraft validity threw ${t::class.java.name}")
                false
            }
            val encoded = try {
                DraftSlot.encode(draft)
            } catch (t: Throwable) {
                if (t !is IllegalArgumentException) add("round=$round DraftSlot.encode threw unchecked ${t::class.java.name}")
                null
            }
            if (encoded != null) {
                val slot = try {
                    DraftSlot.read(encoded)
                } catch (t: Throwable) {
                    add("round=$round DraftSlot.read threw unchecked ${t::class.java.name}: ${t.message}")
                    null
                }
                if (slot != null) {
                    if (expectedValid) {
                        if (slot.damaged || slot.draft != draft || !slot.canSubmit || !slot.canUpload)
                            add("round=$round DraftSlot valid roundtrip failed damaged=${slot.damaged}")
                    } else {
                        if (!slot.damaged || slot.draft != null)
                            add("round=$round DraftSlot accepted invalid draft")
                    }
                }
            }
        }

        if (findings.isNotEmpty()) fail(findings.joinToString("\n"))
    }

    // ------------------------------------------------------------------
    // 6. Catastrophic backtracking in HomeMailRequest.fields and sensitive filter
    // ------------------------------------------------------------------
    @Test(timeout = 60_000)
    fun fuzzCatastrophicBacktrackingHomeFieldsAndSensitiveFilter() {
        val rnd = Random(0x01D00 + 6)
        val findings = mutableListOf<String>()
        fun add(message: String) {
            if (findings.size < 20) findings += message
        }

        val units = listOf("a", "写", "给", "主题", "：", "，", " ", "正文", "邮件", "😀", "\u200B", "\uD800")
        val suffixes = listOf("", "x", "。", "\u0000", "\u202E", "正文：y", "正文：", "正文:x")

        repeat(340) { round ->
            val unit = units[rnd.nextInt(units.size)]
            val count = when (rnd.nextInt(5)) {
                0 -> rnd.nextInt(1, 12)
                1 -> rnd.nextInt(12, 40)
                2 -> rnd.nextInt(40, 120)
                3 -> rnd.nextInt(120, 520)
                else -> rnd.nextInt(520, 1200)
            }
            val repeated = unit.repeat(maxOf(1, count / unit.length))
            val suffix = suffixes[rnd.nextInt(suffixes.size)]
            // 随机阶段把 fields 近失配空格限制在 40 内，指数级路径由下方确定性探针暴露。
            val spaceCount = rnd.nextInt(0, 41)
            val fieldsNearMiss = "a，主题：" + " ".repeat(spaceCount) + (if (rnd.nextBoolean()) "x" else "")

            when (round % 8) {
                0 -> {
                    val inputs = listOf(
                        "写邮件 $fieldsNearMiss$suffix",
                        "给张三写邮件 " + " ".repeat(minOf(spaceCount, 40)) + fieldsNearMiss + suffix,
                        "写邮件 $fieldsNearMiss 正文：${repeated.take(80)}",
                        "回复邮件 " + repeated.take(300),
                        "给" + " ".repeat(minOf(spaceCount, 40)) + "x写邮件 " + repeated.take(120) + suffix
                    )
                    for (input in inputs) {
                        val res = runCatching { HomeMailRequest.nim(input) }
                        if (res.isFailure) {
                            add(
                                "round=$round nim threw ${res.exceptionOrNull()?.javaClass?.name}: " +
                                    "${res.exceptionOrNull()?.message}"
                            )
                        }
                    }
                }

                1 -> {
                    val inputs = listOf(
                        "请帮我看看" + "今天".repeat(minOf(count, 200)) + suffix,
                        "今天有什么邮件" + " ".repeat(minOf(count, 80)) + suffix,
                        "搜索邮件" + ":".repeat(minOf(count, 200)) + " " + repeated.take(80) + suffix,
                        "/mail " + repeated.take(100),
                        "查邮件 " + repeated.take(80)
                    )
                    for (input in inputs) {
                        val nim = runCatching { HomeMailRequest.nim(input) }
                        if (nim.isFailure) {
                            add(
                                "round=$round nim(daily/search) threw ${nim.exceptionOrNull()?.javaClass?.name}: " +
                                    "${nim.exceptionOrNull()?.message}"
                            )
                        }
                        val parsed = runCatching { HomeMailRequest.parse(input) }
                        if (parsed.isFailure) {
                            add(
                                "round=$round parse threw ${parsed.exceptionOrNull()?.javaClass?.name}: " +
                                    "${parsed.exceptionOrNull()?.message}"
                            )
                        } else {
                            val request = parsed.getOrNull()
                            if (request != null && request.filter.isNotEmpty() && request.filter.length !in 1..100) {
                                add("round=$round parse produced out-of-range filter")
                            }
                        }
                    }
                }

                2 -> {
                    val input = when (rnd.nextInt(3)) {
                        0 -> "内容" + "：".repeat(minOf(count, 100)) + repeated.take(150)
                        1 -> "正文:" + repeated.take(400)
                        else -> "自由发".repeat(minOf(count, 50)) + suffix
                    }
                    val base = MailDraft("user@qq.com", "Base", "Base body")
                    val res = runCatching {
                        val content = LetterWriting.content(input)
                        if (content != content.trim()) add("round=$round LetterWriting.content untrimmed")
                        LetterWriting.requested(content)
                        LetterWriting.safe(input)
                        val generated = LetterWriting.generated(
                            "主题：" + input.take(80) + "\n正文：" + input.take(200),
                            base
                        )
                        if (generated != null && (!generated.validSubject || !generated.validBody)) {
                            add("round=$round generated draft violated validity")
                        }
                    }
                    if (res.isFailure) {
                        add(
                            "round=$round LetterWriting threw ${res.exceptionOrNull()?.javaClass?.name}: " +
                                "${res.exceptionOrNull()?.message}"
                        )
                    }
                }

                3 -> {
                    val name = listOf("note.txt", "计划.csv", "a b (1).TXT", "a😀.txt", "a\u200Bb.txt", "\uD83D.txt")[rnd.nextInt(6)]
                    val body = when (rnd.nextInt(4)) {
                        0 -> repeated.take(minOf(count, DraftAttachment.LIMIT))
                        1 -> "x".repeat(minOf(count, DraftAttachment.LIMIT)) + "\u0000"
                        2 -> "\uFEFF" + repeated.take(100)
                        else -> randomBoundaryString(rnd, 80)
                    }
                    val res = runCatching {
                        val attachment = DraftAttachment(name, body)
                        if (attachment.text != body || attachment.name != name) add("round=$round attachment mutated input")
                        if (attachment.size > DraftAttachment.LIMIT) add("round=$round attachment exceeded LIMIT")
                    }
                    val error = res.exceptionOrNull()
                    if (error != null && error !is IllegalArgumentException) {
                        add("round=$round DraftAttachment threw unchecked ${error.javaClass.name}")
                    }
                }

                4 -> {
                    val candidate = listOf(
                        "a".repeat(minOf(count, 2000)) + "@qq.com",
                        repeated.take(200) + "@163.com",
                        "user@" + repeated.take(200) + ".com"
                    )[rnd.nextInt(3)]
                    val resolve = runCatching { MailService.resolve(candidate) }
                    if (resolve.isFailure) {
                        add("round=$round resolve threw ${resolve.exceptionOrNull()?.javaClass?.name}")
                    }
                    val code = if (count >= 8) "Ab1!" + repeated.take(minOf(count, 124)) else repeated.take(7)
                    val valid = runCatching { validMailCode(code) }
                    if (valid.isFailure) {
                        add("round=$round validMailCode threw ${valid.exceptionOrNull()?.javaClass?.name}")
                    }
                    val term = repeated.take(minOf(count, 140)) + suffix
                    val query = runCatching { InboxSearch.create(term, rnd.nextBoolean()) }
                    if (query.isFailure) {
                        add("round=$round InboxSearch.create threw ${query.exceptionOrNull()?.javaClass?.name}")
                    } else if (query.getOrNull() != null) {
                        val q = query.getOrNull()!!
                        if (q.term.length !in 1..100) add("round=$round InboxSearch accepted length ${q.term.length}")
                    }
                }

                5 -> {
                    val total = listOf(0L, -1L, 1L, 65_536L, Long.MAX_VALUE, rnd.nextLong(1L, 2000L))[rnd.nextInt(6)]
                    val bytes = when (rnd.nextInt(4)) {
                        0 -> ("* SEARCH " + " ".repeat(minOf(count, 4096)) + "1\r\n").toByteArray(Charsets.ISO_8859_1)
                        1 -> ("* SEARCH " + "1".repeat(minOf(count, 4096)) + "\r\n").toByteArray(Charsets.ISO_8859_1)
                        2 -> ("* SEARCH " + (1..minOf(count, 120)).joinToString(" ") + "\r\n").toByteArray(Charsets.ISO_8859_1)
                        else -> randomBoundaryString(rnd, 64).toByteArray(Charsets.ISO_8859_1)
                    }
                    val parsed = runCatching {
                        var at = 0
                        parseSearchUids(total) { if (at < bytes.size) bytes[at++].toInt() and 0xFF else -1 }
                    }
                    if (parsed.isFailure) {
                        add("round=$round parseSearchUids threw ${parsed.exceptionOrNull()?.javaClass?.name}")
                    } else {
                        val ids = parsed.getOrNull()
                        if (ids != null) {
                            if (total <= 0L) add("round=$round parseSearchUids returned ids for total=$total")
                            if (ids.size > 101) add("round=$round parseSearchUids returned >101 ids")
                            if (ids.size.toLong() > minOf(total.coerceAtLeast(0L), 65_536L)) {
                                add("round=$round parseSearchUids exceeded total")
                            }
                            if (ids.any { it !in 1L..4294967295L }) add("round=$round parseSearchUids invalid uid")
                            if (ids.zipWithNext().any { (a, b) -> a <= b } || ids.distinct().size != ids.size) {
                                add("round=$round parseSearchUids not strictly descending")
                            }
                        }
                    }
                }

                6 -> {
                    val raw = buildString {
                        fun appendInner() {
                            val tokens = listOf("\u0000", "DATA\r\n", "* SEARCH ", "\r", "\n", "\u007F", "\u0085", "\u00FF", "x", "1")
                            repeat(rnd.nextInt(0, 30)) { append(tokens[rnd.nextInt(tokens.size)]) }
                        }
                        appendInner()
                        append(repeated.take(40))
                    }
                    val bytes = raw.toByteArray(Charsets.ISO_8859_1)
                    val limit = listOf(0, 1, 4, 8, 64, 4096, -1)[rnd.nextInt(7)]
                    val lineResult = runCatching {
                        MailExchange(ByteArrayInputStream(bytes), ByteArrayOutputStream()).line(limit)
                    }
                    val lineError = lineResult.exceptionOrNull()
                    if (lineError != null && lineError !is IOException) {
                        add("round=$round line threw unchecked ${lineError.javaClass.name}")
                    }
                    val line = lineResult.getOrNull()
                    if (line != null && (line.length > limit || line.any { it == '\r' || it == '\n' || it == '\u0000' })) {
                        add("round=$round line returned forbidden content limit=$limit len=${line.length}")
                    }
                    val statusScript = (raw + "\r\nA2 OK done\r\n").toByteArray(Charsets.ISO_8859_1)
                    val statusResult = runCatching {
                        MailExchange(ByteArrayInputStream(statusScript), ByteArrayOutputStream()).status()
                    }
                    val statusError = statusResult.exceptionOrNull()
                    if (statusError != null && statusError !is IOException) {
                        add("round=$round status threw unchecked ${statusError.javaClass.name}")
                    }
                }

                else -> {
                    val account = mkAccount("a1")
                    val key = InboxKey("a1", "v1", 7L)
                    val inbox = CombinedInbox(
                        listOf(
                            AccountHeader(
                                account,
                                InboxHeader(key, 1L, repeated.take(minOf(count, 300)), "from", suffix)
                            )
                        ),
                        emptyList()
                    )
                    val query = repeated.take(minOf(count, 150)) + suffix
                    val res = runCatching {
                        inbox.matches(query)
                        inbox.within(
                            MailPeriod.values()[rnd.nextInt(MailPeriod.values().size)],
                            LocalDate.of(2024, 1, 15),
                            ZoneId.of("UTC"),
                            query
                        )
                    }
                    if (res.isFailure) {
                        add("round=$round CombinedInbox threw ${res.exceptionOrNull()?.javaClass?.name}: ${res.exceptionOrNull()?.message}")
                    }
                }
            }
        }

        // 确定性复现 1：fields 的惰性 ([^\r\n]+?) 与 [\s，,]+ 共享空格字符，失配时指数级回溯。
        val evilSpaces = 800
        val evilFieldsInput = "写邮件 a，主题：" + " ".repeat(evilSpaces) + "x"
        val fieldsStart = System.nanoTime()
        val fieldsResult = runCatching { HomeMailRequest.nim(evilFieldsInput) }
        val fieldsMs = (System.nanoTime() - fieldsStart) / 1_000_000.0
        if (fieldsResult.isFailure) {
            add(
                "REPRO HomeMailRequest.kt:35,69 fields regex threw " +
                    "${fieldsResult.exceptionOrNull()?.javaClass?.name}: ${fieldsResult.exceptionOrNull()?.message}"
            )
        } else if (fieldsResult.getOrNull()?.invalid != true) {
            add("HomeMailRequest.nim fields near-miss did not return invalid")
        }
        if (fieldsMs > 400.0) {
            add(
                "REPRO HomeMailRequest.kt:35,69 HomeMailRequest.nim(\"写邮件 a，主题：\" + \" \"×$evilSpaces + \"x\") " +
                    "exponential backtracking cost=${"%.1f".format(fieldsMs)}ms (budget 400ms; len=${evilFieldsInput.length} <= 2600)"
            )
        }

        // 确定性复现 2：MailIntake sensitive 正则中两个 \s* 与字符类内空格重叠，长空格串 O(N^2) 回溯。
        val sensitiveText = "password" + " ".repeat(DraftAttachment.LIMIT - "password".length)
        val sensitiveStart = System.nanoTime()
        val sensitiveResult = runCatching { DraftAttachment("note.txt", sensitiveText) }
        val sensitiveMs = (System.nanoTime() - sensitiveStart) / 1_000_000.0
        if (sensitiveResult.isFailure) {
            add(
                "REPRO DraftAttachment.kt:16,19 -> MailAssistantModel.kt:42 sensitive regex threw " +
                    "${sensitiveResult.exceptionOrNull()?.javaClass?.name}"
            )
        } else if (sensitiveResult.getOrThrow().text != sensitiveText) {
            add("DraftAttachment sensitive-text construction changed text")
        }
        if (sensitiveMs > 50.0) {
            add(
                "REPRO DraftAttachment.kt:16,19 -> MailAssistantModel.kt:42 DraftAttachment(\"note.txt\", " +
                    "\"password\" + \" \"×${DraftAttachment.LIMIT - 8}) O(N^2) backtracking " +
                    "cost=${"%.1f".format(sensitiveMs)}ms (budget 50ms, len=${sensitiveText.length})"
            )
        }

        if (findings.isNotEmpty()) fail(findings.joinToString("\n"))
    }
}
