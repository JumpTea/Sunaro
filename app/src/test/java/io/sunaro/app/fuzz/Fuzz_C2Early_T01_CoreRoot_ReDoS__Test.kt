// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.AccessOptions
import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.CoreSettingsRepository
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
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.voice.VoiceConfig
import io.sunaro.app.core.voice.VoiceVendor
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * Cycle 1 / C2Early_T01_CoreRoot_ReDoS_ adversarial fuzz tests.
 *
 * Focus: ReDoS-shaped payloads, very long repeated strings, UTF-16 surrogate pairs
 * (including lone surrogates), RTL/bidi control characters, and NUL/control-byte
 * boundaries over the pure-JVM surface of:
 *   - AccessOptions.kt
 *   - CoreSettings.kt (CoreSettings, sanitized/withIntelligence/resetAccountUses,
 *     CoreSettingsRepository and serializers)
 *
 * Android-bound files (CoreHost.kt, EmanatorCore.kt, CoreAssembly.kt, SunaroApp.kt)
 * cannot be instantiated in a pure JVM unit test and are statically audited in the report.
 */
class Fuzz_C2Early_T01_CoreRoot_ReDoS__Test {

    private val redosSamples = listOf(
        "(a+)+$",
        "^(a+)+$",
        "(a|aa)+$",
        "(a|a?)+$",
        "(.*a){20}",
        "(?:a|aa)+!",
        "(a+)+\\1",
        "a".repeat(1024) + "!",
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa!",
        "a?".repeat(200) + "a".repeat(200),
        "(\\w+\\s?)*$",
        "([a-zA-Z]+)*$",
        "\u202E(a+)+$\u2069",
        "(a\u0000+)+$",
        "(\uD800|\uDC00)+$"
    ).toTypedArray()

    private val unicodeSamples = listOf(
        "",
        " ",
        "\u0000",
        "a\u0000b",
        "\u0000\u0001\u001F\u007F\u0085",
        "\u000B\u000C\u001B",
        "\u202E",
        "\u202A\u202B\u202C\u202D\u202E\u202F",
        "\u2066\u2067\u2068\u2069",
        "\u200E\u200F\u061C",
        "\uD800",
        "\uDC00",
        "\uD800\uDC00",
        "\uDBFF\uDFFF",
        "\uD800\uD800",
        "\uDC00\uD800",
        "a\uD83D\uDE00b",
        "😀👨‍👩‍👧‍👦",
        "مرحبا\u202Eabc",
        "שלום\u2066xyz\u2069",
        "العربية\u200F",
        "WHALE",
        "WHALE\u202E",
        "\u202EWHALE",
        "ＷHALE",
        "WHALE\u0000",
        "whale",
        "MAIN",
        "x".repeat(4096),
        "中".repeat(2048),
        "a\"b\\c\n\r\t\u0000",
        "{\"json\":bad}",
        "[1,2,3]",
        "null",
        "\uFFFF\uFEFF"
    )

    private fun preview(s: String): String {
        val head = s.take(48)
        val sb = StringBuilder()
        for (c in head) {
            val code = c.code
            if (code < 0x20 || code == 0x7F || code in 0x80..0x9F ||
                code in 0xD800..0xDFFF || code == 0x202E || code == 0x2066 ||
                code == 0x2067 || code == 0x2068 || code == 0x2069
            ) {
                sb.append("\\u").append(code.toString(16).padStart(4, '0'))
            } else {
                sb.append(c)
            }
        }
        if (s.length > head.length) sb.append("...(len=").append(s.length).append(')')
        return sb.toString()
    }

    private fun randomCodeUnit(rnd: Random): Char = when (rnd.nextInt(8)) {
        0 -> rnd.nextInt(0x00, 0x20).toChar()
        1 -> rnd.nextInt(0x7F, 0xA0).toChar()
        2 -> rnd.nextInt(0x202A, 0x2030).toChar()
        3 -> rnd.nextInt(0x2066, 0x206A).toChar()
        4 -> rnd.nextInt(0xD800, 0xE000).toChar()
        5 -> redosSamples[rnd.nextInt(redosSamples.size)].let { sample ->
            if (sample.isEmpty()) 'a' else sample[rnd.nextInt(sample.length)]
        }
        6 -> (0x20 + rnd.nextInt(0x5F)).toChar()
        else -> rnd.nextInt(0, 0x10000).toChar()
    }

    private fun mutate(rnd: Random, base: String): String {
        var s = base
        val ops = 1 + rnd.nextInt(4)
        repeat(ops) {
            when (rnd.nextInt(8)) {
                0 -> if (s.isNotEmpty()) s = s.substring(0, rnd.nextInt(s.length))
                1 -> {
                    val pos = rnd.nextInt(s.length + 1)
                    s = s.substring(0, pos) + randomCodeUnit(rnd) + s.substring(pos)
                }
                2 -> if (s.isNotEmpty()) {
                    val p = rnd.nextInt(s.length)
                    s = s.substring(0, p) + s.substring(p + 1)
                }
                3 -> s = s + unicodeSamples[rnd.nextInt(unicodeSamples.size)]
                4 -> s = redosSamples[rnd.nextInt(redosSamples.size)] + s
                5 -> if (s.length < 16_384) s = s.repeat(1 + rnd.nextInt(3))
                6 -> s = "\u202E" + s + "\u2069"
                else -> s = unicodeSamples[rnd.nextInt(unicodeSamples.size)] + s
            }
            if (s.length > 65_536) s = s.substring(0, 65_536)
        }
        return s
    }

    private fun randomString(rnd: Random): String = when (rnd.nextInt(8)) {
        0 -> unicodeSamples[rnd.nextInt(unicodeSamples.size)]
        1 -> redosSamples[rnd.nextInt(redosSamples.size)]
        2 -> mutate(rnd, unicodeSamples[rnd.nextInt(unicodeSamples.size)])
        3 -> buildString {
            repeat(rnd.nextInt(0, 65)) { append(rnd.nextInt(0, 0x10000).toChar()) }
        }
        4 -> {
            val unit = unicodeSamples[rnd.nextInt(unicodeSamples.size)]
            if (unit.isNotEmpty() && rnd.nextInt(12) == 0) unit.repeat(rnd.nextInt(1, 9)) else unit
        }
        5 -> buildString {
            repeat(rnd.nextInt(0, 65)) { append(rnd.nextInt(0, 0x80).toChar()) }
        }
        6 -> "a".repeat(rnd.nextInt(0, 4097))
        else -> buildString {
            repeat(rnd.nextInt(0, 6)) { append(unicodeSamples[rnd.nextInt(unicodeSamples.size)]) }
        }
    }

    private fun randomStringSet(rnd: Random, maxSize: Int = 5): Set<String> {
        val result = LinkedHashSet<String>()
        repeat(rnd.nextInt(0, maxSize + 1)) { result.add(randomString(rnd)) }
        return result
    }

    private fun randomSettings(rnd: Random): CoreSettings = CoreSettings(
        letters = LetterAccess(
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
        ),
        persona = HomePersona.values()[rnd.nextInt(HomePersona.values().size)],
        showAdvancedTiers = rnd.nextBoolean(),
        l2Enabled = rnd.nextBoolean(),
        globalComfortOverlay = rnd.nextBoolean(),
        access = AccessOptions(
            useMemory = rnd.nextBoolean(),
            sharedPages = randomStringSet(rnd, 6),
            cloudDream = rnd.nextBoolean(),
            cloudDigest = rnd.nextBoolean(),
            cloudNotifications = rnd.nextBoolean(),
            cloudProposals = rnd.nextBoolean(),
            accountDream = rnd.nextBoolean(),
            accountVision = rnd.nextBoolean()
        ),
        modelHintSeen = rnd.nextBoolean(),
        saveLiveMedia = when (rnd.nextInt(3)) {
            0 -> null
            1 -> true
            else -> false
        },
        backgroundDigestEnabled = rnd.nextBoolean(),
        digestIntervalMin = when (rnd.nextInt(6)) {
            0 -> Int.MIN_VALUE
            1 -> -1
            2 -> 0
            3 -> 14
            4 -> Int.MAX_VALUE
            else -> rnd.nextInt()
        },
        streamReply = rnd.nextBoolean(),
        usageSeconds = when (rnd.nextInt(5)) {
            0 -> Long.MIN_VALUE
            1 -> -1L
            2 -> 0L
            3 -> Long.MAX_VALUE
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
        dreamIntervalHours = when (rnd.nextInt(6)) {
            0 -> Int.MIN_VALUE
            1 -> -1
            2 -> 0
            3 -> 1
            4 -> Int.MAX_VALUE
            else -> rnd.nextInt()
        },
        hapticsEnabled = rnd.nextBoolean(),
        notifFilter = NotificationFilterConfig(
            blockOtpCodes = rnd.nextBoolean(),
            collapseBurstWindowSec = when (rnd.nextInt(5)) {
                0 -> Int.MIN_VALUE
                1 -> -1
                2 -> 0
                3 -> Int.MAX_VALUE
                else -> rnd.nextInt()
            },
            mutedPackages = randomStringSet(rnd, 5)
        ),
        voice = VoiceConfig(
            asrVendor = VoiceVendor.values()[rnd.nextInt(VoiceVendor.values().size)],
            asrEndpoint = randomString(rnd),
            asrModel = randomString(rnd),
            ttsVendor = VoiceVendor.values()[rnd.nextInt(VoiceVendor.values().size)],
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

    // ---------------------------------------------------------------------
    // 1. AccessOptions.shares: exact-match WHALE guard under bidi/surrogate/NUL
    //    lookalikes, long repeated strings and ReDoS-shaped page names.
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_AccessOptions_shares_ReDoS_UnicodeControlBoundaries() {
        val rnd = Random(0x01D00 + 1)
        val pagePool = unicodeSamples + redosSamples.toList()
        repeat(450) { round ->
            val sharedPages = LinkedHashSet<String>()
            if (rnd.nextBoolean()) sharedPages.add("MAIN")
            if (rnd.nextBoolean()) sharedPages.add("WHALE")
            repeat(rnd.nextInt(0, 6)) {
                val candidate = if (rnd.nextBoolean()) {
                    pagePool[rnd.nextInt(pagePool.size)]
                } else {
                    mutate(rnd, pagePool[rnd.nextInt(pagePool.size)])
                }
                sharedPages.add(candidate)
            }
            val options = AccessOptions(
                useMemory = rnd.nextBoolean(),
                sharedPages = sharedPages
            )
            val page = when (rnd.nextInt(7)) {
                0 -> pagePool[rnd.nextInt(pagePool.size)]
                1 -> "WHALE"
                2 -> mutate(rnd, "WHALE")
                3 -> redosSamples[rnd.nextInt(redosSamples.size)]
                4 -> "WHALE" + unicodeSamples[rnd.nextInt(unicodeSamples.size)]
                5 -> "x".repeat(rnd.nextInt(0, 65_537))
                else -> mutate(rnd, pagePool[rnd.nextInt(pagePool.size)])
            }
            val shared = try {
                options.shares(page)
            } catch (t: Throwable) {
                throw AssertionError(
                    "round=$round shares threw ${t::class.simpleName}: ${t.message} " +
                        "len=${page.length} preview=${preview(page)}",
                    t
                )
            }
            val expected = options.useMemory && page != "WHALE" && page in sharedPages
            assertEquals(
                "round=$round shares mismatch page=${preview(page)} useMemory=${options.useMemory} " +
                    "sharedSize=${sharedPages.size}",
                expected,
                shared
            )
            if (page == "WHALE") {
                assertFalse("round=$round literal WHALE must never share", shared)
            }
            if (!options.useMemory) {
                assertFalse("round=$round useMemory=false must never share", shared)
            }
            assertEquals(
                "round=$round shares must be deterministic",
                shared,
                options.shares(page)
            )
            // Encoding lookalikes must not collapse into the literal WHALE block.
            if (page != "WHALE" && sharedPages.contains(page)) {
                assertTrue("round=$round exact set member should share unless disabled", shared || !options.useMemory)
            }
        }
    }

    // ---------------------------------------------------------------------
    // 2. CoreSettings serializer round-trip: NUL/control bytes must be escaped,
    //    bidi/surrogates/long repeats preserved, numeric ranges clamped.
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_CoreSettings_serializerSurrogateNulBidiAndClampBounds() {
        val rnd = Random(0x01D00 + 2)
        val serializer = CoreSettings.serializer()
        repeat(500) { round ->
            val original = randomSettings(rnd)
            val encoded = try {
                CoreJson.encodeToString(serializer, original)
            } catch (t: Throwable) {
                throw AssertionError(
                    "round=$round encodeToString threw ${t::class.simpleName}: ${t.message}",
                    t
                )
            }
            for (i in encoded.indices) {
                val code = encoded[i].code
                if (code < 0x20) {
                    throw AssertionError(
                        "round=$round raw control U+${code.toString(16)} leaked into JSON at index=$i"
                    )
                }
            }
            val decoded = try {
                CoreJson.decodeFromString(serializer, encoded)
            } catch (t: Throwable) {
                throw AssertionError(
                    "round=$round decodeFromString threw ${t::class.simpleName}: ${t.message}",
                    t
                )
            }
            val expected = original.sanitized()
            assertEquals("round=$round round-trip mismatch", expected, decoded)
            assertTrue("round=$round digest lower bound", decoded.digestIntervalMin in 15..1440)
            assertTrue("round=$round dream lower bound", decoded.dreamIntervalHours in 1..168)
            assertTrue("round=$round usage non-negative", decoded.usageSeconds >= 0L)
            assertTrue(
                "round=$round burst window bounds",
                decoded.notifFilter.collapseBurstWindowSec in 0..120
            )
            assertEquals(
                "round=$round sanitized must be idempotent",
                decoded,
                decoded.sanitized()
            )
            assertEquals(
                "round=$round adversarial strings must survive round-trip",
                original.dshGoPackage,
                decoded.dshGoPackage
            )
            assertEquals(
                "round=$round transcript strings must survive round-trip",
                original.transcript,
                decoded.transcript
            )
            assertEquals(
                "round=$round access sharedPages must survive round-trip",
                original.access.sharedPages,
                decoded.access.sharedPages
            )
            val encodedAgain = CoreJson.encodeToString(serializer, decoded)
            assertEquals(
                "round=$round double round-trip unstable",
                decoded,
                CoreJson.decodeFromString(serializer, encodedAgain)
            )
        }
    }

    // ---------------------------------------------------------------------
    // 3. Malformed / control-byte / deep-repeat JSON fed to CoreSettings.serializer
    //    must only succeed or raise SerializationException, never arbitrary errors.
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_CoreSettings_malformedControlAndLongRepeatJsonFailsSafely() {
        val rnd = Random(0x01D00 + 3)
        val serializer = CoreSettings.serializer()
        val base = CoreJson.encodeToString(serializer, CoreSettings())
        val tokens = listOf(
            "\"", "{", "}", "[", "]", ",", ":", "null", "true", "false",
            "NaN", "Infinity", "-1e9999", "\\u0000", "\\uD800", "\\uDFFF",
            "\\u202E", "\\u2069", "\\u0001", "\\",
            "\u0000", "\u0001", "\u001F", "\u007F", "\u0085",
            "\uD800", "\uDC00", "\u202E", "\u2066", "\u2069",
            "/*", "//", "\n", "\r", "\t", "..\\", "__proto__",
            "9".repeat(400), "(a+)+$", "\"".repeat(64), "\\".repeat(64),
            "a".repeat(4096)
        )
        val unexpected = LinkedHashSet<String>()

        fun inspect(input: String, round: Int) {
            try {
                val decoded = CoreJson.decodeFromString(serializer, input)
                val reencoded = CoreJson.encodeToString(serializer, decoded)
                val again = CoreJson.decodeFromString(serializer, reencoded)
                if (decoded != again && unexpected.size < 12) {
                    unexpected += "round=$round unstable accepted document preview=${preview(input)}"
                }
                if (decoded.digestIntervalMin !in 15..1440 && unexpected.size < 12) {
                    unexpected += "round=$round decoded digestIntervalMin=${decoded.digestIntervalMin}"
                }
                if (decoded.dreamIntervalHours !in 1..168 && unexpected.size < 12) {
                    unexpected += "round=$round decoded dreamIntervalHours=${decoded.dreamIntervalHours}"
                }
                if (decoded.usageSeconds < 0 && unexpected.size < 12) {
                    unexpected += "round=$round decoded usageSeconds=${decoded.usageSeconds}"
                }
                if (decoded.notifFilter.collapseBurstWindowSec !in 0..120 && unexpected.size < 12) {
                    unexpected += "round=$round decoded burst=${decoded.notifFilter.collapseBurstWindowSec}"
                }
            } catch (_: SerializationException) {
                // Expected rejection for malformed JSON.
            } catch (t: Throwable) {
                if (unexpected.size < 12) {
                    unexpected += "round=$round preview=${preview(input)} -> " +
                        "${t::class.qualifiedName}: ${t.message}"
                }
            }
        }

        repeat(400) { round ->
            when (round % 5) {
                0 -> {
                    val sb = StringBuilder(base)
                    repeat(rnd.nextInt(1, 9)) {
                        when (rnd.nextInt(4)) {
                            0 -> if (sb.isNotEmpty()) sb.deleteCharAt(rnd.nextInt(sb.length))
                            1 -> sb.insert(rnd.nextInt(sb.length + 1), tokens[rnd.nextInt(tokens.size)])
                            2 -> if (sb.isNotEmpty()) {
                                sb.setCharAt(rnd.nextInt(sb.length), tokens[rnd.nextInt(tokens.size)].first())
                            }
                            else -> if (sb.length < 20_000) sb.append(tokens[rnd.nextInt(tokens.size)])
                        }
                    }
                    inspect(sb.toString(), round)
                }
                1 -> inspect(mutate(rnd, unicodeSamples[rnd.nextInt(unicodeSamples.size)]), round)
                2 -> {
                    val depth = 1 + (round % 48)
                    val nested = when (rnd.nextInt(4)) {
                        0 -> "{".repeat(1) + "\"unknown\":" + "[".repeat(depth) + "\"x\"".repeat(1) +
                            "]".repeat(depth) + "}"
                        1 -> "{\"letters\":" + "{\"unknown\":".repeat(depth) + "null" +
                            "}".repeat(depth) + "}"
                        2 -> "{\"dshGoPackage\":\"" + "\\u0000\\uD800\\u202E".repeat(200) + "\"}"
                        else -> "{\"digestIntervalMin\":" + "9".repeat(1 + rnd.nextInt(300)) +
                            ",\"dreamIntervalHours\":-999,\"usageSeconds\":-999," +
                            "\"notifFilter\":{\"collapseBurstWindowSec\":999}}"
                    }
                    inspect(nested, round)
                }
                3 -> {
                    val sb = StringBuilder()
                    val alphabet = "{}[]\":,truefalsnul0123456789.eE+-\\u \t\n\r\u0000\u0001\u202E\uD800\uDC00"
                    repeat(rnd.nextInt(0, 768)) {
                        sb.append(alphabet[rnd.nextInt(alphabet.length)])
                    }
                    inspect(sb.toString(), round)
                }
                else -> {
                    val valid = CoreSettings(
                        dshGoPackage = redosSamples[rnd.nextInt(redosSamples.size)] +
                            "\u202E" + "\\\"\u0000".repeat(rnd.nextInt(0, 50)),
                        transcript = TranscriptConfig(treeUri = "\uD800\uDC00\u0000\u202E".repeat(rnd.nextInt(0, 50)))
                    )
                    val text = CoreJson.encodeToString(serializer, valid)
                    inspect(text, round)
                }
            }
        }
        assertTrue(
            "malformed/control JSON produced unexpected exceptions or unstable values: $unexpected",
            unexpected.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 4. CoreSettingsRepository persistence with adversarial strings + clamp
    //    boundaries; every reload must reproduce the sanitized model exactly.
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_CoreSettingsRepository_adversarialPersistenceAndReload() {
        val rnd = Random(0x01D00 + 4)
        val parent = Files.createTempDirectory("sunaro_fuzz_c2_t01_4").toFile()
        try {
            val dir = File(parent, "emanator").apply { mkdirs() }
            val repo = CoreSettingsRepository(JsonStore(dir))
            var expected = repo.current()
            repeat(300) { round ->
                val candidate = randomSettings(rnd).copy(brain = BrainConfig())
                val updated = try {
                    repo.update { candidate }
                } catch (t: Throwable) {
                    throw AssertionError(
                        "round=$round repository.update threw ${t::class.simpleName}: ${t.message}",
                        t
                    )
                }
                assertTrue("round=$round update should succeed", updated)
                expected = candidate.sanitized()
                assertEquals(
                    "round=$round in-memory settings mismatch",
                    expected,
                    repo.current()
                )
                assertTrue(
                    "round=$round persisted digest bound",
                    repo.current().digestIntervalMin in 15..1440
                )
                assertTrue(
                    "round=$round persisted dream bound",
                    repo.current().dreamIntervalHours in 1..168
                )
                assertTrue(
                    "round=$round persisted usage bound",
                    repo.current().usageSeconds >= 0L
                )
                assertTrue(
                    "round=$round persisted burst bound",
                    repo.current().notifFilter.collapseBurstWindowSec in 0..120
                )
                if (round % 25 == 24) {
                    val reloaded = CoreSettingsRepository(JsonStore(dir)).current()
                    assertEquals(
                        "round=$round reload mismatch (surrogate/NUL/RTL/long-repeat persistence)",
                        expected,
                        reloaded
                    )
                }
            }
            val finalReloaded = CoreSettingsRepository(JsonStore(dir)).current()
            assertEquals(
                "final reload mismatch (surrogate/NUL/RTL/long-repeat persistence)",
                expected,
                finalReloaded
            )
            assertEquals(
                "final reload must preserve adversarial dshGoPackage exactly",
                expected.dshGoPackage,
                finalReloaded.dshGoPackage
            )
            assertEquals(
                "final reload must preserve adversarial sharedPages exactly",
                expected.access.sharedPages,
                finalReloaded.access.sharedPages
            )
            assertEquals(
                "final reload must preserve adversarial transcript exactly",
                expected.transcript,
                finalReloaded.transcript
            )
        } finally {
            parent.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 5. Consent/effective preferences under adversarial string fields and
    //    extreme level inputs; must neither throw nor corrupt unrelated values.
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_CoreSettings_consentIntelligenceAdversarialStringsNoThrow() {
        val rnd = Random(0x01D00 + 5)
        val seededLevels = intArrayOf(Int.MIN_VALUE, -1000, -1, 0, 1, 2, 3, 1000, Int.MAX_VALUE)
        repeat(400) { round ->
            val before = randomSettings(rnd)
            val level = if (round < seededLevels.size) seededLevels[round] else rnd.nextInt()
            val after = try {
                before.withIntelligence(level)
            } catch (t: Throwable) {
                throw AssertionError(
                    "round=$round withIntelligence(level=$level) threw ${t::class.simpleName}: ${t.message}",
                    t
                )
            }
            val safeLevel = level.coerceIn(0, 2)
            assertEquals("round=$round initiative level must be clamped", safeLevel, after.letters.initiativeLevel)
            assertEquals("round=$round streamReply", safeLevel >= 1, after.streamReply)
            assertEquals("round=$round smartDuplex", safeLevel >= 1, after.voice.smartDuplex)
            assertEquals("round=$round quickReply", safeLevel == 2, after.voice.quickReply)
            assertEquals("round=$round fullDuplex", safeLevel == 2, after.voice.fullDuplex)
            assertEquals(
                "round=$round preferAccount",
                safeLevel == 2 || before.voice.preferAccount,
                after.voice.preferAccount
            )
            // Adversarial strings/unrelated groups must be preserved byte-for-byte.
            assertEquals("round=$round dshGoPackage", before.dshGoPackage, after.dshGoPackage)
            assertEquals("round=$round transcript", before.transcript, after.transcript)
            assertEquals("round=$round notifFilter", before.notifFilter, after.notifFilter)
            assertEquals("round=$round access", before.access, after.access)
            assertEquals("round=$round brain", before.brain, after.brain)
            assertEquals("round=$round visionBrain", before.visionBrain, after.visionBrain)
            assertEquals(
                "round=$round withIntelligence must be idempotent",
                after,
                after.withIntelligence(level)
            )

            val hadModelUse = before.letters.destination.isNotEmpty() ||
                before.letters.independentChat ||
                before.letters.reflectSince > 0 ||
                before.letters.cloudSince > 0 ||
                before.letters.initiativeLevel == 2
            val reset = try {
                before.resetAccountUses()
            } catch (t: Throwable) {
                throw AssertionError(
                    "round=$round resetAccountUses threw ${t::class.simpleName}: ${t.message}",
                    t
                )
            }
            assertFalse("round=$round accountDream", reset.access.accountDream)
            assertFalse("round=$round accountVision", reset.access.accountVision)
            assertFalse("round=$round accountVoice", reset.voice.accountVoice)
            assertEquals(
                "round=$round cloudDream coupling",
                before.access.cloudDream && !before.access.accountDream,
                reset.access.cloudDream
            )
            assertEquals("round=$round reset destination", "", reset.letters.destination)
            assertEquals("round=$round reset cloudSince", 0L, reset.letters.cloudSince)
            assertFalse("round=$round reset uncapped", reset.letters.uncapped)
            assertEquals("round=$round reset reflectSince", 0L, reset.letters.reflectSince)
            assertFalse("round=$round reset independentChat", reset.letters.independentChat)
            assertEquals(
                "round=$round reset useConnectedModel",
                if (hadModelUse) false else before.letters.useConnectedModel,
                reset.letters.useConnectedModel
            )
            // Non-account grants and adversarial share sets stay untouched.
            assertEquals("round=$round reset sharedPages", before.access.sharedPages, reset.access.sharedPages)
            assertEquals("round=$round reset useMemory", before.access.useMemory, reset.access.useMemory)
            assertEquals("round=$round reset dshGoPackage", before.dshGoPackage, reset.dshGoPackage)
            assertEquals("round=$round reset transcript", before.transcript, reset.transcript)
            assertEquals("round=$round reset notifFilter", before.notifFilter, reset.notifFilter)
            assertEquals(
                "round=$round resetAccountUses must be idempotent",
                reset,
                reset.resetAccountUses()
            )

            val enabled = rnd.nextBoolean()
            val dream = before.access.withAccountDream(enabled)
            assertEquals("round=$round accountDream toggle", enabled, dream.accountDream)
            assertEquals(
                "round=$round cloudDream coinvariant",
                before.access.cloudDream && (enabled || !before.access.accountDream),
                dream.cloudDream
            )
            assertEquals("round=$round toggle sharedPages", before.access.sharedPages, dream.sharedPages)
            assertEquals("round=$round toggle useMemory", before.access.useMemory, dream.useMemory)
            assertEquals("round=$round toggle accountVision", before.access.accountVision, dream.accountVision)
            assertEquals(
                "round=$round withAccountDream idempotent",
                dream,
                dream.withAccountDream(enabled)
            )
        }
    }

    // ---------------------------------------------------------------------
    // 6. Timing guard: classic catastrophic-regex inputs, huge repeated strings,
    //    RTL floods and surrogate floods must not cause quadratic/exponential work.
    // ---------------------------------------------------------------------
    @Test(timeout = 30_000)
    fun fuzz_ReDoS_catastrophicPatternsAndLongRepeatsNoBlowup() {
        val rnd = Random(0x01D00 + 6)
        val catastrophic = listOf(
            "a".repeat(20_000) + "!",
            "(a+)+$" + "a".repeat(20_000) + "!",
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa!".repeat(500),
            "(".repeat(10_000) + "a".repeat(10_000),
            "a?".repeat(10_000) + "a".repeat(10_000),
            "\\".repeat(20_000),
            "\"".repeat(20_000),
            "\u202E".repeat(20_000),
            "\u0000".repeat(20_000),
            "\uD800".repeat(20_000),
            "\uDC00".repeat(20_000),
            "😀".repeat(10_000)
        )
        val started = System.nanoTime()
        repeat(350) { round ->
            val base = if (round < catastrophic.size) {
                catastrophic[round]
            } else {
                mutate(rnd, catastrophic[rnd.nextInt(catastrophic.size)])
            }
            val payload = if (round % 11 == 0) base + "\u0000" else base
            val other = redosSamples[rnd.nextInt(redosSamples.size)] +
                unicodeSamples[rnd.nextInt(unicodeSamples.size)] +
                "x".repeat(rnd.nextInt(0, 200))
            val settings = CoreSettings(
                dshGoPackage = payload,
                transcript = TranscriptConfig(
                    treeUri = other,
                    model = payload.take(4096)
                ),
                notifFilter = NotificationFilterConfig(mutedPackages = setOf(other, payload.take(1024)))
            )
            val t0 = System.nanoTime()
            val opts = AccessOptions(useMemory = true, sharedPages = setOf(payload))
            assertTrue("round=$round exact payload share lookup", opts.shares(payload))
            assertFalse("round=$round WHALE must stay blocked", opts.shares("WHALE"))
            val sanitized = settings.sanitized()
            val encoded = CoreJson.encodeToString(CoreSettings.serializer(), sanitized)
            val decoded = CoreJson.decodeFromString(CoreSettings.serializer(), encoded)
            assertEquals("round=$round long payload round-trip", sanitized, decoded)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000
            assertTrue(
                "round=$round pathological input caused slow operation: ${elapsedMs}ms " +
                    "len=${payload.length} preview=${preview(payload)}",
                elapsedMs < 3_000
            )
        }
        val totalMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(
            "ReDoS/long-repeat fuzz loop took too long: ${totalMs}ms",
            totalMs < 25_000
        )
    }
}
