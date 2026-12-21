// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.AccessOptions
import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.DeferralPermission
import io.sunaro.app.core.NotificationFilterConfig
import io.sunaro.app.core.TranscriptConfig
import io.sunaro.app.core.resetAccountUses
import io.sunaro.app.core.sanitized
import io.sunaro.app.core.withIntelligence
import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.brain.ReasoningEffort
import io.sunaro.app.core.letters.LetterAccess
import io.sunaro.app.core.voice.VoiceConfig
import io.sunaro.app.core.voice.VoiceVendor
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Cycle 1 fuzzing for T01_CoreRoot:
 * AccessOptions, CoreSettings, CoreHost, EmanatorCore, CoreAssembly, SunaroApp.
 *
 * Android-framework-bound files (CoreHost / EmanatorCore / CoreAssembly / SunaroApp)
 * are covered by static audit in the report; tests here only use pure Kotlin types.
 */
class Fuzz_T01_CoreRoot_Test {

    private val adversarial: List<String> = listOf(
        "",
        " ",
        "\t\n\r",
        "\u0000",
        "a\u0000b",
        "\u0001\u001F\u007F",
        "中文测试",
        "😀👨‍👩‍👧‍👦",
        "👩🏽‍💻",
        "\uD83D\uDE00",
        "\uD800",
        "\uDC00",
        "\uD800\uD800",
        "\uDC00\uD800",
        "مرحبا بالعالم",
        "שלום",
        "العربية\u202Eabc",
        "\u202E",
        "\u200B\u200D\uFEFF",
        "\"\\\n\r\t",
        "{json:bad}",
        "[]",
        "null",
        "../",
        "../../etc/passwd",
        "..\\..\\windows\\system32",
        "WHALE",
        "whale",
        "Whale",
        " WHALE ",
        "WHALE\u0000",
        "ＷHALE",
        "MAIN",
        "WORLD",
        "NOTEBOOK",
        "GALLERY",
        "https://api.example.com/v1",
        "javascript:alert(1)",
        "file:///etc/passwd",
        "a".repeat(4096),
        "line1\u2028line2\u2029",
        "\uFFFF",
        "\uFEFF",
        "\u000B\u000C",
        "1e999",
        "NaN",
        "Infinity",
        "-0"
    )

    private fun randomString(rnd: Random): String {
        return when (rnd.nextInt(6)) {
            0 -> adversarial[rnd.nextInt(adversarial.size)]
            1 -> buildString {
                repeat(rnd.nextInt(0, 33)) {
                    append(rnd.nextInt(0, 0x10000).toChar())
                }
            }
            2 -> buildString {
                repeat(rnd.nextInt(0, 65)) {
                    append((0x20 + rnd.nextInt(0x5F)).toChar())
                }
            }
            3 -> buildString {
                repeat(rnd.nextInt(0, 65)) {
                    append(rnd.nextInt(0, 0x80).toChar())
                }
            }
            4 -> "a".repeat(rnd.nextInt(0, 2048))
            else -> buildString {
                repeat(rnd.nextInt(0, 6)) {
                    append(adversarial[rnd.nextInt(adversarial.size)])
                }
            }
        }
    }

    private fun randomStringSet(rnd: Random, maxSize: Int = 6): Set<String> {
        val result = LinkedHashSet<String>()
        repeat(rnd.nextInt(0, maxSize + 1)) {
            result.add(randomString(rnd))
        }
        return result
    }

    private fun randomAccessOptions(rnd: Random): AccessOptions = AccessOptions(
        useMemory = rnd.nextBoolean(),
        sharedPages = randomStringSet(rnd),
        cloudDream = rnd.nextBoolean(),
        cloudDigest = rnd.nextBoolean(),
        cloudNotifications = rnd.nextBoolean(),
        cloudProposals = rnd.nextBoolean(),
        accountDream = rnd.nextBoolean(),
        accountVision = rnd.nextBoolean()
    )

    private fun randomLetterAccess(rnd: Random): LetterAccess = LetterAccess(
        shape = rnd.nextInt(),
        since = rnd.nextLong(),
        destination = randomString(rnd),
        cloudSince = rnd.nextLong(),
        notify = rnd.nextBoolean(),
        limit = rnd.nextInt(),
        uncapped = rnd.nextBoolean(),
        reflectSince = rnd.nextLong(),
        independentChat = rnd.nextBoolean(),
        initiativeLevel = when (rnd.nextInt(3)) {
            0 -> null
            1 -> rnd.nextInt(-5, 6)
            else -> listOf(0, 1, 2)[rnd.nextInt(3)]
        },
        useConnectedModel = rnd.nextBoolean()
    )

    private fun randomVoices(rnd: Random): VoiceVendor =
        VoiceVendor.values()[rnd.nextInt(VoiceVendor.values().size)]

    private fun randomSettings(rnd: Random): CoreSettings = CoreSettings(
        letters = randomLetterAccess(rnd),
        persona = HomePersona.values()[rnd.nextInt(HomePersona.values().size)],
        showAdvancedTiers = rnd.nextBoolean(),
        l2Enabled = rnd.nextBoolean(),
        globalComfortOverlay = rnd.nextBoolean(),
        access = randomAccessOptions(rnd),
        modelHintSeen = rnd.nextBoolean(),
        saveLiveMedia = when (rnd.nextInt(3)) {
            0 -> null
            1 -> true
            else -> false
        },
        backgroundDigestEnabled = rnd.nextBoolean(),
        digestIntervalMin = when (rnd.nextInt(5)) {
            0 -> Int.MIN_VALUE
            1 -> -1
            2 -> 0
            3 -> Int.MAX_VALUE
            else -> rnd.nextInt()
        },
        streamReply = rnd.nextBoolean(),
        usageSeconds = when (rnd.nextInt(4)) {
            0 -> Long.MIN_VALUE
            1 -> -1L
            2 -> Long.MAX_VALUE
            else -> rnd.nextLong()
        },
        dshGoHintDismissed = rnd.nextBoolean(),
        dshGoPackage = randomString(rnd),
        transcript = TranscriptConfig(
            enabled = rnd.nextBoolean(),
            treeUri = randomString(rnd),
            cloudTranscribe = rnd.nextBoolean(),
            model = randomString(rnd)
        ),
        brain = BrainConfig(
            endpoint = randomString(rnd),
            model = randomString(rnd),
            reasoningEffort = ReasoningEffort.values()[rnd.nextInt(ReasoningEffort.values().size)]
        ),
        visionBrain = BrainConfig(
            endpoint = randomString(rnd),
            model = randomString(rnd),
            reasoningEffort = ReasoningEffort.values()[rnd.nextInt(ReasoningEffort.values().size)]
        ),
        dreamingEnabled = rnd.nextBoolean(),
        memoryDeferral = DeferralPermission.values()[rnd.nextInt(DeferralPermission.values().size)],
        dreamIntervalHours = when (rnd.nextInt(5)) {
            0 -> Int.MIN_VALUE
            1 -> -1
            2 -> 0
            3 -> Int.MAX_VALUE
            else -> rnd.nextInt()
        },
        hapticsEnabled = rnd.nextBoolean(),
        notifFilter = NotificationFilterConfig(
            blockOtpCodes = rnd.nextBoolean(),
            collapseBurstWindowSec = when (rnd.nextInt(4)) {
                0 -> Int.MIN_VALUE
                1 -> -1
                2 -> Int.MAX_VALUE
                else -> rnd.nextInt()
            },
            mutedPackages = randomStringSet(rnd)
        ),
        voice = VoiceConfig(
            asrVendor = randomVoices(rnd),
            asrEndpoint = randomString(rnd),
            asrModel = randomString(rnd),
            ttsVendor = randomVoices(rnd),
            ttsEndpoint = randomString(rnd),
            ttsVoice = randomString(rnd),
            ttsModel = randomString(rnd),
            ttsRealtimeModel = randomString(rnd),
            fullDuplex = rnd.nextBoolean(),
            smartDuplex = rnd.nextBoolean(),
            vadSilenceMs = rnd.nextInt(),
            autoFallbackSystem = rnd.nextBoolean(),
            accountVoice = rnd.nextBoolean(),
            quickReply = rnd.nextBoolean(),
            boundVoiceKeys = rnd.nextBoolean(),
            preferAccount = rnd.nextBoolean()
        )
    )

    // 1. AccessOptions: consent coupling + WHALE page guard + destructive-field immutability.
    @Test
    fun fuzzAccessOptionsConsentAndSharesInvariants() {
        val rnd = Random(10_001)
        val pages = listOf(
            "MAIN", "WORLD", "NOTEBOOK", "GALLERY", "WHALE",
            "whale", "Whale", " WHALE ", "WHALE\u0000", "ＷHALE", "", "\u0000", "../MAIN"
        )
        repeat(400) { round ->
            val before = randomAccessOptions(rnd)
            val enabled = rnd.nextBoolean()
            val after = before.withAccountDream(enabled)

            assertEquals("round=$round accountDream", enabled, after.accountDream)
            assertEquals(
                "round=$round cloudDream must only survive when enabling or when accountDream was already off",
                before.cloudDream && (enabled || !before.accountDream),
                after.cloudDream
            )
            // Enabling account dream must never auto-grant cloud dream.
            if (enabled && !before.cloudDream) {
                assertFalse("round=$round enabling accountDream granted cloudDream", after.cloudDream)
            }
            // Disabling an active account dream must revoke coupled cloud dream.
            if (!enabled && before.accountDream) {
                assertFalse("round=$round disabling accountDream left cloudDream on", after.cloudDream)
            }
            // All unrelated permissions must remain untouched.
            assertEquals(before.useMemory, after.useMemory)
            assertEquals(before.sharedPages, after.sharedPages)
            assertEquals(before.cloudDigest, after.cloudDigest)
            assertEquals(before.cloudNotifications, after.cloudNotifications)
            assertEquals(before.cloudProposals, after.cloudProposals)
            assertEquals(before.accountVision, after.accountVision)
            // Idempotence of repeated same-direction consent updates.
            assertEquals("round=$round withAccountDream not idempotent", after, after.withAccountDream(enabled))

            val page = if (rnd.nextBoolean()) pages[rnd.nextInt(pages.size)] else randomString(rnd)
            val shared = before.shares(page)
            assertEquals(
                "round=$round shares formula mismatch page=$page",
                before.useMemory && page != "WHALE" && page in before.sharedPages,
                shared
            )
            if (!before.useMemory || page == "WHALE") {
                assertFalse("round=$round page must never share page=$page", shared)
            }
        }
    }

    // 2. CoreSettings.withIntelligence valid slider levels (0..2) preserve all other settings.
    @Test
    fun fuzzWithIntelligenceValidLevelsInvariants() {
        val rnd = Random(10_002)
        val levels = intArrayOf(0, 1, 2)
        repeat(300) { round ->
            val before = randomSettings(rnd)
            val level = levels[rnd.nextInt(levels.size)]
            val after = before.withIntelligence(level)

            assertEquals("round=$round level", level, after.letters.initiativeLevel)
            assertEquals("round=$round notify", level > 0, after.letters.notify)
            assertEquals("round=$round uncapped", level == 2, after.letters.uncapped)
            assertEquals(
                "round=$round reflectSince",
                if (level < 2) 0L else before.letters.reflectSince,
                after.letters.reflectSince
            )
            assertEquals(
                "round=$round useConnectedModel",
                before.letters.useConnectedModel || level == 2,
                after.letters.useConnectedModel
            )
            assertEquals("round=$round streamReply", level >= 1, after.streamReply)
            assertEquals("round=$round smartDuplex", level >= 1, after.voice.smartDuplex)
            assertEquals("round=$round quickReply", level == 2, after.voice.quickReply)
            assertEquals("round=$round fullDuplex", level == 2, after.voice.fullDuplex)
            assertEquals(
                "round=$round preferAccount",
                level == 2 || before.voice.preferAccount,
                after.voice.preferAccount
            )
            assertEquals("round=$round checksMail", level == 2, after.letters.checksMail)
            // Non-intelligence fields untouched.
            assertEquals(before.access, after.access)
            assertEquals(before.brain, after.brain)
            assertEquals(before.visionBrain, after.visionBrain)
            assertEquals(before.transcript, after.transcript)
            assertEquals(before.notifFilter, after.notifFilter)
            assertEquals(before.letters.shape, after.letters.shape)
            assertEquals(before.letters.destination, after.letters.destination)
            assertEquals(before.letters.cloudSince, after.letters.cloudSince)
            assertEquals(before.letters.limit, after.letters.limit)
            // Applying the same level twice is stable.
            assertEquals("round=$round not idempotent", after, after.withIntelligence(level))
        }
    }

    // 3. CoreSettings.withIntelligence must not leak an uncaught exception for out-of-range levels.
    // This test intentionally exposes CoreSettings.kt:58-59 -> LetterAccess.withInitiative require().
    @Test
    fun fuzzWithIntelligenceOutOfRangeLevelsMustNotThrow() {
        val rnd = Random(10_003)
        val seeded = intArrayOf(Int.MIN_VALUE, -1000, -1, 3, 4, 1000, Int.MAX_VALUE)
        val failures = LinkedHashSet<String>()
        repeat(300) { round ->
            val level = when {
                round < seeded.size -> seeded[round]
                else -> {
                    var v = rnd.nextInt()
                    while (v in 0..2) v = rnd.nextInt()
                    v
                }
            }
            val before = randomSettings(rnd)
            try {
                val after = before.withIntelligence(level)
                // If it does not throw, it must not leave partially applied preferences.
                assertEquals(level >= 1, after.streamReply)
                assertEquals(level >= 1, after.voice.smartDuplex)
            } catch (t: Throwable) {
                if (failures.size < 12) {
                    failures += "level=$level -> ${t::class.qualifiedName}: ${t.message}"
                }
            }
        }
        assertTrue(
            "withIntelligence leaked uncaught exceptions for out-of-range levels: $failures",
            failures.isEmpty()
        )
    }

    // 4. CoreSettings.resetAccountUses revokes account-scoped grants and is idempotent.
    @Test
    fun fuzzResetAccountUsesInvariants() {
        val rnd = Random(10_004)
        repeat(400) { round ->
            val before = randomSettings(rnd)
            val hadModelUse = before.letters.destination.isNotEmpty() ||
                before.letters.independentChat ||
                before.letters.reflectSince > 0 ||
                before.letters.cloudSince > 0 ||
                before.letters.initiativeLevel == 2

            val after = before.resetAccountUses()
            val expectedCloudDream = before.access.cloudDream && !before.access.accountDream

            assertFalse("round=$round accountDream", after.access.accountDream)
            assertFalse("round=$round accountVision", after.access.accountVision)
            assertEquals("round=$round cloudDream coupling", expectedCloudDream, after.access.cloudDream)
            assertFalse("round=$round accountVoice", after.voice.accountVoice)

            assertEquals("round=$round destination", "", after.letters.destination)
            assertEquals("round=$round cloudSince", 0L, after.letters.cloudSince)
            assertFalse("round=$round uncapped", after.letters.uncapped)
            assertEquals("round=$round reflectSince", 0L, after.letters.reflectSince)
            assertFalse("round=$round independentChat", after.letters.independentChat)
            assertEquals(
                "round=$round useConnectedModel first-connection default",
                if (hadModelUse) false else before.letters.useConnectedModel,
                after.letters.useConnectedModel
            )
            // Non-account letter fields remain as defined by offline().
            assertEquals(before.letters.shape, after.letters.shape)
            assertEquals(before.letters.since, after.letters.since)
            assertEquals(before.letters.notify, after.letters.notify)
            assertEquals(before.letters.limit, after.letters.limit)
            assertEquals(before.letters.initiativeLevel, after.letters.initiativeLevel)
            // All non-target settings preserved.
            assertEquals(before.copy(letters = after.letters, voice = after.voice, access = after.access), after)
            // Idempotence.
            assertEquals("round=$round resetAccountUses not idempotent", after, after.resetAccountUses())
        }
    }

    // 5. CoreSettings JSON round-trip with adversarial strings and extreme numbers.
    @Test
    fun fuzzCoreSettingsJsonRoundTrip() {
        val rnd = Random(10_005)
        val strict = Json { encodeDefaults = true }
        val pretty = Json {
            encodeDefaults = true
            prettyPrint = true
        }
        val serializer = CoreSettings.serializer()
        repeat(300) { round ->
            val original = randomSettings(rnd)
            val encoder = if (rnd.nextBoolean()) strict else pretty
            val encoded = encoder.encodeToString(serializer, original)
            // JSON strings must never contain raw control characters (must be escaped).
            // Whitespace outside strings (e.g. pretty-print newlines) is legitimate JSON.
            var inString = false
            var escaped = false
            for (i in encoded.indices) {
                val c = encoded[i]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == '"') {
                        inString = false
                    } else if (c.code < 0x20) {
                        throw AssertionError("round=$round raw control U+${c.code.toString(16)} in JSON string at $i")
                    }
                } else if (c == '"') {
                    inString = true
                }
            }
            val decoded = strict.decodeFromString(serializer, encoded)
            // Persisted numeric ranges are normalized at the serialization boundary.
            assertEquals("round=$round round-trip mismatch", original.sanitized(), decoded)
            // Re-encoding a decoded model must decode to the same value.
            val encodedAgain = strict.encodeToString(serializer, decoded)
            assertEquals(
                "round=$round double round-trip mismatch",
                decoded,
                strict.decodeFromString(serializer, encodedAgain)
            )
        }
    }

    // 6. Malformed / deeply nested / mutated JSON must fail with SerializationException, never crash.
    @Test
    fun fuzzMalformedCoreSettingsJsonFailsSafely() {
        val rnd = Random(10_006)
        val strict = Json { encodeDefaults = true }
        val tolerant = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }
        val serializer = CoreSettings.serializer()
        val base = strict.encodeToString(serializer, CoreSettings())
        val tokens = listOf(
            "\"", "{", "}", "[", "]", ",", ":", "null", "true", "false",
            "NaN", "Infinity", "-1e9999", "\\u0000", "\\uD800", "\\",
            "\u0000", "\uD800", "/*", "//", "\n", "\t", "..\\", "__proto__",
            "9".repeat(400)
        )
        val unexpected = LinkedHashSet<String>()

        fun inspect(input: String) {
            for (decoder in listOf(strict, tolerant)) {
                try {
                    val decoded = decoder.decodeFromString(serializer, input)
                    // Any accepted document must still be stable across a round-trip.
                    val reencoded = decoder.encodeToString(serializer, decoded)
                    val again = decoder.decodeFromString(serializer, reencoded)
                    if (decoded != again) {
                        if (unexpected.size < 12) {
                            unexpected += "unstable accepted document: ${input.take(120)}"
                        }
                    }
                } catch (_: SerializationException) {
                    // Expected for malformed input.
                } catch (t: Throwable) {
                    if (unexpected.size < 12) {
                        unexpected += "input=${input.take(120)} -> ${t::class.qualifiedName}: ${t.message}"
                    }
                }
            }
        }

        repeat(400) { round ->
            when (round % 4) {
                0 -> {
                    val sb = StringBuilder(base)
                    repeat(rnd.nextInt(1, 8)) {
                        when (rnd.nextInt(4)) {
                            0 -> if (sb.isNotEmpty()) sb.deleteCharAt(rnd.nextInt(sb.length))
                            1 -> sb.insert(rnd.nextInt(sb.length + 1), tokens[rnd.nextInt(tokens.size)])
                            2 -> if (sb.isNotEmpty()) {
                                sb.setCharAt(rnd.nextInt(sb.length), tokens[rnd.nextInt(tokens.size)].first())
                            }
                            else -> if (sb.length < 16000) sb.append(tokens[rnd.nextInt(tokens.size)])
                        }
                    }
                    inspect(sb.toString())
                }
                1 -> inspect(randomString(rnd))
                2 -> {
                    val depth = rnd.nextInt(1, 65)
                    val nested = when (rnd.nextInt(4)) {
                        0 -> "[".repeat(depth) + "]".repeat(depth)
                        1 -> "{\"x\":".repeat(depth) + "null" + "}".repeat(depth)
                        2 -> "{\"letters\":" + "{\"unknown\":".repeat(depth) + "1" + "}".repeat(depth) + "}"
                        else -> "{\"letters\":{\"shape\":" + "9".repeat(rnd.nextInt(1, 200)) + "}}"
                    }
                    inspect(nested)
                }
                else -> {
                    val sb = StringBuilder()
                    val alphabet = "{}[]\":,truefalsnul0123456789.eE+-\\u \t\n\r\u0000\uD800"
                    repeat(rnd.nextInt(0, 512)) {
                        sb.append(alphabet[rnd.nextInt(alphabet.length)])
                    }
                    inspect(sb.toString())
                }
            }
        }
        assertTrue(
            "malformed JSON produced unexpected exceptions or instability: $unexpected",
            unexpected.isEmpty()
        )
    }

    // 7. Persisted malformed numeric settings must not bypass sane range invariants.
    // This test intentionally exposes missing validation in CoreSettings.kt and CoreSettingsRepository.
    @Test
    fun fuzzExtremeNumericSettingsMustBeRejectedOrClamped() {
        val rnd = Random(10_007)
        val json = Json { encodeDefaults = true }
        val serializer = CoreSettings.serializer()
        val seeded = intArrayOf(Int.MIN_VALUE, -100, -1, 0, 1, 1441, Int.MAX_VALUE)
        val violations = LinkedHashSet<String>()
        repeat(300) { round ->
            val n = when {
                round < seeded.size -> seeded[round]
                rnd.nextInt(2) == 0 -> rnd.nextInt(Int.MIN_VALUE, 0)
                else -> rnd.nextInt(1441, Int.MAX_VALUE)
            }
            val usage = when (rnd.nextInt(4)) {
                0 -> Long.MIN_VALUE
                1 -> -1L
                2 -> Long.MAX_VALUE
                else -> rnd.nextLong()
            }
            val original = CoreSettings(
                digestIntervalMin = n,
                dreamIntervalHours = n,
                usageSeconds = usage,
                notifFilter = NotificationFilterConfig(collapseBurstWindowSec = n)
            )
            val persisted = json.encodeToString(serializer, original)
            val decoded = json.decodeFromString(serializer, persisted)

            if (decoded.digestIntervalMin <= 0 || decoded.digestIntervalMin > 1440) {
                if (violations.size < 12) violations += "digestIntervalMin=${decoded.digestIntervalMin}"
            }
            if (decoded.dreamIntervalHours <= 0) {
                if (violations.size < 12) violations += "dreamIntervalHours=${decoded.dreamIntervalHours}"
            }
            if (decoded.usageSeconds < 0) {
                if (violations.size < 12) violations += "usageSeconds=${decoded.usageSeconds}"
            }
            if (decoded.notifFilter.collapseBurstWindowSec < 0) {
                if (violations.size < 12) {
                    violations += "collapseBurstWindowSec=${decoded.notifFilter.collapseBurstWindowSec}"
                }
            }
        }
        assertTrue(
            "CoreSettings/json accepted out-of-range persisted values without validation/clamping: $violations",
            violations.isEmpty()
        )
    }

    // 8. Android-bound files are static-audited; marker asserts pure defaults of CoreRoot models.
    @Test
    fun staticAuditMarker() {
        val defaults = CoreSettings()
        assertEquals(30, defaults.digestIntervalMin)
        assertEquals(12, defaults.dreamIntervalHours)
        assertEquals(DeferralPermission.UNDECIDED, defaults.memoryDeferral)
        assertTrue(AccessOptions().shares("MAIN"))
        assertFalse(AccessOptions().shares("WHALE"))
    }
}
