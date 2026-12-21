// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.appearance.AppearancePackage
import io.sunaro.app.appearance.AppearanceRepository
import io.sunaro.app.appearance.AppearanceSaveState
import io.sunaro.app.appearance.BackgroundConfig
import io.sunaro.app.appearance.BackgroundKind
import io.sunaro.app.appearance.ColorMath
import io.sunaro.app.appearance.IntroLabels
import io.sunaro.app.appearance.IntroPanelConfig
import io.sunaro.app.appearance.MicroFxConfig
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.appearance.OfficialSplashCaptions
import io.sunaro.app.appearance.PaletteOverride
import io.sunaro.app.appearance.SplashConfig
import io.sunaro.app.appearance.forSharing
import io.sunaro.app.appearance.validated
import io.sunaro.app.appearance.withLocalAssets
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * Cycle 1 / C2Early_T05_AppearanceColorMath_ReDoS_ adversarial fuzz tests.
 *
 * Focus (pure JVM only, no Android Framework objects):
 *  - ReDoS-shaped payloads against the only regex in scope (`ColorMath.hexRegex`);
 *  - very long repeated strings and deep repeated JSON delimiters;
 *  - UTF-16 surrogate pairs, including unpaired high/low surrogates;
 *  - RTL / bidi control characters;
 *  - NUL and C0/C1 control-byte boundaries.
 *
 * Targets (read-only):
 *  - AppearanceConfig.kt
 *  - AppearanceRepository.kt
 *  - ColorMath.kt
 *  - OfficialPresets.kt
 *  - ThemeModels.kt
 *  - ThemeTransfer.kt
 *
 * Tests 1-4 are passing invariant/regression guards. Tests 5-6 intentionally
 * expose unfixed boundary defects (marked DEFECT EXPOSURE) and are expected to
 * fail until the source is repaired in a later phase.
 */
class Fuzz_C2Early_T05_AppearanceColorMath_ReDoS__Test {

    private companion object {
        val HEX6 = Regex("^#[0-9A-F]{6}$")
        val HEX8 = Regex("^#[0-9A-F]{8}$")

        val REDOS_SAMPLES = listOf(
            "(a+)+$",
            "^(a+)+$",
            "(a|aa)+$",
            "(a|a?)+$",
            "(.*a){20}",
            "(?:a|aa)+!",
            "([0-9a-fA-F]{6}|[0-9a-fA-F]{8})+$",
            "(#?[0-9a-fA-F]{6,8})+$",
            "a?".repeat(200) + "a".repeat(200),
            "(\\w+\\s?)*$"
        )

        val ADVERSARIAL_TOKENS = listOf(
            "",
            " ",
            "\t",
            "\n",
            "\r",
            "\u0000",
            "\u0001",
            "\u0007",
            "\u000B",
            "\u000C",
            "\u001B",
            "\u001C",
            "\u001D",
            "\u001E",
            "\u001F",
            "\u007F",
            "\u0085",
            "\u009B",
            "\u202A",
            "\u202B",
            "\u202C",
            "\u202D",
            "\u202E",
            "\u2066",
            "\u2067",
            "\u2068",
            "\u2069",
            "\u200E",
            "\u200F",
            "\u061C",
            "\u200B",
            "\uFEFF",
            "\uFFFD",
            "\u017F",
            "\uD800",
            "\uDBFF",
            "\uDC00",
            "\uDFFF",
            "\uD83D\uDE00",
            "😀",
            "مرحبا",
            "שלום",
            "死",
            "(a+)+$",
            "#FFFFFF",
            "#12345678",
            "##FFFFFF",
            "../",
            "\\"
        )
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private fun recordFailure(failures: MutableList<String>, message: String) {
        if (failures.size < 16) failures += message
    }

    private fun preview(s: String): String {
        val head = s.take(64)
        val sb = StringBuilder()
        for (c in head) {
            val code = c.code
            if (code < 0x20 || code == 0x7F || code in 0x80..0x9F ||
                code in 0xD800..0xDFFF || code == 0x202A || code == 0x202B ||
                code == 0x202C || code == 0x202D || code == 0x202E ||
                code in 0x2066..0x2069 || code == 0x200E || code == 0x200F ||
                code == 0x061C || code == 0x200B || code == 0xFEFF
            ) {
                sb.append("\\u").append(code.toString(16).padStart(4, '0'))
            } else {
                sb.append(c)
            }
        }
        if (s.length > head.length) sb.append("..(len=").append(s.length).append(')')
        return sb.toString()
    }

    private fun firstUnpairedSurrogateIndex(s: String): Int {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < s.length && Character.isLowSurrogate(s[i + 1])) {
                    i += 2
                    continue
                }
                return i
            }
            if (Character.isLowSurrogate(c)) return i
            i++
        }
        return -1
    }

    private fun Random.nextHexDigits(count: Int): String {
        val alphabet = "0123456789abcdefABCDEF"
        val sb = StringBuilder(count)
        repeat(count) { sb.append(alphabet[nextInt(alphabet.length)]) }
        return sb.toString()
    }

    private fun Random.adversarialString(maxTokens: Int = 12): String {
        val sb = StringBuilder()
        repeat(nextInt(0, maxTokens + 1)) {
            sb.append(ADVERSARIAL_TOKENS[nextInt(ADVERSARIAL_TOKENS.size)])
        }
        return sb.toString()
    }

    private fun Random.adversarialFloat(): Float = when (nextInt(10)) {
        0 -> Float.NaN
        1 -> Float.POSITIVE_INFINITY
        2 -> Float.NEGATIVE_INFINITY
        3 -> Float.MAX_VALUE
        4 -> -Float.MAX_VALUE
        5 -> Float.MIN_VALUE
        6 -> -0.0f
        7 -> 0f
        8 -> nextFloat() * 8f - 4f
        else -> nextFloat()
    }

    private fun deepNestedJson(depth: Int): String {
        val sb = StringBuilder(depth * 2 + 1)
        repeat(depth) { sb.append('[') }
        sb.append('0')
        repeat(depth) { sb.append(']') }
        return sb.toString()
    }

    private fun hasIsoControlOrBidiFormat(s: String): Boolean = s.any { c ->
        val code = c.code
        code < 0x20 || code == 0x7F || code in 0x80..0x9F ||
            code in 0x202A..0x202E || code in 0x2066..0x2069 ||
            code == 0x200E || code == 0x200F || code == 0x061C ||
            code == 0x200B || code == 0xFEFF
    }

    // ---------------------------------------------------------------------
    // 1. ColorMath hex validation/regex against ReDoS, long repeats, surrogates,
    //    RTL and NUL/control boundaries.
    // ---------------------------------------------------------------------

    @Test(timeout = 30_000L)
    fun fuzz_ColorMathHex_ReDoS_LongRepeats_Surrogates_Bidi_ControlBoundaries() {
        val rnd = Random(0x01D00 + 1)
        val failures = mutableListOf<String>()
        val fixed = listOf(
            "",
            " ",
            "\t",
            "\n",
            "\r",
            "#000000",
            "#FFFFFF",
            "#ABCDEF",
            "#abcdef",
            "#A1B2C3D4",
            "A1B2C3",
            "\t#abcdef\r",
            "##A1B2C3",
            "#12345",
            "#1234567",
            "#123456789",
            "#GGGGGG",
            "\u0000",
            "\u0000#FFFFFF",
            "#FFFFFF\u0000",
            "\u0001#FFFFFF\u001F",
            "\u007F#FFFFFF",
            "\u0085#FFFFFF",
            "\u202E#FFFFFF\u2069",
            "\u200F#FFFFFF",
            "#\u202EFFFFFF",
            "#\uD800FFFFFF",
            "#FFFFFF\uDC00",
            "#\uD83D\uDE00FFFF",
            "#FFFFFF" + "\u0000".repeat(4096),
            "#" + "a".repeat(20_000),
            " ".repeat(20_000) + "#FFFFFF",
            "\n".repeat(5_000) + "#FFFFFFFF",
            "\u202E".repeat(4_096) + "#123456",
            "(a+)+$".repeat(2_048),
            "#" + "(a+)+$".repeat(1_024),
            "#ABCDEF" + "!".repeat(20_000),
            "#ABCDEF" + "\uD800".repeat(4_096),
            "#ABCDEF" + "\u202E".repeat(4_096)
        )

        val startNs = System.nanoTime()
        repeat(450) { iter ->
            val raw = when (iter % 7) {
                0 -> fixed[rnd.nextInt(fixed.size)]
                1 -> REDOS_SAMPLES[rnd.nextInt(REDOS_SAMPLES.size)]
                2 -> "#" + rnd.nextHexDigits(6)
                3 -> rnd.nextHexDigits(8)
                4 -> rnd.adversarialString(24)
                5 -> {
                    val core = when (rnd.nextInt(5)) {
                        0 -> "#" + rnd.nextHexDigits(6)
                        1 -> "#" + rnd.nextHexDigits(8)
                        2 -> "#" + rnd.nextHexDigits(6) + "\u0000"
                        3 -> "\u202E" + "#" + rnd.nextHexDigits(6)
                        else -> "#" + rnd.nextHexDigits(6) + "\uD800"
                    }
                    "\u0000".repeat(rnd.nextInt(0, 4)) +
                        "\u001C".repeat(rnd.nextInt(0, 3)) +
                        core +
                        "\u001F".repeat(rnd.nextInt(0, 3)) +
                        "\u2069".repeat(rnd.nextInt(0, 3))
                }
                else -> {
                    val unit = when (rnd.nextInt(6)) {
                        0 -> "a"
                        1 -> "#"
                        2 -> "\uD800"
                        3 -> "\u202E"
                        4 -> "\u0000"
                        else -> "(a+)+$"
                    }
                    unit.repeat(rnd.nextInt(1, 512))
                }
            }

            val valid = try {
                ColorMath.isValidHex(raw)
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter isValidHex threw ${t::class.qualifiedName}: ${t.message} raw='${preview(raw)}'"
                )
                false
            }
            val parsed = try {
                ColorMath.parseHex(raw, -1L)
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter parseHex threw ${t::class.qualifiedName}: ${t.message} raw='${preview(raw)}'"
                )
                -2L
            }

            if (valid != (parsed != -1L)) {
                recordFailure(
                    failures,
                    "iter=$iter consistency mismatch valid=$valid parsed=$parsed raw='${preview(raw)}'"
                )
            }
            if (valid) {
                if (parsed !in 0L..0xFFFFFFFFL) {
                    recordFailure(failures, "iter=$iter parsed out of 32-bit range: $parsed raw='${preview(raw)}'")
                }
                try {
                    val low = ColorMath.toHex(parsed, includeAlpha = false)
                    val full = ColorMath.toHex(parsed, includeAlpha = true)
                    if (!HEX6.matches(low)) {
                        recordFailure(failures, "iter=$iter toHex(false) invalid: '$low'")
                    }
                    if (!HEX8.matches(full)) {
                        recordFailure(failures, "iter=$iter toHex(true) invalid: '$full'")
                    }
                } catch (t: Throwable) {
                    recordFailure(failures, "iter=$iter toHex threw ${t::class.qualifiedName}: ${t.message}")
                }
                try {
                    val hue = ColorMath.hueOf(raw)
                    if (!hue.isFinite() || hue < 0f || hue >= 360f) {
                        recordFailure(failures, "iter=$iter hueOf out of range: $hue raw='${preview(raw)}'")
                    }
                } catch (t: Throwable) {
                    recordFailure(failures, "iter=$iter hueOf threw ${t::class.qualifiedName}: ${t.message}")
                }
                try {
                    val safe = ColorMath.withHue(raw, rnd.nextFloat() * 720f - 360f)
                    if (!HEX6.matches(safe)) {
                        recordFailure(failures, "iter=$iter withHue invalid: '$safe' raw='${preview(raw)}'")
                    }
                } catch (t: Throwable) {
                    recordFailure(failures, "iter=$iter withHue threw ${t::class.qualifiedName}: ${t.message}")
                }
            }
        }

        // Deterministic boundary assertions that should hold regardless of RNG.
        val mustBeInvalid = listOf(
            "\u0000#FFFFFF",
            "#FFFFFF\u0000",
            "\u202E#FFFFFF\u2069",
            "#\uD800FFFFFF",
            "#\uDC00FFFFFF",
            "#\uD83D\uDE00FFFF",
            "(a+)+$",
            "#" + "a".repeat(50_000),
            "#ABCDEF" + "!".repeat(50_000)
        )
        mustBeInvalid.forEach { raw ->
            val actual = try { ColorMath.isValidHex(raw) } catch (t: Throwable) {
                recordFailure(failures, "deterministic isValidHex threw ${t::class.simpleName} raw='${preview(raw)}'")
                false
            }
            if (actual) recordFailure(failures, "adversarial raw was wrongly accepted: '${preview(raw)}'")
        }
        if (!ColorMath.isValidHex("#A1B2C3") || !ColorMath.isValidHex("a1b2c3d4") ||
            !ColorMath.isValidHex("\t#abcdef\r")
        ) {
            recordFailure(failures, "baseline valid hex forms were rejected")
        }

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        if (elapsedMs > 15_000L) {
            recordFailure(failures, "ColorMath hex loop took ${elapsedMs}ms (suspected super-linear/ReDoS behavior)")
        }
        assertTrue(
            "ColorMath hex ReDoS/Unicode/control fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 2. ColorMath HSV / parseHex with very long repeated strings and extreme
    //    floats must stay finite/valid and never throw.
    // ---------------------------------------------------------------------

    @Test(timeout = 30_000L)
    fun fuzz_ColorMathHsv_LongRepeatedHex_ExtremeFloats_NoCrash() {
        val rnd = Random(0x01D00 + 2)
        val failures = mutableListOf<String>()
        val hugeStrings = listOf(
            "#" + "a".repeat(65_536),
            " ".repeat(65_536) + "#FFFFFF",
            "\u202E".repeat(32_768) + "#ABCDEF",
            "\u0000".repeat(32_768),
            "\uD800".repeat(32_768),
            "😀".repeat(32_768),
            "(a+)+$".repeat(8_192),
            "#" + "0123456789abcdef".repeat(4_096)
        )

        val startNs = System.nanoTime()
        repeat(400) { iter ->
            val base = when (iter % 5) {
                0 -> hugeStrings[rnd.nextInt(hugeStrings.size)]
                1 -> "#" + rnd.nextHexDigits(6)
                2 -> rnd.adversarialString(20)
                3 -> "#" + rnd.nextHexDigits(6) + ADVERSARIAL_TOKENS[rnd.nextInt(ADVERSARIAL_TOKENS.size)]
                else -> "#" + rnd.nextHexDigits(8)
            }
            val hue = rnd.adversarialFloat()
            val minSat = if (iter % 2 == 0) rnd.adversarialFloat() else rnd.nextFloat()
            val minVal = if (iter % 3 == 0) rnd.adversarialFloat() else rnd.nextFloat()
            val sat = rnd.adversarialFloat()
            val value = rnd.adversarialFloat()

            try {
                val out = ColorMath.withHue(base, hue, minSat, minVal)
                if (!HEX6.matches(out)) {
                    recordFailure(
                        failures,
                        "iter=$iter withHue(base='${preview(base)}', hue=$hue, sat=$minSat, val=$minVal) -> '$out'"
                    )
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter withHue threw ${t::class.qualifiedName}: ${t.message} base='${preview(base)}'"
                )
            }

            try {
                val out = ColorMath.hsvToHex(hue, sat, value)
                if (!HEX6.matches(out)) {
                    recordFailure(
                        failures,
                        "iter=$iter hsvToHex(h=$hue,s=$sat,v=$value) -> '$out'"
                    )
                } else if ((ColorMath.parseHex(out) ushr 24) != 0xFFL) {
                    recordFailure(failures, "iter=$iter hsvToHex produced non-opaque '$out'")
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter hsvToHex threw ${t::class.qualifiedName}: ${t.message} h=$hue s=$sat v=$value"
                )
            }

            try {
                val hueOf = ColorMath.hueOf(base)
                if (!hueOf.isFinite() || hueOf < 0f || hueOf >= 360f) {
                    recordFailure(failures, "iter=$iter hueOf('${preview(base)}') = $hueOf")
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter hueOf threw ${t::class.qualifiedName}: ${t.message} base='${preview(base)}'"
                )
            }

            try {
                val parsed = ColorMath.parseHex(base, Long.MIN_VALUE)
                if (parsed == Long.MIN_VALUE && ColorMath.isValidHex(base)) {
                    recordFailure(
                        failures,
                        "iter=$iter valid hex fell back unexpectedly base='${preview(base)}'"
                    )
                }
                if (parsed != Long.MIN_VALUE && parsed !in 0L..0xFFFFFFFFL) {
                    recordFailure(failures, "iter=$iter parsed range broken: $parsed")
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter parseHex threw ${t::class.qualifiedName}: ${t.message} base='${preview(base)}'"
                )
            }
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        if (elapsedMs > 15_000L) {
            recordFailure(failures, "ColorMath HSV loop took ${elapsedMs}ms (suspected hang)")
        }
        assertTrue(
            "ColorMath HSV/long-repeat fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 3. ThemeTransfer invariants under surrogate/bidi/NUL/long-repeat inputs.
    // ---------------------------------------------------------------------

    @Test(timeout = 30_000L)
    fun fuzz_ThemeTransfer_Surrogates_Bidi_Nul_Control_And_LongRepeats() {
        val rnd = Random(0x01D00 + 3)
        val failures = mutableListOf<String>()

        repeat(350) { iter ->
            val heavy = iter % 25 == 0
            val maxLen = if (heavy) 4_096 else 48
            val tokenString = {
                val s = rnd.adversarialString(if (heavy) 24 else 10)
                if (s.length > maxLen) s.substring(0, maxLen) else s
            }

            val localLines = when (rnd.nextInt(4)) {
                0 -> OfficialSplashCaptions.CLASSIC_EN
                1 -> OfficialSplashCaptions.COMPANION_ZH
                2 -> emptyList()
                else -> List(rnd.nextInt(1, 4)) { tokenString() }
            }
            val importedLines = when (rnd.nextInt(4)) {
                0 -> OfficialSplashCaptions.CLASSIC_EN
                1 -> OfficialSplashCaptions.COMPANION_ZH
                2 -> emptyList()
                else -> List(rnd.nextInt(1, 4)) { tokenString() }
            }
            val localOfficial = localLines == OfficialSplashCaptions.CLASSIC_EN ||
                localLines == OfficialSplashCaptions.COMPANION_ZH
            val importedOfficial = importedLines == OfficialSplashCaptions.CLASSIC_EN ||
                importedLines == OfficialSplashCaptions.COMPANION_ZH
            val localHasAudio = rnd.nextBoolean()
            val local = SplashConfig(
                enabled = rnd.nextBoolean(),
                lines = localLines,
                silhouetteHex = if (rnd.nextBoolean()) "#" + rnd.nextHexDigits(6) else tokenString(),
                customAssetUri = if (rnd.nextBoolean()) tokenString() else null,
                soundEnabled = rnd.nextBoolean(),
                soundVolume = rnd.nextFloat(),
                customAudioUri = if (localHasAudio) tokenString().ifBlank { "content://local/audio" } else null,
                durationMs = rnd.nextLong(),
                tapToSkip = rnd.nextBoolean()
            )
            val imported = SplashConfig(
                enabled = rnd.nextBoolean(),
                lines = importedLines,
                silhouetteHex = if (rnd.nextBoolean()) "#" + rnd.nextHexDigits(8) else tokenString(),
                customAssetUri = "file:///secret/" + tokenString(),
                soundEnabled = rnd.nextBoolean(),
                soundVolume = rnd.adversarialFloat(),
                customAudioUri = "content://imported/" + tokenString(),
                durationMs = rnd.nextLong(),
                tapToSkip = rnd.nextBoolean()
            )

            try {
                val out = imported.withLocalAssets(local)
                if (out.customAssetUri != local.customAssetUri) {
                    recordFailure(failures, "iter=$iter withLocalAssets leaked imported asset URI")
                }
                if (out.customAudioUri != local.customAudioUri) {
                    recordFailure(failures, "iter=$iter withLocalAssets leaked imported audio URI")
                }
                val expectedSil = if (ColorMath.isValidHex(imported.silhouetteHex)) {
                    imported.silhouetteHex
                } else {
                    local.silhouetteHex
                }
                if (out.silhouetteHex != expectedSil) {
                    recordFailure(
                        failures,
                        "iter=$iter silhouette mismatch expected='${preview(expectedSil)}' got='${preview(out.silhouetteHex)}'"
                    )
                }
                if (out.durationMs !in 1_800L..9_000L) {
                    recordFailure(failures, "iter=$iter withLocalAssets duration not clamped: ${out.durationMs}")
                }
                if (local.customAudioUri == null) {
                    if (!out.soundVolume.isFinite() || out.soundVolume !in 0f..1f) {
                        recordFailure(failures, "iter=$iter withLocalAssets volume not sanitized: ${out.soundVolume}")
                    }
                } else if (out.soundVolume != local.soundVolume) {
                    recordFailure(failures, "iter=$iter withLocalAssets overwrote local volume")
                }
                val expectedLines = if (localOfficial && importedOfficial) importedLines else localLines
                if (out.lines != expectedLines) {
                    recordFailure(failures, "iter=$iter withLocalAssets lines rule broken")
                }
                val expectedSoundEnabled = if (local.customAudioUri == null) imported.soundEnabled else local.soundEnabled
                if (out.soundEnabled != expectedSoundEnabled) {
                    recordFailure(failures, "iter=$iter withLocalAssets soundEnabled rule broken")
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter withLocalAssets threw ${t::class.qualifiedName}: ${t.message}"
                )
            }

            val introLabels = IntroLabels(
                brand = tokenString(),
                status = tokenString(),
                action = tokenString(),
                sequence = List(rnd.nextInt(0, 4)) { tokenString() }
            )
            val original = AppearanceConfig(
                onboardingCompleted = true,
                activePresetId = "custom." + tokenString(),
                paletteOverride = PaletteOverride(
                    primary = if (rnd.nextBoolean()) "#" + rnd.nextHexDigits(6) else tokenString(),
                    accent = if (rnd.nextBoolean()) "#" + rnd.nextHexDigits(8) else tokenString(),
                    background = tokenString()
                ),
                splash = imported.copy(
                    customAssetUri = "content://local/secret",
                    customAudioUri = "file:///secret/audio",
                    lines = importedLines
                ),
                intro = IntroPanelConfig(
                    enabled = rnd.nextBoolean(),
                    holdMs = rnd.nextLong(),
                    labels = introLabels
                ),
                background = BackgroundConfig(
                    kind = BackgroundKind.entries[rnd.nextInt(BackgroundKind.entries.size)],
                    imageUri = "content://local/image/" + tokenString(),
                    dim = rnd.adversarialFloat()
                ),
                microFx = MicroFxConfig(
                    scanlines = rnd.nextBoolean(),
                    chromaticEdge = rnd.nextBoolean(),
                    breathingGlow = rnd.nextBoolean(),
                    morphLoader = rnd.nextBoolean(),
                    intensity = rnd.adversarialFloat(),
                    glowIntensity = rnd.adversarialFloat(),
                    glowSpeed = rnd.adversarialFloat()
                ),
                avatarPickerDiscovered = true
            )

            try {
                val shared = original.forSharing()
                if (shared.onboardingCompleted) recordFailure(failures, "iter=$iter forSharing leaked onboarding")
                if (shared.avatarPickerDiscovered) recordFailure(failures, "iter=$iter forSharing leaked picker flag")
                if (shared.splash.customAssetUri != null || shared.splash.customAudioUri != null) {
                    recordFailure(failures, "iter=$iter forSharing leaked local media URI")
                }
                if (shared.splash.lines != OfficialSplashCaptions.CLASSIC_EN &&
                    shared.splash.lines != OfficialSplashCaptions.COMPANION_ZH
                ) {
                    recordFailure(failures, "iter=$iter forSharing leaked edited captions")
                }
                if (shared.intro.labels != IntroLabels()) {
                    recordFailure(failures, "iter=$iter forSharing leaked intro labels")
                }
                if (shared.background.kind != BackgroundKind.AMBIENT || shared.background.imageUri != null) {
                    recordFailure(failures, "iter=$iter forSharing leaked background source")
                }
                if (!shared.background.dim.isFinite()) {
                    recordFailure(failures, "iter=$iter forSharing left non-finite dim")
                }
                if (!shared.splash.soundVolume.isFinite() || shared.splash.soundVolume !in 0f..1f) {
                    recordFailure(failures, "iter=$iter forSharing volume out of range: ${shared.splash.soundVolume}")
                }
                if (shared.splash.durationMs !in 1_800L..9_000L) {
                    recordFailure(failures, "iter=$iter forSharing duration out of range: ${shared.splash.durationMs}")
                }
                if (shared.intro.holdMs !in 0L..60_000L) {
                    recordFailure(failures, "iter=$iter forSharing holdMs out of range: ${shared.intro.holdMs}")
                }
                if (!shared.microFx.intensity.isFinite() || shared.microFx.intensity !in 0.2f..1.5f ||
                    !shared.microFx.glowIntensity.isFinite() || shared.microFx.glowIntensity !in 0.25f..1.6f ||
                    !shared.microFx.glowSpeed.isFinite() || shared.microFx.glowSpeed !in 0.4f..2f
                ) {
                    recordFailure(failures, "iter=$iter forSharing microFx not sanitized: ${shared.microFx}")
                }
                if (shared.activePresetId != original.activePresetId ||
                    shared.paletteOverride != original.paletteOverride
                ) {
                    recordFailure(failures, "iter=$iter forSharing lost theme selection/override")
                }
                if (original.splash.customAssetUri != "content://local/secret" ||
                    original.intro.labels != introLabels
                ) {
                    recordFailure(failures, "iter=$iter forSharing mutated the original config")
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter forSharing threw ${t::class.qualifiedName}: ${t.message}"
                )
            }

            try {
                val rawFx = MicroFxConfig(
                    scanlines = rnd.nextBoolean(),
                    chromaticEdge = rnd.nextBoolean(),
                    breathingGlow = rnd.nextBoolean(),
                    morphLoader = rnd.nextBoolean(),
                    intensity = rnd.adversarialFloat(),
                    glowIntensity = rnd.adversarialFloat(),
                    glowSpeed = rnd.adversarialFloat()
                )
                val safe = rawFx.validated()
                if (!safe.intensity.isFinite() || safe.intensity !in 0.2f..1.5f ||
                    !safe.glowIntensity.isFinite() || safe.glowIntensity !in 0.25f..1.6f ||
                    !safe.glowSpeed.isFinite() || safe.glowSpeed !in 0.4f..2f
                ) {
                    recordFailure(failures, "iter=$iter validated microFx out of range: $safe")
                }
                if (safe.scanlines != rawFx.scanlines || safe.chromaticEdge != rawFx.chromaticEdge ||
                    safe.breathingGlow != rawFx.breathingGlow || safe.morphLoader != rawFx.morphLoader ||
                    safe.glowPosition != rawFx.glowPosition
                ) {
                    recordFailure(failures, "iter=$iter validated changed non-numeric fields")
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter validated threw ${t::class.qualifiedName}: ${t.message}"
                )
            }
        }
        assertTrue(
            "ThemeTransfer surrogate/bidi/NUL/long-repeat fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 4. AppearanceRepository.importPackage malformed/deep/ReDoS JSON:
    //    no Throwable escape, atomic failure, sanitized success invariants.
    // ---------------------------------------------------------------------

    @Test(timeout = 60_000L)
    fun fuzz_RepositoryImport_ReDoS_LongRepeats_DeepNesting_UnicodeControl_NoCrash() {
        val rnd = Random(0x01D00 + 4)
        val failures = mutableListOf<String>()
        val dir = Files.createTempDirectory("sunaro_fuzz_c2early_t05_4").toFile()
        try {
            val repo = AppearanceRepository(JsonStore(dir))
            val malformedTemplates = listOf(
                "",
                " ",
                "\n",
                "\r\n",
                "\u0000",
                "\uFEFF",
                "null",
                "[]",
                "{}",
                "{",
                "}",
                "\"str\"",
                "123",
                "NaN",
                "Infinity",
                "(a+)+$",
                "{\"schema\":",
                "{\"schema\":0}",
                "{\"schema\":-1}",
                "{\"schema\":8}",
                "{\"schema\":2147483647}",
                "{\"schema\":\"7\"}",
                "{\"schema\":7,\"presets\":null}",
                "{\"schema\":7,\"presets\":[null]}",
                "{\"schema\":7,\"config\":[]}",
                "{\"schema\":7,\"config\":null}",
                "{\"schema\":7,\"config\":{\"schemaVersion\":0}}",
                "{\"schema\":7,\"config\":{\"schemaVersion\":999}}",
                "{\"schema\":7,\"presets\":[{\"id\":\"x\"}]}",
                "{\"schema\":7,\"config\":{\"schemaVersion\":7,\"activePresetId\":\"" +
                    "(a+)+$".repeat(64) + "\"}}",
                "{\"schema\":7,\"config\":{\"schemaVersion\":7,\"activePresetId\":\"" +
                    "a".repeat(4_096) + "\"}}",
                "{\"schema\":7,\"config\":{\"schemaVersion\":7,\"splash\":{\"lines\":[\"" +
                    "\u202E\u0000\uD800" + "\"]}}}",
                "{\"schema\":7,\"config\":{\"schemaVersion\":7,\"background\":{\"dim\":NaN}}}",
                "{\"schema\":7,\"config\":{\"schemaVersion\":7,\"background\":{\"dim\":9.5}, " +
                    "\"microFx\":{\"intensity\":99,\"glowIntensity\":-5,\"glowSpeed\":-1}," +
                    "\"splash\":{\"durationMs\":1,\"silhouetteHex\":\"nothex\"}," +
                    "\"intro\":{\"holdMs\":-9}}}"
            )

            val startNs = System.nanoTime()
            repeat(320) { iter ->
                val before = repo.config.value
                val beforeState = repo.saveState.value
                val raw: String = when (iter % 10) {
                    0 -> malformedTemplates[rnd.nextInt(malformedTemplates.size)]
                    1 -> rnd.adversarialString(64)
                    2 -> "(a+)+$".repeat(rnd.nextInt(1, 128))
                    3 -> "{\"schema\":7,\"unknown\":\"" +
                        "(a+)+$".repeat(rnd.nextInt(0, 32)) +
                        "\",\"pad\":\"" + "a".repeat(rnd.nextInt(0, 2_048)) + "\"}"
                    4 -> "{\"schema\":7,\"unknown\":" + deepNestedJson(
                        listOf(16, 64, 256, 1_024, 2_048)[rnd.nextInt(5)]
                    ) + "}"
                    5 -> buildString {
                        append("{\"schema\":7,\"x\":\"")
                        repeat(rnd.nextInt(1, 64)) {
                            append(ADVERSARIAL_TOKENS[rnd.nextInt(ADVERSARIAL_TOKENS.size)])
                                .append(rnd.nextInt(0, 0x10000).toChar())
                        }
                        append("\"}")
                    }
                    6 -> "{\"schema\":7,\"config\":{\"schemaVersion\":7,\"activePresetId\":\"" +
                        "(a+)+$".repeat(rnd.nextInt(1, 32)) + "\"}}"
                    7 -> {
                        val bad = listOf("\uD800", "\uDC00", "\u202E", "\u0000", "\u200B")[rnd.nextInt(5)]
                        val p = OfficialPresets.duskDaylight.copy(
                            id = "fz-$iter-$bad",
                            name = "name-$iter-$bad",
                            official = false
                        )
                        CoreJson.encodeToString(
                            AppearancePackage.serializer(),
                            AppearancePackage(schema = 7, presets = listOf(p), config = null)
                        )
                    }
                    8 -> CoreJson.encodeToString(
                        AppearancePackage.serializer(),
                        AppearancePackage(
                            schema = 7,
                            presets = listOf(
                                OfficialPresets.duskDaylight.copy(
                                    id = "fz-$iter",
                                    name = "name-$iter",
                                    official = false
                                )
                            ),
                            config = null
                        )
                    )
                    else -> "{\"schema\":7,\"presets\":[],\"config\":null}"
                }

                val result = try {
                    repo.importPackage(raw)
                } catch (t: Throwable) {
                    recordFailure(
                        failures,
                        "iter=$iter importPackage threw ${t::class.qualifiedName}: ${t.message} raw='${preview(raw)}'"
                    )
                    null
                }
                if (result == null) return@repeat

                if (result.isFailure) {
                    if (repo.config.value != before) {
                        recordFailure(
                            failures,
                            "iter=$iter failed import mutated config raw='${preview(raw)}'"
                        )
                    }
                    if (repo.saveState.value != beforeState) {
                        recordFailure(
                            failures,
                            "iter=$iter failed import changed saveState " +
                                "$beforeState -> ${repo.saveState.value} raw='${preview(raw)}'"
                        )
                    }
                } else {
                    val c = repo.config.value
                    if (c.schemaVersion != AppearanceConfig.CURRENT_SCHEMA_VERSION) {
                        recordFailure(failures, "iter=$iter imported schemaVersion=${c.schemaVersion}")
                    }
                    val ids = OfficialPresets.all.map { it.id } + c.customPresets.map { it.id }
                    if (c.activePresetId !in ids) {
                        recordFailure(
                            failures,
                            "iter=$iter activePresetId='${preview(c.activePresetId)}' not resolvable"
                        )
                    }
                    if (c.customPresets.any { it.official }) {
                        recordFailure(failures, "iter=$iter imported custom preset kept official=true")
                    }
                    c.paletteOverride.primary?.let {
                        if (!ColorMath.isValidHex(it)) {
                            recordFailure(failures, "iter=$iter invalid paletteOverride.primary stored")
                        }
                    }
                    c.paletteOverride.accent?.let {
                        if (!ColorMath.isValidHex(it)) {
                            recordFailure(failures, "iter=$iter invalid paletteOverride.accent stored")
                        }
                    }
                    c.paletteOverride.background?.let {
                        if (!ColorMath.isValidHex(it)) {
                            recordFailure(failures, "iter=$iter invalid paletteOverride.background stored")
                        }
                    }
                    if (!c.background.dim.isFinite() || c.background.dim !in 0f..0.85f) {
                        recordFailure(failures, "iter=$iter background.dim unsanitized: ${c.background.dim}")
                    }
                    if (!c.splash.soundVolume.isFinite() || c.splash.soundVolume !in 0f..1f ||
                        c.splash.durationMs !in 1_800L..9_000L ||
                        !ColorMath.isValidHex(c.splash.silhouetteHex)
                    ) {
                        recordFailure(failures, "iter=$iter splash fields unsanitized: ${c.splash}")
                    }
                    if (c.intro.holdMs !in 0L..60_000L) {
                        recordFailure(failures, "iter=$iter intro.holdMs unsanitized: ${c.intro.holdMs}")
                    }
                    if (!c.microFx.intensity.isFinite() || c.microFx.intensity !in 0.2f..1.5f ||
                        !c.microFx.glowIntensity.isFinite() || c.microFx.glowIntensity !in 0.25f..1.6f ||
                        !c.microFx.glowSpeed.isFinite() || c.microFx.glowSpeed !in 0.4f..2f
                    ) {
                        recordFailure(failures, "iter=$iter microFx unsanitized: ${c.microFx}")
                    }
                }
            }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            if (elapsedMs > 50_000L) {
                recordFailure(failures, "import fuzz loop took ${elapsedMs}ms (suspected hang/ReDoS)")
            }
            assertTrue(
                "Repository import ReDoS/control fuzz failures (${failures.size} shown):\n" +
                    failures.joinToString("\n"),
                failures.isEmpty()
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 5. DEFECT EXPOSURE: exportPackage emits raw unpaired UTF-16 surrogates,
    //    so UTF-8 file export loses/collides custom preset ids and names.
    // ---------------------------------------------------------------------

    @Test(timeout = 60_000L)
    fun fuzz_DefectExposure_RepositoryExport_UnpairedSurrogateLoss() {
        val rnd = Random(0x01D00 + 5)
        val dir = Files.createTempDirectory("sunaro_fuzz_c2early_t05_5").toFile()
        try {
            val repo = AppearanceRepository(JsonStore(dir))
            val failures = mutableListOf<String>()
            val badUnits = listOf("\uD800", "\uDBFF", "\uDC00", "\uDFFF", "\uD83D", "\uDE00")

            repeat(300) { iter ->
                val bad = badUnits[(iter + rnd.nextInt(badUnits.size)) % badUnits.size]
                val id = "custom.fz-$iter-$bad"
                val name = "fz-$iter-$bad"
                val preset = OfficialPresets.duskDaylight.copy(
                    id = id,
                    name = name,
                    official = false
                )
                try {
                    repo.update {
                        it.copy(
                            customPresets = listOf(preset),
                            activePresetId = id
                        )
                    }
                } catch (t: Throwable) {
                    recordFailure(
                        failures,
                        "iter=$iter update threw ${t::class.qualifiedName}: ${t.message}"
                    )
                    return@repeat
                }

                val exported = try {
                    repo.exportPackage()
                } catch (t: Throwable) {
                    recordFailure(
                        failures,
                        "iter=$iter exportPackage threw ${t::class.qualifiedName}: ${t.message}"
                    )
                    ""
                }
                if (exported.isEmpty()) return@repeat

                val badIndex = firstUnpairedSurrogateIndex(exported)
                if (badIndex >= 0) {
                    recordFailure(
                        failures,
                        "iter=$iter exportPackage contains raw unpaired surrogate at index=$badIndex " +
                            "(id='${preview(id)}', name='${preview(name)}')"
                    )
                }
                val utf8Bytes = try {
                    exported.toByteArray(Charsets.UTF_8)
                } catch (t: Throwable) {
                    recordFailure(
                        failures,
                        "iter=$iter UTF-8 encode threw ${t::class.qualifiedName}: ${t.message}"
                    )
                    return@repeat
                }
                val roundTripped = String(utf8Bytes, Charsets.UTF_8)
                if (roundTripped != exported) {
                    recordFailure(
                        failures,
                        "iter=$iter exportPackage is not UTF-8 lossless; lone surrogate became replacement text"
                    )
                }
            }

            assertTrue(
                "DEFECT EXPOSURE (P2): exportPackage emits raw unpaired surrogates and loses them on UTF-8 export " +
                    "(${failures.size} shown):\n" + failures.joinToString("\n"),
                failures.isEmpty()
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 6. DEFECT EXPOSURE: Unicode case-fold brand overwrite, control/bidi-only
    //    preset names/ids accepted by validatePreset, and C0-separator-wrapped
    //    hex accepted/preserved without canonicalization.
    // ---------------------------------------------------------------------

    @Test(timeout = 120_000L)
    fun fuzz_DefectExposure_BrandCaseFold_PresetControl_And_HexControls() {
        val rnd = Random(0x01D00 + 6)
        val brandFailures = mutableListOf<String>()
        val presetFailures = mutableListOf<String>()
        val hexFailures = mutableListOf<String>()
        val brandDir = Files.createTempDirectory("sunaro_fuzz_c2early_t05_6_brand").toFile()
        val presetDir = Files.createTempDirectory("sunaro_fuzz_c2early_t05_6_preset").toFile()
        try {
            val confusableBrands = listOf(
                "\u017Funaro",
                "\u017FUNARO",
                "|||\u017Funaro",
                "|||\u017FUNARO"
            )
            val invisibleNames = listOf(
                "\u0000",
                "\u0007",
                "\u200B",
                "\u202E\u202C",
                "\u2066\u2069",
                "\uFEFF"
            )

            repeat(300) { iter ->
                // (a) User-defined brand using non-ASCII long-s must not be migrated as stock "Sunaro".
                val brand = confusableBrands[iter % confusableBrands.size]
                try {
                    val store = JsonStore(brandDir)
                    val wrote = store.write(
                        "appearance",
                        AppearanceConfig.serializer(),
                        AppearanceConfig(
                            schemaVersion = 7,
                            intro = IntroPanelConfig(labels = IntroLabels(brand = brand))
                        )
                    )
                    if (!wrote) {
                        if (brandFailures.size < 6) {
                            brandFailures += "iter=$iter fixture write returned false"
                        }
                    } else {
                        val loaded = AppearanceRepository(store).config.value.intro.labels.brand
                        if (loaded != brand && brandFailures.size < 6) {
                            brandFailures += "iter=$iter brand='${preview(brand)}' overwritten to '${preview(loaded)}'"
                        }
                    }
                } catch (t: Throwable) {
                    if (brandFailures.size < 6) {
                        brandFailures += "iter=$iter brand load threw ${t::class.qualifiedName}: ${t.message}"
                    }
                }

                // (b) NUL/control/bidi-only preset name (and sometimes id) must not pass validation.
                val badName = invisibleNames[iter % invisibleNames.size]
                val idPart = if (iter % 2 == 0) "fz-$iter" else "fz-$iter-$badName"
                try {
                    File(presetDir, "appearance.json").delete()
                    File(presetDir, "appearance.json.tmp").delete()
                    File(presetDir, "appearance.json.bak").delete()
                    val repo = AppearanceRepository(JsonStore(presetDir))
                    val preset = OfficialPresets.duskDaylight.copy(
                        id = idPart,
                        name = badName,
                        official = false
                    )
                    val raw = CoreJson.encodeToString(
                        AppearancePackage.serializer(),
                        AppearancePackage(schema = 7, presets = listOf(preset), config = null)
                    )
                    val result = repo.importPackage(raw)
                    if (result.isSuccess) {
                        val stored = repo.config.value.customPresets.lastOrNull()
                        val storedName = stored?.name ?: ""
                        if (presetFailures.size < 6) {
                            presetFailures += "iter=$iter accepted control/bidi preset name='${preview(badName)}' " +
                                "id='${preview(idPart)}' storedNameHasControl=${hasIsoControlOrBidiFormat(storedName)}"
                        }
                    }
                } catch (t: Throwable) {
                    if (presetFailures.size < 6) {
                        presetFailures += "iter=$iter import threw ${t::class.qualifiedName}: ${t.message}"
                    }
                }

                // (c) U+001C..U+001F are C0 control separators, not valid hex decoration.
                val hex = "#" + rnd.nextHexDigits(6)
                val wrapped = "\u001C" + hex + "\u001D"
                try {
                    if (ColorMath.isValidHex(wrapped) && hexFailures.size < 6) {
                        hexFailures += "iter=$iter isValidHex accepted C0-separator wrapped '${preview(wrapped)}'"
                    }
                } catch (t: Throwable) {
                    if (hexFailures.size < 6) {
                        hexFailures += "iter=$iter isValidHex threw ${t::class.qualifiedName}: ${t.message}"
                    }
                }
            }

            val all = mutableListOf<String>()
            if (brandFailures.isNotEmpty()) {
                all += "[brand-unicode-casefold]"
                all += brandFailures
            }
            if (presetFailures.isNotEmpty()) {
                all += "[preset-control-bidi-validation]"
                all += presetFailures
            }
            if (hexFailures.isNotEmpty()) {
                all += "[hex-c0-control-boundary]"
                all += hexFailures
            }
            assertTrue(
                "DEFECT EXPOSURE (P2) boundary defects (${all.size} lines shown):\n" + all.joinToString("\n"),
                all.isEmpty()
            )
        } finally {
            brandDir.deleteRecursively()
            presetDir.deleteRecursively()
        }
    }
}
