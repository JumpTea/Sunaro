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
import io.sunaro.app.core.vision.LiveFault
import io.sunaro.app.core.vision.LiveFocus
import io.sunaro.app.core.vision.LiveFrameGate
import io.sunaro.app.core.vision.LiveFrameSource
import io.sunaro.app.core.vision.LivePhase
import io.sunaro.app.core.vision.LiveVisionSession
import io.sunaro.app.core.vision.VisualSignature
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * T36_CoreVision_1 fuzz suite (Cycle 1).
 *
 * Targets (read-only in this phase):
 * - core/vision/AutoSubject.kt
 * - core/vision/LiveComparison.kt
 * - core/vision/LiveFocus.kt
 * - core/vision/LiveFrameGate.kt
 * - core/vision/LiveVisionSession.kt
 *
 * Only pure JVM/Kotlin APIs are exercised; no Android Context/Bitmap/Uri/Log is touched.
 * LiveVisionSession is instantiated with a pure-Kotlin fake BrainProvider/LiveFrameSource
 * so only its local state machine is exercised (no network, no Android framework).
 */
class Fuzz_T36_CoreVision_1_Test {

    private companion object {
        const val FRAME_W = 72
        const val FRAME_H = 128
        const val FRAME_SIZE = FRAME_W * FRAME_H

        val NASTY_TOKENS = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001B", "\u007F",
            "\u0080", "\u009F", "\u00A0", "\u3000", "\u200B", "\u200E\u200F",
            "\u202A\u202E", "\uFEFF", "\uFFFD",
            "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
            "../../etc/passwd", "..\\..\\windows\\system32", "%2e%2e%2f",
            "file:///etc/hosts", "https://api.deepseek.com", java.net.URI("https", "user:pass", "host", -1, "/x", null, null).toASCIIString(),
            "http://example.com", "https://[::1]:443", "javascript:alert(1)",
            "data:text/html;base64,AAAA",
            "{\"a\":[1,2,", "[[[[[[[[[[", "{\"x\":NaN,\"y\":Infinity}", "null", "true",
            "9223372036854775807", "-9223372036854775808", "1e309", "NaN", "Infinity",
            "image/jpeg", "image/jpeg; charset=", "text/plain\r\nX-Injected: 1",
            "2026-99-99T99:99:99Z", "2026-12-20T00:00:00+99:99", "MQTT\u0000CONNECT",
            "PUBLISH /a/+/#", "# 标题\n- 列表\n```code", "<script>alert(1)</script>",
            "比对", "对比", "比较", "锁定", "上次问", "只看现在", "不要对比", "不要\n对比",
            "上次.*(比|一样)", "\u0000\u0001../\u202E"
        )
    }

    private fun randomSignature(rng: Random): VisualSignature =
        VisualSignature.sample { _, _ -> rng.nextInt() }

    private fun stripeFrame(shift: Int = 0): IntArray = IntArray(FRAME_SIZE) { idx ->
        val x = idx % FRAME_W
        val y = idx / FRAME_W
        if ((((x + shift) / 4) + (y / 4)) % 2 == 0) 0xFFFFFFFF.toInt() else 0x00000000
    }

    private fun Random.nextWeirdString(maxLen: Int): String {
        if (maxLen <= 0) return ""
        val target = nextInt(maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard < target + 8) {
            guard++
            val remaining = target - sb.length
            when (nextInt(14)) {
                0 -> sb.append(nextInt(0, 0x20).toChar())
                1 -> sb.append('\u0000')
                2 -> sb.append("😀")
                3 -> sb.append(if (nextBoolean()) '\uD83D' else '\uDE00')
                4 -> sb.append('\u202E')
                5 -> sb.append(NASTY_TOKENS[nextInt(NASTY_TOKENS.size)])
                6 -> if (remaining >= 2) sb.append('\uD83D').append('\uDE00')
                else -> sb.append(nextInt(0x20, 0x7F).toChar())
            }
        }
        return if (sb.length > target) sb.substring(0, target) else sb.toString()
    }

    private fun preview(value: String, max: Int = 100): String {
        val head = if (value.length > max) value.substring(0, max) + "…" else value
        return buildString {
            head.forEach { ch ->
                when {
                    ch == '\n' -> append("\\n")
                    ch == '\r' -> append("\\r")
                    ch == '\t' -> append("\\t")
                    ch.code < 0x20 || ch.code == 0x7F ->
                        append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    else -> append(ch)
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 1. AutoSubject: malformed frame sizes / state poisoning
    // ---------------------------------------------------------------------
    @Test
    fun autoSubjectMalformedFrameLengthsExposeCrashesAndPoisoning() {
        val rng = Random(0x3601)
        val failures = ArrayList<String>()
        val seen = HashSet<String>()
        fun record(key: String, message: String) {
            if (seen.add(key) && failures.size < 32) failures += message
        }

        fun checkPoint(point: FocusPoint, context: String) {
            if (!point.x.isFinite() || !point.y.isFinite() ||
                point.x < 0f || point.x > 1f || point.y < 0f || point.y > 1f
            ) {
                record("bad-point", "$context returned invalid FocusPoint $point")
            }
        }

        val boundaryLengths = intArrayOf(
            0, 1, 8, 100, 1000, FRAME_SIZE - 361, FRAME_SIZE - 1,
            FRAME_SIZE, FRAME_SIZE + 1, FRAME_SIZE * 2
        )
        for (len in boundaryLengths) {
            val frame = IntArray(len) { rng.nextInt() }
            try {
                val point = AutoSubject().find(frame)
                if (point != null) checkPoint(point, "boundary len=$len")
            } catch (t: Throwable) {
                record(
                    "boundary-$len",
                    "AutoSubject.find frame.size=$len threw ${t.javaClass.name}: ${t.message}"
                )
            }
        }

        // A failed call still stores `previous = frame`; a later valid frame then indexes it.
        run {
            val poisoned = AutoSubject()
            try {
                poisoned.find(IntArray(100) { rng.nextInt() })
            } catch (_: Throwable) {
                // Expected to fail on the malformed frame; the follow-up call must still work.
            }
            try {
                val point = poisoned.find(IntArray(FRAME_SIZE) { rng.nextInt() })
                if (point != null) checkPoint(point, "short-then-valid")
            } catch (t: Throwable) {
                record(
                    "state-poison-short-then-valid",
                    "AutoSubject after failed short frame threw on valid frame: ${t.javaClass.name}: ${t.message}"
                )
            }
        }

        run {
            val poisoned = AutoSubject()
            try {
                poisoned.find(IntArray(FRAME_SIZE) { rng.nextInt() })
            } catch (_: Throwable) {
            }
            try {
                poisoned.find(IntArray(100) { rng.nextInt() })
            } catch (t: Throwable) {
                record(
                    "state-poison-valid-then-short",
                    "AutoSubject.find short frame after valid frame threw ${t.javaClass.name}: ${t.message}"
                )
            }
        }

        run {
            val recovered = AutoSubject()
            try {
                recovered.find(IntArray(0))
            } catch (_: Throwable) {
            }
            recovered.reset()
            try {
                recovered.find(IntArray(FRAME_SIZE) { rng.nextInt() })
            } catch (t: Throwable) {
                record(
                    "reset-recovery",
                    "AutoSubject.reset did not clear poisoned previous: ${t.javaClass.name}: ${t.message}"
                )
            }
        }

        val subject = AutoSubject()
        repeat(300) { round ->
            val len = when (rng.nextInt(6)) {
                0 -> 0
                1 -> rng.nextInt(1, 1000)
                2 -> FRAME_SIZE - 1
                3 -> FRAME_SIZE
                4 -> FRAME_SIZE + rng.nextInt(1, 512)
                else -> rng.nextInt(1000, FRAME_SIZE)
            }
            val frame = IntArray(len) { rng.nextInt() }
            try {
                val point = subject.find(frame)
                if (point != null) checkPoint(point, "round=$round len=$len")
            } catch (t: Throwable) {
                record(
                    if (len == FRAME_SIZE) "fuzz-valid" else "fuzz-malformed",
                    "AutoSubject fuzz round=$round frame.size=$len threw ${t.javaClass.name}: ${t.message}"
                )
            }
            if (round % 37 == 0) subject.reset()
        }

        assertTrue(
            "AutoSubject malformed-frame failures:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 2. AutoSubject: valid-frame sighting invariants
    // ---------------------------------------------------------------------
    @Test
    fun autoSubjectValidFrameInvariants() {
        val rng = Random(0x3602)
        val failures = ArrayList<String>()
        val seen = HashSet<String>()
        fun record(key: String, message: String) {
            if (seen.add(key) && failures.size < 32) failures += message
        }

        fun checkPoint(point: FocusPoint?, context: String): String? {
            if (point == null) return null
            if (!point.x.isFinite() || !point.y.isFinite() ||
                point.x < 0f || point.x > 1f || point.y < 0f || point.y > 1f
            ) {
                record("bad-point", "$context returned invalid FocusPoint $point")
            }
            return "${point.x},${point.y}"
        }

        repeat(300) { round ->
            val subject = AutoSubject()
            val peer = AutoSubject()
            val frame = when (rng.nextInt(3)) {
                0 -> IntArray(FRAME_SIZE) { rng.nextInt() }
                1 -> stripeFrame(rng.nextInt(0, 8))
                else -> IntArray(FRAME_SIZE) { if (rng.nextInt(20) == 0) 0xFFFFFFFF.toInt() else 0 }
            }
            val original = frame.copyOf()
            try {
                val first = subject.find(frame)
                if (first != null) {
                    record(
                        "first-nonnull",
                        "fresh AutoSubject returned $first on first sighting (round=$round)"
                    )
                }
                peer.find(original)

                repeat(rng.nextInt(0, 40)) {
                    frame[rng.nextInt(FRAME_SIZE)] = rng.nextInt()
                }
                val second = subject.find(frame)
                val secondKey = checkPoint(second, "round=$round second")
                val peerSecond = peer.find(frame.copyOf())
                val peerKey = checkPoint(peerSecond, "round=$round peer")

                if ((second == null) != (peerSecond == null)) {
                    record(
                        "nondeterministic-null",
                        "AutoSubject not deterministic round=$round: $secondKey vs $peerKey"
                    )
                } else if (secondKey != null && peerKey != null && secondKey != peerKey) {
                    record(
                        "nondeterministic-point",
                        "AutoSubject not deterministic round=$round: $secondKey vs $peerKey"
                    )
                }

                subject.reset()
                val afterReset = subject.find(frame)
                if (afterReset != null) {
                    record(
                        "reset-first-nonnull",
                        "AutoSubject.find after reset returned $afterReset on first sighting (round=$round)"
                    )
                }
            } catch (t: Throwable) {
                record(
                    "crash-round-$round",
                    "AutoSubject valid frame round=$round threw ${t.javaClass.name}: ${t.message}"
                )
            }
        }

        assertTrue(
            "AutoSubject valid-frame invariant failures:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 3. LiveFocus: malformed pixels, NaN/extreme points, time overflow
    // ---------------------------------------------------------------------
    @Test
    fun liveFocusMalformedPixelsPointsAndClockFuzz() {
        val rng = Random(0x3603)
        val failures = ArrayList<String>()
        val seen = HashSet<String>()
        fun record(key: String, message: String) {
            if (seen.add(key) && failures.size < 32) failures += message
        }

        val badLengths = intArrayOf(
            0, 1, 17, FRAME_SIZE - 361, FRAME_SIZE - 1, FRAME_SIZE + 1, FRAME_SIZE * 2
        )

        // 120 rounds: pending/tracking with malformed pixel arrays.
        repeat(120) { round ->
            val focus = LiveFocus()
            val manual = round % 2 == 0
            val point = if (manual) FocusPoint(0.5f, 0.5f) else null
            focus.select(point, automatic = !manual)
            val len = if (round % 5 == 4) rng.nextInt(1, FRAME_SIZE)
            else badLengths[round % badLengths.size]
            val frame = IntArray(len) { rng.nextInt() }
            val now = round * 200L
            try {
                focus.sample(now) { frame }
            } catch (t: Throwable) {
                record(
                    "malformed-pixels-$manual",
                    "LiveFocus.sample frame.size=$len manualPoint=$manual round=$round threw " +
                        "${t.javaClass.name}: ${t.message}"
                )
            }
            try {
                focus.sample(now + 200) { frame }
            } catch (t: Throwable) {
                record(
                    "malformed-pixels-second-$manual",
                    "LiveFocus second sample frame.size=$len manualPoint=$manual threw " +
                        "${t.javaClass.name}: ${t.message}"
                )
            }
        }

        // Extreme/NaN FocusPoints through public select + valid frame.
        val specialPoints = listOf(
            FocusPoint(Float.NaN, 0.5f),
            FocusPoint(0.5f, Float.NaN),
            FocusPoint(Float.NaN, Float.NaN),
            FocusPoint(Float.POSITIVE_INFINITY, 0.5f),
            FocusPoint(Float.NEGATIVE_INFINITY, 0.5f),
            FocusPoint(0.5f, Float.POSITIVE_INFINITY),
            FocusPoint(Float.MAX_VALUE, Float.MIN_VALUE),
            FocusPoint(-Float.MAX_VALUE, -1f),
            FocusPoint(-0.5f, 1.5f),
            FocusPoint(-0.0f, 0f)
        )
        for (point in specialPoints) {
            val focus = LiveFocus()
            focus.select(point, automatic = false)
            try {
                focus.sample(0L) { stripeFrame() }
            } catch (t: Throwable) {
                record(
                    "point-${point.x}-${point.y}",
                    "LiveFocus.select+sample FocusPoint(${point.x},${point.y}) threw " +
                        "${t.javaClass.name}: ${t.message}"
                )
            }
        }

        // 180 rounds: random point selection, random frames, extreme clocks.
        repeat(180) { round ->
            val focus = LiveFocus()
            val automatic = rng.nextBoolean()
            val point = when (rng.nextInt(5)) {
                0 -> null
                1 -> FocusPoint(0.5f, 0.5f)
                else -> FocusPoint(rng.nextFloat(), rng.nextFloat())
            }
            focus.select(point, automatic = automatic)
            if (rng.nextBoolean()) focus.reminders(rng.nextBoolean())
            var now = when (rng.nextInt(6)) {
                0 -> Long.MIN_VALUE
                1 -> Long.MAX_VALUE
                2 -> rng.nextLong(-100_000L, 100_000L)
                else -> rng.nextLong(0L, 10_000L)
            }
            repeat(4) { step ->
                val nullProvider: () -> IntArray? = { null }
                val shortProvider: () -> IntArray? = {
                    val bad = IntArray(rng.nextInt(0, 100)) { rng.nextInt() }
                    bad
                }
                val stripeProvider: () -> IntArray? = {
                    stripeFrame(rng.nextInt(0, 8))
                }
                val noiseProvider: () -> IntArray? = {
                    IntArray(FRAME_SIZE) { rng.nextInt() }
                }
                val frameProvider: () -> IntArray? = when (rng.nextInt(4)) {
                    0 -> nullProvider
                    1 -> shortProvider
                    2 -> stripeProvider
                    else -> noiseProvider
                }
                try {
                    focus.sample(now, frameProvider)
                    val state = focus.state.value
                    state.point?.let { current ->
                        if (!current.x.isFinite() || !current.y.isFinite() ||
                            current.x < 0f || current.x > 1f || current.y < 0f || current.y > 1f
                        ) {
                            record(
                                "state-point",
                                "LiveFocus.state.point=$current out of bounds round=$round step=$step"
                            )
                        }
                        if (state.searching) {
                            record(
                                "state-searching",
                                "LiveFocus.state has point=$current while searching=true round=$round"
                            )
                        }
                    }
                } catch (t: Throwable) {
                    record(
                        if (frameProvider().let { it == null || it.size != FRAME_SIZE }) "fuzz-malformed"
                        else "fuzz-valid",
                        "LiveFocus.sample round=$round step=$step now=$now threw " +
                            "${t.javaClass.name}: ${t.message}"
                    )
                }
                now = when (rng.nextInt(5)) {
                    0 -> Long.MAX_VALUE
                    1 -> Long.MIN_VALUE
                    2 -> now + rng.nextLong(-1000L, 1000L)
                    else -> now + rng.nextLong(0L, 500L)
                }
            }
        }

        // Deterministic clock overflow: next = Long.MAX_VALUE + 400 wraps negative.
        run {
            val focus = LiveFocus()
            var pixelCalls = 0
            try {
                focus.sample(Long.MAX_VALUE) { pixelCalls++; null }
                focus.sample(Long.MAX_VALUE) { pixelCalls++; null }
                if (pixelCalls != 1) {
                    record(
                        "clock-overflow",
                        "LiveFocus.sample(Long.MAX_VALUE) bypassed 400ms throttle: " +
                            "pixel lambda called $pixelCalls times at the same timestamp"
                    )
                }
            } catch (t: Throwable) {
                record(
                    "clock-overflow-crash",
                    "LiveFocus extreme timestamp threw ${t.javaClass.name}: ${t.message}"
                )
            }
        }

        assertTrue(
            "LiveFocus fuzz failures:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 4. LiveComparison: regex/unicode fuzz, state machine, VisualSignature
    // ---------------------------------------------------------------------
    @Test
    fun liveComparisonRegexUnicodeAndStateMachineFuzz() {
        val rng = Random(0x3604)
        val failures = ArrayList<String>()
        val seen = HashSet<String>()
        fun record(key: String, message: String) {
            if (seen.add(key) && failures.size < 32) failures += message
        }

        repeat(400) { round ->
            val maxLen = if (round % 40 == 0) 4000 else 256
            val text = rng.nextWeirdString(maxLen)
            try {
                LiveComparison.requestsComparison(text)
            } catch (t: Throwable) {
                record(
                    "regex-crash",
                    "requestsComparison(text='${preview(text)}') threw ${t.javaClass.name}: ${t.message}"
                )
            }

            // VisualSignature invariants.
            try {
                val a = randomSignature(rng)
                val b = randomSignature(rng)
                if (a.changedFrom(a)) {
                    record("sig-reflexive", "VisualSignature.changedFrom(self) returned true")
                }
                if (a.changedFrom(b) != b.changedFrom(a)) {
                    record("sig-symmetric", "VisualSignature.changedFrom is not symmetric")
                }
                a.similarTo(b, rng.nextBoolean())
            } catch (t: Throwable) {
                record(
                    "sig-crash",
                    "VisualSignature fuzz round=$round threw ${t.javaClass.name}: ${t.message}"
                )
            }

            // State machine: random pin/select/sent/clear sequences.
            val oldImage = if (round % 7 == 0) {
                ImageAttachment("image/jpeg", "old-$round")
            } else {
                null
            }
            val comparison = LiveComparison(oldImage)
            try {
                repeat(8) { step ->
                    when (rng.nextInt(4)) {
                        0 -> comparison.sent(
                            ImageAttachment("image/jpeg", "img-$round-$step"),
                            randomSignature(rng),
                            rng.nextBoolean()
                        )
                        1 -> comparison.pin(rng.nextBoolean())
                        2 -> {
                            val question = if (rng.nextBoolean()) null else rng.nextWeirdString(64)
                            val selected = comparison.select(question, randomSignature(rng))
                            if (question == null && selected != null) {
                                record(
                                    "null-question-selected",
                                    "LiveComparison.select(null, ...) returned $selected"
                                )
                            }
                        }
                        else -> comparison.clear()
                    }
                }
                comparison.sent(
                    ImageAttachment("image/jpeg", "after-$round"),
                    randomSignature(rng),
                    true
                )
                comparison.clear()
                val afterClear = comparison.select("对比一下", randomSignature(rng))
                if (afterClear != null) {
                    record(
                        "clear-select",
                        "LiveComparison.select returned $afterClear after clear()"
                    )
                }
                if (comparison.pin(true)) {
                    record("clear-pin", "LiveComparison.pin(true) returned true after clear()")
                }
            } catch (t: Throwable) {
                record(
                    "state-crash",
                    "LiveComparison state fuzz round=$round threw ${t.javaClass.name}: ${t.message}"
                )
            }
        }

        // Explicit decline evasion cases (newline/wide gap break DECLINE regex).
        val declines = listOf(
            "不要\n对比" to "newline",
            "不要\r\n比对" to "crlf",
            "不要拿旧图和现在对比" to "gap-6",
            "不要用之前的画面做对比" to "gap-7",
            "do\nnot compare" to "en-newline"
        )
        for ((text, label) in declines) {
            val result = try {
                LiveComparison.requestsComparison(text)
            } catch (t: Throwable) {
                record(
                    "decline-crash-$label",
                    "requestsComparison('${preview(text)}') threw ${t.javaClass.name}: ${t.message}"
                )
                null
            }
            if (result == true) {
                record(
                    "decline-$label",
                    "requestsComparison('${preview(text)}')=true for explicit decline ($label)"
                )
            }
        }

        // Constructor-supplied historical reference is returned before request/decline checks.
        run {
            val old = ImageAttachment("image/jpeg", "OLD_REFERENCE")
            val signature = randomSignature(rng)
            val comparison = LiveComparison(old)
            val plain = try {
                comparison.select("现在几点", signature)
            } catch (t: Throwable) {
                record(
                    "chosen-plain-crash",
                    "LiveComparison.select plain threw ${t.javaClass.name}: ${t.message}"
                )
                null
            }
            if (plain === old) {
                record(
                    "chosen-before-gate",
                    "LiveComparison.select returned constructor chosen image for non-comparison " +
                        "question '现在几点'"
                )
            }
            val declined = try {
                comparison.select("不要对比", signature)
            } catch (t: Throwable) {
                record(
                    "chosen-decline-crash",
                    "LiveComparison.select decline threw ${t.javaClass.name}: ${t.message}"
                )
                null
            }
            if (declined === old) {
                record(
                    "chosen-before-decline",
                    "LiveComparison.select returned historical chosen image despite explicit " +
                        "decline '不要对比'"
                )
            }
        }

        assertTrue(
            "LiveComparison fuzz failures:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 5. LiveFrameGate: cadence invariants and clock overflow
    // ---------------------------------------------------------------------
    @Test
    fun liveFrameGateCadenceAndClockFuzz() {
        val rng = Random(0x3605)
        val failures = ArrayList<String>()
        val seen = HashSet<String>()
        fun record(key: String, message: String) {
            if (seen.add(key) && failures.size < 32) failures += message
        }

        repeat(400) { round ->
            val gate = LiveFrameGate()
            var now = rng.nextLong(0L, 10_000L)
            var latestSig = randomSignature(rng)
            var lastAcceptedAt: Long? = null
            var lastSentSig: VisualSignature? = null
            repeat(8) { step ->
                if (rng.nextInt(4) == 0) latestSig = randomSignature(rng)
                val question = rng.nextInt(5) == 0
                try {
                    val due = gate.isDue(now, question)
                    if (question && !due) {
                        record(
                            "question-not-due",
                            "LiveFrameGate.isDue(now=$now, question=true) returned false"
                        )
                    }
                    val accepted = gate.accept(now, latestSig, question)
                    if (!due && accepted) {
                        record(
                            "accepted-not-due",
                            "LiveFrameGate.accept returned true while isDue=false (now=$now)"
                        )
                    }
                    if (accepted) {
                        val previousAt = lastAcceptedAt
                        if (!question && previousAt != null &&
                            now - previousAt < LiveFrameGate.SPACING_MS
                        ) {
                            record(
                                "spacing",
                                "LiveFrameGate accepted non-question sample at $now after $previousAt " +
                                    "(gap=${now - previousAt} < ${LiveFrameGate.SPACING_MS})"
                            )
                        }
                        val previousSig = lastSentSig
                        if (!question && previousSig != null &&
                            !latestSig.changedFrom(previousSig)
                        ) {
                            record(
                                "unchanged-accepted",
                                "LiveFrameGate accepted unchanged non-question sample at $now " +
                                    "(round=$round step=$step)"
                            )
                        }
                        lastAcceptedAt = now
                        lastSentSig = latestSig
                    }
                } catch (t: Throwable) {
                    record(
                        "gate-crash",
                        "LiveFrameGate fuzz round=$round step=$step now=$now threw " +
                            "${t.javaClass.name}: ${t.message}"
                    )
                }
                now += rng.nextLong(0L, 400L)
            }
        }

        // Extreme clock arithmetic: now - it overflows on Long.MIN/MAX pairs.
        run {
            val gate = LiveFrameGate()
            val sig = randomSignature(rng)
            try {
                gate.accept(Long.MIN_VALUE, sig, false)
                if (!gate.isDue(Long.MAX_VALUE, false)) {
                    record(
                        "clock-overflow-forward",
                        "LiveFrameGate.isDue(Long.MAX_VALUE,false) returned false after sampling " +
                            "at Long.MIN_VALUE (now - it overflowed to -1)"
                    )
                }
            } catch (t: Throwable) {
                record(
                    "clock-crash-forward",
                    "LiveFrameGate extreme clock threw ${t.javaClass.name}: ${t.message}"
                )
            }
            val reverse = LiveFrameGate()
            try {
                reverse.accept(Long.MAX_VALUE, sig, true)
                if (!reverse.isDue(Long.MIN_VALUE, false)) {
                    record(
                        "clock-overflow-reverse",
                        "LiveFrameGate.isDue(Long.MIN_VALUE,false) returned false after sampling " +
                            "at Long.MAX_VALUE (now - it overflowed to 1)"
                    )
                }
            } catch (t: Throwable) {
                record(
                    "clock-crash-reverse",
                    "LiveFrameGate reverse extreme clock threw ${t.javaClass.name}: ${t.message}"
                )
            }
        }

        assertTrue(
            "LiveFrameGate fuzz failures:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 6. LiveVisionSession: ask/trim/cancel/close/fault local state machine
    // ---------------------------------------------------------------------
    @Test
    fun liveVisionSessionStateMachineAndFaultFuzz() {
        runTest {
            val rng = Random(0x3606)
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
            val provider = FakeBrainProvider(target)
            val router = BrainRouter(provider, provider)
            val parentScope = this

            repeat(250) { round ->
                val session = LiveVisionSession(
                    parent = parentScope,
                    router = router,
                    target = target,
                    stillAllowed = { true }
                )
                try {
                    val raw = when (round % 10) {
                        0 -> "   \t\n\u3000 "
                        1 -> "a".repeat(450)
                        2 -> "\u0000"
                        3 -> "对比" + "😀".repeat(120)
                        else -> rng.nextWeirdString(480)
                    }
                    val expected = raw.trim().take(400)
                    val accepted = session.ask(raw)
                    if (expected.isEmpty()) {
                        if (accepted) {
                            record(
                                "ask-blank",
                                "LiveVisionSession.ask('${preview(raw)}') returned true for blank text"
                            )
                        }
                        if (session.status.value.phase != LivePhase.STARTING) {
                            record(
                                "ask-blank-phase",
                                "blank ask changed phase to ${session.status.value.phase}"
                            )
                        }
                    } else {
                        if (!accepted) {
                            record(
                                "ask-reject",
                                "LiveVisionSession.ask rejected non-blank text '${preview(raw)}'"
                            )
                        }
                        val status = session.status.value
                        if (status.phase != LivePhase.ANSWERING) {
                            record(
                                "ask-phase",
                                "ask phase=${status.phase}, expected ANSWERING"
                            )
                        }
                        if (status.question != expected) {
                            record(
                                "ask-question",
                                "ask stored question length=${status.question.length}, " +
                                    "expected length=${expected.length} after trim/take(400)"
                            )
                        }
                    }

                    val expectedRequests = session.status.value.requests
                    session.pinLatest(
                        enabled = rng.nextBoolean(),
                        expected = if (rng.nextBoolean()) expectedRequests else expectedRequests + 1
                    )
                    if (session.status.value.pinnedAt != null) {
                        record(
                            "pin-without-recent",
                            "LiveVisionSession.pinLatest set pinnedAt=${session.status.value.pinnedAt} " +
                                "with no recent sample"
                        )
                    }

                    when (rng.nextInt(3)) {
                        0 -> session.interrupt()
                        1 -> session.toggleMute()
                        else -> Unit
                    }

                    if (rng.nextBoolean()) {
                        val now = when (rng.nextInt(5)) {
                            0 -> 0L
                            1 -> 1L
                            2 -> Long.MAX_VALUE
                            3 -> Long.MIN_VALUE
                            else -> rng.nextLong()
                        }
                        try {
                            // Standby deliberately skips frame sampling. Exercise the error on a real question.
                            if (session.status.value.phase != LivePhase.ANSWERING) session.ask("inspect")
                            session.onFrame(CameraOnlySource(null), now)
                        } catch (t: Throwable) {
                            record(
                                "onframe-crash",
                                "LiveVisionSession.onFrame(now=$now) threw " +
                                    "${t.javaClass.name}: ${t.message}"
                            )
                        }
                        val status = session.status.value
                        if (status.phase != LivePhase.ENDED || status.fault != LiveFault.CAMERA) {
                            record(
                                "onframe-null-signature",
                                "onFrame with null signature produced phase=${status.phase} " +
                                    "fault=${status.fault}, expected ENDED/CAMERA"
                            )
                        }
                        if (session.ask("still there")) {
                            record(
                                "ask-after-close",
                                "LiveVisionSession.ask returned true after camera fault close"
                            )
                        }
                    }
                } catch (t: Throwable) {
                    record(
                        "session-crash",
                        "LiveVisionSession round=$round threw ${t.javaClass.name}: ${t.message}"
                    )
                } finally {
                    try {
                        session.close()
                    } catch (t: Throwable) {
                        record(
                            "close-crash",
                            "LiveVisionSession.close threw ${t.javaClass.name}: ${t.message}"
                        )
                    }
                }

                try {
                    session.close()
                    session.interrupt()
                    session.toggleMute()
                    session.pinLatest(true)
                } catch (t: Throwable) {
                    record(
                        "post-close-crash",
                        "LiveVisionSession post-close method threw ${t.javaClass.name}: ${t.message}"
                    )
                }
                if (session.status.value.phase != LivePhase.ENDED) {
                    record(
                        "post-close-phase",
                        "closed session phase=${session.status.value.phase}, expected ENDED"
                    )
                }
            }

            // Destination gate closes the session on ask and onFrame.
            repeat(50) { round ->
                val session = LiveVisionSession(
                    parent = parentScope,
                    router = router,
                    target = target,
                    stillAllowed = { false }
                )
                try {
                    val accepted = session.ask("你好-$round")
                    if (accepted) {
                        record(
                            "destination-ask",
                            "ask returned true when stillAllowed=false"
                        )
                    }
                    val status = session.status.value
                    if (status.phase != LivePhase.ENDED || status.fault != LiveFault.DESTINATION) {
                        record(
                            "destination-fault",
                            "stillAllowed=false ask produced phase=${status.phase} " +
                                "fault=${status.fault}, expected ENDED/DESTINATION"
                        )
                    }
                } catch (t: Throwable) {
                    record(
                        "destination-crash",
                        "stillAllowed=false round=$round threw ${t.javaClass.name}: ${t.message}"
                    )
                } finally {
                    session.close()
                }
            }

            assertTrue(
                "LiveVisionSession fuzz failures:\n" + failures.joinToString("\n"),
                failures.isEmpty()
            )
        }
    }
}

private class FakeBrainProvider(
    private val target: VisionTarget?
) : BrainProvider {
    override val mode: BrainMode = BrainMode.CLOUD
    override fun isReady(): Boolean = true
    override fun visionTarget(): VisionTarget? = target
    override fun stream(request: BrainRequest): Flow<BrainChunk> = emptyFlow()
}

private class CameraOnlySource(
    private val sig: VisualSignature?
) : LiveFrameSource {
    override fun signature(): VisualSignature? = sig
    override suspend fun compress(): ImageAttachment? = null
}
