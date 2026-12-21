// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.ui.panels.readThemePackage
import io.sunaro.app.ui.settings.SettingsDestination
import io.sunaro.app.ui.settings.searchTerms
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import kotlin.random.Random

/**
 * Cycle 1 early focused fuzz suite for C2Early_T47_UiSettingsPanels_ReDoS_.
 *
 * Focus:
 * - catastrophic regex backtracking in the SettingsDestination regex pipeline
 * - very long repeated strings and quadratic substring matching
 * - Unicode surrogate pairs / unpaired surrogates / NFKC expansion
 * - RTL bidi controls and zero-width formatting controls
 * - NUL / C0 / C1 / DEL boundary bytes and the NO_MATCH_TERM sentinel
 * - readThemePackage byte boundaries, malformed UTF-8 and the 2 MiB cap
 *
 * Only pure-JVM public/internal APIs are called. No Android Framework object is created.
 */
class Fuzz_C2Early_T47_UiSettingsPanels_ReDoS__Test {

    private companion object {
        const val BASE_SEED = 0x01D00
        const val TWO_MIB = 2 * 1024 * 1024
    }

    @Volatile
    private var probeRepeatedChar: Char = 'a'

    @Volatile
    private var probeMissChar: Char = 'b'

    // ---------------------------------------------------------------------
    // 1. Regex backtracking / ReDoS pressure on SettingsDestination
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_redosRegexBacktrackingPayloads_boundedAndSemanticallyStable() {
        val rng = Random(BASE_SEED + 1)
        val failures = mutableListOf<String>()
        searchTerms("deep seek 免 api key TTS")

        repeat(420) { round ->
            val payload = redosPayload(rng, round)
            val started = System.nanoTime()
            val terms = try {
                searchTerms(payload)
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "round=$round searchTerms threw ${t::class.qualifiedName}: ${t.message} " +
                        "payload=${preview(payload)}"
                )
                emptyList()
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L
            if (elapsedMs > 500L) {
                recordFailure(
                    failures,
                    "round=$round regex pipeline took ${elapsedMs}ms (budget 500ms) " +
                        "len=${payload.length} payload=${preview(payload)}"
                )
            }
            if (payload.isBlank()) {
                if (terms.isNotEmpty()) {
                    recordFailure(failures, "round=$round blank payload produced terms=$terms")
                }
            } else if (terms.isEmpty()) {
                recordFailure(failures, "round=$round non-blank payload produced no terms ${preview(payload)}")
            }
            if (terms.any { it.isBlank() }) {
                recordFailure(failures, "round=$round blank term produced for ${preview(payload)}")
            }
            try {
                val again = searchTerms(payload)
                if (again != terms) {
                    recordFailure(failures, "round=$round non-deterministic terms for ${preview(payload)}")
                }
                val destination = SettingsDestination.entries[rng.nextInt(SettingsDestination.entries.size)]
                destination.matches(terms, "Sunaro 设置")
                destination.targetLabel(terms)
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "round=$round matching threw ${t::class.qualifiedName}: ${t.message} " +
                        "payload=${preview(payload)}"
                )
            }
        }

        // Deterministic long linear probes: exponential/quadratic backtracking would blow up here.
        val longProbes = listOf(
            "deep" + " ".repeat(200_000) + "x",
            "免" + "\t".repeat(200_000) + "apix",
            "免" + " ".repeat(200_000) + "api",
            "免 api ".repeat(20_000) + "x",
            "deep" + " ".repeat(200_000) + "seek" + " ".repeat(20_000) + "x"
        )
        for ((index, payload) in longProbes.withIndex()) {
            val started = System.nanoTime()
            try {
                val terms = searchTerms(payload)
                val elapsedMs = (System.nanoTime() - started) / 1_000_000L
                if (elapsedMs > 1_000L) {
                    recordFailure(
                        failures,
                        "longProbe[$index] took ${elapsedMs}ms (budget 1000ms) len=${payload.length}"
                    )
                }
                if (terms.isEmpty() || terms.any { it.isBlank() }) {
                    recordFailure(failures, "longProbe[$index] invalid terms size=${terms.size}")
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "longProbe[$index] threw ${t::class.qualifiedName}: ${t.message} len=${payload.length}"
                )
            }
        }

        if ("deepseek" in searchTerms("DSH-GO")) {
            recordFailure(failures, "DSH-GO must not be canonicalized to deepseek")
        }
        if (!SettingsDestination.ADVANCED.matches("DSH-GO", "")) {
            recordFailure(failures, "ADVANCED must match DSH-GO")
        }
        if (!SettingsDestination.MODEL.matches("DS账号", "")) {
            recordFailure(failures, "MODEL must match attached non-ASCII DS suffix")
        }
        if ("免钥" !in searchTerms("免 api key")) {
            recordFailure(failures, "keyless alias must canonicalize to 免钥")
        }

        assertTrue(
            "regex ReDoS / semantic fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 2. Long repetitions + surrogate pairs / NFKC expansion
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_longRepeatedStringsAndUnicodeSurrogatePairs_noCrash() {
        val rng = Random(BASE_SEED + 2)
        val failures = mutableListOf<String>()
        val queryAtoms = listOf(
            "a", "ab", "免key", "DS", "deep seek", "D_S", "MQTT", "/", ".", " ", "\u3000",
            "😀", "👨‍👩‍👧‍👦", "\uD83D\uDE00", "\uD800", "\uDC00", "\uD83D", "\uDE00",
            "e\u0301", "ﬃ", "\uFDFA", "\uFFFD", "中文", "深度求索", "\u0000", "\u202E"
        )
        val labelAtoms = listOf(
            "A", "设置", " ", "😀", "\uD800", "\uDC00", "\u0000", "\u202E", "\u3000",
            "TTS", "DS"
        )

        repeat(460) { round ->
            val target = when {
                round % 23 == 0 -> rng.nextInt(20_000, 50_000)
                round % 7 == 0 -> rng.nextInt(2_000, 8_000)
                else -> rng.nextInt(0, 400)
            }
            val query = buildRepeated(rng, queryAtoms, target)
            val label = buildRepeated(rng, labelAtoms, rng.nextInt(0, 300))
            try {
                val terms = searchTerms(query)
                if (query.isBlank()) {
                    if (terms.isNotEmpty()) {
                        recordFailure(failures, "round=$round blank query produced terms=${terms.size}")
                    }
                } else {
                    if (terms.isEmpty()) {
                        recordFailure(
                            failures,
                            "round=$round non-blank query produced no terms ${preview(query)}"
                        )
                    }
                    if (terms.any { it.isBlank() }) {
                        recordFailure(failures, "round=$round blank term ${preview(query)}")
                    }
                }
                val again = searchTerms(query)
                if (again != terms) {
                    recordFailure(failures, "round=$round non-deterministic terms len=${query.length}")
                }
                val destination = SettingsDestination.entries[rng.nextInt(SettingsDestination.entries.size)]
                if (destination.matches(query, label) != destination.matches(terms, label)) {
                    recordFailure(
                        failures,
                        "round=$round wrapper/terms mismatch query=${preview(query)} label=${preview(label)}"
                    )
                }
                destination.targetLabel(terms)
                for (item in SettingsDestination.entries) {
                    item.matches(terms, label)
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "round=$round threw ${t::class.qualifiedName}: ${t.message} " +
                        "query=${preview(query)} label=${preview(label)}"
                )
            }
        }

        try {
            val repeatedKeyless = "免key ".repeat(5_000)
            val keylessTerms = searchTerms(repeatedKeyless)
            if (keylessTerms.size != 5_000 || keylessTerms.any { it != "免钥" }) {
                recordFailure(
                    failures,
                    "repeated keyless expected 5000 免钥 terms, got size=${keylessTerms.size} " +
                        "sample=${keylessTerms.take(3)}"
                )
            }

            val hugeEmoji = "😀".repeat(30_000) + "\uD83DDS\uDE00" + "a".repeat(20_000)
            val hugeTerms = searchTerms(hugeEmoji)
            if (hugeTerms.isEmpty() || hugeTerms.any { it.isBlank() }) {
                recordFailure(failures, "huge emoji/surrogate query produced invalid terms")
            }

            val loneRepeated = "\uD800".repeat(10_000) + "\uDC00".repeat(10_000)
            val loneTerms = searchTerms(loneRepeated)
            if (loneTerms.isEmpty() || loneTerms.any { it.isBlank() }) {
                recordFailure(failures, "lone surrogate repetition produced invalid terms")
            }
        } catch (t: Throwable) {
            recordFailure(
                failures,
                "targeted long/surrogate checks threw ${t::class.qualifiedName}: ${t.message}"
            )
        }

        assertTrue(
            "long repetition / surrogate fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 3. RTL bidi + control bytes: no crash / no blank reset
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_rtlBidiAndControlBytes_noCrashAndNoBlankReset() {
        val rng = Random(BASE_SEED + 3)
        val failures = mutableListOf<String>()
        val controls = charArrayOf(
            '\u0000', '\u0001', '\u0007', '\u001B',
            '\u007F', '\u0080', '\u0085', '\u009F', '\u061C', '\u200B', '\u200C', '\u200D',
            '\u200E', '\u200F', '\u2028', '\u2029', '\u202A', '\u202B', '\u202C', '\u202D',
            '\u202E', '\u2060', '\u2066', '\u2067', '\u2068', '\u2069', '\uFEFF', '\u00AD'
        )
        val bases = listOf(
            "", "TTS", "DS", "免 key", "MQTT", "API key", "Home Assistant",
            "深度求索", "m..q--t--t"
        )

        repeat(350) { round ->
            val base = bases[rng.nextInt(bases.size)]
            val query = injectControls(rng, base, controls)
            val label = "语音与连接设置"
            try {
                val terms = searchTerms(query)
                if (query.isBlank()) {
                    if (terms.isNotEmpty()) {
                        recordFailure(failures, "round=$round blank query produced terms")
                    }
                } else {
                    if (terms.isEmpty()) {
                        recordFailure(
                            failures,
                            "round=$round non-blank query produced no terms ${preview(query)}"
                        )
                    }
                    if (terms.any { it.isBlank() }) {
                        recordFailure(failures, "round=$round blank term ${preview(query)}")
                    }
                }
                if (searchTerms(query) != terms) {
                    recordFailure(failures, "round=$round non-deterministic terms ${preview(query)}")
                }
                for (destination in SettingsDestination.entries) {
                    val viaTerms = destination.matches(terms, label)
                    val viaQuery = destination.matches(query, label)
                    if (viaTerms != viaQuery) {
                        recordFailure(
                            failures,
                            "round=$round matches mismatch query=${preview(query)} dest=$destination"
                        )
                    }
                    destination.targetLabel(terms)
                }
                if (!query.isBlank() && query.isNotEmpty() && query.all { it in controls }) {
                    if (SettingsDestination.entries.any { it.matches(terms, label) }) {
                        recordFailure(
                            failures,
                            "round=$round control-only query matched clean label ${preview(query)}"
                        )
                    }
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "round=$round threw ${t::class.qualifiedName}: ${t.message} query=${preview(query)}"
                )
            }
        }

        assertTrue(
            "RTL/control no-crash fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 4. Defect exposure: whitespace mismatch + NUL sentinel + invisible controls
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_invisibleControlsAndNulSentinel_exposesDefects() {
        val rng = Random(BASE_SEED + 4)
        val failures = mutableListOf<String>()
        val formattingControls = listOf(
            '\u202A', '\u202B', '\u202C', '\u202D', '\u202E',
            '\u2066', '\u2067', '\u2068', '\u2069',
            '\u200E', '\u200F', '\u061C',
            '\u200B', '\u200C', '\u200D', '\u2060', '\uFEFF', '\u00AD',
            '\u0000', '\u0001', '\u0007', '\u001B',
            '\u007F', '\u0080', '\u0085', '\u009F'
        )
        val formattingSet = formattingControls.toSet()
        val punctuation = listOf(
            ".", "_", "-", "—", "–", "‐", "－", ",", "、", "/", "，", "／",
            "._-", "///", ",,,", ".--，、/"
        )
        val visibleCases = listOf(
            Triple(SettingsDestination.VOICE, "TTS", "实时语音"),
            Triple(SettingsDestination.WORLD, "MQTT", "连接设置"),
            Triple(SettingsDestination.MODEL, "API key", "模型设置"),
            Triple(SettingsDestination.WORLD, "Home Assistant", "连接设置"),
            Triple(SettingsDestination.MODEL, "DS账号", "模型"),
            Triple(SettingsDestination.MODEL, "免 key", "模型"),
            Triple(SettingsDestination.MODEL, "deep seek", "模型"),
            Triple(SettingsDestination.ADVANCED, "DSH-GO", "扩展")
        )

        // Concrete repros.
        if (SettingsDestination.MODEL.matches("/", "A\u0000B")) {
            recordFailure(
                failures,
                "repro: MODEL.matches(\"/\", \"A\\u0000B\") returned true (NUL sentinel collision)"
            )
        }
        if (!SettingsDestination.VOICE.matches("TTS", "实时语音")) {
            recordFailure(failures, "baseline VOICE.matches(\"TTS\", \"实时语音\") unexpectedly false")
        }
        if (!SettingsDestination.VOICE.matches("\u202ETTS", "实时语音")) {
            recordFailure(
                failures,
                "repro: VOICE.matches(\"\\u202ETTS\", \"实时语音\") returned false (RLO not neutralized)"
            )
        }
        if (!SettingsDestination.VOICE.matches("TT\u200BS", "实时语音")) {
            recordFailure(
                failures,
                "repro: VOICE.matches(\"TT\\u200BS\", \"实时语音\") returned false (ZWSP not neutralized)"
            )
        }
        if (!SettingsDestination.VOICE.matches("TTS\u0000", "实时语音")) {
            recordFailure(
                failures,
                "repro: VOICE.matches(\"TTS\\u0000\", \"实时语音\") returned false (NUL not neutralized)"
            )
        }
        for (code in 0x1C..0x1F) {
            val c = code.toChar()
            val tag = "\\u" + code.toString(16).padStart(4, '0')
            val split = searchTerms("alpha${c}beta")
            if (split != listOf("alpha", "beta")) {
                recordFailure(
                    failures,
                    "repro D1: searchTerms(\"alpha${tag}beta\")=${split.map { preview(it) }} expected [alpha, beta]"
                )
            }
            val keyless = searchTerms("免${c}key")
            if (keyless != listOf("免钥")) {
                recordFailure(
                    failures,
                    "repro D1: searchTerms(\"免${tag}key\")=${keyless.map { preview(it) }} expected [免钥]"
                )
            }
            val dsQuery = "ds${c}账号"
            if (!SettingsDestination.MODEL.matches(dsQuery, "")) {
                recordFailure(
                    failures,
                    "repro D1: MODEL.matches(\"ds${tag}账号\", \"\")=false terms=${searchTerms(dsQuery).map { preview(it) }}"
                )
            }
        }

        repeat(400) { round ->
            // A. Punctuation-only queries must never match, including NUL-bearing labels.
            val punctBuilder = StringBuilder()
            repeat(1 + rng.nextInt(3)) { punctBuilder.append(punctuation[rng.nextInt(punctuation.size)]) }
            val punctuationQuery = punctBuilder.toString()
            val nPrefix = listOf("", "A", "设置", "😀", "\u202E")[rng.nextInt(5)]
            val nSuffix = listOf("", "B", "语音", "\uD83D", "\u0001")[rng.nextInt(5)]
            val nulLabel = nPrefix + "\u0000" + nSuffix
            val destination = SettingsDestination.entries[rng.nextInt(SettingsDestination.entries.size)]
            try {
                if (destination.matches(punctuationQuery, nulLabel)) {
                    recordFailure(
                        failures,
                        "round=$round punctuation-only query '$punctuationQuery' matched dest=$destination " +
                            "label=${preview(nulLabel)} (terms=${searchTerms(punctuationQuery)})"
                    )
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "round=$round punctuation sentinel threw ${t::class.qualifiedName}: ${t.message}"
                )
            }

            // B. An invisible formatting control inside a visible query must not break matching
            // and must not leak into canonical search terms.
            val (cleanDest, cleanQuery, cleanLabel) = visibleCases[rng.nextInt(visibleCases.size)]
            val control = formattingControls[rng.nextInt(formattingControls.size)]
            val dirtyQuery = insertControl(rng, cleanQuery, control)
            try {
                if (!cleanDest.matches(cleanQuery, cleanLabel)) {
                    recordFailure(
                        failures,
                        "round=$round baseline clean query '$cleanQuery' failed for $cleanDest"
                    )
                }
                if (!cleanDest.matches(dirtyQuery, cleanLabel)) {
                    recordFailure(
                        failures,
                        "round=$round invisible control ${control.code.toString(16)} broke visible query " +
                            "clean='$cleanQuery' dirty=${preview(dirtyQuery)} dest=$cleanDest"
                    )
                }
                val dirtyTerms = searchTerms(dirtyQuery)
                if (dirtyTerms.any { term -> term.any { it in formattingSet } }) {
                    recordFailure(
                        failures,
                        "round=$round invisible control leaked into terms " +
                            "query=${preview(dirtyQuery)} terms=${dirtyTerms.map { preview(it) }}"
                    )
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "round=$round invisible control check threw ${t::class.qualifiedName}: ${t.message}"
                )
            }
        }

        assertTrue(
            "invisible-control / NUL-sentinel defects (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 5. Defect exposure: quadratic substring matching on long repeated runs
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_longRepeatedStrings_exposesQuadraticMatchCost() {
        val rng = Random(BASE_SEED + 5)
        val failures = mutableListOf<String>()
        val units = listOf(
            "a", "ab", "a.", "a_", "免key", "DS", "deep ", "/", ".", " ",
            "\uD83D\uDE00", "\uD800", "\u0000", "\u202E", "\u3000", "A"
        )
        val labelUnits = listOf("a", "A", "设置", " ", "😀", "\u0000", "\u202E", "TTS", "/")

        repeat(320) { round ->
            val queryLength = if (round % 31 == 0) rng.nextInt(2_000, 8_000) else rng.nextInt(0, 500)
            val query = buildRepeated(rng, units, queryLength)
            val label = buildRepeated(rng, labelUnits, rng.nextInt(0, 400))
            try {
                val terms = searchTerms(query)
                if (query.isNotBlank() && terms.isEmpty()) {
                    recordFailure(failures, "round=$round non-blank query lost all terms len=$queryLength")
                }
                if (terms.any { it.isBlank() }) {
                    recordFailure(failures, "round=$round blank term len=$queryLength")
                }
                val destination = SettingsDestination.entries[rng.nextInt(SettingsDestination.entries.size)]
                destination.matches(terms, label)
                destination.targetLabel(terms)
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "round=$round threw ${t::class.qualifiedName}: ${t.message} len=$queryLength"
                )
            }
        }

        // Worst case for naive indexOf/contains: a long almost-match of repeated characters.
        // Measure two sizes and expose superlinear growth independently of JIT/CPU speed.
        fun measure(labelSize: Int): Long {
            // Volatile chars keep JIT from constant-folding the repeated probe strings.
            val repeated = probeRepeatedChar.toString()
            val missed = probeMissChar.toString()
            val label = repeated.repeat(labelSize)
            val query = repeated.repeat(labelSize / 4) + missed + repeated.repeat(labelSize / 4)
            // Invoke reflectively so JIT cannot inline/constant-fold the probe call cross-frame.
            val matchesMethod = SettingsDestination.MODEL.javaClass.getMethod(
                "matches", String::class.java, String::class.java
            )
            var best = Long.MAX_VALUE
            repeat(2) {
                val started = System.nanoTime()
                val matched = try {
                    matchesMethod.invoke(SettingsDestination.MODEL, query, label) as Boolean
                } catch (t: Throwable) {
                    recordFailure(
                        failures,
                        "quadratic probe threw ${t::class.qualifiedName}: ${t.message}"
                    )
                    false
                }
                val elapsed = System.nanoTime() - started
                if (matched) recordFailure(failures, "quadratic probe unexpectedly matched")
                if (elapsed < best) best = elapsed
            }
            return best
        }

        val repeated = probeRepeatedChar.toString()
        val missed = probeMissChar.toString()
        val warmLabel = repeated.repeat(30_000)
        val warmQuery = repeated.repeat(7_500) + missed + repeated.repeat(7_500)
        repeat(2) { SettingsDestination.MODEL.matches(warmQuery, warmLabel) }
        val smallNs = measure(80_000)
        val largeNs = measure(160_000)
        val ratio = largeNs.toDouble() / smallNs.coerceAtLeast(1L).toDouble()
        if ((largeNs > 30_000_000L && ratio > 2.8) || largeNs > 2_000_000_000L) {
            recordFailure(
                failures,
                "quadratic substring probe: label80k/query40k=${smallNs / 1_000_000}ms, " +
                    "label160k/query80k=${largeNs / 1_000_000}ms, ratio=${"%.2f".format(ratio)} " +
                    "(expected ~2x linear, observed superlinear)"
            )
        }

        assertTrue(
            "long repeated-string complexity failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 6. readThemePackage byte boundaries / controls / malformed UTF-8
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_readThemePackage_byteBoundariesControlUnicodeAndLimit() = runTest {
        val rng = Random(BASE_SEED + 6)
        val failures = mutableListOf<String>()

        repeat(360) { round ->
            try {
                when (round) {
                    0 -> {
                        val bytes = ByteArray(TWO_MIB) { 'a'.code.toByte() }
                        val actual = readThemePackage(ChunkedInputStream(bytes, rng, 4096))
                        if (actual == null || actual.length != TWO_MIB) {
                            recordFailure(
                                failures,
                                "round=0 exact 2 MiB payload failed: actualLen=${actual?.length}"
                            )
                        }
                    }
                    1 -> {
                        val bytes = ByteArray(TWO_MIB + 1)
                        val actual = readThemePackage(ChunkedInputStream(bytes, rng, 4096))
                        if (actual != null) {
                            recordFailure(failures, "round=1 2 MiB + 1 NUL byte must return null")
                        }
                    }
                    2 -> {
                        val bytes = ByteArray(TWO_MIB)
                        val actual = readThemePackage(ChunkedInputStream(bytes, rng, 4096))
                        if (actual == null || actual.length != TWO_MIB ||
                            actual.firstOrNull() != '\u0000' || actual.lastOrNull() != '\u0000'
                        ) {
                            recordFailure(
                                failures,
                                "round=2 exact 2 MiB NUL payload failed: actualLen=${actual?.length}"
                            )
                        }
                    }
                    3 -> {
                        val bytes = ByteArray(TWO_MIB) { 'x'.code.toByte() }
                        val emoji = byteArrayOf(
                            0xF0.toByte(), 0x9F.toByte(), 0x98.toByte(), 0x80.toByte()
                        )
                        System.arraycopy(emoji, 0, bytes, TWO_MIB - 4, emoji.size)
                        val actual = readThemePackage(ChunkedInputStream(bytes, rng, 4096))
                        if (actual == null || actual.length != TWO_MIB - 2 ||
                            !actual.endsWith("\uD83D\uDE00") || hasUnpairedSurrogate(actual)
                        ) {
                            recordFailure(
                                failures,
                                "round=3 2 MiB boundary UTF-8 emoji payload failed: " +
                                    "actualLen=${actual?.length} tail=${actual?.takeLast(4)?.let { preview(it) }}"
                            )
                        }
                    }
                    4 -> {
                        val bytes = ByteArray(TWO_MIB + 1) { 'z'.code.toByte() }
                        bytes[bytes.lastIndex] = 0xFF.toByte()
                        val actual = readThemePackage(ChunkedInputStream(bytes, rng, 4096))
                        if (actual != null) {
                            recordFailure(failures, "round=4 2 MiB + 1 malformed byte must return null")
                        }
                    }
                    else -> {
                        val length = when {
                            round % 41 == 0 -> rng.nextInt(16_000, 48_000)
                            else -> rng.nextInt(0, 2_048)
                        }
                        val bytes = randomBytePayload(rng, length)
                        val expected = String(bytes, Charsets.UTF_8)
                        val maxChunk = if (length > 8_192) 4096 else 97
                        val actual = readThemePackage(ChunkedInputStream(bytes, rng, maxChunk))
                        if (actual == null) {
                            recordFailure(
                                failures,
                                "round=$round length=$length returned null unexpectedly"
                            )
                        } else {
                            if (actual != expected) {
                                recordFailure(
                                    failures,
                                    "round=$round length=$length decode mismatch actualLen=${actual.length}"
                                )
                            }
                            if (hasUnpairedSurrogate(actual)) {
                                recordFailure(
                                    failures,
                                    "round=$round length=$length decoded output has unpaired surrogate"
                                )
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "round=$round readThemePackage threw ${t::class.qualifiedName}: ${t.message}"
                )
            }
        }

        // Non-contract InputStream counts: defensive stream boundary checks.
        val oversizedFailure = try {
            readThemePackage(OversizedCountInputStream())
            null
        } catch (t: Throwable) {
            t
        }
        if (oversizedFailure != null && oversizedFailure !is IOException) {
            recordFailure(
                failures,
                "D4: stream returning count=buffer.size+1 produced " +
                    "${oversizedFailure::class.qualifiedName}: ${oversizedFailure.message}; " +
                    "expected IOException or null"
            )
        }
        try {
            val negativeValue = readThemePackage(NegativeCountInputStream())
            if (negativeValue != null) {
                recordFailure(
                    failures,
                    "D4b: stream returning -2 was treated as EOF and returned " +
                        "len=${negativeValue.length}; expected IOException"
                )
            }
        } catch (t: Throwable) {
            if (t !is IOException) {
                recordFailure(
                    failures,
                    "D4b: stream returning -2 produced ${t::class.qualifiedName}: ${t.message}"
                )
            }
        }

        assertTrue(
            "readThemePackage byte boundary fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------
    private fun recordFailure(failures: MutableList<String>, message: String) {
        if (failures.size < 24) failures += message
    }

    private fun redosPayload(rng: Random, round: Int): String {
        val n = listOf(1, 2, 4, 16, 64, 256, 1024, 4096)[rng.nextInt(8)]
        val ws = listOf(" ", "\t", "\n", "\r", "\u3000", "\u00A0", "\r\n")[rng.nextInt(7)]
        val k = (n / 4).coerceAtLeast(1)
        return when (round % 14) {
            0 -> "deep" + ws.repeat(n) + "x"
            1 -> "deep" + ws.repeat(n) + "seekx"
            2 -> "deep" + ws.repeat(n) + "seek"
            3 -> "免" + ws.repeat(n) + "keyless"
            4 -> "免" + ws.repeat(n) + "api" + ws.repeat(n.coerceAtMost(512)) + "x"
            5 -> "免 api key ".repeat(k)
            6 -> "deep seek ".repeat(k)
            7 -> "ds ".repeat(k)
            8 -> "D_S ".repeat(k)
            9 -> "a" + ws.repeat(n) + "b"
            10 -> "a._-".repeat(k)
            11 -> "免" + ws.repeat(n) + "api" + ws.repeat(n.coerceAtMost(512)) + "key"
            12 -> "deep" + ws.repeat(n) + "seek" + ws.repeat(n.coerceAtMost(512)) + "x"
            else -> "deep" + ws.repeat(n) + "deep" + ws.repeat(n.coerceAtMost(512)) + "x"
        }
    }

    private fun buildRepeated(rng: Random, atoms: List<String>, target: Int): String {
        if (target <= 0) return ""
        val sb = StringBuilder(target + 8)
        while (sb.length < target) {
            sb.append(atoms[rng.nextInt(atoms.size)])
        }
        return if (sb.length > target) sb.substring(0, target) else sb.toString()
    }

    private fun injectControls(rng: Random, base: String, controls: CharArray): String {
        var value = base
        repeat(1 + rng.nextInt(4)) {
            val c = controls[rng.nextInt(controls.size)].toString()
            value = when (rng.nextInt(5)) {
                0 -> c + value
                1 -> value + c
                2 -> {
                    val index = if (value.isEmpty()) 0 else rng.nextInt(value.length + 1)
                    value.substring(0, index) + c + value.substring(index)
                }
                3 -> c.repeat(1 + rng.nextInt(8)) + value
                else -> {
                    if (value.isEmpty()) c
                    else {
                        val index = rng.nextInt(value.length)
                        value.substring(0, index) + c.repeat(1 + rng.nextInt(4)) + value.substring(index)
                    }
                }
            }
        }
        return value
    }

    private fun insertControl(rng: Random, base: String, control: Char): String {
        val index = if (base.isEmpty()) 0 else rng.nextInt(base.length + 1)
        return base.substring(0, index) + control + base.substring(index)
    }

    private fun randomBytePayload(rng: Random, target: Int): ByteArray {
        if (target <= 0) return ByteArray(0)
        val chunks = listOf(
            byteArrayOf(0),
            byteArrayOf(0x01, 0x07, 0x1B, 0x7F),
            byteArrayOf(
                0x80.toByte(), 0x9F.toByte(), 0xC0.toByte(), 0xC1.toByte(),
                0xF5.toByte(), 0xFF.toByte()
            ),
            byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()),
            byteArrayOf(0xE2.toByte(), 0x80.toByte(), 0xAE.toByte()),
            byteArrayOf(0xE2.toByte(), 0x80.toByte(), 0xAA.toByte()),
            byteArrayOf(0xF0.toByte(), 0x9F.toByte(), 0x98.toByte(), 0x80.toByte()),
            "\u0000\u202E免key😀\uFEFF".toByteArray(Charsets.UTF_8)
        )
        val out = ByteArray(target)
        var pos = 0
        while (pos < target) {
            val chunk = if (rng.nextInt(5) == 0) {
                byteArrayOf(rng.nextInt(256).toByte())
            } else {
                chunks[rng.nextInt(chunks.size)]
            }
            val count = minOf(chunk.size, target - pos)
            System.arraycopy(chunk, 0, out, pos, count)
            pos += count
        }
        return out
    }

    private fun hasUnpairedSurrogate(value: String): Boolean {
        var index = 0
        while (index < value.length) {
            val c = value[index]
            if (Character.isHighSurrogate(c)) {
                if (index + 1 >= value.length || !Character.isLowSurrogate(value[index + 1])) {
                    return true
                }
                index += 2
            } else if (Character.isLowSurrogate(c)) {
                return true
            } else {
                index++
            }
        }
        return false
    }

    private fun preview(value: String, max: Int = 48): String {
        val shown = StringBuilder()
        var index = 0
        while (index < value.length && index < max) {
            val c = value[index]
            if (c.code in 0x20..0x7E) shown.append(c)
            else shown.append("\\u").append(c.code.toString(16).padStart(4, '0'))
            index++
        }
        if (value.length > max) shown.append("...(len=${value.length})")
        return shown.toString()
    }

    private class ChunkedInputStream(
        private val bytes: ByteArray,
        private val rng: Random,
        private val maxChunk: Int
    ) : InputStream() {
        private var position = 0
        private val cap = maxChunk.coerceAtLeast(1)

        override fun read(): Int {
            if (position >= bytes.size) return -1
            return bytes[position++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (position >= bytes.size) return -1
            val count = minOf(len, 1 + rng.nextInt(cap), bytes.size - position)
            System.arraycopy(bytes, position, b, off, count)
            position += count
            return count
        }
    }

    private class OversizedCountInputStream : InputStream() {
        override fun read(): Int = -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len <= 0) return 0
            b[off] = 'x'.code.toByte()
            return len + 1
        }
    }

    private class NegativeCountInputStream : InputStream() {
        private var calls = 0
        override fun read(): Int = -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            return if (calls++ == 0) -2 else -1
        }
    }
}
