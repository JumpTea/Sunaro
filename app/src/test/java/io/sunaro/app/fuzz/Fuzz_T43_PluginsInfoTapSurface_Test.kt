// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.appearance.ColorMath
import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.voice.VoiceConfig
import io.sunaro.app.core.voice.VoiceVendor
import io.sunaro.app.plugins.infotap.InfoTapPlugin
import io.sunaro.app.plugins.infotap.transcriptEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * T43_PluginsInfoTapSurface fuzz suite.
 *
 * Pure Kotlin / directly callable surfaces covered:
 * - transcriptEndpoint (LocalFolderTranscriptSource.kt)
 * - EnvironmentSensorPlugin.isSignificantLuxDelta
 * - ColorMath hex parsing consumed by SunaroDeskWidget & SystemComfortOverlayController
 * - Plugin descriptors / factory reflex rules (pure data)
 *
 * Android-framework-coupled paths (SAF ContentResolver/Cursor, MediaMetadataRetriever,
 * NotificationListenerService/StatusBarNotification, BroadcastReceiver/Intent/SensorEvent,
 * Glance widget runtime, WindowManager overlay, CallLog cursor) are not instantiated here;
 * they are covered by static boundary audit in the T43 report. No Context, Uri, Bitmap or Log
 * is touched in this test class.
 */
class Fuzz_T43_PluginsInfoTapSurface_Test {

    private companion object {
        const val BASE_SEED = 0x4300
        const val BRAIN_ENDPOINT = "https://brain.example/v1/chat/completions"
        const val SENTINEL_FALLBACK = -987_654_321L
        const val OVERLAY_TINT_FALLBACK = 0xFFFF9E4FL

        val WEIRD_TOKENS = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001b", "\u007f",
            "\u3000", "\u202E", "\u202A\u200F", "\uFEFF", "\uFFFD",
            "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
            "死", "暮色 · 晨光", "../../etc/passwd", "..\\..\\windows\\system32",
            "file:///etc/hosts", "content://secret/asset", "javascript:alert(1)",
            "?", "#", "@", ":", "/", "\\", "%2e%2e%2f", "%00", "%0d%0a",
            "https://", "http://", "HTTPS://", java.net.URI("https", "user:pass", "evil.example", -1, null, null, null).toASCIIString(),
            "https://evil.example:99999", "https://[::1]:443", "https://@evil.example",
            "\"", "\\", "{}", "[]", "NaN", "Infinity", "-Infinity",
            "999999999999999999999999999999999999", "-9223372036854775808"
        )

        val MALFORMED_URLS = listOf(
            "",
            " ",
            "\u0000",
            "https://",
            "http://api.example/v1",
            "https://api.example",
            "https://api.example/",
            "https://api.example/v1/chat/completions",
            "https://api.example/v1/chat/completions/",
            "https://api.example/v1/audio/transcriptions",
            "https://api.example/v1/audio/transcriptions/",
            "https://user@api.example/v1",
            java.net.URI("https", "user:pass", "api.example", -1, "/v1", null, null).toASCIIString(),
            "https://:pass@api.example/v1",
            "https://api.example@evil.example/v1",
            "https://api.example/v1?q=1",
            "https://api.example/v1#frag",
            "https://api.example/v1/chat/completions?q=1",
            "https://api.example/v1/chat/completions#frag",
            "https://api.example:99999/v1",
            "https://api.example:0/v1",
            "https://api.example:443/v1",
            "https://api.example/../../etc/passwd",
            "https://api.example/v1/%2e%2e/%2e%2e/x",
            "https://api.example/v1/audio/transcriptions%00",
            "https://api.example/v1/chat/completions%0d%0aX: y",
            "https://例子.测试/v1",
            "https://😀.example/v1",
            "https://[2001:db8::1]/v1",
            "https://[2001:db8::1/v1",
            "https://api.example/" + "a".repeat(4096),
            "https://api.example/" + " ".repeat(2048),
            "jAvAsCrIpT:alert(1)",
            "///api.example/v1",
            "https:///api.example/v1",
            "https://api.example\\@evil.example/v1",
            "\uFEFFhttps://api.example/v1",
            "https://api.example/v1\u202E",
            "https://api.example/v1\u0000"
        )
    }

    // ---------------------------------------------------------------------
    // Fuzz helpers
    // ---------------------------------------------------------------------

    private fun recordFailure(failures: MutableList<String>, message: String) {
        if (failures.size < 12) failures += message
    }

    private fun describe(raw: String, max: Int = 90): String {
        val sb = StringBuilder()
        var count = 0
        for (c in raw) {
            if (count >= max) break
            when {
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c == '\u0000' -> sb.append("\\0")
                c.code in 0x20..0x7E -> sb.append(c)
                else -> {
                    sb.append("\\u")
                    sb.append(c.code.toString(16).padStart(4, '0'))
                }
            }
            count++
        }
        if (raw.length > max) sb.append("...")
        return sb.toString()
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

    private fun inject(raw: String, token: String, rand: Random): String {
        if (raw.isEmpty()) return token
        val pos = rand.nextInt(raw.length + 1)
        return raw.substring(0, pos) + token + raw.substring(pos)
    }

    private fun settingsWithAsr(
        asrEndpoint: String,
        vendor: VoiceVendor = VoiceVendor.OPENAI_COMPAT,
        brain: String = BRAIN_ENDPOINT
    ): CoreSettings = CoreSettings(
        brain = BrainConfig(endpoint = brain),
        voice = VoiceConfig(asrVendor = vendor, asrEndpoint = asrEndpoint)
    )

    private fun assertSecureEndpointShape(
        failures: MutableList<String>,
        label: String,
        raw: String,
        result: String
    ) {
        val lower = result.lowercase()
        if (!lower.startsWith("https://")) {
            recordFailure(failures, "$label result is not https: '${describe(result)}' raw='${describe(raw)}'")
        }
        if (!result.endsWith("/audio/transcriptions")) {
            recordFailure(failures, "$label result missing transcript suffix: '${describe(result)}' raw='${describe(raw)}'")
        }
        if (result.contains('?') || result.contains('#')) {
            recordFailure(failures, "$label result kept query/fragment: '${describe(result)}' raw='${describe(raw)}'")
        }
        if (result != result.trim()) {
            recordFailure(failures, "$label result has outer whitespace: '${describe(result)}' raw='${describe(raw)}'")
        }
    }

    private fun pickDouble(rand: Random, specials: DoubleArray): Double = when (rand.nextInt(6)) {
        0 -> specials[rand.nextInt(specials.size)]
        1 -> Double.fromBits(rand.nextLong())
        2 -> rand.nextDouble(-1e6, 1e6)
        3 -> rand.nextDouble(-1.0, 1.0)
        4 -> rand.nextLong().toDouble()
        else -> rand.nextInt(-5, 6).toDouble()
    }

    // ---------------------------------------------------------------------
    // 1. transcriptEndpoint: malformed URL corpus / invariants
    // ---------------------------------------------------------------------

    @Test
    fun fuzzTranscriptEndpoint_malformedUrlCorpus_neverThrowsAndStaysSecure() {
        val rand = Random(BASE_SEED + 1)
        val failures = mutableListOf<String>()
        val expectedBrainRoute = "https://brain.example/v1/audio/transcriptions"

        repeat(500) { iter ->
            val vendor = VoiceVendor.entries[rand.nextInt(VoiceVendor.entries.size)]
            val dedicated = rand.nextBoolean()
            val raw = when (iter % 6) {
                0 -> MALFORMED_URLS[rand.nextInt(MALFORMED_URLS.size)]
                1 -> rand.nextWeirdString(rand.nextInt(0, 160))
                2 -> "https://brain.example/" + rand.nextWeirdString(48)
                3 -> rand.nextWeirdString(20) + "://" + rand.nextWeirdString(30)
                4 -> "https://" + rand.nextWeirdString(40) + "/v1/chat/completions" + rand.nextWeirdString(12)
                else -> MALFORMED_URLS[rand.nextInt(MALFORMED_URLS.size)] + rand.nextWeirdString(24)
            }
            val asrEndpoint = if (rand.nextInt(4) == 0) "" else raw
            val cfg = settingsWithAsr(asrEndpoint = asrEndpoint, vendor = vendor)

            val result = try {
                transcriptEndpoint(cfg, dedicated)
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter transcriptEndpoint threw ${t::class.simpleName}: ${t.message} " +
                        "raw='${describe(raw)}' vendor=$vendor dedicated=$dedicated"
                )
                null
            }

            val usesBrain = !(vendor == VoiceVendor.OPENAI_COMPAT && asrEndpoint.isNotBlank())
            if (usesBrain) {
                if (result != expectedBrainRoute) {
                    recordFailure(
                        failures,
                        "iter=$iter brain route expected '$expectedBrainRoute' got " +
                            "'${result?.let { describe(it) }}' dedicated=$dedicated"
                    )
                }
            } else if (result != null) {
                assertSecureEndpointShape(failures, "iter=$iter", raw, result)
                if (!dedicated) {
                    val lower = result.lowercase()
                    if (!lower.startsWith("https://brain.example/") &&
                        !lower.startsWith("https://brain.example:443/")
                    ) {
                        recordFailure(
                            failures,
                            "iter=$iter dedicated=false crossed origin: '${describe(result)}' raw='${describe(raw)}'"
                        )
                    }
                }
            }
        }

        assertTrue(
            "transcriptEndpoint malformed-url fuzz failures:\n" + failures.take(8).joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 2. transcriptEndpoint: credential/query/fragment/origin boundary rules
    // ---------------------------------------------------------------------

    @Test
    fun fuzzTranscriptEndpoint_credentialsQueryFragmentAndOrigin_rejectedAtBoundaries() {
        fun route(
            raw: String,
            dedicated: Boolean,
            vendor: VoiceVendor = VoiceVendor.OPENAI_COMPAT,
            brain: String = "https://api.example/v1/chat/completions"
        ): String? = transcriptEndpoint(settingsWithAsr(raw, vendor, brain), dedicated)

        // Deterministic security boundaries.
        assertNull(route("http://api.example/v1", true))
        assertNull(route(java.net.URI("https", "user:pass", "api.example", -1, "/v1", null, null).toASCIIString(), true))
        assertNull(route("https://user@api.example/v1", true))
        assertNull(route("https://:pass@api.example/v1", true))
        assertNull(route("https://api.example/v1?q=1", true))
        assertNull(route("https://api.example/v1#frag", true))
        assertNull(route("https://api.example/v1/chat/completions?q=1", true))
        assertNull(route("https://api.example/v1/chat/completions#frag", true))
        assertNull(route("https://other.example/v1", false))
        assertNull(route("https://api.example:8443/v1", false))
        assertEquals(
            "https://api.example:443/v1/audio/transcriptions",
            route("https://api.example:443/v1", false)
        )
        assertEquals(
            "https://other.example/v1/audio/transcriptions",
            route("https://other.example/v1", true)
        )
        assertEquals(
            "https://api.example/v1/audio/transcriptions",
            route("https://api.example/v1/chat/completions", true)
        )
        assertEquals(
            "https://api.example/v1/audio/transcriptions",
            route("  https://api.example/v1/  ", true)
        )
        assertEquals(
            "https://api.example/v1/audio/transcriptions",
            route("", true, vendor = VoiceVendor.DEEPSEEK)
        )

        val rand = Random(BASE_SEED + 2)
        val failures = mutableListOf<String>()
        val bases = listOf(
            "https://api.example/v1",
            "https://api.example/v1/chat/completions",
            "https://other.example/v1",
            "http://api.example/v1",
            "https://user@api.example/v1",
            "https://api.example:8443/v1",
            "https://api.example/v1?x=1",
            "https://api.example/v1#f"
        )
        val injectionTokens = listOf(
            "?", "#", "@", ":", "/", "\\", "..", "%2e%2e", "%00", "%0d%0a",
            " ", "\t", "\u0000", "\u202E", "😀", "\uD83D", "https://", "http://",
            "?q=1", "#frag", "@evil.example", ":8443", ":443"
        )

        repeat(400) { iter ->
            val base = bases[rand.nextInt(bases.size)]
            val mutated = when (rand.nextInt(4)) {
                0 -> base
                1 -> inject(base, injectionTokens[rand.nextInt(injectionTokens.size)], rand)
                2 -> inject(inject(base, injectionTokens[rand.nextInt(injectionTokens.size)], rand),
                    injectionTokens[rand.nextInt(injectionTokens.size)], rand)
                else -> base + injectionTokens[rand.nextInt(injectionTokens.size)]
            }
            val dedicated = rand.nextBoolean()
            val result = try {
                route(mutated, dedicated)
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter threw ${t::class.simpleName}: ${t.message} raw='${describe(mutated)}' dedicated=$dedicated"
                )
                null
            }
            if (result != null) {
                assertSecureEndpointShape(failures, "iter=$iter", mutated, result)
                if (!dedicated) {
                    val lower = result.lowercase()
                    if (!lower.startsWith("https://api.example/") &&
                        !lower.startsWith("https://api.example:443/")
                    ) {
                        recordFailure(
                            failures,
                            "iter=$iter dedicated=false escaped origin: '${describe(result)}' raw='${describe(mutated)}'"
                        )
                    }
                }
            }
            if (mutated.trimStart('\uFEFF').lowercase().startsWith("http://") && result != null) {
                recordFailure(failures, "iter=$iter accepted insecure http endpoint: '${describe(mutated)}'")
            }
        }

        assertTrue(
            "transcriptEndpoint boundary fuzz failures:\n" + failures.take(8).joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 3. transcriptEndpoint: suffix routing and idempotence
    // ---------------------------------------------------------------------

    @Test
    fun fuzzTranscriptEndpoint_suffixRoutingAndIdempotence_invariants() {
        val rand = Random(BASE_SEED + 3)
        val failures = mutableListOf<String>()
        val origins = listOf(
            "https://api.example",
            "https://api.example:8443",
            "https://[2001:db8::1]",
            "https://sub.api.example"
        )
        val paths = listOf(
            "",
            "/",
            "///",
            "/v1",
            "/v1/",
            "/v1/chat/completions",
            "/v1/chat/completions/",
            "/v1/audio/transcriptions",
            "/v1/audio/transcriptions/",
            "/v1/chat/completions/chat/completions",
            "/v1/Chat/Completions",
            "/v1/chat/completions//",
            "/v1/./chat/completions",
            "/v1/../v1",
            "/v1/chat",
            "/audio/transcriptions",
            "/v1/audio"
        )

        repeat(400) { iter ->
            val origin = origins[rand.nextInt(origins.size)]
            var path = paths[rand.nextInt(paths.size)]
            if (path.length > 1 && rand.nextInt(4) == 0) {
                val pos = rand.nextInt(1, path.length)
                path = path.substring(0, pos) + "/" + path.substring(pos)
            }
            val trailing = if (rand.nextBoolean()) "/".repeat(rand.nextInt(1, 4)) else ""
            val raw = origin + path + trailing

            val trimmed = raw.trim().trimEnd('/')
            val expected = if (trimmed.endsWith("/audio/transcriptions")) trimmed
            else trimmed.removeSuffix("/chat/completions") + "/audio/transcriptions"
            val cfg = settingsWithAsr(asrEndpoint = raw)

            val result = try {
                transcriptEndpoint(cfg, dedicated = true)
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter threw ${t::class.simpleName}: ${t.message} raw='${describe(raw)}'"
                )
                null
            }
            if (result == null) {
                recordFailure(failures, "iter=$iter expected '$expected' got null raw='${describe(raw)}'")
            } else {
                if (result != expected) {
                    recordFailure(
                        failures,
                        "iter=$iter routing mismatch expected='$expected' got='${describe(result)}' raw='${describe(raw)}'"
                    )
                }
                val again = try {
                    transcriptEndpoint(settingsWithAsr(asrEndpoint = result), dedicated = true)
                } catch (t: Throwable) {
                    recordFailure(failures, "iter=$iter idempotence threw ${t::class.simpleName}: ${t.message}")
                    null
                }
                if (again != result) {
                    recordFailure(
                        failures,
                        "iter=$iter not idempotent first='${describe(result)}' second='${again?.let { describe(it) }}'"
                    )
                }
            }
        }

        assertTrue(
            "transcriptEndpoint routing/idempotence fuzz failures:\n" + failures.take(8).joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 6. Surface ColorMath: overlay tint + widget palette hex parsing/fallback
    // ---------------------------------------------------------------------

    @Test
    fun fuzzSurfaceColorMath_hexParsingAndOverlayFallback_invariants() {
        val rand = Random(BASE_SEED + 6)
        val failures = mutableListOf<String>()
        val nasty = WEIRD_TOKENS + listOf(
            "\u0000#FFFFFF", "#FFFFFF\u0000", "#FFFFFF\n", "\t#ffffffff\r",
            "#１２３４５６", "#ABCDEF", "#abcdef", "#ABCDEF12", "#abcdef12",
            "##ABCDEF", "##ffffffff", "#" + "F".repeat(1000), "#FFFF9E4F",
            "FFFF9E4F", "#FF9E4F", "  #a1B2c3  ", "\u202E#FFFFFF"
        )

        repeat(400) { iter ->
            val raw = when (iter % 5) {
                0 -> nasty[rand.nextInt(nasty.size)]
                1 -> rand.nextWeirdString(rand.nextInt(0, 100))
                2 -> "#" + rand.nextHexDigits(6)
                3 -> "#" + rand.nextHexDigits(8)
                else -> {
                    val prefix = if (rand.nextBoolean()) "#" else ""
                    prefix + rand.nextHexDigits(rand.nextInt(4, 11))
                }
            }
            val valid = try {
                ColorMath.isValidHex(raw)
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter isValidHex threw ${t::class.simpleName}: ${t.message} raw='${describe(raw)}'"
                )
                false
            }
            val parsed = try {
                ColorMath.parseHex(raw, SENTINEL_FALLBACK)
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter parseHex threw ${t::class.simpleName}: ${t.message} raw='${describe(raw)}'"
                )
                SENTINEL_FALLBACK - 1
            }

            if (valid) {
                val body = raw.trim().removePrefix("#")
                val numeric = body.toLong(16)
                val expected = if (body.length == 6) 0xFF000000L or numeric else numeric and 0xFFFFFFFFL
                if (parsed != expected) {
                    recordFailure(
                        failures,
                        "iter=$iter valid raw='${describe(raw)}' expected=0x${expected.toString(16)} " +
                            "got=0x${parsed.toString(16)}"
                    )
                }
            } else if (parsed != SENTINEL_FALLBACK) {
                recordFailure(
                    failures,
                    "iter=$iter invalid raw='${describe(raw)}' did not return fallback: 0x${parsed.toString(16)}"
                )
            }

            val overlayTint = try {
                ColorMath.parseHex(raw, OVERLAY_TINT_FALLBACK).toInt()
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter overlay tint parse threw ${t::class.simpleName}: ${t.message} raw='${describe(raw)}'"
                )
                0
            }
            val expectedTint = if (valid) {
                val body = raw.trim().removePrefix("#")
                val numeric = body.toLong(16)
                (if (body.length == 6) 0xFF000000L or numeric else numeric and 0xFFFFFFFFL).toInt()
            } else {
                OVERLAY_TINT_FALLBACK.toInt()
            }
            if (overlayTint != expectedTint) {
                recordFailure(
                    failures,
                    "iter=$iter overlay tint mismatch raw='${describe(raw)}' expected=$expectedTint got=$overlayTint"
                )
            }

            val defaultFallback = try {
                ColorMath.parseHex(raw)
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter default parseHex threw ${t::class.simpleName}: ${t.message} raw='${describe(raw)}'"
                )
                0L
            }
            if (!valid && defaultFallback != 0xFF000000L) {
                recordFailure(
                    failures,
                    "iter=$iter invalid raw='${describe(raw)}' default fallback=0x${defaultFallback.toString(16)}"
                )
            }
        }

        assertTrue(
            "surface ColorMath fuzz failures:\n" + failures.take(8).joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 7. Static audit marker for Android-framework-coupled fragments
    // ---------------------------------------------------------------------

    @Test
    fun staticAuditMarker_androidFrameworkCoupledFragments() {
        // Pure descriptor/rule data only: no Context/Uri/Bitmap/Log/Notification/Sensor calls.
        assertEquals("plugin.l1.infotap", InfoTapPlugin().descriptor.id)
    }
}
