// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.appearance.AmbientStyle
import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.appearance.AppearancePackage
import io.sunaro.app.appearance.AppearanceRepository
import io.sunaro.app.appearance.AppearanceSaveState
import io.sunaro.app.appearance.BackgroundConfig
import io.sunaro.app.appearance.BackgroundKind
import io.sunaro.app.appearance.ColorMath
import io.sunaro.app.appearance.GlowPosition
import io.sunaro.app.appearance.IntroLabels
import io.sunaro.app.appearance.IntroPanelConfig
import io.sunaro.app.appearance.MicroFxConfig
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.appearance.OfficialSplashCaptions
import io.sunaro.app.appearance.PaletteOverride
import io.sunaro.app.appearance.ShapeSpec
import io.sunaro.app.appearance.SilhouetteRim
import io.sunaro.app.appearance.SplashConfig
import io.sunaro.app.appearance.SplashStyle
import io.sunaro.app.appearance.SpiritLook
import io.sunaro.app.appearance.SpiritMotion
import io.sunaro.app.appearance.SpiritStyle
import io.sunaro.app.appearance.ThemeMode
import io.sunaro.app.appearance.ThemePalette
import io.sunaro.app.appearance.ThemePreset
import io.sunaro.app.appearance.forSharing
import io.sunaro.app.appearance.validated
import io.sunaro.app.appearance.withLocalAssets
import io.sunaro.app.core.brain.Ring
import io.sunaro.app.core.brain.WindSpirit as CoreWindSpirit
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.CorePrettyJson
import io.sunaro.app.core.store.JsonStore
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * T05_AppearanceColorMath fuzz suite.
 *
 * Targets:
 * - AppearanceConfig.kt / ThemeModels.kt / OfficialPresets.kt
 * - ColorMath.kt
 * - ThemeTransfer.kt
 * - AppearanceRepository.kt (import/export, validation, migration, persistence)
 *
 * No Android Framework class (Context/Bitmap/Uri/Log) is instantiated here.
 * JsonStore is created through its JVM File-based internal constructor.
 */
class Fuzz_T05_AppearanceColorMath_Test {

    private companion object {
        const val BASE_SEED = 0x0507

        val HEX6 = Regex("^#[0-9A-F]{6}$")
        val HEX8 = Regex("^#[0-9A-F]{8}$")

        val WEIRD_TOKENS = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001b", "\u007f",
            "\u3000", "\u202E", "\u202A\u200F", "\uFEFF", "\uFFFD",
            "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
            "死", "暮色 · 晨光", "../../etc/passwd", "..\\..\\windows\\system32",
            "file:///etc/hosts", "content://secret/asset", "javascript:alert(1)",
            "#FFFFFF", "##FFFFFF", "#12345", "#1234567", "#GGGGGG", "NaN", "Infinity",
            "999999999999999999999999999999999999", "-9223372036854775808",
            "\"", "\\", "{}", "[]"
        )

        val SPECIAL_FLOATS = listOf(
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            Float.MAX_VALUE,
            -Float.MAX_VALUE,
            Float.MIN_VALUE,
            -Float.MIN_VALUE,
            0f,
            -0.0f,
            1f,
            -1f
        )
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private fun recordFailure(failures: MutableList<String>, message: String) {
        if (failures.size < 16) failures += message
    }

    private fun Random.nextWeirdString(maxLen: Int): String {
        val target = if (maxLen <= 0) 0 else nextInt(maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard < target + 8) {
            guard++
            when (nextInt(18)) {
                0 -> sb.append(nextInt(0, 0x20).toChar())
                1 -> sb.append('\u0000')
                2 -> sb.append("😀")
                3 -> sb.append(if (nextBoolean()) '\uD83D' else '\uDE00')
                4 -> sb.append("\u202E")
                5 -> sb.append("\u3000")
                6, 7 -> sb.append(WEIRD_TOKENS[nextInt(WEIRD_TOKENS.size)])
                8 -> sb.append("../")
                9 -> sb.append("\\\\")
                else -> sb.append(nextInt(0x20, 0x7F).toChar())
            }
        }
        return if (sb.length > maxLen) sb.substring(0, maxLen) else sb.toString()
    }

    private fun Random.nextHexDigits(count: Int): String {
        val alphabet = "0123456789abcdefABCDEF"
        val sb = StringBuilder(count)
        repeat(count) { sb.append(alphabet[nextInt(alphabet.length)]) }
        return sb.toString()
    }

    private fun Random.nextHexish(): String = when (nextInt(10)) {
        0 -> "#" + nextHexDigits(6)
        1 -> nextHexDigits(6)
        2 -> "#" + nextHexDigits(8)
        3 -> nextHexDigits(8)
        4 -> "#" + nextHexDigits(7)
        5 -> "#" + nextHexDigits(5)
        6 -> listOf("#GGGGGG", "##A1B2C3", "red", "", " ", "#FFFFFF\u0000", "#😀😀😀")[nextInt(7)]
        7 -> nextWeirdString(16)
        8 -> "#" + nextHexDigits(6).lowercase()
        else -> listOf("#000000", "#FFFFFF", "#ffffffff", "#A1B2C3D4")[nextInt(4)]
    }

    private fun Random.nextMutatedFloat(): Float = when (nextInt(5)) {
        0 -> SPECIAL_FLOATS[nextInt(SPECIAL_FLOATS.size)]
        1 -> nextFloat() * 10f - 5f
        2 -> nextDouble(-1e6, 1e6).toFloat()
        3 -> listOf(-0.0f, 0.0f, 1.0f, -1.0f)[nextInt(4)]
        else -> nextFloat()
    }

    /** Keeps valid surrogate pairs (emoji) but replaces lone surrogates so JSON text round-trips. */
    private fun sanitizeSurrogates(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1])) {
                sb.append(c).append(s[i + 1])
                i += 2
            } else if (Character.isHighSurrogate(c) || Character.isLowSurrogate(c)) {
                sb.append('\uFFFD')
                i++
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun jsonLog(raw: String): String =
        raw.take(100).map { if (it.code in 0x20..0x7E) it else '?' }.joinToString("")

    private fun randomRect(rand: Random): ShapeSpec =
        ShapeSpec(
            capsuleDp = rand.nextInt(0, 2000),
            cardDp = rand.nextInt(0, 2000),
            inputDp = rand.nextInt(0, 2000)
        )

    private fun presetProblems(p: ThemePreset): List<String> {
        val out = mutableListOf<String>()
        fun paletteProblems(
            label: String,
            palette: ThemePalette,
            edgeA: String,
            edgeB: String,
            aurora: List<String>,
            moodTints: Map<String, String>
        ) {
            val hexFields = linkedMapOf(
                "$label.background" to palette.background,
                "$label.surface" to palette.surface,
                "$label.surfaceVariant" to palette.surfaceVariant,
                "$label.primary" to palette.primary,
                "$label.secondary" to palette.secondary,
                "$label.accent" to palette.accent,
                "$label.onBackground" to palette.onBackground,
                "$label.onSurface" to palette.onSurface,
                "$label.muted" to palette.muted,
                "$label.outline" to palette.outline,
                "$label.telemetry" to palette.telemetry,
                "$label.error" to palette.error,
                "$label.comfortTint" to palette.comfortTint,
                "$label.edgeA" to edgeA,
                "$label.edgeB" to edgeB
            )
            aurora.forEachIndexed { i, v -> hexFields["$label.aurora[$i]"] = v }
            moodTints.forEach { (k, v) -> hexFields["$label.moodTints[$k]"] = v }
            hexFields.forEach { (k, v) ->
                if (!ColorMath.isValidHex(v)) out += "$k is not a valid hex: '$v'"
            }
            if (aurora.size < 2) out += "$label.aurora has fewer than 2 entries: ${aurora.size}"
        }
        if (p.id.isBlank()) out += "blank id"
        if (p.name.isBlank()) out += "blank name"
        if (!p.glow.isFinite() || p.glow !in 0f..1f) out += "glow out of range: ${p.glow}"
        if (p.blurDp < 0) out += "negative blurDp: ${p.blurDp}"
        if (minOf(p.shape.capsuleDp, p.shape.cardDp, p.shape.inputDp) < 0) out += "negative shape: ${p.shape}"
        paletteProblems("base", p.palette, p.edgeA, p.edgeB, p.aurora, p.moodTints)
        p.light?.let { l ->
            if (!l.glow.isFinite() || l.glow !in 0f..1f) out += "light glow out of range: ${l.glow}"
            paletteProblems("light", l.palette, l.edgeA, l.edgeB, l.aurora, l.moodTints)
        }
        return out
    }

    private fun deepNestedJson(depth: Int, rand: Random): String {
        val sb = StringBuilder("{\"schema\":7,\"unknown\":")
        val closers = StringBuilder()
        repeat(depth) {
            if (rand.nextBoolean()) {
                sb.append("[")
                closers.append("]")
            } else {
                sb.append("{\"k\":")
                closers.append("}")
            }
        }
        sb.append("\"v\"")
        for (i in closers.lastIndex downTo 0) sb.append(closers[i])
        sb.append("}")
        return sb.toString()
    }

    // ---------------------------------------------------------------------
    // 1. ColorMath hex parsing / hue / finite conversion
    // ---------------------------------------------------------------------

    @Test
    fun fuzzColorMath_parsingHueAndToHex_finiteInvariants() {
        val rand = Random(BASE_SEED + 1)
        val failures = mutableListOf<String>()
        val nastyStrings = WEIRD_TOKENS + listOf(
            "\u0000#FFFFFF", "#FFFFFF\u0000", "#FFFFFF\n", "\t#ffffffff\r",
            "#１２３４５６", "#ABCDEF", "#abcdef", "#ABCDEF12", "#abcdef12",
            "##ABCDEF", "##ffffffff", "#" + "F".repeat(1000)
        )

        repeat(500) { iter ->
            val raw = when (iter % 6) {
                0 -> nastyStrings[rand.nextInt(nastyStrings.size)]
                1 -> rand.nextWeirdString(rand.nextInt(0, 120))
                2 -> "#" + rand.nextHexDigits(6)
                3 -> rand.nextHexDigits(6)
                4 -> "#" + rand.nextHexDigits(8)
                else -> rand.nextWeirdString(rand.nextInt(1, 20))
            }
            val valid = try {
                ColorMath.isValidHex(raw)
            } catch (t: Throwable) {
                recordFailure(failures, "iter=$iter isValidHex threw ${t::class.simpleName} raw='${jsonLog(raw)}'")
                false
            }
            val parsed = try {
                ColorMath.parseHex(raw, -1L)
            } catch (t: Throwable) {
                recordFailure(failures, "iter=$iter parseHex threw ${t::class.simpleName} raw='${jsonLog(raw)}'")
                -2L
            }
            if (valid) {
                if (parsed == -1L || parsed !in 0L..0xFFFFFFFFL) {
                    recordFailure(failures, "iter=$iter isValidHex=true but parseHex=$parsed raw='${jsonLog(raw)}'")
                }
                val low = try { ColorMath.toHex(parsed, false) } catch (t: Throwable) {
                    recordFailure(failures, "iter=$iter toHex(low) threw $t"); null
                }
                val full = try { ColorMath.toHex(parsed, true) } catch (t: Throwable) {
                    recordFailure(failures, "iter=$iter toHex(full) threw $t"); null
                }
                if (low != null && !HEX6.matches(low)) {
                    recordFailure(failures, "iter=$iter toHex(low) invalid format '$low'")
                }
                if (full != null && !HEX8.matches(full)) {
                    recordFailure(failures, "iter=$iter toHex(full) invalid format '$full'")
                }
            } else if (parsed != -1L) {
                recordFailure(failures, "iter=$iter isValidHex=false but parseHex did not return fallback: $parsed raw='${jsonLog(raw)}'")
            }

            val hue = try {
                ColorMath.hueOf(raw)
            } catch (t: Throwable) {
                recordFailure(failures, "iter=$iter hueOf threw ${t::class.simpleName} raw='${jsonLog(raw)}'")
                Float.NaN
            }
            if (!hue.isFinite() || hue < 0f || hue >= 360f) {
                recordFailure(failures, "iter=$iter hueOf out of [0,360): $hue raw='${jsonLog(raw)}'")
            }

            val argb = rand.nextLong()
            try {
                val low = ColorMath.toHex(argb, false)
                val full = ColorMath.toHex(argb, true)
                if (!HEX6.matches(low)) recordFailure(failures, "iter=$iter toHex($argb,false)='$low'")
                if (!HEX8.matches(full)) recordFailure(failures, "iter=$iter toHex($argb,true)='$full'")
            } catch (t: Throwable) {
                recordFailure(failures, "iter=$iter toHex(argb=$argb) threw $t")
            }

            val base = if (iter % 2 == 0) "#" + rand.nextHexDigits(6) else raw
            val newHue = listOf(
                0f, 360f, -360f, 720.5f, -0.0f, Float.MAX_VALUE, -Float.MAX_VALUE,
                rand.nextFloat() * 1000f - 500f,
                if (rand.nextBoolean()) 1e20f else -1e20f
            )[rand.nextInt(9)]
            try {
                val out = ColorMath.withHue(base, newHue, rand.nextFloat(), rand.nextFloat())
                if (!HEX6.matches(out)) {
                    recordFailure(failures, "iter=$iter withHue(base='${jsonLog(base)}',hue=$newHue) invalid='$out'")
                }
            } catch (t: Throwable) {
                recordFailure(failures, "iter=$iter withHue finite parameters threw ${t::class.simpleName}: ${t.message}")
            }

            val h = listOf(0f, 60f, 120f, 180f, 240f, 300f, 359.999f, rand.nextFloat() * 720f - 360f)[rand.nextInt(8)]
            try {
                val out = ColorMath.hsvToHex(h, rand.nextFloat(), rand.nextFloat())
                if (!HEX6.matches(out)) {
                    recordFailure(failures, "iter=$iter hsvToHex valid params invalid='$out'")
                } else if ((ColorMath.parseHex(out) ushr 24) != 0xFFL) {
                    recordFailure(failures, "iter=$iter hsvToHex produced non-opaque alpha '$out'")
                }
            } catch (t: Throwable) {
                recordFailure(failures, "iter=$iter hsvToHex valid params threw ${t::class.simpleName}: ${t.message}")
            }
        }
        assertTrue(
            "ColorMath finite fuzz failures (${failures.size} shown):\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 2. ColorMath non-finite / extreme float inputs
    // ---------------------------------------------------------------------

    @Test
    fun fuzzColorMath_nonFiniteAndExtremeFloats_mustNotCrash() {
        val rand = Random(BASE_SEED + 2)
        val failures = mutableListOf<String>()

        repeat(400) { iter ->
            val base = "#" + rand.nextHexDigits(6)
            val hue = if (iter % 4 == 0) SPECIAL_FLOATS[rand.nextInt(SPECIAL_FLOATS.size)]
            else listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, rand.nextFloat() * 720f - 360f)[rand.nextInt(4)]
            val sat = if (iter % 3 == 0) SPECIAL_FLOATS[rand.nextInt(SPECIAL_FLOATS.size)]
            else if (iter % 3 == 1) rand.nextFloat() * 4f - 2f else rand.nextFloat()
            val value = if (iter % 3 == 1) SPECIAL_FLOATS[rand.nextInt(SPECIAL_FLOATS.size)]
            else if (iter % 3 == 2) rand.nextFloat() * 4f - 2f else rand.nextFloat()

            try {
                val out = ColorMath.withHue(base, hue, sat, value)
                if (!HEX6.matches(out)) {
                    recordFailure(failures, "iter=$iter withHue(base=$base,hue=$hue,sat=$sat,value=$value) invalid='$out'")
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter withHue(base=$base,hue=$hue,sat=$sat,value=$value) threw " +
                        "${t::class.simpleName}: ${t.message}"
                )
            }

            try {
                val out = ColorMath.hsvToHex(hue, sat, value)
                if (!HEX6.matches(out)) {
                    recordFailure(failures, "iter=$iter hsvToHex(hue=$hue,sat=$sat,value=$value) invalid='$out'")
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter hsvToHex(hue=$hue,sat=$sat,value=$value) threw " +
                        "${t::class.simpleName}: ${t.message}"
                )
            }
        }
        assertTrue(
            "ColorMath non-finite/extreme fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 3. ThemeTransfer privacy/ranges and MicroFx/Splash validation
    // ---------------------------------------------------------------------

    @Test
    fun fuzzThemeTransfer_privacyAndRangeSanitization() {
        val rand = Random(BASE_SEED + 3)
        val failures = mutableListOf<String>()

        repeat(300) { iter ->
            val customAsset = rand.nextWeirdString(40).ifBlank { "../asset" }
            val customAudio = rand.nextWeirdString(40)
            val importedLines = when (rand.nextInt(4)) {
                0 -> OfficialSplashCaptions.CLASSIC_EN
                1 -> OfficialSplashCaptions.COMPANION_ZH
                2 -> emptyList()
                else -> List(rand.nextInt(1, 4)) { rand.nextWeirdString(30) }
            }
            val localLines = when (rand.nextInt(4)) {
                0 -> OfficialSplashCaptions.CLASSIC_EN
                1 -> OfficialSplashCaptions.COMPANION_ZH
                2 -> emptyList()
                else -> List(rand.nextInt(1, 4)) { rand.nextWeirdString(30) }
            }
            val localOfficial = localLines == OfficialSplashCaptions.CLASSIC_EN ||
                localLines == OfficialSplashCaptions.COMPANION_ZH
            val importedOfficial = importedLines == OfficialSplashCaptions.CLASSIC_EN ||
                importedLines == OfficialSplashCaptions.COMPANION_ZH
            val localHasAudio = rand.nextBoolean()
            val local = SplashConfig(
                enabled = rand.nextBoolean(),
                style = SplashStyle.entries[rand.nextInt(SplashStyle.entries.size)],
                lines = localLines,
                silhouetteHex = if (rand.nextBoolean()) "#" + rand.nextHexDigits(8) else rand.nextWeirdString(12),
                rim = SilhouetteRim.entries[rand.nextInt(SilhouetteRim.entries.size)],
                customAssetUri = if (rand.nextBoolean()) customAsset else null,
                soundEnabled = rand.nextBoolean(),
                soundVolume = rand.nextFloat(), // healthy recipient value in [0,1)
                customAudioUri = if (localHasAudio) customAudio.ifBlank { "content://local/audio" } else null,
                durationMs = listOf(Long.MIN_VALUE, Long.MAX_VALUE, -1L, 0L, 1799L, 1800L, 9001L, rand.nextLong())[rand.nextInt(8)],
                tapToSkip = rand.nextBoolean()
            )
            val importedVolume = when (rand.nextInt(6)) {
                0 -> Float.NaN
                1 -> Float.POSITIVE_INFINITY
                2 -> Float.NEGATIVE_INFINITY
                3 -> -0.5f
                4 -> 1.5f
                else -> rand.nextFloat() * 2f - 0.5f
            }
            val importedDuration = listOf(
                Long.MIN_VALUE, Long.MAX_VALUE, -1L, 0L, 1799L, 1800L, 9001L, rand.nextLong()
            )[rand.nextInt(8)]
            val importedAsset = if (rand.nextBoolean()) "../../imported" else "file:///secret/asset"
            val importedAudio = "file:///secret/audio"
            val imported = SplashConfig(
                enabled = rand.nextBoolean(),
                style = SplashStyle.entries[rand.nextInt(SplashStyle.entries.size)],
                lines = importedLines,
                silhouetteHex = if (rand.nextBoolean()) "#" + rand.nextHexDigits(6) else rand.nextWeirdString(10),
                rim = SilhouetteRim.entries[rand.nextInt(SilhouetteRim.entries.size)],
                customAssetUri = importedAsset,
                soundEnabled = rand.nextBoolean(),
                soundVolume = importedVolume,
                customAudioUri = importedAudio,
                durationMs = importedDuration,
                tapToSkip = rand.nextBoolean()
            )

            try {
                val out = imported.withLocalAssets(local)
                if (out.customAssetUri != local.customAssetUri) {
                    recordFailure(failures, "iter=$iter asset uri leaked: ${out.customAssetUri}")
                }
                if (out.customAudioUri != local.customAudioUri) {
                    recordFailure(failures, "iter=$iter audio uri leaked: ${out.customAudioUri}")
                }
                val expectedSil = if (ColorMath.isValidHex(imported.silhouetteHex)) imported.silhouetteHex else local.silhouetteHex
                if (out.silhouetteHex != expectedSil) {
                    recordFailure(failures, "iter=$iter silhouette expected=$expectedSil got=${out.silhouetteHex}")
                }
                if (out.durationMs !in 1_800L..9_000L) {
                    recordFailure(failures, "iter=$iter duration not clamped: ${out.durationMs}")
                }
                if (local.customAudioUri == null) {
                    if (!out.soundVolume.isFinite() || out.soundVolume !in 0f..1f) {
                        recordFailure(
                            failures,
                            "iter=$iter soundVolume not sanitized: imported=$importedVolume -> out=${out.soundVolume}"
                        )
                    }
                } else if (out.soundVolume != local.soundVolume) {
                    recordFailure(failures, "iter=$iter local audio volume overwritten: ${out.soundVolume}")
                }
                val expectedLines = if (localOfficial && importedOfficial) importedLines else localLines
                if (out.lines != expectedLines) {
                    recordFailure(failures, "iter=$iter lines rule broken: out=${out.lines.size} expected=${expectedLines.size}")
                }
                val expectedSoundEnabled = if (local.customAudioUri == null) imported.soundEnabled else local.soundEnabled
                if (out.soundEnabled != expectedSoundEnabled) {
                    recordFailure(failures, "iter=$iter soundEnabled expected=$expectedSoundEnabled got=${out.soundEnabled}")
                }
                if (out.enabled != imported.enabled || out.style != imported.style || out.rim != imported.rim ||
                    out.tapToSkip != imported.tapToSkip
                ) {
                    recordFailure(failures, "iter=$iter non-local styling field was not copied from imported config")
                }
            } catch (t: Throwable) {
                recordFailure(failures, "iter=$iter withLocalAssets threw ${t::class.simpleName}: ${t.message}")
            }

            try {
                val introLabels = IntroLabels(
                    brand = rand.nextWeirdString(20),
                    status = rand.nextWeirdString(20),
                    action = rand.nextWeirdString(20),
                    sequence = List(rand.nextInt(0, 4)) { rand.nextWeirdString(12) }
                )
                val original = AppearanceConfig(
                    onboardingCompleted = true,
                    activePresetId = if (iter % 3 == 0) OfficialPresets.ID_HOLO_RAIN else "custom." + rand.nextWeirdString(20),
                    paletteOverride = PaletteOverride(
                        primary = rand.nextHexish(),
                        accent = rand.nextHexish(),
                        background = rand.nextHexish()
                    ),
                    splash = imported.copy(
                        customAssetUri = "content://local/secret",
                        customAudioUri = "file:///secret/" + rand.nextWeirdString(12),
                        lines = importedLines
                    ),
                    intro = IntroPanelConfig(
                        enabled = rand.nextBoolean(),
                        holdMs = rand.nextLong(),
                        labels = introLabels
                    ),
                    background = BackgroundConfig(
                        kind = BackgroundKind.entries[rand.nextInt(BackgroundKind.entries.size)],
                        imageUri = "content://secret/img/" + rand.nextWeirdString(12),
                        dim = rand.nextFloat()
                    ),
                    microFx = MicroFxConfig(
                        scanlines = rand.nextBoolean(),
                        chromaticEdge = rand.nextBoolean(),
                        breathingGlow = rand.nextBoolean(),
                        morphLoader = rand.nextBoolean(),
                        intensity = rand.nextMutatedFloat(),
                        glowIntensity = rand.nextMutatedFloat(),
                        glowSpeed = rand.nextMutatedFloat(),
                        glowPosition = GlowPosition.entries[rand.nextInt(GlowPosition.entries.size)]
                    ),
                    avatarPickerDiscovered = true,
                    ring = if (rand.nextBoolean()) Ring.entries[rand.nextInt(Ring.entries.size)] else null,
                    spirit = CoreWindSpirit.entries[rand.nextInt(CoreWindSpirit.entries.size)],
                    spiritStyles = mapOf(
                        CoreWindSpirit.SOLANO to SpiritStyle(
                            SpiritLook.entries[rand.nextInt(SpiritLook.entries.size)],
                            SpiritMotion.entries[rand.nextInt(SpiritMotion.entries.size)]
                        )
                    )
                )
                val shared = original.forSharing()
                if (shared.onboardingCompleted) recordFailure(failures, "iter=$iter forSharing leaked onboardingCompleted")
                if (shared.avatarPickerDiscovered) recordFailure(failures, "iter=$iter forSharing leaked avatarPickerDiscovered")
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
                if (shared.background != BackgroundConfig(dim = original.background.dim)) {
                    recordFailure(failures, "iter=$iter forSharing leaked background kind/uri")
                }
                if (shared.schemaVersion != AppearanceConfig.CURRENT_SCHEMA_VERSION) {
                    recordFailure(failures, "iter=$iter forSharing schemaVersion=${shared.schemaVersion}")
                }
                if (shared.activePresetId != original.activePresetId ||
                    shared.paletteOverride != original.paletteOverride
                ) {
                    recordFailure(failures, "iter=$iter forSharing lost theme selection/override")
                }
                if (original.splash.customAssetUri == null || original.intro.labels != introLabels) {
                    recordFailure(failures, "iter=$iter forSharing mutated the original config")
                }
            } catch (t: Throwable) {
                recordFailure(failures, "iter=$iter forSharing threw ${t::class.simpleName}: ${t.message}")
            }

            val rawFx = MicroFxConfig(
                scanlines = rand.nextBoolean(),
                chromaticEdge = rand.nextBoolean(),
                breathingGlow = rand.nextBoolean(),
                morphLoader = rand.nextBoolean(),
                intensity = rand.nextMutatedFloat(),
                glowIntensity = rand.nextMutatedFloat(),
                glowSpeed = rand.nextMutatedFloat(),
                glowPosition = GlowPosition.entries[rand.nextInt(GlowPosition.entries.size)]
            )
            try {
                val out = rawFx.validated()
                if (!out.intensity.isFinite() || out.intensity !in 0.2f..1.5f) {
                    recordFailure(failures, "iter=$iter validated intensity=${out.intensity} from ${rawFx.intensity}")
                }
                if (!out.glowIntensity.isFinite() || out.glowIntensity !in 0.25f..1.6f) {
                    recordFailure(failures, "iter=$iter validated glowIntensity=${out.glowIntensity} from ${rawFx.glowIntensity}")
                }
                if (!out.glowSpeed.isFinite() || out.glowSpeed !in 0.4f..2f) {
                    recordFailure(failures, "iter=$iter validated glowSpeed=${out.glowSpeed} from ${rawFx.glowSpeed}")
                }
                if (out.scanlines != rawFx.scanlines || out.chromaticEdge != rawFx.chromaticEdge ||
                    out.breathingGlow != rawFx.breathingGlow || out.morphLoader != rawFx.morphLoader ||
                    out.glowPosition != rawFx.glowPosition
                ) {
                    recordFailure(failures, "iter=$iter validated changed non-numeric fields")
                }
            } catch (t: Throwable) {
                recordFailure(failures, "iter=$iter validated threw ${t::class.simpleName}: ${t.message}")
            }
        }
        assertTrue(
            "ThemeTransfer/MicroFx fuzz failures (${failures.size} shown):\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 4. OfficialPresets + AppearanceConfig serialization round-trips
    // ---------------------------------------------------------------------

    @Test
    fun fuzzOfficialPresets_andAppearanceConfig_serializationRoundTrip() {
        val rand = Random(BASE_SEED + 4)
        val failures = mutableListOf<String>()

        val ids = OfficialPresets.all.map { it.id }
        if (ids.size != ids.toSet().size) recordFailure(failures, "duplicate official preset ids: $ids")
        val expectedIds = setOf(
            OfficialPresets.ID_DUSK,
            OfficialPresets.ID_DUSK_DAYLIGHT,
            OfficialPresets.ID_HOLO_RAIN,
            OfficialPresets.ID_MIDNIGHT_AMBER,
            OfficialPresets.ID_MATERIAL_YOU,
            OfficialPresets.ID_MINIMAL_LIGHT
        )
        if (ids.toSet() != expectedIds) recordFailure(failures, "official ids mismatch: $ids")
        OfficialPresets.all.forEach { preset ->
            if (!preset.official) recordFailure(failures, "official preset ${preset.id} has official=false")
            presetProblems(preset).forEach { recordFailure(failures, "official preset ${preset.id}: $it") }
            try {
                val json = CoreJson.encodeToString(ThemePreset.serializer(), preset)
                val back = CoreJson.decodeFromString(ThemePreset.serializer(), json)
                if (back != preset) recordFailure(failures, "official preset ${preset.id} JSON roundtrip mismatch")
            } catch (t: Throwable) {
                recordFailure(failures, "official preset ${preset.id} JSON roundtrip threw $t")
            }
        }
        if (OfficialPresets.dusk.palette != OfficialPresets.duskDaylight.palette ||
            OfficialPresets.dusk.light != null
        ) {
            recordFailure(failures, "dusk should share duskDaylight base palette with light=null")
        }

        repeat(250) { iter ->
            val base = OfficialPresets.all[rand.nextInt(OfficialPresets.all.size)]
            val lightSource = base.light ?: OfficialPresets.duskDaylight.light
            val poly = base.copy(
                id = sanitizeSurrogates("fuzz-$iter-" + rand.nextWeirdString(10)),
                name = sanitizeSurrogates(rand.nextWeirdString(20)).ifBlank { "n-$iter" },
                official = rand.nextBoolean(),
                mode = ThemeMode.entries[rand.nextInt(ThemeMode.entries.size)],
                dynamicColor = rand.nextBoolean(),
                shape = randomRect(rand),
                blurDp = rand.nextInt(0, 200),
                glow = rand.nextFloat(),
                ambient = AmbientStyle.entries[rand.nextInt(AmbientStyle.entries.size)],
                light = if (rand.nextBoolean()) lightSource?.copy(glow = rand.nextFloat()) else null
            )
            try {
                val json = CoreJson.encodeToString(ThemePreset.serializer(), poly)
                val back = CoreJson.decodeFromString(ThemePreset.serializer(), json)
                if (back != poly) recordFailure(failures, "iter=$iter ThemePreset JSON roundtrip mismatch")
                val pretty = CorePrettyJson.encodeToString(ThemePreset.serializer(), poly)
                if (CoreJson.decodeFromString(ThemePreset.serializer(), pretty) != poly) {
                    recordFailure(failures, "iter=$iter ThemePreset pretty JSON roundtrip mismatch")
                }
            } catch (t: Throwable) {
                recordFailure(failures, "iter=$iter ThemePreset roundtrip threw ${t::class.simpleName}: ${t.message}")
            }

            val cfg = AppearanceConfig(
                onboardingCompleted = rand.nextBoolean(),
                activePresetId = if (rand.nextBoolean()) base.id else sanitizeSurrogates("custom." + rand.nextWeirdString(16)),
                customPresets = if (rand.nextBoolean()) listOf(poly) else emptyList(),
                paletteOverride = PaletteOverride(
                    primary = sanitizeSurrogates(rand.nextHexish()),
                    accent = sanitizeSurrogates(rand.nextHexish()),
                    background = sanitizeSurrogates(rand.nextHexish())
                ),
                splash = SplashConfig(
                    enabled = rand.nextBoolean(),
                    style = SplashStyle.entries[rand.nextInt(SplashStyle.entries.size)],
                    lines = List(rand.nextInt(0, 5)) { sanitizeSurrogates(rand.nextWeirdString(30)) },
                    silhouetteHex = sanitizeSurrogates(rand.nextHexish()),
                    rim = SilhouetteRim.entries[rand.nextInt(SilhouetteRim.entries.size)],
                    customAssetUri = sanitizeSurrogates(rand.nextWeirdString(20)).ifBlank { null },
                    soundEnabled = rand.nextBoolean(),
                    soundVolume = rand.nextFloat(),
                    customAudioUri = sanitizeSurrogates(rand.nextWeirdString(20)).ifBlank { null },
                    durationMs = rand.nextLong(),
                    tapToSkip = rand.nextBoolean()
                ),
                intro = IntroPanelConfig(
                    enabled = rand.nextBoolean(),
                    holdMs = rand.nextLong(),
                    labels = IntroLabels(
                        brand = sanitizeSurrogates(rand.nextWeirdString(12)),
                        status = sanitizeSurrogates(rand.nextWeirdString(12)),
                        action = sanitizeSurrogates(rand.nextWeirdString(12)),
                        sequence = List(rand.nextInt(0, 5)) { sanitizeSurrogates(rand.nextWeirdString(10)) }
                    )
                ),
                background = BackgroundConfig(
                    kind = BackgroundKind.entries[rand.nextInt(BackgroundKind.entries.size)],
                    imageUri = sanitizeSurrogates(rand.nextWeirdString(25)).ifBlank { null },
                    dim = rand.nextFloat()
                ),
                microFx = MicroFxConfig(
                    scanlines = rand.nextBoolean(),
                    chromaticEdge = rand.nextBoolean(),
                    breathingGlow = rand.nextBoolean(),
                    morphLoader = rand.nextBoolean(),
                    intensity = rand.nextFloat() * 3f - 1f,
                    glowIntensity = rand.nextFloat() * 3f - 1f,
                    glowSpeed = rand.nextFloat() * 3f - 1f,
                    glowPosition = GlowPosition.entries[rand.nextInt(GlowPosition.entries.size)]
                ),
                avatarPickerDiscovered = rand.nextBoolean(),
                ring = if (rand.nextBoolean()) Ring.entries[rand.nextInt(Ring.entries.size)] else null,
                spirit = CoreWindSpirit.entries[rand.nextInt(CoreWindSpirit.entries.size)],
                spiritStyles = mapOf(
                    CoreWindSpirit.SOLANO to SpiritStyle(
                        SpiritLook.entries[rand.nextInt(SpiritLook.entries.size)],
                        SpiritMotion.entries[rand.nextInt(SpiritMotion.entries.size)]
                    ),
                    CoreWindSpirit.REFOLO to SpiritStyle(
                        SpiritLook.entries[rand.nextInt(SpiritLook.entries.size)],
                        SpiritMotion.entries[rand.nextInt(SpiritMotion.entries.size)]
                    )
                )
            )
            try {
                val json = CoreJson.encodeToString(AppearanceConfig.serializer(), cfg)
                val back = CoreJson.decodeFromString(AppearanceConfig.serializer(), json)
                if (back != cfg) recordFailure(failures, "iter=$iter AppearanceConfig JSON roundtrip mismatch")
                val pretty = CorePrettyJson.encodeToString(AppearanceConfig.serializer(), cfg)
                if (CoreJson.decodeFromString(AppearanceConfig.serializer(), pretty) != cfg) {
                    recordFailure(failures, "iter=$iter AppearanceConfig pretty JSON roundtrip mismatch")
                }
            } catch (t: Throwable) {
                recordFailure(failures, "iter=$iter AppearanceConfig roundtrip threw ${t::class.simpleName}: ${t.message}")
            }
        }
        assertTrue(
            "OfficialPresets/serialization fuzz failures (${failures.size} shown):\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 5. importPackage malformed JSON: no crash, failures are atomic
    // ---------------------------------------------------------------------

    @Test
    fun fuzzRepositoryImportMalformedJson_noCrashAndAtomicFailure() {
        val rand = Random(BASE_SEED + 5)
        val dir = Files.createTempDirectory("sunaro_fuzz_t05_5").toFile()
        try {
            val repo = AppearanceRepository(JsonStore(dir))
            val failures = mutableListOf<String>()
            val malformedTemplates = listOf(
                "", " ", "\n", "\u0000", "null", "[]", "{}", "{", "}", "\"str\"", "123", "NaN", "Infinity",
                "{\"schema\":", "{\"schema\":0}", "{\"schema\":8}", "{\"schema\":-1}",
                "{\"schema\":2147483647}", "{\"schema\":\"7\"}", "{\"schema\":7,",
                "{\"schema\":7,\"presets\":null}", "{\"schema\":7,\"presets\":[null]}",
                "{\"schema\":7,\"config\":[]}", "{\"schema\":7,\"config\":null}",
                "{\"schema\":7,\"config\":{\"schemaVersion\":0}}",
                "{\"schema\":7,\"config\":{\"schemaVersion\":99}}",
                "{\"schema\":7,\"config\":{\"schemaVersion\":7,\"activePresetId\":\"" + "a".repeat(4096) + "\"}}",
                "{\"schema\":7,\"presets\":[{\"id\":\"x\"}]}",
                "{\"schema\":7,\"presets\":[{\"id\":\"\\u0000\",\"name\":\"   \"}]}",
                "\uFEFF{\"schema\":7}"
            )
            repeat(300) { iter ->
                val raw = when (iter % 8) {
                    0 -> malformedTemplates[rand.nextInt(malformedTemplates.size)]
                    1 -> rand.nextWeirdString(rand.nextInt(0, 200))
                    2 -> "{\"schema\":7," + rand.nextWeirdString(60) + "}"
                    3 -> "{\"schema\":7,\"config\":{\"activePresetId\":\"" +
                        rand.nextWeirdString(80).replace("\"", "").replace("\\", "") + "\"}}"
                    4 -> deepNestedJson(if (iter % 2 == 0) 128 else 512, rand)
                    5 -> "{\"schema\":7,\"presets\":[" + List(rand.nextInt(0, 4)) {
                        "{\"id\":\"" + rand.nextWeirdString(20).replace("\"", "").replace("\\", "") + "\"}"
                    }.joinToString(",") + "]}"
                    6 -> "{\"schema\":" + rand.nextInt(-5, 15) + ",\"presets\":[],\"config\":null}"
                    else -> "{\"schema\":7,\"config\":{\"splash\":{\"lines\":[" + List(rand.nextInt(0, 4)) {
                        "\"" + rand.nextWeirdString(20).replace("\"", "").replace("\\", "") + "\""
                    }.joinToString(",") + "]}}}"
                }
                val before = repo.config.value
                val beforeState = repo.saveState.value
                try {
                    val result = repo.importPackage(raw)
                    if (result.isFailure) {
                        if (repo.config.value != before) {
                            recordFailure(
                                failures,
                                "iter=$iter failed import mutated config raw='${jsonLog(raw)}' " +
                                    "(state $beforeState -> ${repo.saveState.value})"
                            )
                        }
                    } else {
                        val c = repo.config.value
                        if (c.schemaVersion != AppearanceConfig.CURRENT_SCHEMA_VERSION) {
                            recordFailure(failures, "iter=$iter imported schemaVersion=${c.schemaVersion}")
                        }
                        if (c.activePresetId.isBlank()) {
                            recordFailure(failures, "iter=$iter imported blank activePresetId")
                        }
                        val allIds = OfficialPresets.all.map { it.id } + c.customPresets.map { it.id }
                        if (c.activePresetId !in allIds) {
                            recordFailure(
                                failures,
                                "iter=$iter activePresetId '${c.activePresetId}' is not resolvable (raw='${jsonLog(raw)}')"
                            )
                        }
                    }
                } catch (t: Throwable) {
                    recordFailure(
                        failures,
                        "iter=$iter importPackage threw ${t::class.qualifiedName}: ${t.message} raw='${jsonLog(raw)}'"
                    )
                }
            }
            assertTrue(
                "Malformed import fuzz failures (${failures.size} shown):\n" + failures.joinToString("\n"),
                failures.isEmpty()
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 6. importPackage validation / range sanitization / bad presets
    // ---------------------------------------------------------------------

    @Test
    fun fuzzRepositoryImportValidation_sanitizesLimitsAndRejectsBadPresets() {
        val rand = Random(BASE_SEED + 6)
        val dir = Files.createTempDirectory("sunaro_fuzz_t05_6").toFile()
        try {
            val repo = AppearanceRepository(JsonStore(dir))
            val failures = mutableListOf<String>()

            val floatLiterals = listOf(
                "NaN", "\"NaN\"", "Infinity", "\"Infinity\"", "-Infinity", "\"-Infinity\"",
                "1e400", "-1e400", "1e39", "-1e39", "3.4028235e38", "-3.4028235e38",
                "-1", "0", "0.42", "1.5", "999999"
            )
            val longLiterals = listOf(
                "-9223372036854775808", "9223372036854775807", "-1", "0", "1",
                "9223372036854775808", "-9223372036854775809", "1e20", "9999999999999999999999"
            )
            val safeStrings = listOf(
                "#A1B2C3", "#a1b2c3", "#FFFFFFFF", "#GGGGGG", "#12345", "red", "../",
                "😀", "", "#123456789", "##A1B2C3"
            )

            repeat(240) { iter ->
                val before = repo.config.value
                var expectedFailure = false
                var expectedPresetId: String? = null
                val raw: String = when (iter % 5) {
                    0 -> {
                        val dim = floatLiterals[rand.nextInt(floatLiterals.size)]
                        "{\"schema\":7,\"config\":{\"schemaVersion\":7,\"background\":{\"dim\":$dim}}}"
                    }
                    1 -> {
                        val i = floatLiterals[rand.nextInt(floatLiterals.size)]
                        val gi = floatLiterals[rand.nextInt(floatLiterals.size)]
                        val gs = floatLiterals[rand.nextInt(floatLiterals.size)]
                        "{\"schema\":7,\"config\":{\"schemaVersion\":7,\"microFx\":{" +
                            "\"intensity\":$i,\"glowIntensity\":$gi,\"glowSpeed\":$gs}}}"
                    }
                    2 -> {
                        val vol = floatLiterals[rand.nextInt(floatLiterals.size)]
                        val dur = longLiterals[rand.nextInt(longLiterals.size)]
                        val sil = safeStrings[rand.nextInt(safeStrings.size)]
                        "{\"schema\":7,\"config\":{\"schemaVersion\":7,\"splash\":{" +
                            "\"soundVolume\":$vol,\"durationMs\":$dur,\"silhouetteHex\":\"$sil\"}}}"
                    }
                    3 -> {
                        val hold = longLiterals[rand.nextInt(longLiterals.size)]
                        val p = safeStrings[rand.nextInt(safeStrings.size)]
                        val a = safeStrings[rand.nextInt(safeStrings.size)]
                        val b = safeStrings[rand.nextInt(safeStrings.size)]
                        "{\"schema\":7,\"config\":{\"schemaVersion\":7,\"intro\":{\"holdMs\":$hold}," +
                            "\"paletteOverride\":{\"primary\":\"$p\",\"accent\":\"$a\",\"background\":\"$b\"}}}"
                    }
                    else -> {
                        val valid = OfficialPresets.duskDaylight.copy(id = "fuzz-$iter", official = true)
                        if (rand.nextInt(3) == 0) {
                            val weirdId = listOf(
                                "custom.already", "official.dusk", "../evil", "id-$iter", "😀-$iter"
                            )[rand.nextInt(5)]
                            val p = valid.copy(id = weirdId, name = "名-$iter")
                            expectedPresetId = if (weirdId.startsWith("custom.")) weirdId else "custom.$weirdId"
                            CoreJson.encodeToString(
                                AppearancePackage.serializer(),
                                AppearancePackage(schema = 7, presets = listOf(p), config = null)
                            )
                        } else {
                            expectedFailure = true
                            val mutant = when (rand.nextInt(10)) {
                                0 -> valid.copy(id = "   ")
                                1 -> valid.copy(name = "")
                                2 -> valid.copy(aurora = listOf("#FFFFFF"))
                                3 -> valid.copy(shape = ShapeSpec(capsuleDp = -1))
                                4 -> valid.copy(blurDp = -1)
                                5 -> valid.copy(glow = 1.5f)
                                6 -> valid.copy(palette = valid.palette.copy(primary = "not-hex"))
                                7 -> valid.copy(light = valid.light!!.copy(aurora = listOf("#112233")))
                                8 -> valid.copy(light = valid.light!!.copy(glow = -0.1f))
                                else -> valid.copy(light = valid.light!!.copy(edgeA = "#12"))
                            }
                            CoreJson.encodeToString(
                                AppearancePackage.serializer(),
                                AppearancePackage(schema = 7, presets = listOf(mutant), config = null)
                            )
                        }
                    }
                }

                val result = try {
                    repo.importPackage(raw)
                } catch (t: Throwable) {
                    recordFailure(
                        failures,
                        "iter=$iter importPackage threw ${t::class.simpleName}: ${t.message} raw='${jsonLog(raw)}'"
                    )
                    null
                }
                if (result == null) return@repeat

                if (expectedFailure) {
                    if (result.isSuccess) {
                        recordFailure(failures, "iter=$iter invalid preset was accepted")
                    }
                    if (repo.config.value != before) {
                        recordFailure(failures, "iter=$iter rejected preset import mutated config")
                    }
                    return@repeat
                }
                if (result.isFailure) {
                    if (repo.config.value != before) {
                        recordFailure(
                            failures,
                            "iter=$iter failed import mutated config raw='${jsonLog(raw)}'"
                        )
                    }
                    return@repeat
                }

                val c = repo.config.value
                if (!c.background.dim.isFinite() || c.background.dim !in 0f..0.85f) {
                    recordFailure(failures, "iter=$iter background.dim not sanitized: ${c.background.dim}")
                }
                if (!c.microFx.intensity.isFinite() || c.microFx.intensity !in 0.2f..1.5f) {
                    recordFailure(failures, "iter=$iter microFx.intensity not sanitized: ${c.microFx.intensity}")
                }
                if (!c.microFx.glowIntensity.isFinite() || c.microFx.glowIntensity !in 0.25f..1.6f) {
                    recordFailure(failures, "iter=$iter microFx.glowIntensity not sanitized: ${c.microFx.glowIntensity}")
                }
                if (!c.microFx.glowSpeed.isFinite() || c.microFx.glowSpeed !in 0.4f..2f) {
                    recordFailure(failures, "iter=$iter microFx.glowSpeed not sanitized: ${c.microFx.glowSpeed}")
                }
                if (!c.splash.soundVolume.isFinite() || c.splash.soundVolume !in 0f..1f) {
                    recordFailure(failures, "iter=$iter splash.soundVolume not sanitized: ${c.splash.soundVolume}")
                }
                if (c.splash.durationMs !in 1_800L..9_000L) {
                    recordFailure(failures, "iter=$iter splash.durationMs not clamped: ${c.splash.durationMs}")
                }
                if (!ColorMath.isValidHex(c.splash.silhouetteHex)) {
                    recordFailure(failures, "iter=$iter splash.silhouetteHex invalid: '${c.splash.silhouetteHex}'")
                }
                listOf(c.paletteOverride.primary, c.paletteOverride.accent, c.paletteOverride.background).forEach { v ->
                    if (v != null && !ColorMath.isValidHex(v)) {
                        recordFailure(failures, "iter=$iter paletteOverride not sanitized: '$v'")
                    }
                }
                if (c.intro.holdMs < 0L) {
                    recordFailure(failures, "iter=$iter imported negative intro.holdMs=${c.intro.holdMs} raw='${jsonLog(raw)}'")
                }
                if (expectedPresetId != null) {
                    if (c.activePresetId != expectedPresetId) {
                        recordFailure(
                            failures,
                            "iter=$iter activePresetId expected=$expectedPresetId got=${c.activePresetId}"
                        )
                    }
                    val imported = c.customPresets.firstOrNull { it.id == expectedPresetId }
                    if (imported == null) {
                        recordFailure(failures, "iter=$iter expected preset id '$expectedPresetId' missing")
                    } else if (imported.official) {
                        recordFailure(failures, "iter=$iter imported preset kept official=true")
                    }
                    val ids = c.customPresets.map { it.id }
                    if (ids.size != ids.toSet().size) {
                        recordFailure(failures, "iter=$iter duplicate custom preset ids after merge: $ids")
                    }
                }
            }
            assertTrue(
                "Import validation fuzz failures (${failures.size} shown):\n" + failures.joinToString("\n"),
                failures.isEmpty()
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 7. Corrupt store loading, persistence round-trip, export privacy, NaN export
    // ---------------------------------------------------------------------

    @Test
    fun fuzzRepositoryPersistenceCorruption_andExportImportRoundTrip() {
        val rand = Random(BASE_SEED + 7)
        val dir = Files.createTempDirectory("sunaro_fuzz_t05_7").toFile()
        val dir2 = Files.createTempDirectory("sunaro_fuzz_t05_7b").toFile()
        try {
            val failures = mutableListOf<String>()
            val validJson = CoreJson.encodeToString(AppearanceConfig.serializer(), AppearanceConfig())

            repeat(200) { iter ->
                dir.listFiles()?.forEach { it.delete() }
                val file = JsonStore(dir).fileFor("appearance")
                val bytes: ByteArray = when (iter % 6) {
                    0 -> ByteArray(rand.nextInt(0, 64)) { rand.nextInt(256).toByte() }
                    1 -> validJson.substring(0, rand.nextInt(validJson.length + 1)).toByteArray(Charsets.UTF_8)
                    2 -> rand.nextWeirdString(rand.nextInt(0, 200)).toByteArray(Charsets.UTF_8)
                    3 -> "{\"schemaVersion\":${listOf(-1, 0, 8, Int.MIN_VALUE, Int.MAX_VALUE)[rand.nextInt(5)]}}"
                        .toByteArray(Charsets.UTF_8)
                    4 -> ("{\"schemaVersion\":7,\"activePresetId\":\"" +
                        rand.nextWeirdString(30).replace("\"", "").replace("\\", "") + "\"}")
                        .toByteArray(Charsets.UTF_8)
                    else -> {
                        val chars = validJson.toCharArray()
                        chars[rand.nextInt(chars.size)] = rand.nextInt(0x20, 0x7F).toChar()
                        String(chars).toByteArray(Charsets.UTF_8)
                    }
                }
                file.parentFile?.mkdirs()
                file.writeBytes(bytes)
                File(dir, "appearance.json.bak").delete()
                File(dir, "appearance.json.tmp").delete()
                File(dir, "appearance.json.new").delete()

                try {
                    val repo = AppearanceRepository(JsonStore(dir))
                    val cfg = repo.config.value
                    if (cfg.schemaVersion != AppearanceConfig.CURRENT_SCHEMA_VERSION) {
                        recordFailure(failures, "iter=$iter loaded schemaVersion=${cfg.schemaVersion}")
                    }
                    if (repo.saveState.value == AppearanceSaveState.UNREADABLE && cfg != AppearanceConfig()) {
                        recordFailure(failures, "iter=$iter UNREADABLE state did not fall back to default config")
                    }
                } catch (t: Throwable) {
                    recordFailure(
                        failures,
                        "iter=$iter repository load threw ${t::class.qualifiedName}: ${t.message}"
                    )
                }
            }

            repeat(80) { iter ->
                dir.listFiles()?.forEach { it.delete() }
                dir2.listFiles()?.forEach { it.delete() }
                val repo = AppearanceRepository(JsonStore(dir))
                val presetId = "custom.fuzz-$iter-${rand.nextInt(1000)}"
                val preset = OfficialPresets.duskDaylight.copy(
                    id = presetId,
                    name = "Preset $iter",
                    official = false
                )
                val cfg = AppearanceConfig(
                    onboardingCompleted = true,
                    activePresetId = presetId,
                    customPresets = listOf(preset),
                    paletteOverride = PaletteOverride(
                        primary = "#" + rand.nextHexDigits(6),
                        accent = null,
                        background = "#" + rand.nextHexDigits(8)
                    ),
                    splash = SplashConfig(
                        lines = listOf("private caption $iter"),
                        customAssetUri = "content://local/asset",
                        customAudioUri = "file:///local/audio",
                        soundVolume = 0.4f,
                        durationMs = 5200L,
                        silhouetteHex = "#123456"
                    ),
                    intro = IntroPanelConfig(
                        labels = IntroLabels(brand = "MyBrand", status = "s", action = "a", sequence = listOf("x"))
                    ),
                    background = BackgroundConfig(
                        kind = BackgroundKind.LOCAL_IMAGE,
                        imageUri = "content://local/img",
                        dim = rand.nextFloat() * 0.85f
                    ),
                    microFx = MicroFxConfig(
                        intensity = rand.nextFloat() * 1.3f + 0.2f,
                        glowIntensity = rand.nextFloat() * 1.35f + 0.25f,
                        glowSpeed = rand.nextFloat() * 1.6f + 0.4f
                    )
                )
                repo.update { cfg }
                if (repo.saveState.value != AppearanceSaveState.SAVED) {
                    recordFailure(failures, "iter=$iter update did not reach SAVED: ${repo.saveState.value}")
                }
                if (!repo.flush()) recordFailure(failures, "iter=$iter flush failed")
                val reloaded = AppearanceRepository(JsonStore(dir)).config.value
                if (reloaded != cfg) recordFailure(failures, "iter=$iter store roundtrip mismatch")

                val exported = try {
                    repo.exportPackage()
                } catch (t: Throwable) {
                    recordFailure(failures, "iter=$iter exportPackage threw ${t::class.simpleName}: ${t.message}")
                    return@repeat
                }
                if (exported.contains("content://local") || exported.contains("file:///local") ||
                    exported.contains("private caption") || exported.contains("MyBrand")
                ) {
                    recordFailure(failures, "iter=$iter exportPackage leaked local/private data")
                }
                val pkg = try {
                    CoreJson.decodeFromString(AppearancePackage.serializer(), exported)
                } catch (t: Throwable) {
                    recordFailure(failures, "iter=$iter exported package not decodable: ${t.message}")
                    return@repeat
                }
                if (pkg.config?.onboardingCompleted != false) {
                    recordFailure(failures, "iter=$iter exported config leaked onboardingCompleted")
                }
                if (pkg.config?.splash?.customAssetUri != null || pkg.config?.splash?.customAudioUri != null) {
                    recordFailure(failures, "iter=$iter exported config contains local URI")
                }
                val recipient = AppearanceRepository(JsonStore(dir2))
                val res = recipient.importPackage(exported)
                if (res.isFailure) {
                    recordFailure(
                        failures,
                        "iter=$iter export->import failed: ${res.exceptionOrNull()?.message}"
                    )
                } else {
                    val imported = recipient.config.value
                    if (imported.splash.customAssetUri != null || imported.splash.customAudioUri != null) {
                        recordFailure(failures, "iter=$iter imported config opened foreign local URI")
                    }
                    if (imported.background.kind != BackgroundKind.AMBIENT || imported.background.imageUri != null) {
                        recordFailure(failures, "iter=$iter imported config kept foreign background asset")
                    }
                    if (imported.intro.labels != IntroLabels()) {
                        recordFailure(failures, "iter=$iter imported config overwrote recipient labels")
                    }
                }
            }

            // NaN config through update(): persistence and export must not throw uncaught.
            dir.listFiles()?.forEach { it.delete() }
            val nanRepo = AppearanceRepository(JsonStore(dir))
            nanRepo.update { it.copy(background = it.background.copy(dim = Float.NaN)) }
            try {
                val dim = nanRepo.config.value.background.dim
                if (!dim.isFinite() || dim !in 0f..0.85f) {
                    recordFailure(failures, "iter=nan update left non-finite background.dim=$dim")
                }
                val out = nanRepo.exportPackage()
                val decoded = CoreJson.decodeFromString(AppearancePackage.serializer(), out)
                if (decoded.config == null || !decoded.config!!.background.dim.isFinite()) {
                    recordFailure(failures, "iter=nan exported package carried non-finite background.dim")
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=nan update/export threw ${t::class.qualifiedName} on NaN background.dim: ${t.message}"
                )
            }

            assertTrue(
                "Persistence/export fuzz failures (${failures.size} shown):\n" + failures.joinToString("\n"),
                failures.isEmpty()
            )
        } finally {
            dir.deleteRecursively()
            dir2.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 8. Failed write during importPackage must not expose unpersisted config
    // ---------------------------------------------------------------------

    @Test
    fun fuzzRepositoryImportWriteFailure_mustNotExposeUnpersistedConfig() {
        val rand = Random(BASE_SEED + 8)
        val parent = Files.createTempDirectory("sunaro_fuzz_t05_8").toFile()
        try {
            val blockedRoot = File(parent, "blocked-root")
            blockedRoot.writeText("not a directory")
            val repo = AppearanceRepository(JsonStore(blockedRoot))
            val failures = mutableListOf<String>()

            repeat(200) { iter ->
                val hex = "#" + (0x100000 + iter).toString(16).padStart(6, '0').uppercase()
                val pkg = AppearancePackage(
                    schema = AppearanceConfig.CURRENT_SCHEMA_VERSION,
                    presets = emptyList(),
                    config = AppearanceConfig(
                        schemaVersion = AppearanceConfig.CURRENT_SCHEMA_VERSION,
                        onboardingCompleted = rand.nextBoolean(),
                        paletteOverride = PaletteOverride(
                            primary = hex,
                            accent = null,
                            background = "#" + rand.nextHexDigits(6)
                        ),
                        background = BackgroundConfig(dim = (iter % 80) / 100f),
                        splash = SplashConfig(
                            soundVolume = rand.nextFloat(),
                            durationMs = 2000L + iter * 10L
                        ),
                        microFx = MicroFxConfig(intensity = 0.2f + (iter % 100) / 100f)
                    )
                )
                val raw = CoreJson.encodeToString(AppearancePackage.serializer(), pkg)
                val before = repo.config.value
                val result = try {
                    repo.importPackage(raw)
                } catch (t: Throwable) {
                    recordFailure(
                        failures,
                        "iter=$iter importPackage threw ${t::class.simpleName}: ${t.message}"
                    )
                    null
                }
                if (result != null) {
                    if (result.isSuccess) {
                        recordFailure(failures, "iter=$iter import succeeded despite unwritable store")
                    }
                    if (repo.config.value != before) {
                        recordFailure(
                            failures,
                            "iter=$iter failed import mutated in-memory config: " +
                                "before=${before.paletteOverride.primary}/${before.background.dim}, " +
                                "after=${repo.config.value.paletteOverride.primary}/${repo.config.value.background.dim}, " +
                                "saveState=${repo.saveState.value}"
                        )
                    }
                }
            }
            assertTrue(
                "Failed-import rollback fuzz failures (${failures.size} shown):\n" + failures.joinToString("\n"),
                failures.isEmpty()
            )
        } finally {
            parent.deleteRecursively()
        }
    }
}
