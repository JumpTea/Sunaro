// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.ui.panels.readThemePackage
import io.sunaro.app.ui.settings.SettingsDestination
import io.sunaro.app.ui.settings.searchTerms
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.random.Random

/**
 * T47_UiSettingsPanels fuzz tests.
 *
 * Pure JVM/Kotlin targets reachable from ui/settings & ui/panels:
 *  - SettingsDestination.kt: searchTerms / SettingsDestination.matches / targetLabel
 *  - ThemePackageControls.kt: readThemePackage(InputStream)
 *
 * Android/Compose-only files are covered by staticAuditMarker() and the report.
 */
class Fuzz_T47_UiSettingsPanels_Test {

    // ---------------------------------------------------------------------
    // Fuzz #1: adversarial Unicode / length / punctuation for searchTerms
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_searchTerms_adversarialInputs() {
        val rng = Random(4701)
        val seeds = listOf(
            "", " ", "\t\n", ".", "_", "-", "—", "，、/", "免key", "免 api key",
            "DS", "DSH-GO", "deep seek", "深度求索账号", "ＭＱＴＴ", "\u0000",
            "\uD800", "\uDFFF", "\u202E", "😀👨‍👩‍👧‍👦", "a".repeat(300),
            "免key ".repeat(50), "home assistant", "一键免钥登录"
        )

        repeat(300) { round ->
            val base = seeds[rng.nextInt(seeds.size)]
            val query = mutate(rng, base) + if (round % 97 == 0) "\u0000" else ""
            val terms = try {
                searchTerms(query)
            } catch (t: Throwable) {
                throw AssertionError(
                    "round=$round searchTerms threw ${t::class.simpleName}: ${t.message} " +
                        "len=${query.length} preview=${preview(query)} hex=${previewHex(query)}",
                    t
                )
            }
            if (query.isBlank()) {
                assertTrue("round=$round blank query must produce empty terms", terms.isEmpty())
            } else {
                assertTrue(
                    "round=$round non-blank query must produce non-empty terms: ${preview(query)}",
                    terms.isNotEmpty()
                )
            }
            assertTrue(
                "round=$round terms must never contain blank entries: $terms query=${preview(query)}",
                terms.none { it.isBlank() }
            )
            assertEquals(
                "round=$round searchTerms must be deterministic for ${preview(query)}",
                terms,
                searchTerms(query)
            )
        }

        val huge = "免 api key ".repeat(10_000) + "深度求索" + "\uD800"
        val hugeTerms = try {
            searchTerms(huge)
        } catch (t: Throwable) {
            throw AssertionError("oversized query (${huge.length} chars) threw ${t::class.simpleName}", t)
        }
        assertTrue("oversized query must still produce terms", hugeTerms.isNotEmpty())
    }

    // ---------------------------------------------------------------------
    // Fuzz #2: matches() invariants across arbitrary labels / queries
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_settingsDestination_matchesInvariants() {
        val rng = Random(4702)
        val safeLabel = "Sunaro设置A1"
        val labelsPool = listOf(
            safeLabel, "OpenAI/兼容", "A/B", "设置\u0000标签", "\uD800", "😀 模型",
            "a".repeat(512), "one,two", "甲、乙"
        )
        val baseQueries = listOf(
            "", "  ", "DS", "深度求索账号", "免key", "mqtt", "home assistant",
            "ＭＱＴＴ", "A/B", "免　ＫＥＹ"
        )

        repeat(300) { round ->
            val base = baseQueries[rng.nextInt(baseQueries.size)]
            val query = mutate(rng, base)
            val label = labelsPool[rng.nextInt(labelsPool.size)]
            val terms = searchTerms(query)
            for (destination in SettingsDestination.entries) {
                val viaWrapper = destination.matches(query, label)
                val viaTerms = destination.matches(terms, label)
                assertEquals(
                    "round=$round dest=$destination query=${preview(query)} label=${preview(label)}",
                    viaTerms,
                    viaWrapper
                )
                if (terms.isEmpty()) {
                    assertTrue(
                        "empty terms must match every destination: dest=$destination label=${preview(label)}",
                        viaWrapper
                    )
                }
            }
        }

        for (blank in listOf("", " ", "\t\n\r", "\u3000".repeat(3))) {
            assertEquals("blank query must yield no terms", emptyList<String>(), searchTerms(blank))
            for (destination in SettingsDestination.entries) {
                assertTrue(
                    "blank query must match all destinations: dest=$destination",
                    destination.matches(blank, safeLabel)
                )
            }
        }

        for (destination in SettingsDestination.entries) {
            assertEquals(
                "fullwidth NFKC equivalence: dest=$destination",
                destination.matches("DS", safeLabel),
                destination.matches("ＤＳ", safeLabel)
            )
            assertEquals(
                "joiner underscore equivalence: dest=$destination",
                destination.matches("deepseek", safeLabel),
                destination.matches("deep_seek", safeLabel)
            )
            assertEquals(
                "joiner dash equivalence: dest=$destination",
                destination.matches("deepseek", safeLabel),
                destination.matches("deep-seek", safeLabel)
            )
            assertEquals(
                "keyless fullwidth equivalence: dest=$destination",
                destination.matches("免key", safeLabel),
                destination.matches("免　ＫＥＹ", safeLabel)
            )
        }

        val punctuationOnly = listOf(".", "-", "_", "—", "–", "，", "、", "/", ",", ".--，、/")
        for (p in punctuationOnly) {
            val matched = SettingsDestination.entries.count { it.matches(p, safeLabel) }
            assertTrue(
                "punctuation-only query '$p' must not match punctuation-free label '$safeLabel' (matched=$matched)",
                matched == 0
            )
        }
    }

    // ---------------------------------------------------------------------
    // Fuzz #3: deepseek / keyless positive canonicalization and DSH-GO safety
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_deepSeekAndKeylessAliasCanonicalization() {
        val rng = Random(4703)
        val dsForms = listOf(
            "DS", "ds", "Ds", "ｄｓ", "ＤＳ", "deepseek", "DeepSeek", "DEEPSEEK",
            "deep seek", "deep\tseek", "deep\nseek", "deep　seek", "深度求索",
            "D-S", "d_s", "d.s", "D—S"
        )
        val suffixes = listOf(
            "账号", "账户", "授权", "退出登录", "退出账号", "一键登录",
            "一键免钥登录", "免key", "免 api key", "免　key", "免KEY"
        )
        val seps = listOf("", " ", "\t", "\n", "\u3000", "\u00A0")

        repeat(250) { round ->
            val form = dsForms[rng.nextInt(dsForms.size)]
            val suffix = suffixes[rng.nextInt(suffixes.size)]
            val sep = seps[rng.nextInt(seps.size)]
            val query = form + sep + suffix
            val terms = try {
                searchTerms(query)
            } catch (t: Throwable) {
                throw AssertionError("round=$round query=${preview(query)} threw ${t::class.simpleName}", t)
            }
            assertTrue(
                "round=$round query=${preview(query)} expected deepseek token in $terms",
                "deepseek" in terms
            )
            assertTrue(
                "round=$round query=${preview(query)} expected MODEL match, terms=$terms",
                SettingsDestination.MODEL.matches(query, "")
            )

            if (rng.nextInt(4) == 0) {
                val keySuffix = listOf("key", "KEY", "api key", "api　key", "ApiKey")
                    .let { it[rng.nextInt(it.size)] }
                val keylessQuery = "免" + seps[rng.nextInt(seps.size)] + keySuffix
                val keylessTerms = searchTerms(keylessQuery)
                assertTrue(
                    "keyless query ${preview(keylessQuery)} expected 免钥 token in $keylessTerms",
                    "免钥" in keylessTerms
                )
                assertTrue(
                    "keyless query ${preview(keylessQuery)} should match MODEL",
                    SettingsDestination.MODEL.matches(keylessQuery, "")
                )
            }
        }

        val dshForms = listOf(
            "DSH-GO", "dsh-go", "dsh_go", "dsh.go", "dshgo", "dsh—go", "DSH GO"
        )
        for (form in dshForms) {
            val terms = searchTerms(form)
            assertFalse(
                "DSH-GO variant '$form' must not be canonicalized to deepseek: $terms",
                "deepseek" in terms
            )
            assertTrue(
                "ADVANCED should still match '$form': terms=$terms",
                SettingsDestination.ADVANCED.matches(form, "")
            )
        }
    }

    // ---------------------------------------------------------------------
    // Fuzz #4: search contract boundaries that expose real defects
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_searchContractBoundaries_exposesDefects() {
        val rng = Random(4704)
        val model = SettingsDestination.MODEL
        val prefixes = listOf("DS", "ds", "Ds", "ＤＳ", "ｄｓ", "D-S", "d_s", "d.s", "D—S")
        val chineseSuffixes = listOf(
            "账号", "帐号", "账户", "授权", "余额", "钱包", "密钥", "接口地址",
            "多模态", "识图", "看图", "相册", "实时视觉", "视觉模型", "逐字",
            "流式", "整句", "深度求索", "退出登录", "退出账号", "一键登录", "免钥登陆", "免key"
        )
        val separators = listOf("/", ",", "、", "，")
        val failures = ArrayList<String>()
        var failureCount = 0

        fun check(ok: Boolean, description: String) {
            if (!ok) {
                failureCount++
                if (failures.size < 12) failures.add(description)
            }
        }

        // Baselines that work in the current implementation.
        check(model.matches("DS 账号", ""), "baseline 'DS 账号' should match MODEL")
        check(model.matches("DS账号", ""), "baseline 'DS账号' should match MODEL")

        repeat(240) { round ->
            when (round % 3) {
                0 -> {
                    val prefix = prefixes[rng.nextInt(prefixes.size)]
                    val suffix = chineseSuffixes[rng.nextInt(chineseSuffixes.size)]
                    val query = prefix + suffix
                    check(
                        model.matches(query, ""),
                        "attached DS variant '$query' should match MODEL (terms=${searchTerms(query)})"
                    )
                }
                1 -> {
                    val prefix = prefixes[rng.nextInt(prefixes.size)]
                    val suffix = chineseSuffixes[rng.nextInt(chineseSuffixes.size)]
                    val sep = separators[rng.nextInt(separators.size)]
                    val query = prefix + sep + suffix
                    check(
                        model.matches(query, ""),
                        "separator DS variant '$query' should match MODEL (terms=${searchTerms(query)})"
                    )
                }
                else -> {
                    val prefix = prefixes[rng.nextInt(prefixes.size)]
                    val suffix = chineseSuffixes[rng.nextInt(chineseSuffixes.size)]
                    val first = prefix + " " + suffix
                    val second = suffix + " " + prefix
                    check(
                        model.matches(first, "") == model.matches(second, ""),
                        "term-order invariance broken: '$first' (${model.matches(first, "")}) vs " +
                            "'$second' (${model.matches(second, "")})"
                    )
                }
            }
        }

        // Punctuation-only queries must not match labels that contain separator punctuation.
        check(!model.matches("/", "A/B"), "punctuation-only '/' matched label 'A/B'")
        check(!model.matches(",", "A,B"), "punctuation-only ',' matched label 'A,B'")
        check(!model.matches("、", "A、B"), "punctuation-only '、' matched label 'A、B'")

        if (failureCount > 0) {
            throw AssertionError(
                "found $failureCount search contract boundary failures (showing first ${failures.size}):\n" +
                    failures.joinToString("\n")
            )
        }
    }

    // ---------------------------------------------------------------------
    // Fuzz #5: targetLabel specificity/monotonicity on malformed term lists
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_targetLabel_monotonicAndMalformedTerms() {
        val rng = Random(4705)
        val targetedTerms = listOf(
            "mqtt", "webhook", "homeassistant", "hass", "ha", "一键开灯", "选择默认灯",
            "免钥登录", "免钥登陆", "deepseek", "flash", "sse", "api key", "多模态",
            "护眼阈值", "自动记忆整理", "tts", "asr", "全双工", "震动", "跨应用"
        )
        fun anyTargetLabel(terms: List<String>): Int? =
            SettingsDestination.entries.firstNotNullOfOrNull { it.targetLabel(terms) }

        repeat(250) { round ->
            val targeted = targetedTerms[rng.nextInt(targetedTerms.size)]
            val baseTerms = buildList {
                add(targeted)
                repeat(rng.nextInt(6)) { add(randomToken(rng)) }
            }.shuffled(rng)

            val label = try {
                anyTargetLabel(baseTerms)
            } catch (t: Throwable) {
                throw AssertionError("round=$round targetLabel threw on terms=$baseTerms", t)
            }
            assertNotNull(
                "round=$round targeted term '$targeted' must resolve a targetLabel (terms=$baseTerms)",
                label
            )
            assertEquals(
                "round=$round single-char/blank terms must not change targetLabel",
                label,
                anyTargetLabel(baseTerms + listOf("a", "", "\u0000"))
            )

            // Query-derived terms should also resolve known raw target terms.
            val query = variantCaseWidth(rng, targeted)
            val queryTerms = searchTerms(query)
            assertNotNull(
                "round=$round query=${preview(query)} terms=$queryTerms must resolve targetLabel",
                anyTargetLabel(queryTerms)
            )

            // Control-character sentinel terms cannot appear in static target strings.
            val sentinel = listOf("\u0001" + rng.nextInt(100_000).toString(16), "\u0002abc")
            assertNull(
                "round=$round sentinel terms=$sentinel must not resolve targetLabel",
                anyTargetLabel(sentinel)
            )
            assertEquals(
                "round=$round targetLabel must be deterministic",
                anyTargetLabel(baseTerms),
                anyTargetLabel(baseTerms)
            )
        }

        assertNull(anyTargetLabel(emptyList()))
        assertNull(anyTargetLabel(listOf("x", "\u0003")))
        assertNotNull(SettingsDestination.WORLD.targetLabel(listOf("mqtt")))
        assertNotNull(SettingsDestination.MODEL.targetLabel(listOf("flash")))
    }

    // ---------------------------------------------------------------------
    // Fuzz #6: readThemePackage round-trip over random bytes / malformed UTF-8
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_readThemePackage_roundTripsRandomBytesAndMalformedUtf8() = runTest {
        val rng = Random(4706)
        val seedByteSets = listOf(
            byteArrayOf(),
            "{}".toByteArray(Charsets.UTF_8),
            "{\"v\":1,\"name\":\"😀\"}".toByteArray(Charsets.UTF_8),
            byteArrayOf(0x00, 0x01, 0x1F, 0x7F),
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 0x7B, 0x7D),
            byteArrayOf(0x80.toByte(), 0xBF.toByte(), 0xC0.toByte(), 0xC1.toByte(), 0xF5.toByte(), 0xFF.toByte()),
            byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()),
            byteArrayOf(0xE2.toByte(), 0x82.toByte()),
            byteArrayOf(0xF0.toByte(), 0x9F.toByte(), 0x98.toByte(), 0x80.toByte()),
            "مرحبا שלום 中文 \u0000 \u202E".toByteArray(Charsets.UTF_8)
        )

        repeat(250) { round ->
            val bytes: ByteArray = when (rng.nextInt(4)) {
                0 -> {
                    seedByteSets[rng.nextInt(seedByteSets.size)]
                }
                1 -> {
                    val mutated = seedByteSets[rng.nextInt(seedByteSets.size)].copyOf()
                    repeat(1 + rng.nextInt(6)) {
                        if (mutated.isNotEmpty()) {
                            mutated[rng.nextInt(mutated.size)] = rng.nextInt(256).toByte()
                        }
                    }
                    mutated
                }
                2 -> ByteArray(rng.nextInt(0, 129)) { rng.nextInt(256).toByte() }
                else -> ByteArray(rng.nextInt(0, 2048)) { rng.nextInt(256).toByte() }
            }
            val expected = String(bytes, Charsets.UTF_8)
            val actual = try {
                readThemePackage(ChunkedInputStream(bytes, rng))
            } catch (t: Throwable) {
                throw AssertionError(
                    "round=$round len=${bytes.size} hex=${previewHex(bytes)} threw " +
                        "${t::class.simpleName}: ${t.message}",
                    t
                )
            }
            assertEquals(
                "round=$round len=${bytes.size} hex=${previewHex(bytes)}",
                expected,
                actual
            )
            assertEquals(
                "round=$round second read must match",
                actual,
                readThemePackage(ByteArrayInputStream(bytes))
            )
        }
    }

    // ---------------------------------------------------------------------
    // Fuzz #7: 2 MiB boundary and broken streams for readThemePackage
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_readThemePackage_boundsAndBrokenStreams() = runTest {
        val rng = Random(4707)
        val limit = 2 * 1024 * 1024

        repeat(220) { round ->
            when (round) {
                0 -> {
                    val bytes = ByteArray(limit - 1) { 'a'.code.toByte() }
                    val out = readThemePackage(ChunkedInputStream(bytes, rng, maxChunk = 4096))
                    assertNotNull("limit-1 must be accepted", out)
                    assertEquals("limit-1 length", bytes.size, out!!.length)
                }
                1 -> {
                    val bytes = ByteArray(limit) { 'b'.code.toByte() }
                    val out = readThemePackage(ChunkedInputStream(bytes, rng, maxChunk = 4096))
                    assertNotNull("exact 2 MiB must be accepted", out)
                    assertEquals("exact 2 MiB length", bytes.size, out!!.length)
                }
                2 -> {
                    val bytes = ByteArray(limit + 1) { 'c'.code.toByte() }
                    assertNull(
                        "limit+1 must be rejected as null",
                        readThemePackage(ChunkedInputStream(bytes, rng, maxChunk = 4096))
                    )
                }
                3 -> {
                    val bytes = ByteArray(limit + 8192) { 'd'.code.toByte() }
                    assertNull(
                        "oversized 2 MiB + 8 KiB must be rejected as null",
                        readThemePackage(ChunkedInputStream(bytes, rng, maxChunk = 4096))
                    )
                }
                else -> when (round % 4) {
                    0 -> {
                        val atCall = 1 + rng.nextInt(3)
                        val bytes = ByteArray(atCall + rng.nextInt(8)) { rng.nextInt(256).toByte() }
                        var threw = false
                        try {
                            readThemePackage(ZeroReadInputStream(bytes, atCall))
                        } catch (_: IOException) {
                            threw = true
                        }
                        assertTrue("round=$round zero-byte read at call $atCall must surface IOException", threw)
                    }
                    1 -> {
                        val failAt = rng.nextInt(4)
                        val bytes = ByteArray(40 + rng.nextInt(128)) { rng.nextInt(256).toByte() }
                        var threw = false
                        try {
                            readThemePackage(FailingInputStream(bytes, failAt))
                        } catch (_: IOException) {
                            threw = true
                        }
                        assertTrue("round=$round upstream IOException at call $failAt must propagate", threw)
                    }
                    2 -> {
                        val bytes = ByteArray(rng.nextInt(0, 512)) { rng.nextInt(256).toByte() }
                        val expected = String(bytes, Charsets.UTF_8)
                        assertEquals(
                            "round=$round single-byte stream",
                            expected,
                            readThemePackage(SingleByteInputStream(bytes))
                        )
                    }
                    else -> {
                        val bytes = ByteArray(rng.nextInt(0, 1024)) { rng.nextInt(256).toByte() }
                        val expected = String(bytes, Charsets.UTF_8)
                        assertEquals(
                            "round=$round random chunk stream",
                            expected,
                            readThemePackage(ChunkedInputStream(bytes, rng))
                        )
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // Static audit marker for Android/Compose-bound files
    // ---------------------------------------------------------------------
    @Test
    fun staticAuditMarker() {
        // Android/Compose-only UI files were audited statically (see T47_UiSettingsPanels.md).
        assertEquals(emptyList<String>(), searchTerms(" \t\n "))
        assertTrue(SettingsDestination.entries.any { it.name == "WORLD" })
        assertNull(SettingsDestination.MODEL.targetLabel(emptyList()))
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------
    private fun randomToken(rng: Random): String = TOKENS[rng.nextInt(TOKENS.size)]

    private fun randomChar(rng: Random): Char = CHARS[rng.nextInt(CHARS.size)]

    private fun mutate(rng: Random, base: String, maxLength: Int = 2048): String {
        var value = base.take(maxLength)
        repeat(1 + rng.nextInt(4)) {
            value = when (rng.nextInt(7)) {
                0 -> {
                    if (value.isEmpty()) randomToken(rng)
                    else {
                        val index = rng.nextInt(value.length)
                        value.substring(0, index) + value.substring(index + 1)
                    }
                }
                1 -> {
                    val index = if (value.isEmpty()) 0 else rng.nextInt(value.length + 1)
                    value.substring(0, index) + randomToken(rng) + value.substring(index)
                }
                2 -> {
                    if (value.isEmpty()) randomToken(rng)
                    else {
                        val index = rng.nextInt(value.length)
                        value.substring(0, index) + randomChar(rng) + value.substring(index + 1)
                    }
                }
                3 -> value + randomToken(rng)
                4 -> randomToken(rng) + value
                5 -> {
                    if (value.length > 1) {
                        val a = rng.nextInt(value.length)
                        val b = rng.nextInt(value.length)
                        val low = minOf(a, b)
                        val high = maxOf(a, b)
                        value.substring(0, low) + value.substring(low, high).reversed() + value.substring(high)
                    } else {
                        value + randomToken(rng)
                    }
                }
                else -> value.map { c -> if (rng.nextInt(6) == 0) randomChar(rng) else c }.joinToString("")
            }
        }
        return if (value.length > maxLength) value.take(maxLength) else value
    }

    private fun variantCaseWidth(rng: Random, value: String): String = buildString {
        for (c in value) {
            when {
                c == ' ' && rng.nextBoolean() -> append('\u3000')
                c in '!'..'~' && rng.nextInt(3) == 0 -> append((c.code + 0xFEE0).toChar())
                c in 'a'..'z' && rng.nextBoolean() -> append(c.uppercaseChar())
                else -> append(c)
            }
        }
    }

    private fun preview(value: String, max: Int = 48): String {
        val shown = value.take(max).map { c ->
            when {
                c.code < 0x20 || c.code == 0x7F -> "\\u" + c.code.toString(16).padStart(4, '0')
                c.isSurrogate() -> "\\u" + c.code.toString(16).padStart(4, '0')
                else -> c.toString()
            }
        }.joinToString("")
        return if (value.length > max) "$shown…(${value.length})" else shown
    }

    private fun previewHex(value: String, max: Int = 24): String =
        value.take(max).map { it.code.toString(16).padStart(4, '0') }.joinToString(" ") +
            if (value.length > max) " …(${value.length})" else ""

    private fun previewHex(bytes: ByteArray, max: Int = 24): String =
        bytes.take(max).joinToString(" ") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') } +
            if (bytes.size > max) " …(${bytes.size})" else ""

    private class ChunkedInputStream(
        private val bytes: ByteArray,
        private val rng: Random,
        private val maxChunk: Int = 31
    ) : InputStream() {
        private var position = 0
        private val chunkCap = maxChunk.coerceAtLeast(1)

        override fun read(): Int {
            if (position >= bytes.size) return -1
            return bytes[position++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (position >= bytes.size) return -1
            val n = minOf(len, 1 + rng.nextInt(chunkCap), bytes.size - position)
            System.arraycopy(bytes, position, b, off, n)
            position += n
            return n
        }
    }

    private class SingleByteInputStream(private val bytes: ByteArray) : InputStream() {
        private var position = 0

        override fun read(): Int {
            if (position >= bytes.size) return -1
            return bytes[position++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (position >= bytes.size) return -1
            b[off] = bytes[position++]
            return 1
        }
    }

    private class ZeroReadInputStream(
        private val bytes: ByteArray,
        private val zeroAtCall: Int
    ) : InputStream() {
        private var position = 0
        private var calls = 0

        override fun read(): Int {
            if (position >= bytes.size) return -1
            return bytes[position++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            calls++
            if (calls == zeroAtCall) return 0
            if (position >= bytes.size) return -1
            val n = minOf(len, bytes.size - position, 1)
            System.arraycopy(bytes, position, b, off, n)
            position += n
            return n
        }
    }

    private class FailingInputStream(
        private val bytes: ByteArray,
        private val failAtCall: Int
    ) : InputStream() {
        private var position = 0
        private var calls = 0

        override fun read(): Int {
            if (position >= bytes.size) return -1
            return bytes[position++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val call = calls++
            if (call == failAtCall) throw IOException("synthetic upstream failure at call $call")
            if (position >= bytes.size) return -1
            val n = minOf(len, bytes.size - position, 8)
            System.arraycopy(bytes, position, b, off, n)
            position += n
            return n
        }
    }

    companion object {
        private val TOKENS = arrayOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001", "\u001F", "\u007F",
            ".", "_", "-", "—", "–", "－", ",", "，", "、", "/", "\\", ":", ";", "'",
            "\"", "(", ")", "[", "]", "@", "#", "?", "&", "=", "+", "*", "%",
            "免", "key", "api", "免key", "免 api key", "免　key", "免-KEY",
            "DS", "ds", "ＤＳ", "deepseek", "DeepSeek", "deep seek", "深度求索",
            "DSH-GO", "dsh-go", "dshgo", "账号", "帐号", "账户", "授权", "余额",
            "钱包", "密钥", "多模态", "识图", "逐字", "流式", "sse", "ＭＱＴＴ",
            "mqtt", "homeassistant", "home assistant", "一键开灯", "免钥登录",
            "😀", "👨‍👩‍👧‍👦", "🇨🇳", "\u202E", "\u200B", "\uFEFF", "\uFFFD",
            "\uD800", "\uDC00", "\uD800\uDC00", "\u0301", "e\u0301", "ﬁ", "①",
            "㍿", "ＡＢＣ", "a".repeat(64), "x".repeat(257)
        )

        private val CHARS = charArrayOf(
            '\u0000', '\u0001', '\u001F', '\u007F', ' ', '\t', '\n', '\r',
            '.', '_', '-', '—', '–', ',', '，', '、', '/', '\\', ':', ';',
            '免', '钥', '账', '号', '帐', '余', '额', '密', 'A', 'a', 'Z', 'z',
            '0', '9', 'Ｄ', 'ｓ', '／', '\u202E', '\u200B', '\uFEFF', '\uFFFD',
            '\uD800', '\uDC00', '\uFFFF', '\u0301'
        )
    }
}
