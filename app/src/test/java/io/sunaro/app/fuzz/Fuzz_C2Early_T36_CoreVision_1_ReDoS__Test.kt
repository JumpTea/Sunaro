// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainProvider
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ImageAttachment
import io.sunaro.app.core.brain.VisionTarget
import io.sunaro.app.core.vision.AutoSubject
import io.sunaro.app.core.vision.FocusPoint
import io.sunaro.app.core.vision.LiveComparison
import io.sunaro.app.core.vision.LiveFocus
import io.sunaro.app.core.vision.LiveFrameGate
import io.sunaro.app.core.vision.LiveVisionSession
import io.sunaro.app.core.vision.RegionTracker
import io.sunaro.app.core.vision.VisualSignature
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * C2Early_T36_CoreVision_1_ReDoS fuzz suite (Cycle 1).
 *
 * Specialised attacks:
 * - Regular-expression backtracking (ReDoS) in LiveComparison
 * - Very long repeated strings
 * - Unicode surrogate pairs / truncation boundaries
 * - RTL bidirectional control characters
 * - NUL / C0 / C1 control-byte boundaries
 *
 * Only pure JVM APIs are used (no Android framework classes, no network).
 */
class Fuzz_C2Early_T36_CoreVision_1_ReDoS__Test {

    private companion object {
        const val FRAME_W = RegionTracker.WIDTH
        const val FRAME_H = RegionTracker.HEIGHT
        const val FRAME_SIZE = FRAME_W * FRAME_H
    }

    private class VisionProvider(private val target: VisionTarget?) : BrainProvider {
        override val mode: BrainMode = BrainMode.CLOUD
        override fun isReady(): Boolean = true
        override fun visionTarget(): VisionTarget? = target
        override fun stream(request: BrainRequest): Flow<BrainChunk> = emptyFlow()
    }

    private fun wellFormedUtf16(value: String): Boolean {
        var i = 0
        while (i < value.length) {
            val c = value[i].code
            when {
                c in 0xD800..0xDBFF -> {
                    if (i + 1 >= value.length) return false
                    val next = value[i + 1].code
                    if (next !in 0xDC00..0xDFFF) return false
                    i += 2
                }
                c in 0xDC00..0xDFFF -> return false
                else -> i++
            }
        }
        return true
    }

    private fun hexUnits(value: String): String = buildString {
        value.forEach { ch ->
            append("\\u").append(ch.code.toString(16).padStart(4, '0'))
        }
    }

    private fun preview(value: String, max: Int = 140): String {
        val head = if (value.length > max) value.substring(0, max) + "…(len=${value.length})" else value
        return buildString {
            head.forEach { ch ->
                when {
                    ch == '\n' -> append("\\n")
                    ch == '\r' -> append("\\r")
                    ch == '\t' -> append("\\t")
                    ch.code < 0x20 || ch.code == 0x7F ||
                        ch.code in 0x80..0x9F ||
                        ch.code in 0x200E..0x200F ||
                        ch.code in 0x202A..0x202E ||
                        ch.code in 0x2066..0x2069 ||
                        ch.code in 0xD800..0xDFFF ->
                        append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    else -> append(ch)
                }
            }
        }
    }

    private fun minElapsedNs(times: Int, block: () -> Unit): Long {
        var best = Long.MAX_VALUE
        repeat(times) {
            val start = System.nanoTime()
            block()
            val elapsed = System.nanoTime() - start
            if (elapsed < best) best = elapsed
        }
        return best
    }

    // ---------------------------------------------------------------------
    // 1. ReDoS: COMPARE's "上次.*(比|一样)" shows super-linear backtracking
    // ---------------------------------------------------------------------
    @Test
    fun liveComparisonRegexRedosBacktrackingFuzz() {
        val rng = Random(0x01D00 + 1)
        val failures = ArrayList<String>()
        val seen = HashSet<String>()
        fun record(key: String, message: String) {
            if (seen.add(key) && failures.size < 32) failures += message
        }

        val tokens = arrayOf(
            "上次", "比", "一样", "对比", "比对", "比较", "不要", "别", "不用",
            "do", "not", "compare", " ", "\t", "\n", "\r", "\u0000", "\u0001",
            "\u007F", "\u202E", "\u202A", "\u2066", "😀", "\uD83D", "\uDE00", "a", "0"
        )
        val sig = VisualSignature.sample { x, y -> x * 31 + y * 17 }

        repeat(400) { round ->
            val targetLen = when (round % 8) {
                0 -> rng.nextInt(400, 800)
                1 -> 400
                2 -> 800
                else -> rng.nextInt(0, 600)
            }
            val sb = StringBuilder()
            while (sb.length < targetLen) {
                sb.append(tokens[rng.nextInt(tokens.size)])
            }
            val text = if (sb.length > targetLen) sb.substring(0, targetLen) else sb.toString()
            try {
                val first = LiveComparison.requestsComparison(text)
                val second = LiveComparison.requestsComparison(text)
                if (first != second) {
                    record(
                        "redos-nondeterministic",
                        "requestsComparison non-deterministic for '${preview(text)}': $first vs $second"
                    )
                }
                val comparison = LiveComparison()
                comparison.select(text, sig)
            } catch (t: Throwable) {
                record(
                    "redos-crash-${t.javaClass.name}",
                    "requestsComparison/select round=$round text='${preview(text)}' threw " +
                        "${t.javaClass.name}: ${t.message}"
                )
            }
        }

        // Deterministic super-linear scaling probe: same number of "上次" candidates,
        // doubled input length. Linear scanning ~2x, catastrophic backtracking ~4x.
        val warm = "上次".repeat(600)
        repeat(3) { LiveComparison.requestsComparison(warm) }
        val smallText = "上次".repeat(3_000)
        val largeText = "上次".repeat(6_000)
        repeat(2) {
            LiveComparison.requestsComparison(smallText)
            LiveComparison.requestsComparison(largeText)
        }
        val smallNs = minElapsedNs(3) { LiveComparison.requestsComparison(smallText) }
        val largeNs = minElapsedNs(3) { LiveComparison.requestsComparison(largeText) }
        val ratio = largeNs.toDouble() / smallNs.coerceAtLeast(1L)
        if (ratio > 3.0) {
            record(
                "redos-quadratic-compare",
                "LiveComparison COMPARE '上次.*(比|一样)' exhibits super-linear backtracking: " +
                    "len=${smallText.length} took ${smallNs}ns, len=${largeText.length} took " +
                    "${largeNs}ns, ratio=${"%.2f".format(ratio)} (>3.0); " +
                    "repro: LiveComparison.requestsComparison(\"上次\".repeat(6000))"
            )
        }

        assertTrue(
            "LiveComparison ReDoS / long-regex fuzz failures:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 2. Super-long repeated strings through LiveComparison
    // ---------------------------------------------------------------------
    @Test
    fun liveComparisonSuperlongRepeatedStringsFuzz() {
        val rng = Random(0x01D00 + 2)
        val failures = ArrayList<String>()
        val seen = HashSet<String>()
        fun record(key: String, message: String) {
            if (seen.add(key) && failures.size < 32) failures += message
        }

        val sig = VisualSignature.sample { x, y -> x * 13 + y * 29 }
        val tokens = arrayOf(
            "上次", "对比", "不要", "一样", "比", "do", "not", "compare",
            " ", "\n", "\u0000", "\u007F", "\u202E", "😀", "\uD83D", "\uDE00", "a", "中"
        )

        repeat(350) { round ->
            val text = when (round % 12) {
                0 -> "a".repeat(rng.nextInt(50_000, 120_000))
                1 -> "上次".repeat(rng.nextInt(600, 1_200))
                2 -> " ".repeat(rng.nextInt(20_000, 60_000)) + "对比" +
                    "\u0000".repeat(rng.nextInt(20_000, 60_000))
                3 -> "\u202E".repeat(rng.nextInt(5_000, 20_000)) + "不要对比"
                4 -> "😀".repeat(rng.nextInt(5_000, 20_000))
                5 -> "\uD83D".repeat(rng.nextInt(5_000, 20_000))
                6 -> "do ".repeat(rng.nextInt(5_000, 20_000))
                7 -> "不要".repeat(rng.nextInt(300, 800)) + "对比"
                8 -> "比".repeat(rng.nextInt(5_000, 20_000))
                9 -> "\u0000".repeat(rng.nextInt(10_000, 40_000)) + "对比"
                10 -> buildString {
                    while (length < 20_000) {
                        append(tokens[rng.nextInt(tokens.size)])
                    }
                }
                else -> ""
            }
            try {
                val first = LiveComparison.requestsComparison(text)
                val second = LiveComparison.requestsComparison(text)
                if (first != second) {
                    record(
                        "superlong-nondeterministic",
                        "requestsComparison changed on repeat for len=${text.length} round=$round"
                    )
                }
                val comparison = LiveComparison(
                    if (round % 5 == 0) ImageAttachment("image/jpeg", "seed") else null
                )
                val image = ImageAttachment("image/jpeg", "img-$round")
                comparison.sent(image, sig, round % 2 == 0)
                val selected = comparison.select(text, sig)
                if (selected != null && selected !== image && selected.base64Data != "seed") {
                    record(
                        "superlong-unexpected-selection",
                        "LiveComparison.select returned unexpected image '${selected.base64Data}' " +
                            "round=$round len=${text.length}"
                    )
                }
            } catch (t: Throwable) {
                record(
                    "superlong-crash-${t.javaClass.name}",
                    "super-long string round=$round len=${text.length} threw " +
                        "${t.javaClass.name}: ${t.message}"
                )
            }
        }

        assertTrue(
            "LiveComparison super-long repeated string fuzz failures:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 3. Unicode surrogate pairs at the ask() 400-unit truncation boundary
    // ---------------------------------------------------------------------
    @Test
    fun liveVisionSessionAskSurrogatePairBoundaryFuzz() = runTest {
        val rng = Random(0x01D00 + 3)
        val failures = ArrayList<String>()
        val seen = HashSet<String>()
        fun record(key: String, message: String) {
            if (seen.add(key) && failures.size < 32) failures += message
        }

        val config = BrainConfig(
            endpoint = "https://vision.example.com/v1/chat",
            model = "vision-fuzz"
        )
        val target = VisionTarget.from(config) ?: error("failed to build VisionTarget")
        val provider = VisionProvider(target)
        val router = BrainRouter(provider, provider)
        val parentScope = this

        val validTokens = arrayOf(
            "a", "中", "é", "😀", "\uD83D\uDE00", "👨‍👩‍👧‍👦", "\u200D", "\uFE0F", " "
        )

        fun check(raw: String, label: String) {
            val session = LiveVisionSession(
                parent = parentScope,
                router = router,
                target = target,
                stillAllowed = { true }
            )
            try {
                val trimmed = raw.trim()
                val expectedAccepted = trimmed.isNotEmpty()
                val accepted = session.ask(raw)
                if (accepted != expectedAccepted) {
                    record(
                        "ask-accept-$label",
                        "ask($label) accepted=$accepted expected=$expectedAccepted raw='${preview(raw)}'"
                    )
                }
                if (accepted) {
                    val question = session.status.value.question
                    if (question.length > 400) {
                        record(
                            "ask-overlong-$label",
                            "ask($label) stored question length=${question.length} > 400"
                        )
                    }
                    // The session contract is trim + take(400) UTF-16 units, matching the
                    // existing LiveVisionSession fuzz contract even when a pair is cut.
                    val expectedQuestion = trimmed.take(400)
                    if (question != expectedQuestion) {
                        record(
                            "ask-contract-$label",
                            "ask($label) stored question differs from trim/take(400): " +
                                "rawLen=${raw.length}, trimmedLen=${trimmed.length}, " +
                                "questionLen=${question.length}, questionTail=${hexUnits(question.takeLast(6))}, " +
                                "rawTail=${hexUnits(trimmed.takeLast(6))}, raw='${preview(raw)}'"
                        )
                    }
                }
            } catch (t: Throwable) {
                record(
                    "ask-surrogate-crash-$label",
                    "ask($label) raw='${preview(raw)}' threw ${t.javaClass.name}: ${t.message}"
                )
            } finally {
                try {
                    session.close()
                } catch (t: Throwable) {
                    record(
                        "ask-surrogate-close-crash-$label",
                        "LiveVisionSession.close threw ${t.javaClass.name}: ${t.message}"
                    )
                }
            }
        }

        // Deterministic surrogate-pair cut points around the 400 UTF-16 code unit limit.
        val prefixes = intArrayOf(0, 1, 100, 396, 397, 398, 399, 400, 401, 402, 798, 799, 800)
        for (prefix in prefixes) {
            check("a".repeat(prefix) + "😀", "emoji-prefix-$prefix")
            check("a".repeat(prefix) + "👨‍👩‍👧‍👦", "family-prefix-$prefix")
        }
        check("a".repeat(398) + "😀", "exact-400-well-formed")
        check("a".repeat(399) + "😀", "cut-high-surrogate-at-399")

        repeat(400) { round ->
            val raw = when (round % 7) {
                0 -> "a".repeat(399) + "😀"
                1 -> "a".repeat(398) + "😀"
                2 -> "中".repeat(399) + "😀"
                3 -> "a".repeat(399) + "👨‍👩‍👧‍👦"
                4 -> "a".repeat(rng.nextInt(0, 420)) + "😀"
                5 -> buildString {
                    val goal = rng.nextInt(350, 480)
                    while (length < goal) append(validTokens[rng.nextInt(validTokens.size)])
                }
                6 -> "\uD83D".repeat(rng.nextInt(380, 410)) + "a"
                else -> "a"
            }
            check(raw, "round-$round")
        }

        assertTrue(
            "LiveVisionSession ask() surrogate-pair boundary failures:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 4. RTL bidi controls and NUL/control bytes in COMPARE / DECLINE
    // ---------------------------------------------------------------------
    @Test
    fun liveComparisonBidiAndNulControlDeclineFuzz() {
        val rng = Random(0x01D00 + 4)
        val failures = ArrayList<String>()
        val seen = HashSet<String>()
        fun record(key: String, message: String) {
            if (seen.add(key) && failures.size < 32) failures += message
        }

        val controls = charArrayOf(
            '\u202A', '\u202B', '\u202C', '\u202D', '\u202E',
            '\u2066', '\u2067', '\u2068', '\u2069',
            '\u200B', '\u200E', '\u200F', '\u061C',
            '\u0000', '\u0001', '\u001B', '\u007F', '\u0085', '\uFEFF', ' '
        )

        // DECLINE allows at most 12 arbitrary characters between 不要/别... and 对比.
        // Bidi/control padding beyond 12 (or any non-whitespace control inside English
        // "do[control]not compare") bypasses the explicit refusal.
        for (ch in controls) {
            var firstBypassPad = -1
            for (pad in 0..24) {
                val text = "不要" + ch.toString().repeat(pad) + "对比"
                try {
                    if (LiveComparison.requestsComparison(text)) {
                        firstBypassPad = pad
                        break
                    }
                } catch (t: Throwable) {
                    record(
                        "decline-cn-crash-${ch.code.toString(16)}-$pad",
                        "requestsComparison('${preview(text)}') threw ${t.javaClass.name}: ${t.message}"
                    )
                }
            }
            if (firstBypassPad >= 0) {
                record(
                    "decline-cn-bypass-${ch.code.toString(16)}",
                    "explicit Chinese decline not recognised with U+${ch.code.toString(16).padStart(4, '0')} " +
                        "padding: first bypass at pad=$firstBypassPad, text='${preview("不要" + ch.toString().repeat(firstBypassPad) + "对比")}'"
                )
            }

            if (!ch.isWhitespace()) {
                val en = "do" + ch + "not compare"
                try {
                    if (LiveComparison.requestsComparison(en)) {
                        record(
                            "decline-en-bypass-${ch.code.toString(16)}",
                            "explicit English decline not recognised with control " +
                                "U+${ch.code.toString(16).padStart(4, '0')}: text='${preview(en)}'"
                        )
                    }
                } catch (t: Throwable) {
                    record(
                        "decline-en-crash-${ch.code.toString(16)}",
                        "requestsComparison('${preview(en)}') threw ${t.javaClass.name}: ${t.message}"
                    )
                }
            }
        }

        val tokens = arrayOf(
            "比对", "对比", "比较", "上次", "比", "一样", "不要", "别", "不用",
            "do", "not", "compare", "\u202E", "\u202A", "\u2066", "\u0000",
            "\u0001", "\u001B", "\u007F", "\u0085", "\u200F", "\uFEFF", "a", " ", "\n"
        )
        val sig = VisualSignature.sample { x, y -> x * 7 + y * 3 }

        repeat(400) { round ->
            val targetLen = rng.nextInt(0, 180)
            val sb = StringBuilder()
            while (sb.length < targetLen) {
                sb.append(tokens[rng.nextInt(tokens.size)])
            }
            val text = sb.toString()
            try {
                val r1 = LiveComparison.requestsComparison(text)
                val r2 = LiveComparison.requestsComparison(text)
                if (r1 != r2) {
                    record(
                        "bidi-nondeterministic",
                        "requestsComparison non-deterministic for '${preview(text)}': $r1 vs $r2"
                    )
                }
                val comparison = LiveComparison()
                val image = ImageAttachment("image/jpeg", "img-$round")
                comparison.sent(image, sig, false)
                val selected = comparison.select(text, sig)
                if (selected != null && selected !== image) {
                    record(
                        "bidi-unexpected-selection",
                        "LiveComparison.select returned unexpected image for '${preview(text)}'"
                    )
                }
            } catch (t: Throwable) {
                record(
                    "bidi-control-crash-${t.javaClass.name}",
                    "bidi/control regex round=$round text='${preview(text)}' threw " +
                        "${t.javaClass.name}: ${t.message}"
                )
            }
        }

        assertTrue(
            "LiveComparison bidi/NUL control decline failures:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 5. NUL / control-byte pixel patterns across AutoSubject/LiveFocus/Gate
    // ---------------------------------------------------------------------
    @Test
    fun controlBytePixelBoundaryFuzzAcrossVisionPipelines() {
        val rng = Random(0x01D00 + 5)
        val failures = ArrayList<String>()
        val seen = HashSet<String>()
        fun record(key: String, message: String) {
            if (seen.add(key) && failures.size < 32) failures += message
        }

        fun checkPoint(point: FocusPoint?, label: String, round: Int) {
            if (point == null) return
            if (!point.x.isFinite() || !point.y.isFinite() ||
                point.x < 0f || point.x > 1f || point.y < 0f || point.y > 1f
            ) {
                record(
                    "bad-point-$label",
                    "$label returned invalid FocusPoint $point round=$round"
                )
            }
        }

        val patterns = intArrayOf(
            0x00000000, 0x000000FF, 0x0000FF00, 0x00FF0000,
            0x000D0A00, 0x001B001B, 0x007F007F, 0x00800080,
            0x009F009F, 0x202E202E, 0xD83DDE00.toInt(), 0xFFFFFFFF.toInt()
        )

        repeat(400) { round ->
            val frame = IntArray(FRAME_SIZE)
            when (round % 5) {
                0 -> frame.fill(patterns[rng.nextInt(patterns.size)])
                1 -> for (i in frame.indices) {
                    frame[i] = patterns[(i / 3 + round) % patterns.size]
                }
                2 -> for (i in frame.indices) {
                    val x = i % FRAME_W
                    val y = i / FRAME_W
                    frame[i] = if (((x / 4) + (y / 4) + round) % 2 == 0) {
                        patterns[round % patterns.size]
                    } else {
                        0
                    }
                }
                3 -> for (i in frame.indices) {
                    val base = patterns[rng.nextInt(patterns.size)]
                    frame[i] = if (rng.nextInt(8) == 0) base xor rng.nextInt() else base
                }
                else -> for (i in frame.indices) {
                    frame[i] = rng.nextInt()
                }
            }

            try {
                val subject = AutoSubject()
                val first = subject.find(frame)
                if (first != null) {
                    record(
                        "autosubject-first-nonnull",
                        "fresh AutoSubject returned $first on first sighting round=$round"
                    )
                }
                val secondFrame = frame.copyOf()
                repeat(rng.nextInt(1, 64)) {
                    secondFrame[rng.nextInt(FRAME_SIZE)] = patterns[rng.nextInt(patterns.size)]
                }
                val second = subject.find(secondFrame)
                checkPoint(second, "AutoSubject", round)

                val focus = LiveFocus()
                val manual = rng.nextBoolean()
                val point = if (manual) FocusPoint(rng.nextFloat(), rng.nextFloat()) else null
                focus.select(point, automatic = !manual)
                if (rng.nextBoolean()) focus.reminders(rng.nextBoolean())
                val now = when (rng.nextInt(6)) {
                    0 -> 0L
                    1 -> Long.MAX_VALUE
                    2 -> Long.MIN_VALUE
                    3 -> -1L
                    4 -> Long.MAX_VALUE - 1
                    else -> rng.nextLong(0L, 100_000L)
                }
                focus.sample(now) { secondFrame.copyOf() }
                checkPoint(focus.state.value.point, "LiveFocus", round)

                val gate = LiveFrameGate()
                val sigA = VisualSignature.sample { x, y ->
                    secondFrame[(y * 13 + x * 7) % FRAME_SIZE]
                }
                val sigB = VisualSignature.sample { x, y ->
                    frame[(y * 11 + x * 5) % FRAME_SIZE]
                }
                val question = rng.nextBoolean()
                if (question && !gate.isDue(now, true)) {
                    record(
                        "gate-question-not-due",
                        "LiveFrameGate.isDue(now=$now, question=true) returned false round=$round"
                    )
                }
                gate.accept(now, sigA, question)
                val nextNow = if (now == Long.MAX_VALUE) Long.MAX_VALUE else now + rng.nextLong(0L, 2_000L)
                gate.accept(nextNow, sigB, rng.nextBoolean())
            } catch (t: Throwable) {
                record(
                    "control-byte-crash-${t.javaClass.name}",
                    "control-byte pixel fuzz round=$round threw ${t.javaClass.name}: ${t.message}"
                )
            }
        }

        assertTrue(
            "Control-byte pixel boundary fuzz failures:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 6. LiveVisionSession.ask: RTL bidi + NUL/C0/C1 control-byte boundaries
    // ---------------------------------------------------------------------
    @Test
    fun liveVisionSessionAskBidiAndControlByteFuzz() = runTest {
        val rng = Random(0x01D00 + 6)
        val failures = ArrayList<String>()
        val seen = HashSet<String>()
        fun record(key: String, message: String) {
            if (seen.add(key) && failures.size < 32) failures += message
        }

        val config = BrainConfig(
            endpoint = "https://vision.example.com/v1/chat",
            model = "vision-fuzz"
        )
        val target = VisionTarget.from(config) ?: error("failed to build VisionTarget")
        val provider = VisionProvider(target)
        val router = BrainRouter(provider, provider)
        val parentScope = this

        val controlTokens = arrayOf(
            "a", "中", " ", "\t", "\n", "\r", "\u0000", "\u0001", "\u0007",
            "\u0008", "\u000B", "\u000C", "\u001B", "\u001F", "\u007F",
            "\u0080", "\u0085", "\u009F", "\u200B", "\u200D", "\u200E",
            "\u200F", "\u202A", "\u202E", "\u2066", "\u2069", "\uFEFF", "\u061C"
        )

        repeat(350) { round ->
            val session = LiveVisionSession(
                parent = parentScope,
                router = router,
                target = target,
                stillAllowed = { true }
            )
            try {
                val raw = when (round % 10) {
                    0 -> "\u202E".repeat(rng.nextInt(1, 500)) + "对比"
                    1 -> "不要" + "\u202E".repeat(rng.nextInt(0, 30)) + "对比"
                    2 -> "compare\u0000\u0001\u001B" + "a".repeat(rng.nextInt(0, 500))
                    3 -> "\u0000".repeat(rng.nextInt(1, 500))
                    4 -> "\u001B".repeat(rng.nextInt(1, 400)) + "锁\u202E定"
                    5 -> "a".repeat(399) + "\u202E"
                    6 -> "do\u0000not\u202Ecompare " + "\u0085".repeat(rng.nextInt(0, 100))
                    else -> {
                        val goal = rng.nextInt(0, 800)
                        buildString {
                            while (length < goal) {
                                append(controlTokens[rng.nextInt(controlTokens.size)])
                            }
                        }
                    }
                }
                val accepted = session.ask(raw)
                if (raw.trim().isEmpty() && accepted) {
                    record(
                        "ask-control-blank-accepted",
                        "ask returned true for blank/control-only input '${preview(raw)}'"
                    )
                }
                if (accepted) {
                    val status = session.status.value
                    val question = status.question
                    if (question.length > 400) {
                        record(
                            "ask-control-overlong",
                            "ask stored question length=${question.length} > 400"
                        )
                    }
                    // Existing product/test contract stores trim + take(400) verbatim,
                    // including control characters, rather than silently rewriting text.
                    val expectedQuestion = raw.trim().take(400)
                    if (question != expectedQuestion) {
                        record(
                            "ask-control-contract",
                            "ask stored question differs from trim/take(400): " +
                                "rawLen=${raw.length}, questionLen=${question.length}, " +
                                "raw='${preview(raw)}'"
                        )
                    }
                }
                session.interrupt()
                session.close()
            } catch (t: Throwable) {
                record(
                    "ask-control-crash-${t.javaClass.name}",
                    "LiveVisionSession ask/control round=$round threw ${t.javaClass.name}: ${t.message}"
                )
            } finally {
                try {
                    session.close()
                } catch (t: Throwable) {
                    record(
                        "ask-control-close-crash-${t.javaClass.name}",
                        "LiveVisionSession close threw ${t.javaClass.name}: ${t.message}"
                    )
                }
            }
        }

        assertTrue(
            "LiveVisionSession ask() bidi/control-byte failures:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }
}
