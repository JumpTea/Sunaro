// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.letters.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import kotlin.random.Random

/**
 * Cycle 1 / C2Early_T15_CoreLetters_2_ReDoS_
 *
 * Adversarial fuzzing focused on:
 * - catastrophic regex backtracking (ReDoS)
 * - extreme repeated strings
 * - Unicode surrogate pairs / lone surrogates / truncation boundaries
 * - RTL bidi controls, Unicode format controls and line/paragraph separators
 * - NUL / C0 / C1 / DEL control-byte boundaries
 *
 * Only pure-JVM public/internal APIs are exercised. Android-coupled entry points
 * (LetterWorker/LetterBox/Initiative) remain static-audit only.
 * Every method uses a fixed seed Random(0x01D00 + idx) and 300..500 mutation rounds.
 */
class Fuzz_C2Early_T15_CoreLetters_2_ReDoS__Test {

    private companion object {
        const val NOW = 1_800_000_000_000L
    }

    private val liveAccess = LetterAccess(
        shape = 1,
        since = 1L,
        destination = "dest",
        cloudSince = 1L,
        notify = true,
        limit = 3,
        uncapped = false,
        reflectSince = 0L,
        independentChat = true,
        initiativeLevel = 2,
        useConnectedModel = true
    )

    // Template always contains the "%1$s" placeholder so LocalInitiative.suggestion embeds user text.
    private val sampleStrings: (Int) -> String = { id -> "模板$id %1\$s\n固定第二行" }

    private fun visible(value: String, limit: Int = 160): String {
        val head = if (value.length > limit) value.substring(0, limit) else value
        return buildString {
            for (ch in head) {
                when {
                    ch == '\n' -> append("\\n")
                    ch == '\r' -> append("\\r")
                    ch == '\t' -> append("\\t")
                    ch.code < 0x20 || ch.code in 0x7F..0x9F ||
                        ch.code in 0xD800..0xDFFF ||
                        ch.category == CharCategory.FORMAT ||
                        ch == '\u2028' || ch == '\u2029' ->
                        append("\\u%04X".format(ch.code))
                    else -> append(ch)
                }
            }
            if (value.length > limit) append("…(len=${value.length})")
        }
    }

    private fun wellFormedUtf16(value: String): Boolean {
        var i = 0
        while (i < value.length) {
            val c = value[i]
            when {
                c.isHighSurrogate() -> {
                    if (i + 1 >= value.length || !value[i + 1].isLowSurrogate()) return false
                    i += 2
                }
                c.isLowSurrogate() -> return false
                else -> i++
            }
        }
        return true
    }

    private fun hasIsoOrFormat(value: String): Boolean =
        value.any { it.isISOControl() || it.category == CharCategory.FORMAT }

    private fun hasBidiFormat(value: String): Boolean =
        value.any {
            it == '\u061C' || it == '\u200E' || it == '\u200F' ||
                it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' ||
                it.category == CharCategory.FORMAT
        }

    private fun hasUnicodeLineSeparator(value: String): Boolean =
        value.any { it == '\u2028' || it == '\u2029' }

    private fun Random.pickString(atoms: List<String>, maxAtoms: Int): String {
        val count = nextInt(0, maxAtoms + 1)
        return buildString { repeat(count) { append(atoms[nextInt(atoms.size)]) } }
    }

    private fun Random.weirdText(atoms: List<String>, maxLen: Int): String {
        if (maxLen <= 0) return ""
        val target = nextInt(0, maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard < target * 2 + 16) {
            guard++
            sb.append(atoms[nextInt(atoms.size)])
        }
        return if (sb.length > maxLen) sb.substring(0, maxLen) else sb.toString()
    }

    private inline fun timed(label: String, budgetMs: Long, block: () -> Unit) {
        val started = System.nanoTime()
        block()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertTrue("$label exceeded ${budgetMs}ms budget: ${elapsedMs}ms", elapsedMs <= budgetMs)
    }

    private fun assertSplitShape(raw: String) {
        val lines = LetterPolicy.split(raw)
        assertTrue("split must return <= 3 lines for len=${raw.length}", lines.size <= 3)
        assertEquals("split lines must be distinct", lines.size, lines.distinct().size)
        for (line in lines) {
            assertTrue("split line must not be blank: <${visible(line)}>", line.isNotBlank())
            assertTrue("split line length ${line.length} > 360: <${visible(line)}>", line.length <= 360)
            val last = line.lastOrNull()
            assertFalse("split line ends with high surrogate: <${visible(line)}>", last != null && last.isHighSurrogate())
        }
        val first = raw.trim().lines().firstOrNull()?.trim()
        if (first.equals("SILENT", ignoreCase = true)) {
            assertTrue("SILENT header must yield empty split: <${visible(raw)}>", lines.isEmpty())
        }
    }

    private fun assertSuggestionShape(text: String) {
        val reply = LocalInitiative.suggestion(text, sampleStrings)
        assertTrue("suggestion lines <= 3: <${visible(text)}>", reply.lines.size <= 3)
        assertEquals("suggestion lines must be distinct: <${visible(text)}>", reply.lines.size, reply.lines.distinct().size)
        for (line in reply.lines) {
            assertTrue("suggestion line blank: <${visible(text)}>", line.isNotBlank())
            assertTrue("suggestion line too long ${line.length}: <${visible(text)}>", line.length <= 360)
            val last = line.lastOrNull()
            assertFalse("suggestion line ends with high surrogate: <${visible(line)}>", last != null && last.isHighSurrogate())
        }
    }

    private fun makeDoc(text: String): ProjectDocument =
        ProjectDocument.preview(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)), "text/plain", "orig")

    private fun meetingItem(
        id: String = "notice",
        title: String = "周会",
        body: String = "明天 10:30 开会",
        thread: String = "thread",
        timestamp: Long = NOW
    ) = InfoItem(
        id = id,
        kind = InfoSourceKind.NOTIFICATION,
        sourcePkg = "com.google.android.gm",
        sourceLabel = "Demo",
        title = title,
        body = body,
        timestamp = timestamp,
        handled = false,
        threadKey = thread
    )

    private class FakeDelivery : MailDelivery {
        val schedules = mutableListOf<Long>()
        val parts = mutableListOf<Long>()
        override fun schedule(time: Long) {
            schedules.add(time)
        }
        override fun part(time: Long) {
            parts.add(time)
        }
        override fun dismiss() {}
        override fun notifyUser() {}
    }

    // ---------------------------------------------------------------------------------------------
    // 1) LetterPolicy regex backtracking + 200k repeated-string probes
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 30_000L)
    fun fuzzLetterPolicyRegexBacktrackingAndExtremeRepetition() {
        val rnd = Random(0x01D00 + 0)
        val atoms = listOf(
            "a", "Z", "0", "9", "_", "-", "密码", "验证码", "密钥", "令牌", "私钥",
            "https://", "http://", "别打扰", "别再", "提醒", "跟进", "明天", "提醒我",
            "纠结", "选哪", "准备", "喜欢", " ", "\n", "：", ":",
            "\u0000", "\u202E", "\u200B", "\uD800", "\uDC00", "🌙"
        )
        val loopStarted = System.nanoTime()
        repeat(420) { i ->
            val text = when (i % 10) {
                0 -> "a".repeat(rnd.nextInt(0, 800)) + listOf("", "1", "密码", "https://")[rnd.nextInt(4)]
                1 -> "1".repeat(rnd.nextInt(0, 800)) + listOf("", "x", "7")[rnd.nextInt(3)]
                2 -> "别".repeat(rnd.nextInt(0, 400)) + listOf("", "打扰", "提醒", "跟进")[rnd.nextInt(4)]
                3 -> "明天".repeat(rnd.nextInt(1, 300)) + "提醒"
                4 -> "https://" + "a".repeat(rnd.nextInt(0, 500)) + listOf("", "/", "://", "?")[rnd.nextInt(4)]
                5 -> "A".repeat(rnd.nextInt(20, 600)) + listOf("", "-", "_", "0")[rnd.nextInt(4)]
                6 -> "别再".repeat(rnd.nextInt(1, 300)) + "跟进"
                7 -> "喜欢".repeat(rnd.nextInt(1, 300)) + "收集"
                8 -> rnd.pickString(atoms, 80)
                else -> rnd.pickString(atoms, 120)
            }
            val sensitive = LetterPolicy.sensitive(text)
            val topic = LetterPolicy.topic(text)
            assertTrue("topic out of range: $topic for <${visible(text)}>", topic in -1..3)
            if (sensitive) {
                assertEquals("sensitive text must classify as -1: <${visible(text)}>", -1, topic)
            }
            assertSplitShape(text)
        }
        val loopMs = (System.nanoTime() - loopStarted) / 1_000_000L
        assertTrue("LetterPolicy regex loop exceeded 15000ms budget: ${loopMs}ms", loopMs <= 15000L)

        val huge = listOf(
            "a".repeat(200_000),
            "1".repeat(200_000),
            "别".repeat(200_000),
            "明天".repeat(100_000),
            "https://" + "a".repeat(200_000),
            "A".repeat(200_000) + "_",
            "别再".repeat(100_000) + "跟进",
            "密码".repeat(100_000),
            "a".repeat(199_999) + "0"
        )
        for ((index, text) in huge.withIndex()) {
            timed("LetterPolicy huge regex probe #$index len=${text.length}", 5000L) {
                val sensitive = LetterPolicy.sensitive(text)
                val topic = LetterPolicy.topic(text)
                assertTrue("topic range on huge probe", topic in -1..3)
                if (sensitive) assertEquals("sensitive huge text must be topic -1", -1, topic)
                assertSplitShape(text)
            }
        }

        assertTrue(LetterPolicy.sensitive("1234567"))
        assertTrue(LetterPolicy.sensitive("https://x"))
        assertTrue(LetterPolicy.sensitive("a".repeat(28)))
        assertEquals(-1, LetterPolicy.topic("验证码 1234567"))
        assertEquals(2, LetterPolicy.topic("明天提醒我开会"))
        assertEquals(3, LetterPolicy.topic("我喜欢学画画"))
    }

    // ---------------------------------------------------------------------------------------------
    // 2) LocalInitiative regex backtracking + huge repeated courtesy/plan bait
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 30_000L)
    fun fuzzLocalInitiativeRegexBacktrackingAndRepeatedText() {
        val rnd = Random(0x01D00 + 1)
        val atoms = listOf(
            "嗯", "好的", "好吧", "收到", "谢谢", "ok", "thanks", "！", "。", "，", " ",
            "马上", "明天", "准备", "喜欢", "纠结", "提醒", "清单", "去旅行", "出门前",
            "不去", "已经", "完成", "取消", "a", "1", "\u0000", "\u202E", "\uD800", "🌙"
        )
        val loopStarted = System.nanoTime()
        repeat(420) { i ->
            val text = when (i % 9) {
                0 -> "嗯".repeat(rnd.nextInt(0, 500)) + listOf("", "！", "。", "呀", "x", "\u0000")[rnd.nextInt(6)]
                1 -> "好的".repeat(rnd.nextInt(0, 250)) + listOf("", "！", "x")[rnd.nextInt(3)]
                2 -> "好吧" + listOf("，", ",", " ")[rnd.nextInt(3)].repeat(rnd.nextInt(0, 500)) +
                    listOf("", "完成", "x")[rnd.nextInt(3)]
                3 -> "不去" + "了".repeat(rnd.nextInt(0, 500)) + listOf("", "x")[rnd.nextInt(2)]
                4 -> listOf("完成", "取消", "出发", "出门")[rnd.nextInt(4)] +
                    " ".repeat(rnd.nextInt(0, 500)) + listOf("", "x", "了")[rnd.nextInt(3)]
                5 -> listOf("马上", "明天", "准备", "喜欢", "纠结")[rnd.nextInt(5)] +
                    "一".repeat(rnd.nextInt(0, 300))
                6 -> "明天" + " ".repeat(rnd.nextInt(0, 100)) + "提醒我"
                7 -> listOf("去旅行清单", "面试该带什么", "出门前带什么", "好的！", "已经完成了", "马上出门")[rnd.nextInt(6)]
                else -> rnd.pickString(atoms, 50)
            }
            val resolved = LocalInitiative.resolved(text)
            if (resolved) assertEquals("resolved text must be topic -1", -1, LetterPolicy.topic(text))
            val soon = LocalInitiative.soon(text)
            val created = listOf(0L, 1L, NOW, Long.MAX_VALUE - 1000L, Long.MAX_VALUE)[rnd.nextInt(5)]
            val expiry = LocalInitiative.expiresAt(text, created)
            val expectedExpiry = if (soon) {
                if (created > Long.MAX_VALUE - 15 * 60_000L) Long.MAX_VALUE else created + 15 * 60_000L
            } else Long.MAX_VALUE
            assertEquals("expiresAt mismatch soon=$soon created=$created", expectedExpiry, expiry)
            LocalInitiative.smallTalk(text)
            val checklist = LocalInitiative.checklist(text, rnd.nextBoolean(), sampleStrings)
            if (checklist != null) {
                assertEquals(TaskKind.CHECKLIST, checklist.kind)
                assertTrue("checklist text must not be blank", checklist.text.isNotBlank())
            }
            assertSuggestionShape(text)
        }
        val loopMs = (System.nanoTime() - loopStarted) / 1_000_000L
        assertTrue("LocalInitiative regex loop exceeded 15000ms budget: ${loopMs}ms", loopMs <= 15000L)

        timed("smallTalk huge 嗯 backtracking probe", 5000L) {
            assertFalse(LocalInitiative.smallTalk("嗯".repeat(200_000) + "呀"))
        }
        timed("smallTalk huge punctuation probe", 5000L) {
            assertFalse(LocalInitiative.smallTalk("好的" + "，".repeat(200_000) + "x"))
        }
        timed("resolved huge prefix punctuation probe", 5000L) {
            assertFalse(LocalInitiative.resolved("好吧" + "，".repeat(200_000) + "x"))
        }
        timed("resolved huge trailing space probe", 5000L) {
            assertFalse(LocalInitiative.resolved("完成" + " ".repeat(200_000) + "x"))
        }
        timed("soon huge suffix probe", 5000L) {
            assertTrue(LocalInitiative.soon("马上" + "a".repeat(200_000)))
        }
        timed("checklist huge rejected length probe", 5000L) {
            assertNull(LocalInitiative.checklist("去旅行" + "a".repeat(200_000) + "清单", true, sampleStrings))
        }
        timed("suggestion huge truncated take64 probe", 5000L) {
            assertSuggestionShape("喜欢" + "a".repeat(200_000))
        }
        timed("topic huge repeated interest probe", 5000L) {
            assertEquals(3, LetterPolicy.topic("喜欢" + "汉".repeat(200_000)))
        }

        assertTrue(LocalInitiative.smallTalk("好的！"))
        assertTrue(LocalInitiative.smallTalk("  THANKS... "))
        assertFalse(LocalInitiative.smallTalk("好的但是明天"))
        assertTrue(LocalInitiative.soon("马上出门"))
        assertFalse(LocalInitiative.soon("明天马上出门"))
        assertTrue(LocalInitiative.resolved("行程已经取消了"))
        assertNotNull(LocalInitiative.checklist("去旅行清单", true, sampleStrings))
        assertNull(LocalInitiative.checklist("别列出去旅行清单", true, sampleStrings))
    }

    // ---------------------------------------------------------------------------------------------
    // 3) Unicode surrogate pairs / lone surrogates / truncation boundaries
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 30_000L)
    fun fuzzUnicodeSurrogatesAndTruncationBoundaries() {
        val rnd = Random(0x01D00 + 2)
        val surrogates = listOf(
            "a", "Z", "汉", "喜欢", "去旅行", "清单", " ",
            "\uD800", "\uDBFF", "\uDC00", "\uDFFF", "\uD83D", "\uDE00",
            "\uD83D\uDE00", "\uD800\uD800", "\uDC00\uDC00", "🌙",
            "👨‍👩‍👧‍👦", "\u0000", "\u202E", "\u2028"
        )
        repeat(400) { i ->
            val raw = rnd.weirdText(surrogates, 420)
            assertSplitShape(raw)
            assertSuggestionShape("喜欢" + raw)

            val title = if (i % 5 == 0) "a".repeat(99) + "🌙" else raw.take(100)
            if (MaterialBatch.validTitle(title)) {
                assertTrue(
                    "validTitle accepted malformed UTF-16: <${visible(title)}>",
                    wellFormedUtf16(title)
                )
                assertFalse(
                    "validTitle accepted ISO/FORMAT char: <${visible(title)}>",
                    hasIsoOrFormat(title)
                )
                assertTrue(
                    "validTitle accepted non-UTF-8 encodable title: <${visible(title)}>",
                    runCatching { title.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess
                )
            }

            val checklist = LocalInitiative.checklist("去旅行" + raw.take(30) + "清单", rnd.nextBoolean(), sampleStrings)
            if (checklist != null) {
                assertEquals(TaskKind.CHECKLIST, checklist.kind)
                assertTrue(checklist.text.isNotBlank())
            }

            val partner = PartnerReply.parse(
                "RESEARCH_WIKI\n" + raw.take(40) + "\n" +
                    "目标描述" + raw.take(20) + "\n理由" + raw.take(20)
            )
            partner.offer?.let { offer ->
                assertTrue("offer must be valid", offer.valid)
                assertTrue("offer goal must be well-formed UTF-16", wellFormedUtf16(offer.goal))
                assertTrue("offer query must be well-formed UTF-16", wellFormedUtf16(offer.query.words))
            }

            val queued = LetterPolicy.queue(Mailbox(), "喜欢" + raw.take(150), "", NOW, liveAccess)
            if (queued.excerpt.isNotEmpty()) {
                assertTrue("queued excerpt > 220", queued.excerpt.length <= 220)
                val last = queued.excerpt.lastOrNull()
                assertFalse("queued excerpt ends with high surrogate", last != null && last.isHighSurrogate())
            }
        }

        // Deterministic boundary truncations around 64 / 220 / 360.
        val cut360 = LetterPolicy.split("IDEA\n" + "a".repeat(359) + "🌙")
        assertEquals(2, cut360.size)
        assertEquals("IDEA", cut360[0])
        assertEquals(359, cut360[1].length)
        assertFalse(cut360[1].lastOrNull()?.isHighSurrogate() == true)
        val cut64 = LocalInitiative.suggestion("喜欢" + "a".repeat(61) + "🌙", sampleStrings)
        assertTrue(cut64.lines.all { it.length <= 360 && wellFormedUtf16(it) })

        // ---- DEFECT EXPOSURE: malformed UTF-16 / surrogate hash collisions ----
        val violations = mutableListOf<String>()

        val splitLone = LetterPolicy.split("IDEA\n\uDC00low\uD800mid")
        if (splitLone.any { !wellFormedUtf16(it) }) {
            violations.add(
                "LetterPolicy.kt:211 LetterPolicy.split retains unpaired surrogates: " +
                    splitLone.joinToString(" | ") { "<${visible(it)}>" }
            )
        }

        val suggestionLone = LocalInitiative.suggestion("喜欢\uD800mid", sampleStrings)
        if (suggestionLone.lines.any { !wellFormedUtf16(it) }) {
            violations.add(
                "LocalInitiative.kt:79-80 suggestion embeds unpaired surrogate into output line: " +
                    suggestionLone.lines.joinToString(" | ") { "<${visible(it)}>" }
            )
        }

        val checklistLone = LocalInitiative.checklist("去旅行\uD800清单", true, sampleStrings)
        if (checklistLone != null) {
            violations.add(
                "LocalInitiative.kt:57 checklist accepts lone high surrogate input <${visible("去旅行\uD800清单")}>"
            )
        }

        val cfgSurrogate = BrainConfig("https://example.com", "\uD800")
        val cfgQuestion = BrainConfig("https://example.com", "?")
        val targetSurrogate = LetterTarget.api(cfgSurrogate)
        val targetQuestion = LetterTarget.api(cfgQuestion)
        if (targetSurrogate != null && targetQuestion != null &&
            targetSurrogate.id == targetQuestion.id && targetSurrogate.label != targetQuestion.label
        ) {
            violations.add(
                "LetterPolicy.kt:63-64 LetterTarget.api hashes lone surrogate identically to '?': " +
                    "id=${targetSurrogate.id} labels=<${visible(targetSurrogate.label)}> vs <${visible(targetQuestion.label)}>"
            )
        }

        val threadA = meetingItem(id = "same-id", thread = "\uD800")
        val threadB = meetingItem(id = "same-id", thread = "?")
        val access = InboxAccess(notifications = true)
        val draftA = MeetingSource.drafts(listOf(threadA), access, NOW)
        val draftB = MeetingSource.drafts(listOf(threadB), access, NOW)
        if (draftA.size == 1 && draftB.size == 1 && draftA[0].mailVersion == draftB[0].mailVersion) {
            violations.add(
                "MeetingSource.kt:15 version() encodes lone surrogate as '?' causing mailVersion collision: " +
                    "threadKey=U+D800 and threadKey=? -> ${draftA[0].mailVersion}"
            )
        }
        if (draftA.size == 1 && MeetingSource.current(draftA[0], listOf(threadB), access, NOW)) {
            violations.add(
                "MeetingSource.kt:15/40 current() accepts a different threadKey notification via surrogate hash collision"
            )
        }

        assertTrue(
            "Unicode surrogate boundary violations:\n" + violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 4) RTL bidi / Unicode FORMAT controls / line & paragraph separators
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 30_000L)
    fun fuzzRtlBidiAndLineSeparatorControls() {
        val rnd = Random(0x01D00 + 3)
        val bidiAtoms = listOf(
            "a", "汉", "喜欢", "去旅行", "清单", "提醒", "报告", " ",
            "\u202A", "\u202B", "\u202C", "\u202D", "\u202E",
            "\u2066", "\u2067", "\u2068", "\u2069",
            "\u200E", "\u200F", "\u061C", "\u200B", "\u200C", "\u200D",
            "\uFEFF", "\uDB40\uDC01", "\u2028", "\u2029", "🌙"
        )
        repeat(380) { i ->
            val raw = rnd.weirdText(bidiAtoms, 220)
            assertSplitShape(raw)
            assertSuggestionShape("喜欢" + raw)

            val title = raw.take(100)
            val valid = MaterialBatch.validTitle(title)
            if (valid) {
                assertFalse("validTitle accepted ISO/FORMAT: <${visible(title)}>", hasIsoOrFormat(title))
                assertTrue("validTitle accepted malformed UTF-16: <${visible(title)}>", wellFormedUtf16(title))
            }

            val checklist = LocalInitiative.checklist("去旅行" + raw.take(40) + "清单", rnd.nextBoolean(), sampleStrings)
            if (checklist != null) {
                assertEquals(TaskKind.CHECKLIST, checklist.kind)
                assertTrue(checklist.text.isNotBlank())
            }

            val topic = LetterPolicy.topic(raw)
            assertTrue("topic out of range: $topic", topic in -1..3)
            val sensitive = LetterPolicy.sensitive(raw)
            if (sensitive) assertEquals(-1, topic)
            LocalInitiative.smallTalk(raw)
            LocalInitiative.resolved(raw)
            LocalInitiative.soon(raw)

            val partner = PartnerReply.parse(
                "RESEARCH_WIKI\n" + raw.take(40) + "\n" + "目标描述" + raw.take(20) + "\n理由" + raw.take(20)
            )
            partner.offer?.let { offer ->
                assertTrue("offer must be valid", offer.valid)
                assertTrue("offer goal must not contain FORMAT", !hasIsoOrFormat(offer.goal))
                assertTrue("offer query must not contain FORMAT", !hasIsoOrFormat(offer.query.words))
            }
        }

        // ---- DEFECT EXPOSURE: bidi/line-separator sanitization gaps ----
        val violations = mutableListOf<String>()

        val splitBidi = LetterPolicy.split("IDEA\n\u202Egnp.exe")
        if (splitBidi.any { hasBidiFormat(it) }) {
            violations.add(
                "LetterPolicy.kt:211 LetterPolicy.split retains bidi/format controls: " +
                    splitBidi.joinToString(" | ") { "<${visible(it)}>" }
            )
        }
        val splitLineSep = LetterPolicy.split("IDEA\nrow\u2028break\u2029para")
        if (splitLineSep.any { hasUnicodeLineSeparator(it) }) {
            violations.add(
                "LetterPolicy.kt:211 LetterPolicy.split retains U+2028/U+2029 line separators: " +
                    splitLineSep.joinToString(" | ") { "<${visible(it)}>" }
            )
        }

        val suggestionBidi = LocalInitiative.suggestion("喜欢\u202Egnp.exe", sampleStrings)
        if (suggestionBidi.lines.any { hasBidiFormat(it) }) {
            violations.add(
                "LocalInitiative.kt:79-80 suggestion embeds RTL override U+202E: " +
                    suggestionBidi.lines.joinToString(" | ") { "<${visible(it)}>" }
            )
        }
        val suggestionLineSep = LocalInitiative.suggestion("喜欢\u2028hidden\u2029tail", sampleStrings)
        if (suggestionLineSep.lines.any { hasUnicodeLineSeparator(it) }) {
            violations.add(
                "LocalInitiative.kt:79-80 suggestion embeds U+2028/U+2029 line separators: " +
                    suggestionLineSep.lines.joinToString(" | ") { "<${visible(it)}>" }
            )
        }
        val suggestionCr = LocalInitiative.suggestion("喜欢\r注入", sampleStrings)
        if (suggestionCr.lines.any { "注入" in it || "\r" in it }) {
            violations.add(
                "LocalInitiative.kt:79 suggestion only replaces '\\n' with space, so '\\r' injects extra lines: " +
                    suggestionCr.lines.joinToString(" | ") { "<${visible(it)}>" }
            )
        }

        if (MaterialBatch.validTitle("报告\u2028exe.txt")) {
            violations.add("MaterialBatch.kt:81-83 validTitle accepts U+2028 line separator in single-line title")
        }
        if (MaterialBatch.validTitle("报告\u2029exe.txt")) {
            violations.add("MaterialBatch.kt:81-83 validTitle accepts U+2029 paragraph separator in single-line title")
        }
        if (LocalInitiative.checklist("去旅行\u2028清单", true, sampleStrings) != null) {
            violations.add("LocalInitiative.kt:57 checklist accepts U+2028 line separator between plan and 清单")
        }
        if (LocalInitiative.checklist("去旅行\u2029清单", true, sampleStrings) != null) {
            violations.add("LocalInitiative.kt:57 checklist accepts U+2029 paragraph separator between plan and 清单")
        }

        if (!LetterPolicy.sensitive("123\u200B4567")) {
            violations.add(
                "LetterPolicy.kt:125 sensitive() misses 7-digit secret split by zero-width U+200B: " +
                    "sensitive(\"123\\u200B4567\") == false"
            )
        }
        if (!LetterPolicy.sensitive("a".repeat(14) + "\u200B" + "b".repeat(14))) {
            violations.add(
                "LetterPolicy.kt:125 sensitive() misses 28-char token split by zero-width U+200B"
            )
        }
        val negativeBypass = LocalInitiative.suggestion("喜欢pass\u200Bword", sampleStrings)
        if (negativeBypass.lines.isNotEmpty()) {
            violations.add(
                "LocalInitiative.kt:21/65 negative() keyword check bypassed by U+200B in password; " +
                    "suggestion lines=<${visible(negativeBypass.lines.joinToString(" | "))}>"
            )
        }

        assertTrue(
            "RTL/bidi and line-separator boundary violations:\n" + violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 5) NUL / C0 / C1 / DEL control boundaries and control-bearing sanitizers
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 30_000L)
    fun fuzzNulControlBytesAndSanitizerBoundaries() {
        val rnd = Random(0x01D00 + 4)
        val controlAtoms = listOf(
            "a", "Z", "1", "汉", "喜欢", "明天", "清单", " ",
            "\u0000", "\u0001", "\u0007", "\u0008", "\u000B", "\u000C",
            "\u001B", "\u001F", "\u007F", "\u0080", "\u0085", "\u009F", "🌙"
        )
        repeat(420) { i ->
            val raw = rnd.weirdText(controlAtoms, 220)
            val sensitive = LetterPolicy.sensitive(raw)
            val topic = LetterPolicy.topic(raw)
            assertTrue("topic out of range: $topic", topic in -1..3)
            if (sensitive) assertEquals(-1, topic)
            assertSplitShape(raw)
            assertSuggestionShape("喜欢" + raw)

            val title = raw.take(100)
            if (MaterialBatch.validTitle(title)) {
                assertFalse("validTitle accepted ISO/FORMAT: <${visible(title)}>", hasIsoOrFormat(title))
                assertTrue("validTitle accepted malformed UTF-16: <${visible(title)}>", wellFormedUtf16(title))
            }

            val checklist = LocalInitiative.checklist("去旅行" + raw.take(40) + "清单", rnd.nextBoolean(), sampleStrings)
            if (checklist != null) {
                assertEquals(TaskKind.CHECKLIST, checklist.kind)
                assertTrue(checklist.text.isNotBlank())
            }

            val queued = LetterPolicy.queue(Mailbox(), "喜欢" + raw.take(180), "", NOW, liveAccess)
            if (queued.excerpt.isNotEmpty()) {
                assertTrue("queued excerpt > 220", queued.excerpt.length <= 220)
                val last = queued.excerpt.lastOrNull()
                assertFalse("queued excerpt ends with high surrogate", last != null && last.isHighSurrogate())
            }

            val partner = PartnerReply.parse(
                "RESEARCH_WIKI\nquery words\ngoal text\n" + raw.take(120)
            )
            partner.offer?.let { offer ->
                assertTrue("offer must be valid", offer.valid)
                assertTrue("offer lines <= 3", partner.lines.size <= 3)
                assertTrue("offer lines length <= 360", partner.lines.all { it.length <= 360 })
            }
        }

        // ---- DEFECT EXPOSURE: NUL/C0/C1/DEL and sanitizer gaps ----
        val violations = mutableListOf<String>()

        val splitControl = LetterPolicy.split("IDEA\nline\u0000break\u0085nel\u001B[31m\u007F")
        if (splitControl.any { hasIsoOrFormat(it) }) {
            violations.add(
                "LetterPolicy.kt:211 LetterPolicy.split retains NUL/C0/C1/ESC controls: " +
                    splitControl.joinToString(" | ") { "<${visible(it)}>" }
            )
        }

        val suggestionControl = LocalInitiative.suggestion("喜欢\u0000\u001B[31m\u0085\u007Fmsg", sampleStrings)
        if (suggestionControl.lines.any { hasIsoOrFormat(it) }) {
            violations.add(
                "LocalInitiative.kt:79-80 suggestion embeds NUL/ESC/C1 controls into lines: " +
                    suggestionControl.lines.joinToString(" | ") { "<${visible(it)}>" }
            )
        }

        val queuedToxic = LetterPolicy.queue(
            Mailbox(), "明天\u0000\u202Ex\uD800出门", "", NOW, liveAccess
        )
        val queuedExcerpt = queuedToxic.excerpt
        if (queuedExcerpt.isNotEmpty() && (hasIsoOrFormat(queuedExcerpt) || !wellFormedUtf16(queuedExcerpt))) {
            violations.add(
                "LetterPolicy.kt:181 queue() excerpt retains controls/bidi/unpaired surrogate: " +
                    "<${visible(queuedExcerpt)}>"
            )
        }

        val partnerToxic = PartnerReply.parse(
            "RESEARCH_WIKI\nquery words\ngoal text\nreason\u0000\u202E"
        )
        if (partnerToxic.offer != null && partnerToxic.lines.any { hasIsoOrFormat(it) }) {
            violations.add(
                "Research/PartnerReply via LetterPolicy.kt:211 offer reason retains NUL/U+202E: " +
                    partnerToxic.lines.joinToString(" | ") { "<${visible(it)}>" }
            )
        }

        val targetControl = LetterTarget.api(BrainConfig("https://example.com", "model\u0000\u202E\n伪造"))
        if (targetControl != null && hasIsoOrFormat(targetControl.label)) {
            violations.add(
                "LetterPolicy.kt:65 LetterTarget.api label copies unvalidated model with NUL/bidi/newline: " +
                    "<${visible(targetControl.label)}>"
            )
        }

        assertTrue(
            "NUL/control boundary violations:\n" + violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 6) MaterialBatch / LetterDispatch / MeetingSource structural fuzz under toxic inputs
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 30_000L)
    fun fuzzMaterialDispatchAndMeetingSourceBoundaries() {
        val rnd = Random(0x01D00 + 5)
        val slot = LetterPolicy.daytime(NOW)
        val access = LetterAccess(
            since = 1L, destination = "", cloudSince = 0L, notify = false,
            limit = 3, uncapped = false, reflectSince = 0L, independentChat = false
        )
        val toxicTitles = listOf(
            "", " ", "标题", "标题😀", "a".repeat(100), "a".repeat(101),
            "\u0000标题", "报告\u202Eexe.txt", "报告\u2028hidden", "\uD800bad"
        )
        val toxicLines = listOf(
            "ok", "两条消息", "a".repeat(360), "a".repeat(361),
            "\u0000nul", "\u202Ebidi", "\uD800lone", "\uDC00low",
            "row\u2028break", "line\u0085nel"
        )

        var draftCount = 0
        repeat(340) { iter ->
            // ---- MaterialBatch ----
            val fileCount = rnd.nextInt(1, MaterialBatch.MAX_FILES + 1)
            val docs: List<ProjectDocument?> = List(fileCount) { idx ->
                when (rnd.nextInt(6)) {
                    0 -> null
                    1 -> makeDoc("文档$idx 内容 第一段\n\n第二段 ${rnd.nextInt(1000)}")
                    2 -> makeDoc("a".repeat(4100 + rnd.nextInt(0, 120)))
                    3 -> makeDoc("短文档$idx 😀 内容")
                    4 -> makeDoc("格式\u202E测试$idx 内容\u2028第二行")
                    else -> makeDoc("文档$idx ${"重复".repeat(rnd.nextInt(1, 30))}")
                }
            }
            val evidenceCount = rnd.nextInt(0, 4)
            val originalEvidence = List(evidenceCount) { i ->
                Evidence("原始$i", "原始摘录$i-" + "x".repeat(rnd.nextInt(0, 50)))
            }
            val context = MaterialContext(
                goal = "目标$iter",
                evidence = originalEvidence,
                recipient = null,
                project = null,
                version = null,
                lookupSites = rnd.nextInt(0, 3)
            )
            val batch = MaterialBatch(context, docs)
            val initial = batch.initial { "候选$it" }
            assertEquals(fileCount, initial.size)
            for ((index, choice) in initial.withIndex()) {
                assertEquals(docs[index] != null, choice.included)
                if (docs[index]?.sections?.size == 1) assertNotNull(choice.range) else assertNull(choice.range)
            }
            val choices = List(if (rnd.nextInt(6) == 0) fileCount + 1 else fileCount) { index ->
                val base = initial.getOrNull(index) ?: MaterialChoice("x", null, true)
                val range = when (rnd.nextInt(6)) {
                    0 -> base.range
                    1 -> null
                    2 -> MaterialRange(rnd.nextInt(-2, 3), rnd.nextInt(-5, 10), rnd.nextInt(-5, 10))
                    3 -> MaterialRange(0, 0, 0)
                    4 -> MaterialRange(Int.MIN_VALUE, Int.MAX_VALUE, Int.MIN_VALUE)
                    else -> MaterialRange(0, 1, 0)
                }
                val title = if (rnd.nextInt(3) == 0) toxicTitles[rnd.nextInt(toxicTitles.size)] else base.title
                val included = if (rnd.nextInt(5) == 0) !base.included else base.included
                MaterialChoice(title, range, included)
            }
            val current = if (rnd.nextInt(7) == 0) context.copy(goal = context.goal + "!") else context

            val issue = batch.issue(choices, current)
            if (choices.size != fileCount || current != context) {
                assertEquals(BatchIssue.CHANGED, issue)
            } else if (choices.none { it.included }) {
                assertEquals(BatchIssue.EMPTY, issue)
            }
            val confirmed = batch.confirm(choices, current)
            if (issue == null) {
                assertNotNull("confirm must succeed when issue is null", confirmed)
                val added = confirmed!!.drop(originalEvidence.size)
                assertTrue(added.all { it.title.isNotBlank() && it.excerpt.isNotBlank() })
                assertEquals(BatchIssue.CHANGED, batch.issue(choices, current))
                batch.close()
                assertNull(batch.confirm(choices, current))
            } else {
                assertNull(confirmed)
                batch.close()
            }
            assertNull(batch.excerpt(0, MaterialChoice("t", MaterialRange(0, 0, 0), true)))

            // ---- LetterDispatch.reconcile + PendingLetters ----
            val pendingId = "p-$iter-${rnd.nextInt(1000)}"
            val line = toxicLines[rnd.nextInt(toxicLines.size)]
            val pending = PendingLetters(
                id = pendingId,
                due = slot + 1000L,
                started = slot - 1000L,
                remaining = listOf(line),
                proactive = rnd.nextBoolean(),
                grant = access.copy(),
                sources = emptyList(),
                expiresAt = slot + 30 * 60_000L
            )
            val box = Mailbox(
                messages = listOf(Letter("hi", slot, dispatch = pendingId)),
                paused = false,
                pending = pending
            )
            val delivery = FakeDelivery()
            val dispatch = LetterDispatch(
                delivery, { slot }, { access }, { "" }, { true }, { emptyList<MemoryLink>() }
            )
            val outcome = runCatching { dispatch.reconcile(Mailbox(), box) }
            assertTrue("LetterDispatch.reconcile threw: ${outcome.exceptionOrNull()}", outcome.isSuccess)
            val result = outcome.getOrThrow()
            assertEquals("reconcile must only touch pending", box.copy(pending = result.pending), result)
            result.pending?.let { surviving ->
                assertTrue(
                    "surviving pending must be valid for line=<${visible(line)}>",
                    surviving.valid(box, slot, access) { true }
                )
            }
            assertEquals("reconcile must be idempotent", result, dispatch.reconcile(result, result))
            delivery.parts.clear()
            dispatch.saved(box.copy(pending = result.pending.takeIf { it != pending }), result)
            assertTrue("delivery part calls bounded", delivery.parts.size <= 1)

            // ---- MeetingSource.drafts / current ----
            val count = rnd.nextInt(0, 4)
            val items = List(count) { idx ->
                val title = when (rnd.nextInt(5)) {
                    0 -> "周会"
                    1 -> "会议通知"
                    2 -> "周会\u0000"
                    3 -> "\u202E周会"
                    else -> "Meeting"
                }
                val body = when (rnd.nextInt(6)) {
                    0 -> "明天 10:30 开会"
                    1 -> "明天 14:00 项目评审"
                    2 -> "2030-06-15 14:30 会议"
                    3 -> "明天 10:30 开会\u0000"
                    4 -> "明天 10:30 开会\u202E"
                    else -> "明天 10:30 开会 " + "a".repeat(rnd.nextInt(0, 80))
                }
                InfoItem(
                    id = "id-$iter-$idx-${rnd.nextInt(100)}",
                    kind = InfoSourceKind.NOTIFICATION,
                    sourcePkg = listOf("com.google.android.gm", "com.microsoft.office.outlook", "com.random")[rnd.nextInt(3)],
                    sourceLabel = "Demo",
                    title = title,
                    body = body,
                    timestamp = NOW + rnd.nextLong(-1000L, 1000L),
                    handled = rnd.nextInt(5) == 0,
                    threadKey = listOf("", "thread", "t1", "\uD800", "?")[rnd.nextInt(5)]
                )
            }
            val allowed = if (rnd.nextInt(8) == 0) InboxAccess() else InboxAccess(notifications = true)
            val draftsOutcome = runCatching { MeetingSource.drafts(items, allowed, NOW) }
            assertTrue("MeetingSource.drafts threw: ${draftsOutcome.exceptionOrNull()}", draftsOutcome.isSuccess)
            val drafts = draftsOutcome.getOrThrow()
            if (drafts.isNotEmpty()) draftCount++
            for (step in drafts) {
                assertEquals(NimTool.CALENDAR, step.tool)
                assertTrue(step.text.isNotBlank())
                assertNotNull(step.start)
                assertNotNull(step.mailVersion)
                assertEquals(44, step.mailVersion!!.length)
                assertTrue(
                    "current() must recognize its own generated draft",
                    MeetingSource.current(step, items, allowed, NOW)
                )
                assertFalse(MeetingSource.current(step.copy(start = (step.start ?: 0L) + 1L), items, allowed, NOW))
            }
            val repeated = MeetingSource.drafts(items, allowed, NOW)
            assertEquals("drafts must be deterministic", drafts.map { it.mailVersion to it.start }, repeated.map { it.mailVersion to it.start })
        }

        assertTrue("expected some valid meeting drafts in fuzz, got $draftCount", draftCount > 0)

        // Duplicate-timestamp tie now deterministically picks one draft.
        val dupA = meetingItem(id = "dup-a")
        val dupB = meetingItem(id = "dup-b")
        assertEquals(1, MeetingSource.drafts(listOf(dupA), InboxAccess(notifications = true), NOW).size)
        assertEquals(1, MeetingSource.drafts(listOf(dupA, dupB), InboxAccess(notifications = true), NOW).size)
        // Controls / RTL override in title or body must be rejected by upstream MailIntake.blocked.
        assertTrue(
            MeetingSource.drafts(listOf(meetingItem(title = "周会\u202E")), InboxAccess(notifications = true), NOW).isEmpty()
        )
        assertTrue(
            MeetingSource.drafts(listOf(meetingItem(body = "明天 10:30 开会\u0000")), InboxAccess(notifications = true), NOW).isEmpty()
        )
        timed("MeetingSource huge repeated payload probe", 5000L) {
            val huge = meetingItem(body = "明天 10:30 开会 " + "a".repeat(20_000))
            MeetingSource.drafts(listOf(huge), InboxAccess(notifications = true), NOW)
        }
    }
}
