// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.NotificationFilterConfig
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.digest.LocalDigestComposer
import io.sunaro.app.core.digest.MessageBrief
import io.sunaro.app.core.digest.NotificationFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * C2Early_T29_CoreDigest_2_ReDoS_ fuzz suite:
 *  - InfoModels.kt
 *  - InfoPriority.kt
 *  - LocalDigestComposer.kt
 *  - MessageBrief.kt
 *  - NotificationFilter.kt
 *
 * Specialty: regex backtracking (ReDoS), long repeated strings, Unicode surrogate pairs,
 * RTL bidi controls, NUL/control byte boundaries.
 * Pure JVM; no android.* framework types are instantiated.
 */
class Fuzz_C2Early_T29_CoreDigest_2_ReDoS__Test {

    private companion object {
        const val SEED_BASE = 0x01D00

        val BIDI_CONTROLS = setOf(
            '\u202A', '\u202B', '\u202C', '\u202D', '\u202E',
            '\u2066', '\u2067', '\u2068', '\u2069',
            '\u200E', '\u200F', '\u061C'
        )

        val C0_C1_CONTROLS = listOf(
            "\u0000", "\u0001", "\u0007", "\u0008", "\u000B", "\u000C",
            "\u001B", "\u001F", "\u007F", "\u0080", "\u0085", "\u009F"
        )

        val ASCII_WS = setOf(' ', '\t', '\n', '\r', '\u000B', '\u000C')

        val SURROGATE_PAIRS = listOf(
            "😀" to "😁",   // U+1F600 / U+1F601 share high surrogate D83D
            "🤀" to "🤁",   // U+1F900 / U+1F901 share high surrogate D83E
            "𠀀" to "𠀁"    // U+20000 / U+20001 share high surrogate D840
        )
    }

    private fun esc(s: String): String {
        val sb = StringBuilder()
        val limit = minOf(s.length, 160)
        for (i in 0 until limit) {
            val c = s[i]
            when {
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c.code < 0x20 || c.code == 0x7F ->
                    sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                c.isHighSurrogate() || c.isLowSurrogate() ->
                    sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> sb.append(c)
            }
        }
        if (s.length > limit) sb.append("...<len=").append(s.length).append('>')
        return sb.toString()
    }

    private fun hasUnpairedSurrogate(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogate()) {
                if (i + 1 >= s.length || !s[i + 1].isLowSurrogate()) return true
                i += 2
            } else if (c.isLowSurrogate()) {
                return true
            } else {
                i++
            }
        }
        return false
    }

    private fun notification(
        id: String,
        title: String,
        body: String,
        timestamp: Long = 1_000L,
        pkg: String = "com.example.app",
        label: String = "示例"
    ) = InfoItem(
        id = id,
        kind = InfoSourceKind.NOTIFICATION,
        sourcePkg = pkg,
        sourceLabel = label,
        title = title,
        body = body,
        timestamp = timestamp
    )

    // ---------------------------------------------------------------------
    // 1. COUNT_SUFFIX_REGEX ReDoS / quadratic backtracking
    // ---------------------------------------------------------------------
    @Test
    fun fuzzCountSuffixRegex_redosAndBacktrackingBounds() {
        val rand = Random(SEED_BASE + 1)
        val suffixes = listOf(
            "(1条新消息)", " (3条新消息)", "（12+条以上新消息）",
            "( 9 条新消息 )", "（１条新消息）", " (9条以上新消息)"
        )
        val prefixes = listOf("标题", "群聊", "A", "😀", "\u202Efoo", "x\u0000y")

        repeat(360) { iter ->
            val title = when (iter % 7) {
                0 -> " ".repeat(rand.nextInt(0, 40)) + "（"
                1 -> "（" + " ".repeat(rand.nextInt(0, 40)) + "x"
                2 -> buildString {
                    repeat(rand.nextInt(0, 6)) { append("（ ") }
                    append("x")
                }
                3 -> prefixes[rand.nextInt(prefixes.size)] +
                    suffixes[rand.nextInt(suffixes.size)].repeat(rand.nextInt(1, 6))
                4 -> prefixes[rand.nextInt(prefixes.size)] +
                    " ".repeat(rand.nextInt(0, 6)) + "（０条新消息）"
                5 -> prefixes[rand.nextInt(prefixes.size)] + "\u0000" +
                    suffixes[rand.nextInt(suffixes.size)]
                else -> prefixes[rand.nextInt(prefixes.size)] +
                    suffixes[rand.nextInt(suffixes.size)]
            }
            val item = notification("id-$iter", title, "body", timestamp = iter.toLong())
            val d1 = item.displayTitle()
            val d2 = item.displayTitle()
            assertEquals("displayTitle deterministic iter=$iter title=${esc(title)}", d1, d2)
            assertTrue(
                "displayTitle grew iter=$iter title=${esc(title)} out=${esc(d1)}",
                d1.length <= title.length
            )
            val d3 = item.copy(title = d1, threadKey = "").displayTitle()
            assertEquals("displayTitle idempotent iter=$iter title=${esc(title)}", d1, d3)
            val key = item.normalizedThreadKey()
            assertEquals("normalizedThreadKey deterministic iter=$iter", key, item.normalizedThreadKey())

            if (iter % 7 == 6) {
                val p = prefixes[iter % prefixes.size]
                val exact = p + suffixes[iter % suffixes.size]
                assertEquals(
                    "ASCII suffix must be stripped iter=$iter title=${esc(exact)}",
                    p,
                    notification("exact-$iter", exact, "").displayTitle()
                )
            }
        }

        // Warm up the JVM regex/jit path before timing.
        repeat(3) {
            notification("warm", "（  ", "b").displayTitle()
        }

        // Quadratic backtracking: '（' followed by many spaces, no digits.
        val badParen = "（" + " ".repeat(14_000) + "x"
        val t0 = System.nanoTime()
        val outParen = notification("dos-paren", badParen, "b").displayTitle()
        val parenMs = (System.nanoTime() - t0) / 1_000_000.0
        assertTrue(
            "COUNT_SUFFIX_REGEX quadratic backtracking (InfoModels.kt:36,41): " +
                "len=${badParen.length} took=${"%.1f".format(parenMs)}ms " +
                "outLen=${outParen.length}; expected O(n) < 300ms",
            parenMs < 300.0
        )

        // Quadratic backtracking: long leading whitespace before '（' with no match.
        val badLeading = " ".repeat(12_000) + "（"
        val t1 = System.nanoTime()
        val outLeading = notification("dos-leading", badLeading, "b").displayTitle()
        val leadingMs = (System.nanoTime() - t1) / 1_000_000.0
        assertTrue(
            "COUNT_SUFFIX_REGEX leading-whitespace backtracking (InfoModels.kt:36,41): " +
                "len=${badLeading.length} took=${"%.1f".format(leadingMs)}ms " +
                "outLen=${outLeading.length}; expected O(n) < 300ms",
            leadingMs < 300.0
        )
    }

    // ---------------------------------------------------------------------
    // 2. Repeated count-suffix while-loop quadratic complexity
    // ---------------------------------------------------------------------
    @Test
    fun fuzzRepeatedSuffixLoop_linearComplexity() {
        val rand = Random(SEED_BASE + 2)
        val suffixes = listOf(
            "(1条新消息)", " (3条新消息)", "（12+条以上新消息）",
            "( 9 条新消息 )", "（９条新消息）"
        )
        val prefixes = listOf("标题", "群聊", "A", "😀", "\u202Eabc", "x\u0000y")

        repeat(330) { iter ->
            val prefix = prefixes[rand.nextInt(prefixes.size)]
            val repeats = rand.nextInt(1, 24)
            val built = buildString {
                repeat(repeats) { append(suffixes[rand.nextInt(suffixes.size)]) }
            }
            val title = prefix + built
            val item = notification("rep-$iter", title, "body", timestamp = iter.toLong())
            val once = item.displayTitle()
            assertEquals("repeated suffix deterministic iter=$iter", once, item.displayTitle())
            assertEquals("repeated suffix not fully stripped iter=$iter title=${esc(title)}", prefix, once)
            assertEquals(
                "repeated suffix must be idempotent iter=$iter",
                once,
                item.copy(title = once, threadKey = "").displayTitle()
            )
            val key1 = item.normalizedThreadKey()
            val key2 = item.copy(title = once, threadKey = "").normalizedThreadKey()
            assertEquals("normalized key stable after suffix strip iter=$iter", key1, key2)
        }

        repeat(3) {
            notification("warm", "T(1条新消息)", "b").displayTitle()
        }
        val big = "T" + "(1条新消息)".repeat(3_000)
        val t0 = System.nanoTime()
        val out = notification("dos-repeat", big, "b").displayTitle()
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        assertEquals("3000 repeated suffixes should collapse to prefix", "T", out)
        assertTrue(
            "stripCountSuffixes while-loop is quadratic (InfoModels.kt:38-45): " +
                "len=${big.length} repeats=3000 took=${"%.1f".format(elapsedMs)}ms; expected O(n) < 300ms",
            elapsedMs < 300.0
        )
    }

    // ---------------------------------------------------------------------
    // 3. Unicode surrogate pairs at truncation / burst-signature boundaries
    // ---------------------------------------------------------------------
    @Test
    fun fuzzSurrogatePairs_truncationBoundaries() {
        val rand = Random(SEED_BASE + 3)
        val validAtoms = listOf(
            "a", "Z", "中", "文", "😀", "😁", "👨‍👩‍👧‍👦", "🤀", "𠀀",
            "。", "，", " ", "请回复确认", "今天", "好的", "谢谢", "\u202E"
        )
        val loneAtoms = listOf("\uD83D", "\uDE00", "a\uD83D", "\uDE00b", "\uD800", "\uDC00")

        var collisions = 0
        val samples = mutableListOf<String>()
        var digestChecks = 0

        repeat(400) { iter ->
            // Valid surrogate-pair generation near the 140-char summary preview boundary.
            val body = buildString {
                append("a".repeat(rand.nextInt(120, 155)))
                append(validAtoms[rand.nextInt(validAtoms.size)])
                repeat(rand.nextInt(4, 30)) {
                    append(validAtoms[rand.nextInt(validAtoms.size)])
                }
            }
            val summary = MessageBrief.summarize(body)
            for (p in summary.points) {
                assertFalse(
                    "MessageBrief preview split surrogate pair iter=$iter text=${esc(p.text)}",
                    hasUnpairedSurrogate(p.text)
                )
            }

            val title = buildString {
                repeat(rand.nextInt(1, 20)) { append(validAtoms[rand.nextInt(validAtoms.size)]) }
            }.ifBlank { "标题" }
            val digest = LocalDigestComposer.compose(
                listOf(
                    notification("sur-$iter", title, body),
                    InfoItem(
                        id = "tr-$iter",
                        kind = InfoSourceKind.TRANSCRIPT,
                        sourcePkg = "com.example.rec",
                        sourceLabel = "录音",
                        title = title,
                        body = body,
                        timestamp = iter.toLong()
                    )
                )
            )
            for (out in digest.bullets + digest.headline) {
                assertFalse(
                    "LocalDigestComposer output split surrogate pair iter=$iter out=${esc(out)}",
                    hasUnpairedSurrogate(out)
                )
            }
            digestChecks++

            val pkg = "com." + buildString {
                repeat(rand.nextInt(1, 8)) { append(validAtoms[rand.nextInt(validAtoms.size)]) }
            } + "app"
            val label = NotificationFilter.resolveReadableAppLabel(pkg, null, null)
            assertNotNull(label)
            assertFalse(
                "resolveReadableAppLabel split surrogate pair iter=$iter pkg=${esc(pkg)} label=${esc(label)}",
                hasUnpairedSurrogate(label)
            )

            // Lone-surrogate inputs must not crash any public entry point.
            if (iter % 5 == 0) {
                val lone = "a".repeat(rand.nextInt(0, 160)) +
                    loneAtoms[rand.nextInt(loneAtoms.size)] +
                    loneAtoms[rand.nextInt(loneAtoms.size)]
                val loneResult = MessageBrief.summarize(lone)
                assertTrue("lone-surrogate points out of range", loneResult.points.size in 0..6)
                val loneDigest = LocalDigestComposer.compose(
                    listOf(notification("lone-$iter", lone, lone))
                )
                assertEquals("LOCAL", loneDigest.mode)
                assertTrue("lone-surrogate digest empty", loneDigest.bullets.isNotEmpty())
            }

            // Burst signature bug: 47 ASCII chars + two different astral chars sharing
            // the same high surrogate. body.trim().take(48) cuts between high/low surrogate,
            // making both signatures identical -> distinct notification silently dropped.
            val prefix = buildString {
                repeat(47) { append(('a' + ((iter + it) % 26))) }
            }
            val pair = SURROGATE_PAIRS[iter % SURROGATE_PAIRS.size]
            val bodyA = prefix + pair.first + "A"
            val bodyB = prefix + pair.second + "B"
            val filter = NotificationFilter {
                NotificationFilterConfig(blockOtpCodes = false, collapseBurstWindowSec = 15)
            }
            val pkgName = "com.burst.$iter"
            val first = filter.shouldAccept(pkgName, "标题", bodyA, 1_000L)
            val second = filter.shouldAccept(pkgName, "标题", bodyB, 2_000L)
            assertTrue("first burst notification must pass iter=$iter", first)
            if (!second) {
                collisions++
                if (samples.size < 3) {
                    samples.add(
                        "iter=$iter bodyA=${esc(bodyA)} bodyB=${esc(bodyB)} acceptedSecond=false"
                    )
                }
            }
        }

        assertEquals("all 400 surrogate fuzz rounds executed", 400, digestChecks)
        assertTrue(
            "Unicode surrogate-pair burst signature collision x$collisions " +
                "(NotificationFilter.kt:45 body.trim().take(48) splits pair): samples=$samples",
            collisions == 0
        )
    }

    // ---------------------------------------------------------------------
    // 4. RTL bidi controls and NUL/C0/C1 boundaries in label sanitation
    // ---------------------------------------------------------------------
    @Test
    fun fuzzBidiAndControlBoundaries_sanitizedLabels() {
        val rand = Random(SEED_BASE + 4)
        val bidiList = BIDI_CONTROLS.toList()
        val safeAtoms = listOf("abc", "应用", "😀", "x", "Z", "   ", "com", "dev")

        var fallbackBidiLeaks = 0
        var fallbackIsoLeaks = 0
        var pmLeaks = 0
        var substLeaks = 0
        val samples = mutableListOf<String>()

        val filter = NotificationFilter {
            NotificationFilterConfig(blockOtpCodes = true, collapseBurstWindowSec = 0)
        }

        repeat(420) { iter ->
            // Fallback package-derived label path.
            val bidi = bidiList[iter % bidiList.size]
            val pkg = "com.evil$bidi" + safeAtoms[rand.nextInt(safeAtoms.size)] +
                C0_C1_CONTROLS[rand.nextInt(C0_C1_CONTROLS.size)] + "x"
            val resolved = NotificationFilter.resolveReadableAppLabel(pkg, null, null)
            assertNotNull(resolved)
            assertTrue("resolved fallback label grew pkg iter=$iter", resolved.length <= pkg.length)
            if (resolved.any { it in BIDI_CONTROLS }) {
                fallbackBidiLeaks++
                if (samples.size < 4) {
                    samples.add("fallback iter=$iter pkg=${esc(pkg)} resolved=${esc(resolved)}")
                }
            }
            if (resolved.any { it.isISOControl() }) {
                fallbackIsoLeaks++
                if (samples.size < 4) {
                    samples.add("fallbackIso iter=$iter pkg=${esc(pkg)} resolved=${esc(resolved)}")
                }
            }

            // PackageManager / substitution label paths.
            val pkgShort = "com.pkg$iter"
            val controlA = C0_C1_CONTROLS[rand.nextInt(C0_C1_CONTROLS.size)]
            val controlB = C0_C1_CONTROLS[rand.nextInt(C0_C1_CONTROLS.size)]
            val rawPm = " $controlA$bidi" + "应用" + controlB + " "
            val resolvedPm = NotificationFilter.resolveReadableAppLabel(pkgShort, rawPm, null)
            if (resolvedPm.any { it.isISOControl() || it in BIDI_CONTROLS }) {
                pmLeaks++
                if (samples.size < 4) {
                    samples.add("pm iter=$iter rawPm=${esc(rawPm)} resolved=${esc(resolvedPm)}")
                }
            }

            val rawSubst = controlA + bidi + "sub" + controlB
            val resolvedSubst = NotificationFilter.resolveReadableAppLabel(pkgShort, null, rawSubst)
            if (resolvedSubst.any { it.isISOControl() || it in BIDI_CONTROLS }) {
                substLeaks++
                if (samples.size < 4) {
                    samples.add("subst iter=$iter rawSubst=${esc(rawSubst)} resolved=${esc(resolvedSubst)}")
                }
            }

            // Smoke other digest APIs with bidi/control/surrogate mix.
            val text = buildString {
                repeat(rand.nextInt(2, 14)) {
                    when (rand.nextInt(6)) {
                        0 -> append(bidiList[rand.nextInt(bidiList.size)])
                        1 -> append(C0_C1_CONTROLS[rand.nextInt(C0_C1_CONTROLS.size)])
                        2 -> append("😀")
                        3 -> append("总结消息")
                        4 -> append("请回复确认")
                        else -> append(safeAtoms[rand.nextInt(safeAtoms.size)])
                    }
                }
            }
            val summary = MessageBrief.summarize(text)
            assertTrue("summary points out of range iter=$iter", summary.points.size in 0..6)
            val homeInput = listOf("总结消息：", "整理消息：", "abc：", "")[iter % 4] + text
            val routed = MessageBrief.fromHome(homeInput)
            if (routed != null) {
                assertTrue(
                    "fromHome payload longer than input iter=$iter",
                    routed.length <= homeInput.length
                )
            }
            val item = notification("rtl-$iter", "标题" + text.take(20), "正文" + text)
            val digest = LocalDigestComposer.compose(listOf(item))
            assertEquals("LOCAL", digest.mode)
            assertEquals(1, digest.itemCount)
            assertTrue("digest bullets empty iter=$iter", digest.bullets.isNotEmpty())

            val accepted = filter.shouldAccept("com.rtl.$iter", item.title, item.body, 1_000L)
            assertTrue(
                "includes/shouldAccept mismatch iter=$iter",
                accepted == filter.includes(item)
            )
        }

        val problems = mutableListOf<String>()
        if (fallbackBidiLeaks > 0 || fallbackIsoLeaks > 0) {
            problems.add(
                "fallbackLabelLeaks bidi=$fallbackBidiLeaks isoControl=$fallbackIsoLeaks (NotificationFilter.kt:112-134)"
            )
        }
        if (pmLeaks > 0) {
            problems.add("pmLabelSanitizationBypass x$pmLeaks (NotificationFilter.kt:103-104)")
        }
        if (substLeaks > 0) {
            problems.add("substNameSanitizationBypass x$substLeaks (NotificationFilter.kt:106-107)")
        }
        assertTrue(
            "RTL/control label boundary violations:\n" + problems.joinToString("\n") +
                "\nsamples=$samples",
            problems.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 5. NotificationFilter / MessageBrief long-input regex performance
    // ---------------------------------------------------------------------
    @Test
    fun fuzzOtpAndBriefRegex_longRepeatedInputs() {
        val rand = Random(SEED_BASE + 5)
        val tokens = listOf(
            "1", "０", "١", "9 ", "123-", "sign", "in", "api_", "key", "one-",
            "time", "password", "验证码", "otp", "请", "嗯", "。", " ", "-", "."
        )
        val extraAtoms = listOf(
            "\u0000", "\u0001", "\u001B", "\u007F", "\u0080", "\u202E",
            "\u3000", "😀", "\uD83D", "\uDE00"
        )
        val filter = NotificationFilter {
            NotificationFilterConfig(blockOtpCodes = true, collapseBurstWindowSec = 0)
        }
        val mutedFilter = NotificationFilter {
            NotificationFilterConfig(
                blockOtpCodes = false,
                collapseBurstWindowSec = 0,
                mutedPackages = setOf("com.muted")
            )
        }

        repeat(350) { iter ->
            val sb = StringBuilder()
            val target = rand.nextInt(1, 700)
            while (sb.length < target) {
                if (rand.nextInt(6) == 0) {
                    sb.append(extraAtoms[rand.nextInt(extraAtoms.size)])
                } else {
                    sb.append(tokens[rand.nextInt(tokens.size)])
                }
            }
            val s = if (sb.length > target) sb.substring(0, target) else sb.toString()
            val cut = rand.nextInt(0, s.length + 1)
            val title = s.substring(0, cut)
            val body = s.substring(cut)
            val ts = 1_000L + iter
            val item = notification("otp-$iter", title, body, timestamp = ts, pkg = "com.example.$iter")
            val accepted = filter.shouldAccept(item.sourcePkg, item.title, item.body, item.timestamp)
            assertEquals("includes/shouldAccept mismatch iter=$iter", filter.includes(item), accepted)
            assertFalse(
                "muted package must be rejected iter=$iter",
                mutedFilter.shouldAccept("com.muted", title, body, ts)
            )
            assertTrue(
                "non-notification must always be included iter=$iter",
                mutedFilter.includes(
                    InfoItem("call-$iter", InfoSourceKind.CALL_LOG, "com.muted", "l", title, body, ts)
                )
            )

            val sumInput = if (s.length > MessageBrief.INPUT_LIMIT) s.substring(0, MessageBrief.INPUT_LIMIT) else s
            val summary = MessageBrief.summarize(sumInput)
            assertTrue("points out of range iter=$iter", summary.points.size in 0..6)
            assertEquals(
                "summary inputLines mismatch iter=$iter",
                sumInput.lineSequence().filterNot(String::isBlank).count(),
                summary.inputLines
            )

            val homeInput = if (iter % 2 == 0) "总结消息：$s" else s
            val routed = MessageBrief.fromHome(homeInput)
            if (routed != null) {
                assertTrue(
                    "fromHome payload longer than input iter=$iter",
                    routed.length <= homeInput.length
                )
            }

            val digest = LocalDigestComposer.compose(
                listOf(
                    notification(
                        "compose-$iter",
                        if (title.isBlank()) "T" else title,
                        body
                    )
                )
            )
            assertEquals("LOCAL", digest.mode)
            assertEquals(1, digest.itemCount)
            assertTrue("compose bullets size=${digest.bullets.size} iter=$iter", digest.bullets.size in 1..3)
        }

        // Targeted long repeated-string probes across every regex-heavy API.
        val t0 = System.nanoTime()
        val longDigits = "1".repeat(60_000) + " 验证码 123456"
        val otpAccepted = filter.shouldAccept("com.long.1", "", longDigits, 2_000L)
        assertFalse("long OTP notification must be blocked", otpAccepted)
        filter.shouldAccept(
            "com.long.2",
            "a".repeat(30_000),
            "api-".repeat(10_000) + "key",
            2_000L
        )
        val s1 = MessageBrief.summarize("a".repeat(24_000))
        val s2 = MessageBrief.summarize("嗯".repeat(24_000))
        val s3 = MessageBrief.summarize("1-".repeat(12_000))
        val s4 = MessageBrief.summarize("请".repeat(12_000))
        val s5 = MessageBrief.summarize("sign".repeat(6_000))
        val d1 = LocalDigestComposer.compose(
            listOf(notification("big", "标题", "x".repeat(800)))
        )
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        assertTrue("s1 points out of range", s1.points.size in 0..6)
        assertTrue("s2 points out of range", s2.points.size in 0..6)
        assertTrue("s3 points out of range", s3.points.size in 0..6)
        assertTrue("s4 points out of range", s4.points.size in 0..6)
        assertTrue("s5 points out of range", s5.points.size in 0..6)
        assertTrue("d1 bullets empty", d1.bullets.isNotEmpty())
        assertTrue(
            "Long repeated-string regex probes took ${"%.1f".format(elapsedMs)}ms; expected bounded work",
            elapsedMs < 2_500.0
        )
    }

    // ---------------------------------------------------------------------
    // 6. Unicode whitespace / control boundaries in count-suffix stripping
    // ---------------------------------------------------------------------
    @Test
    fun fuzzSuffixUnicodeWhitespaceAndControlBounds() {
        val rand = Random(SEED_BASE + 6)
        val unicodeSpaces = listOf(
            "\u3000", "\u00A0", "\u2000", "\u2001", "\u2002", "\u2003",
            "\u2009", "\u202F", "\u205F"
        )
        val asciiSpaces = listOf(" ", "\t", "\n", "\r", "\u000B", "\u000C")
        val prefixes = listOf("标题", "群聊", "张三", "A", "😀", "\u202Efoo", "x\u0000y")
        val suffixShapes = listOf(
            { ws: String -> "（3${ws}条新消息）" },
            { ws: String -> "（${ws}3条新消息）" },
            { ws: String -> "( 3 条新消息 )" + ws }
        )

        var unicodeWsFailures = 0
        var controlCrashFree = 0
        val samples = mutableListOf<String>()

        repeat(340) { iter ->
            val p = prefixes[iter % prefixes.size]
            val shape = suffixShapes[iter % suffixShapes.size]
            val useUnicode = rand.nextBoolean()
            val ws = if (useUnicode) {
                unicodeSpaces[rand.nextInt(unicodeSpaces.size)]
            } else {
                asciiSpaces[rand.nextInt(asciiSpaces.size)]
            }
            val suffix = shape(ws)
            val title = p + suffix
            val item = notification("ws-$iter", title, "body", timestamp = iter.toLong())
            val d = item.displayTitle()
            assertEquals("displayTitle deterministic iter=$iter", d, item.displayTitle())
            assertTrue("displayTitle grew iter=$iter", d.length <= title.length)

            val wsIsAsciiWhitespace = ws.length == 1 && ws[0] in ASCII_WS
            if (!wsIsAsciiWhitespace) {
                // Unicode whitespace inside/around the localized count suffix should
                // be tolerated just like ASCII \s; otherwise suffix leaks into title.
                if (d != p) {
                    unicodeWsFailures++
                    if (samples.size < 4) {
                        samples.add(
                            "iter=$iter ws=U+${ws[0].code.toString(16).padStart(4, '0')} " +
                                "title=${esc(title)} out=${esc(d)} expected=${esc(p)}"
                        )
                    }
                }
            } else {
                assertEquals(
                    "ASCII whitespace suffix must be stripped iter=$iter title=${esc(title)}",
                    p,
                    d
                )
            }

            // NUL/C0/RTL embedded around suffix: must never crash and stay deterministic.
            val bidiList = BIDI_CONTROLS.toList()
            val nastyTitle = p + C0_C1_CONTROLS[rand.nextInt(C0_C1_CONTROLS.size)] +
                suffixesSafe(rand) + bidiList[rand.nextInt(bidiList.size)]
            val nastyItem = notification("nasty-$iter", nastyTitle, "body", timestamp = iter.toLong())
            val nd1 = nastyItem.displayTitle()
            val nd2 = nastyItem.displayTitle()
            assertEquals("nasty displayTitle deterministic iter=$iter", nd1, nd2)
            assertTrue("nasty displayTitle grew iter=$iter", nd1.length <= nastyTitle.length)
            val nk1 = nastyItem.normalizedThreadKey()
            val nk2 = nastyItem.normalizedThreadKey()
            assertEquals("nasty normalizedThreadKey deterministic iter=$iter", nk1, nk2)
            controlCrashFree++
        }

        assertEquals("all control-boundary rounds executed", 340, controlCrashFree)
        assertTrue(
            "COUNT_SUFFIX_REGEX rejects Unicode whitespace (InfoModels.kt:36 \\s is ASCII-only) " +
                "x$unicodeWsFailures samples=$samples",
            unicodeWsFailures == 0
        )
    }

    private fun suffixesSafe(rand: Random): String {
        val list = listOf("（3条新消息）", "(1条新消息)", " (2条以上新消息)")
        return list[rand.nextInt(list.size)]
    }
}
