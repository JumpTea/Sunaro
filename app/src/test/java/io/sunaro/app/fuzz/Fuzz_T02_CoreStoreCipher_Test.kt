// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonExtractor
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.store.StartupDns
import io.sunaro.app.core.store.awaitResponse
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.nio.file.Files
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.random.Random

/**
 * Cycle 1 fuzz/robustness tests for T02_CoreStoreCipher:
 * JsonStore, JsonExtractor, HistoryCipher, CoreHttp (+ static audit marker for
 * Android-only SecretStore / HistoryCipher.android / StartupDns default clock).
 *
 * Regression fuzz suite covering CoreHttp, HistoryCipher, JsonExtractor, JsonStore, and StartupDns.
 */
class Fuzz_T02_CoreStoreCipher_Test {

    // ---------------------------------------------------------------------
    // 1. JsonExtractor
    // ---------------------------------------------------------------------

    @Test
    fun fuzzJsonExtractorVariantsAndMalformedInputs() {
        val rnd = Random(0x7A01)
        val corpus = listOf(
            "{\"a\":1}",
            "prefix {\"a\":\"x}y\\\"z\",\"b\":{\"c\":[1,2]}} suffix",
            "```json\n{\"ok\":true}\n```",
            "```JSON {\"outer\":{\"inner\":\"}\"}}```",
            "text { not json } then {\"second\":1}",
            "{\"emoji\":\"😀𠮷\",\"rtl\":\"\u202Eabc\",\"nul\":\"\\u0000\"}",
            "{\"nested\":{\"a\":{\"b\":{\"c\":\"null\"}}}}",
            "{\"unterminated\":\"abc}",
            "{\"a\":1",
            "} {\"a\":1} {",
            "```json\n```",
            "```\n{\"x\":1}\n```",
            "",
            "   \n\t",
            "{\"escaped\":\"\\\\\\\"\"}",
            "{",
            "}",
            "\"{\"",
            "{\"a\":1e309,\"b\":-0.0,\"c\":9223372036854775808}"
        )
        val tokens = WEIRD_TOKENS + listOf(":", ",", "null", "true", "false", "1e309", "-", "+", "0x10", "\"key\"")

        var extractedCount = 0
        repeat(400) { round ->
            val raw = when (round % 5) {
                0 -> randomNoisyString(rnd)
                1, 2 -> mutateString(rnd, corpus.random(rnd), tokens, 6)
                else -> mutateString(rnd, corpus.random(rnd), WEIRD_TOKENS, 5)
            }
            val out = try {
                JsonExtractor.extractFirstObject(raw)
            } catch (t: Throwable) {
                throw AssertionError(
                    "round=$round extractFirstObject threw ${t::class.java.name}: ${t.message}; raw=${preview(raw)}",
                    t
                )
            }
            if (out != null) {
                extractedCount++
                assertTrue(
                    "round=$round extracted length=${out.length} rawLen=${raw.length}",
                    out.length >= 2 && out.length <= raw.length
                )
                assertTrue(
                    "round=$round extracted not wrapped in braces: ${preview(out)}",
                    out.first() == '{' && out.last() == '}'
                )
                assertTrue(
                    "round=$round extracted object unbalanced: ${preview(out)} raw=${preview(raw)}",
                    hasBalancedOuterObject(out)
                )
            }
        }
        assertTrue("fuzz should extract at least one object", extractedCount > 0)

        // Deterministic invariants.
        val obj = "{\"a\":\"x}y\\\"z\",\"b\":[1,2,{\"c\":\"😀\"}]}"
        assertEquals(obj, JsonExtractor.extractFirstObject("prose 😀\n```json\n$obj\n```\ntail"))
        assertEquals(obj, JsonExtractor.extractFirstObject("prefix $obj suffix"))
        assertNull(JsonExtractor.extractFirstObject("{\"a\":\"unterminated}"))
        assertNull(JsonExtractor.extractFirstObject(""))
        assertNull(JsonExtractor.extractFirstObject("   \n\t"))
        val deep = "{".repeat(4000) + "}".repeat(4000)
        assertEquals(deep, JsonExtractor.extractFirstObject(deep))
        val droppedNul = "\u0000\u0001\uFFFD" + obj + "\u202E\uD7FF"
        assertEquals(obj, JsonExtractor.extractFirstObject(droppedNul))

        // DEFECT EXPOSURE (P2): an unclosed leading '{' prevents recovery of a
        // later balanced JSON object because tracking starts at the first brace and
        // never restarts at inner/later '{' when the first object stays unbalanced.
        val problems = mutableListOf<String>()
        val brokenLead = "preface { broken text then {\"ok\":true}"
        val recovered = JsonExtractor.extractFirstObject(brokenLead)
        if (recovered != "{\"ok\":true}") {
            problems += "extractFirstObject did not recover later balanced object after unbalanced leading '{': " +
                "raw=$brokenLead actual=$recovered"
        }
        val nestedUnclosed = "{ outer { \"inner\": 1 }"
        if (JsonExtractor.extractFirstObject(nestedUnclosed) != "{ \"inner\": 1 }") {
            problems += "extractFirstObject did not recover nested balanced object inside an unclosed outer object: " +
                "raw=$nestedUnclosed actual=${JsonExtractor.extractFirstObject(nestedUnclosed)}"
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 2. HistoryCipher (pure JVM cipher path with injected SecretKey)
    // ---------------------------------------------------------------------

    @Test
    fun fuzzHistoryCipherEnvelopeRoundTripAndTamper() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = HistoryCipher { key }
        val rnd = Random(0xC1F3)
        val names = listOf(
            "",
            "session_1.json",
            "letters.json",
            "memory_profile.json",
            "名字 😀.json",
            "\u0000",
            "\u202Eabc",
            LONE_HIGH,
            LONE_LOW
        )
        val edgeSizes = listOf(0, 1, 15, 16, 31, 32, 64, 255, 1024, 2048)

        repeat(300) { round ->
            val name = if (round % 3 == 0) {
                names.random(rnd)
            } else {
                buildString {
                    append("file_${round}_")
                    repeat(rnd.nextInt(0, 10)) { append((33 + rnd.nextInt(90)).toChar()) }
                }
            }
            val size = if (round % 2 == 0) edgeSizes.random(rnd) else rnd.nextInt(0, 2049)
            val plain = rnd.nextBytes(size)

            val sealed = cipher.seal(name, plain)
            assertEquals(
                "round=$round envelope length",
                4 + 12 + plain.size + 16,
                sealed.size
            )
            assertEquals("round=$round magic0", 0x53.toByte(), sealed[0])
            assertEquals("round=$round magic1", 0x4E.toByte(), sealed[1])
            assertEquals("round=$round magic2", 0x52.toByte(), sealed[2])
            assertEquals("round=$round magic3", 1.toByte(), sealed[3])

            assertArrayEquals("round=$round roundtrip name=${preview(name)}", plain, cipher.open(name, sealed))

            // Wrong AAD name must fail authentication.
            assertHistoryOpenRejected(cipher, name + "x", sealed, "round=$round wrong-name")

            // Single-byte tamper at random location must be rejected cleanly.
            if (rnd.nextBoolean()) {
                val tampered = sealed.copyOf()
                val idx = rnd.nextInt(tampered.size)
                tampered[idx] = (tampered[idx].toInt() xor (1 + rnd.nextInt(255))).toByte()
                assertHistoryOpenRejected(cipher, name, tampered, "round=$round tamper-index=$idx")
            }

            // Random nonce invariant: sealing same plaintext twice must differ.
            if (round % 30 == 0) {
                val sealedAgain = cipher.seal(name, plain)
                if (sealed.contentEquals(sealedAgain)) {
                    fail("round=$round AES-GCM sealed same plaintext to identical envelope (nonce reuse)")
                }
                assertArrayEquals(plain, cipher.open(name, sealedAgain))
            }
        }

        // Malformed envelope fuzzing: must never return data or throw unexpected errors.
        repeat(250) { round ->
            val len = if (round % 5 == 0) rnd.nextInt(0, 8) else rnd.nextInt(0, 65)
            val bytes = rnd.nextBytes(len)
            if (rnd.nextBoolean() && len >= 4) {
                bytes[0] = 0x53
                bytes[1] = 0x4E
                bytes[2] = 0x52
                bytes[3] = 1
            }
            assertHistoryOpenRejected(cipher, "malformed_$round", bytes, "malformed round=$round len=$len")
        }

        // Empty/truncated/bad-magic boundary cases.
        assertHistoryOpenRejected(cipher, "x", ByteArray(0), "empty")
        assertHistoryOpenRejected(cipher, "x", ByteArray(31) { 0x53 }, "31-bytes")
        assertHistoryOpenRejected(cipher, "x", byteArrayOf(0x53, 0x4E, 0x52, 2) + ByteArray(28), "bad-version")
        assertHistoryOpenRejected(cipher, "x", ByteArray(32), "zero-magic")
    }

    // ---------------------------------------------------------------------
    // 3. JsonStore persistence / migration / corruption (pure JVM)
    // ---------------------------------------------------------------------

    @Test
    fun fuzzJsonStorePersistenceLegacyMigrationAndCorruption() {
        val rnd = Random(0x570A)
        val stringSer = String.serializer()
        val mapSer = MapSerializer(String.serializer(), String.serializer())
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = HistoryCipher { key }
        val problems = mutableListOf<String>()

        withTempDir("sunaro_fuzz_store_") { base ->
            val plainRoot = File(base, "plain").apply { mkdirs() }
            val plainStore = JsonStore(plainRoot, null)

            repeat(200) { round ->
                val name = "cfg_${rnd.nextInt(0, 40)}"
                val value = randomString(rnd)
                assertTrue("round=$round plain write", plainStore.write(name, stringSer, value))
                assertEquals("round=$round plain read-back", value, plainStore.read(name, stringSer))
                assertTrue(plainStore.exists(name))
                assertTrue(plainStore.exists("$name.json"))
                assertTrue("fileFor should append .json once", plainStore.fileFor("$name.json").name == "$name.json")
                if (round % 7 == 0) {
                    assertTrue(plainStore.delete(name))
                    assertNull(plainStore.read(name, stringSer))
                    assertFalse(plainStore.exists(name))
                }
            }

            // Unprotected legacy object JSON is readable directly.
            File(plainRoot, "legacy.json").writeText("{\"k\":\"v\",\"emoji\":\"😀\"}")
            assertEquals(mapOf("k" to "v", "emoji" to "😀"), plainStore.read("legacy", mapSer))

            // Malformed unprotected JSON returns null and is overwritten successfully.
            File(plainRoot, "broken.json").writeText("{ not json")
            assertNull(plainStore.read("broken", mapSer))
            assertTrue(plainStore.write("broken", mapSer, mapOf("ok" to "yes")))
            assertEquals(mapOf("ok" to "yes"), plainStore.read("broken", mapSer))

            // Long value + every special char roundtrip.
            val longValue = "x".repeat(4096) + randomString(rnd, 60)
            assertTrue(plainStore.write("long_value", stringSer, longValue))
            assertEquals(longValue, plainStore.read("long_value", stringSer))

            // DEFECT EXPOSURE (P2): lone surrogate is replaced during JSON UTF-8 encoding.
            val lone = "a" + LONE_HIGH + "b"
            val wroteLone = plainStore.write("lone_surrogate", stringSer, lone)
            val readLone = plainStore.read("lone_surrogate", stringSer)
            if (wroteLone && readLone != lone) {
                problems += "JsonStore roundtrip corrupts lone surrogate string: input=${preview(lone)} " +
                    "saved=${preview(readLone ?: "<null>")}"
            }
            if (!wroteLone) {
                problems += "JsonStore failed to write lone surrogate string"
            }
        }

        withTempDir("sunaro_fuzz_secure_") { base ->
            val secureRoot = File(base, "secure").apply { mkdirs() }
            val store = JsonStore(secureRoot, cipher)
            val protectedNames = listOf(
                "session_",
                "avatar_",
                "letters.json",
                "sessions_index.json",
                "memory_profile.json",
                "native_profiles.json",
                "whale_memory.json",
                "gallery_vision_index.json"
            )
            repeat(200) { round ->
                val pn = protectedNames.random(rnd)
                val name = if (pn.endsWith(".json")) pn else "$pn$round"
                val marker = "marker_${rnd.nextLong()}_${rnd.nextInt()}"
                val value = mapOf("marker" to marker, "text" to randomString(rnd))
                assertTrue("round=$round secure write name=$name", store.write(name, mapSer, value))
                val file = store.fileFor(name)
                val raw = file.readBytes()
                assertTrue(
                    "round=$round protected file must start with SN R v1 magic name=$name",
                    raw.size >= 4 &&
                        raw[0] == 0x53.toByte() &&
                        raw[1] == 0x4E.toByte() &&
                        raw[2] == 0x52.toByte() &&
                        raw[3] == 1.toByte()
                )
                val sealedJson = cipher.open(file.name, raw).toString(Charsets.UTF_8)
                assertTrue("round=$round marker should exist inside decrypted payload", sealedJson.contains(marker))
                assertEquals("round=$round secure read-back name=$name", value, store.read(name, mapSer))
            }

            // Unprotected names stay plaintext even when cipher is configured.
            assertTrue(store.write("settings", mapSer, mapOf("v" to "1")))
            val settingsRaw = store.fileFor("settings").readText()
            assertTrue("unprotected store should stay plaintext JSON", settingsRaw.trimStart().startsWith("{"))
            assertEquals(mapOf("v" to "1"), store.read("settings", mapSer))

            // Legacy protected plaintext object migrates to encrypted envelope on read.
            File(secureRoot, "letters.json").writeText("{\"legacy\":\"letter\"}")
            assertEquals(mapOf("legacy" to "letter"), store.read("letters.json", mapSer))
            val migrated = File(secureRoot, "letters.json").readBytes()
            assertTrue(
                "legacy protected file should be re-sealed after successful read",
                migrated.size >= 4 &&
                    migrated[0] == 0x53.toByte() &&
                    migrated[1] == 0x4E.toByte()
            )

            // Corrupt protected file: read returns null + flag, write blocked until delete.
            assertTrue(store.write("session_corrupt", mapSer, mapOf("a" to "b")))
            val corruptFile = store.fileFor("session_corrupt")
            corruptFile.writeBytes(byteArrayOf(0x53, 0x4E, 0x52, 1, 2, 3))
            assertNull(store.read("session_corrupt", mapSer))
            assertTrue("historyProblem should become true after protected read failure", store.historyProblem.value)
            assertFalse(
                "write is expected to be blocked while protected file is unreadable",
                store.write("session_corrupt", mapSer, mapOf("a" to "c"))
            )
            store.clearHistoryWarning()
            assertFalse(store.historyProblem.value)
            assertTrue(store.delete("session_corrupt"))
            assertTrue(store.write("session_corrupt", mapSer, mapOf("a" to "c")))
            assertEquals(mapOf("a" to "c"), store.read("session_corrupt", mapSer))
        }

        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 4. JsonStore path traversal (DEFECT EXPOSURE)
    // ---------------------------------------------------------------------

    @Test
    fun fuzzJsonStorePathTraversalEscape() {
        val rnd = Random(0x7A47)
        val ser = String.serializer()
        withTempDir("sunaro_fuzz_escape_") { base ->
            val root = File(base, "emanator").apply { mkdirs() }
            val store = JsonStore(root, null)
            val canonicalRoot = root.canonicalFile.toPath()
            val problems = mutableListOf<String>()

            val traversalSamples = listOf(
                "../escape",
                "..\\escape",
                "sub/../../escape",
                "./../escape",
                "../../outside/evil",
                "..",
                "../session_x",
                "a/b/../../../escape",
                "....//escape",
                "..%2fescape"
            )
            repeat(200) { round ->
                val sample = traversalSamples[round % traversalSamples.size]
                val mutated = mutateString(rnd, sample, listOf("../", "..\\", "/..", "\\..", ".", "sub/"), 2)
                val file = try {
                    store.fileFor(mutated)
                } catch (t: Throwable) {
                    if (problems.size < 12) {
                        problems += "round=$round fileFor(name=$mutated) threw ${t::class.java.name}: ${t.message}"
                    }
                    null
                }
                if (file != null) {
                    val canonical = try {
                        file.canonicalFile.toPath()
                    } catch (t: Throwable) {
                        if (problems.size < 12) {
                            problems += "round=$round canonicalFile(name=$mutated) threw ${t::class.java.name}: ${t.message}"
                        }
                        null
                    }
                    if (canonical != null && !canonical.startsWith(canonicalRoot) && problems.size < 12) {
                        problems += "round=$round fileFor(name=$mutated) escapes root: canonical=$canonical root=$canonicalRoot"
                    }
                }
            }

            val escapedWriteTarget = File(base, "escape.json")
            val wrote = store.write("../escape", ser, "pwn")
            if (escapedWriteTarget.exists()) {
                problems += "write(\"../escape\") created file OUTSIDE root: ${escapedWriteTarget.absolutePath}"
            }
            if (wrote) {
                problems += "write(\"../escape\") returned true for traversal name"
            }

            val victim = File(base, "victim.json").apply { writeText("\"keep\"") }
            val deleted = store.delete("../victim")
            if (!victim.exists()) {
                problems += "delete(\"../victim\") deleted file OUTSIDE root: ${victim.absolutePath}"
            }
            if (deleted) {
                problems += "delete(\"../victim\") returned true for traversal name"
            }

            val outsideSecret = File(base, "outside_secret.json").apply { writeText("\"TOPSECRET\"") }
            val leaked = store.read("../outside_secret", ser)
            if (leaked == "TOPSECRET") {
                problems += "read(\"../outside_secret\") leaked file OUTSIDE root: ${outsideSecret.absolutePath}"
            }

            if (File.separatorChar == '\\') {
                val winTarget = File(base, "win_escape.json")
                val winWrote = store.write("..\\win_escape", ser, "pwn")
                if (winTarget.exists()) {
                    problems += "write(\"..\\\\win_escape\") created file OUTSIDE root on Windows: ${winTarget.absolutePath}"
                }
                if (winWrote) {
                    problems += "write(\"..\\\\win_escape\") returned true for Windows traversal name"
                }
            }

            assertTrue(problems.joinToString("\n"), problems.isEmpty())
        }
    }

    // ---------------------------------------------------------------------
    // 5. StartupDns retry state machine
    // ---------------------------------------------------------------------

    @Test
    fun fuzzStartupDnsRetryStateMachine() {
        val rnd = Random(0xD05)
        val sentinel: List<InetAddress> = listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        val hostTokens = listOf(
            " ", "\t", "\u0000", "\n", ".", "..", "-", "_", ":",
            "😀", "\u202E", LONE_HIGH, "API.DEEPSEEK.COM", "api.deepseek.com.evil",
            "xn--", "/", "@", "a".repeat(32)
        )
        val uptimes = listOf(0L, 1L, 5999L, 6000L, 6001L, Long.MAX_VALUE, Long.MIN_VALUE, -1L)

        repeat(300) { round ->
            val host = mutateString(rnd, "api.deepseek.com", hostTokens, 3)
            val uptime = uptimes.random(rnd)
            val shouldRetry = host.equals("api.deepseek.com", ignoreCase = true) && uptime <= 6000L
            val firstError = UnknownHostException("first-$round")
            val secondError = UnknownHostException("second-$round")
            val resolver = RecordingDns { _, index ->
                if (index == 1) throw firstError
                if (shouldRetry) sentinel else throw secondError
            }
            val waits = mutableListOf<Long>()
            val dns = StartupDns(
                resolver = resolver,
                uptimeMs = { uptime },
                waitMs = { waits.add(it) }
            )

            if (shouldRetry) {
                val result = dns.lookup(host)
                assertSame("round=$round retry result host=${preview(host)} uptime=$uptime", sentinel, result)
                assertEquals(
                    "round=$round retry should re-query original host string",
                    listOf(host, host),
                    resolver.calls
                )
                assertEquals("round=$round retry wait must be exactly 2200ms", listOf(2200L), waits)
            } else {
                var caught: Throwable? = null
                try {
                    dns.lookup(host)
                } catch (t: Throwable) {
                    caught = t
                }
                assertSame(
                    "round=$round non-retry should rethrow first error host=${preview(host)} uptime=$uptime",
                    firstError,
                    caught
                )
                assertEquals("round=$round no retry lookup count", listOf(host), resolver.calls)
                assertTrue("round=$round no retry should not sleep", waits.isEmpty())
            }
        }

        // Explicit case-insensitive retry.
        val mixedResolver = RecordingDns { _, index ->
            if (index == 1) throw UnknownHostException("mixed-first") else sentinel
        }
        val mixedWaits = mutableListOf<Long>()
        val mixedDns = StartupDns(mixedResolver, { 0L }, { mixedWaits.add(it) })
        assertSame(sentinel, mixedDns.lookup("API.DeepSeek.Com"))
        assertEquals(listOf("API.DeepSeek.Com", "API.DeepSeek.Com"), mixedResolver.calls)
        assertEquals(listOf(2200L), mixedWaits)

        // Trailing-dot FQDN is NOT retried (current narrow contract).
        val dotResolver = RecordingDns { _, _ -> throw UnknownHostException("dot") }
        val dotWaits = mutableListOf<Long>()
        val dotError = try {
            StartupDns(dotResolver, { 0L }, { dotWaits.add(it) }).lookup("api.deepseek.com.")
            null
        } catch (t: UnknownHostException) {
            t
        }
        assertNotNull(dotError)
        assertEquals(1, dotResolver.calls.size)
        assertTrue(dotWaits.isEmpty())

        // First success must not query uptime or sleep.
        val okResolver = RecordingDns { _, _ -> sentinel }
        val okDns = StartupDns(
            resolver = okResolver,
            uptimeMs = { throw AssertionError("uptimeMs must not be called on successful first lookup") },
            waitMs = { throw AssertionError("waitMs must not be called on successful first lookup") }
        )
        assertSame(sentinel, okDns.lookup("api.deepseek.com"))

        // Second lookup failure is propagated as-is.
        val secondError = UnknownHostException("real-second")
        val failTwice = RecordingDns { _, index ->
            if (index == 1) throw UnknownHostException("real-first") else throw secondError
        }
        val secondCaught = try {
            StartupDns(failTwice, { 0L }, { }).lookup("api.deepseek.com")
            null
        } catch (t: UnknownHostException) {
            t
        }
        assertSame(secondError, secondCaught)
        assertEquals(2, failTwice.calls.size)

        // Interrupted wait restores interrupt flag and rethrows original DNS error.
        val interruptFirst = UnknownHostException("interrupt-first")
        val interruptResolver = RecordingDns { _, _ -> throw interruptFirst }
        val interruptedDns = StartupDns(
            resolver = interruptResolver,
            uptimeMs = { 100L },
            waitMs = { throw InterruptedException("wait interrupted") }
        )
        var interruptCaught: Throwable? = null
        try {
            interruptedDns.lookup("api.deepseek.com")
        } catch (t: Throwable) {
            interruptCaught = t
        }
        val interruptFlag = Thread.currentThread().isInterrupted
        if (interruptFlag) Thread.interrupted()
        assertSame(interruptFirst, interruptCaught)
        assertTrue("InterruptedException must restore interrupt status", interruptFlag)
        assertEquals(1, interruptResolver.calls.size)

        // Empty resolver result currently passes through (audited as P2 contract gap).
        val emptyDns = StartupDns(RecordingDns { _, _ -> emptyList() }, { 0L }, { })
        assertTrue(emptyDns.lookup("example.invalid").isEmpty())
    }

    // ---------------------------------------------------------------------
    // 6. CoreHttp sameSecureOrigin + timeout edges
    // ---------------------------------------------------------------------

    @Test
    fun fuzzCoreHttpSameSecureOriginAndTimeoutEdges() {
        val rnd = Random(0xC0DE)
        val bases = listOf(
            "https://api.deepseek.com",
            "https://api.deepseek.com/v1/chat",
            "https://API.DeepSeek.COM:443/x?y=1#f",
            "http://api.deepseek.com",
            "https://api.deepseek.com@evil.example",
            "https://[::1]:443/",
            java.net.URI("https", "user:pass", "api.deepseek.com", -1, "/", null, null).toASCIIString(),
            "wss://api.deepseek.com/ws"
        )
        val urlTokens = WEIRD_TOKENS + listOf(
            ":", "@", "#", "?", "/", "\\", ".", "..", " ", "\t", "\r\n",
            "https://", "http://", ":443", ":8443", "api.deepseek.com", "evil.com",
            "[::1]", "%2e", "xn--", "a".repeat(80)
        )

        assertTrue(CoreHttp.sameSecureOrigin("https://api.deepseek.com/v1", "https://api.deepseek.com:443/chat"))
        assertTrue(CoreHttp.sameSecureOrigin("https://API.DeepSeek.COM/a", "https://api.deepseek.com/b"))
        assertFalse(CoreHttp.sameSecureOrigin("http://api.deepseek.com", "https://api.deepseek.com"))
        assertFalse(CoreHttp.sameSecureOrigin("https://api.deepseek.com", "https://api.deepseek.com.evil.com"))
        assertFalse(CoreHttp.sameSecureOrigin("https://api.deepseek.com", "https://api.deepseek.com@evil.com"))
        assertFalse(CoreHttp.sameSecureOrigin("https://api.deepseek.com", "https://evil.com#@api.deepseek.com"))
        assertFalse(CoreHttp.sameSecureOrigin("https://api.deepseek.com", "https://api.deepseek.com:8443"))
        assertFalse(CoreHttp.sameSecureOrigin("https://api.deepseek.com", "https://api.deepseek.com."))
        assertFalse(CoreHttp.sameSecureOrigin("", "https://api.deepseek.com"))
        assertFalse(CoreHttp.sameSecureOrigin("not a url", "https://api.deepseek.com"))
        assertFalse(CoreHttp.sameSecureOrigin("https://api.deepseek.com", "wss://api.deepseek.com"))

        repeat(400) { round ->
            val a = mutateString(rnd, bases.random(rnd), urlTokens, 4)
            val b = if (round % 3 == 0) mutateString(rnd, bases.random(rnd), urlTokens, 4) else a
            val ab = sameOriginOrFail(a, b, "round=$round")
            val ba = sameOriginOrFail(b, a, "round=$round reversed")
            assertEquals(
                "sameSecureOrigin must be symmetric round=$round a=${preview(a)} b=${preview(b)}",
                ab,
                ba
            )
            if (ab) {
                assertTrue(
                    "true origin match must be reflexive for a round=$round a=${preview(a)}",
                    sameOriginOrFail(a, a, "round=$round self-a")
                )
                assertTrue(
                    "true origin match must be reflexive for b round=$round b=${preview(b)}",
                    sameOriginOrFail(b, b, "round=$round self-b")
                )
            }
        }

        // Extreme timeout values: OkHttp validates and throws IllegalArgumentException;
        // assert no other exception type / arithmetic overflow escapes.
        val timeoutValues = listOf(
            Long.MIN_VALUE, -10L, -1L, 0L, 1L, 15L, 30L,
            Int.MAX_VALUE.toLong(), Int.MAX_VALUE.toLong() + 1L, Long.MAX_VALUE
        )
        var constructed = 0
        var rejected = 0
        for (connect in timeoutValues) {
            for (read in timeoutValues) {
                try {
                    val client = CoreHttp.client(connect, read)
                    constructed++
                    assertTrue("connectTimeoutMillis must be non-negative", client.connectTimeoutMillis >= 0)
                    assertTrue("readTimeoutMillis must be non-negative", client.readTimeoutMillis >= 0)
                } catch (_: IllegalArgumentException) {
                    rejected++
                } catch (t: Throwable) {
                    throw AssertionError(
                        "CoreHttp.client($connect, $read) threw unexpected ${t::class.java.name}: ${t.message}",
                        t
                    )
                }
            }
        }
        assertTrue("zero timeout pair must construct a client", constructed > 0)
        assertTrue("negative/oversized timeouts must be rejected by validation", rejected > 0)
    }

    // ---------------------------------------------------------------------
    // 7. CoreHttp.awaitResponse state machine (success/failure/cancel/late)
    // ---------------------------------------------------------------------

    @Test
    fun fuzzCoreHttpAwaitResponseCallbacksAndCancellation() = runTest {
        val rnd = Random(0xA771)
        repeat(200) { round ->
            when (rnd.nextInt(3)) {
                0 -> {
                    val call = FakeCall(FakeCall.Mode.SUCCESS)
                    val response = call.awaitResponse()
                    assertEquals("round=$round success code", 200, response.code)
                    response.close()
                }
                1 -> {
                    val expected = IOException("fail-$round")
                    val call = FakeCall(FakeCall.Mode.FAILURE, expected)
                    var caught: Throwable? = null
                    try {
                        call.awaitResponse().close()
                    } catch (t: Throwable) {
                        caught = t
                    }
                    assertTrue(
                        "round=$round failure must resume with IOException, got ${caught?.let { it::class.java.name }}",
                        caught is IOException
                    )
                    assertEquals("round=$round failure message", expected.message, caught?.message)
                }
                else -> {
                    val call = FakeCall(FakeCall.Mode.MANUAL)
                    var result: Response? = null
                    var finished = false
                    val job = launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            result = call.awaitResponse()
                        } finally {
                            finished = true
                        }
                    }
                    assertNotNull("round=$round enqueue must register callback", call.callback)
                    job.cancel()
                    job.join()
                    assertTrue("round=$round cancel() must be invoked on cancellation", call.isCanceled())
                    assertTrue("round=$round continuation must finish cancelled", finished)
                    assertNull("round=$round cancelled await must not deliver response", result)

                    // Late callbacks after cancellation must never throw.
                    try {
                        call.callback?.onResponse(call, call.buildResponse())
                        call.callback?.onResponse(call, call.buildResponse(204))
                        call.callback?.onFailure(call, IOException("late-failure-$round"))
                    } catch (t: Throwable) {
                        throw AssertionError(
                            "round=$round late callback after cancellation threw ${t::class.java.name}: ${t.message}",
                            t
                        )
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 8. Android Framework dependent slices: static audit marker
    // ---------------------------------------------------------------------

    @Test
    fun staticAuditMarker() {
        // SecretStore (Context/SharedPreferences/AndroidKeyStore/Base64/Log),
        // HistoryCipher.android() (AndroidKeyStore), JsonStore(context) and
        // StartupDns default uptimeMs (android.os.SystemClock/Process) cannot be
        // instantiated without Android Framework.
        assertTrue(true)
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private fun assertHistoryOpenRejected(
        cipher: HistoryCipher,
        name: String,
        bytes: ByteArray,
        context: String
    ) {
        var accepted = false
        try {
            cipher.open(name, bytes)
            accepted = true
        } catch (_: IllegalArgumentException) {
            // Expected for bad magic / truncated envelope (require()).
        } catch (_: GeneralSecurityException) {
            // Expected for AEAD tag / key / parameter failures.
        } catch (t: Throwable) {
            throw AssertionError(
                "$context open threw unexpected ${t::class.java.name}: ${t.message}",
                t
            )
        }
        if (accepted) {
            fail("$context open accepted malformed/tampered envelope")
        }
    }

    private fun sameOriginOrFail(a: String, b: String, context: String): Boolean {
        return try {
            CoreHttp.sameSecureOrigin(a, b)
        } catch (t: Throwable) {
            throw AssertionError(
                "$context sameSecureOrigin threw ${t::class.java.name}: ${t.message}; " +
                    "a=${preview(a)} b=${preview(b)}",
                t
            )
        }
    }

    private fun hasBalancedOuterObject(s: String): Boolean {
        if (s.length < 2 || s.first() != '{' || s.last() != '}') return false
        var depth = 0
        var inString = false
        var escaped = false
        for (i in s.indices) {
            val c = s[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (inString && c == '\\') {
                escaped = true
                continue
            }
            if (c == '"') {
                inString = !inString
                continue
            }
            if (inString) continue
            if (c == '{') {
                depth++
            } else if (c == '}') {
                depth--
                if (depth < 0) return false
            }
        }
        return depth == 0 && !inString
    }

    private fun mutateString(rnd: Random, base: String, tokens: List<String>, maxOps: Int = 4): String {
        val sb = StringBuilder(base)
        val ops = rnd.nextInt(0, maxOps + 1)
        repeat(ops) {
            when (rnd.nextInt(4)) {
                0 -> if (sb.isNotEmpty()) sb.deleteAt(rnd.nextInt(sb.length))
                1 -> if (sb.length < 8192) sb.insert(rnd.nextInt(sb.length + 1), tokens.random(rnd))
                2 -> if (sb.isNotEmpty()) {
                    val token = tokens.random(rnd)
                    if (token.isNotEmpty()) sb.setCharAt(rnd.nextInt(sb.length), token[0])
                }
                else -> if (sb.length < 8192) sb.append(tokens.random(rnd))
            }
        }
        return sb.toString()
    }

    private fun randomString(rnd: Random, maxTokens: Int = 24): String {
        val pool = listOf(
            "a", "Z", "0", " ", "\t", "\n", "\u0000", "\u0001", "\u001F",
            "\"", "\\", "/", "..", "{", "}", "[", "]", "😀", "𠮷",
            "\u202E", "\u200B", "\uFFFD", "é", "中文"
        )
        val count = rnd.nextInt(0, maxTokens + 1)
        return buildString { repeat(count) { append(pool.random(rnd)) } }
    }

    private fun randomNoisyString(rnd: Random, maxTokens: Int = 90): String {
        val count = rnd.nextInt(0, maxTokens + 1)
        return buildString { repeat(count) { append(WEIRD_TOKENS.random(rnd)) } }
    }

    private fun preview(s: String, max: Int = 160): String {
        val cut = if (s.length <= max) s else s.substring(0, max) + "...(len=${s.length})"
        return buildString {
            for (c in cut) {
                if (c.code < 32 || c.code in 0x7F..0x9F || c.code in 0xD800..0xDFFF) {
                    append("\\u")
                    append(c.code.toString(16).padStart(4, '0'))
                } else {
                    append(c)
                }
            }
        }
    }

    private fun <T> withTempDir(prefix: String, block: (File) -> T): T {
        val dir = Files.createTempDirectory(prefix).toFile()
        try {
            return block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private class RecordingDns(
        private val behavior: (String, Int) -> List<InetAddress>
    ) : Dns {
        val calls = mutableListOf<String>()

        override fun lookup(hostname: String): List<InetAddress> {
            calls.add(hostname)
            return behavior(hostname, calls.size)
        }
    }

    private class FakeCall(
        private val mode: Mode = Mode.MANUAL,
        private val failure: IOException = IOException("boom")
    ) : Call {
        enum class Mode { MANUAL, SUCCESS, FAILURE }

        var callback: Callback? = null
        private var canceled = false
        private val req: Request = Request.Builder().url("https://api.deepseek.com/chat").build()

        override fun request(): Request = req

        override fun execute(): Response = throw IOException("execute not used")

        override fun enqueue(responseCallback: Callback) {
            callback = responseCallback
            when (mode) {
                Mode.MANUAL -> Unit
                Mode.SUCCESS -> responseCallback.onResponse(this, buildResponse())
                Mode.FAILURE -> responseCallback.onFailure(this, failure)
            }
        }

        override fun cancel() {
            canceled = true
        }

        override fun isExecuted(): Boolean = false

        override fun isCanceled(): Boolean = canceled

        override fun timeout(): Timeout = Timeout.NONE

        override fun clone(): Call = FakeCall(mode, failure)

        fun buildResponse(code: Int = 200): Response =
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("OK")
                .body("{}".toResponseBody())
                .build()
    }

    companion object {
        private val LONE_HIGH = 0xD800.toChar().toString()
        private val LONE_LOW = 0xDC00.toChar().toString()

        private val WEIRD_TOKENS = listOf(
            "\u0000", "\u0001", "\u001F", "\u007F", "\uFFFD",
            "😀", "𠮷", LONE_HIGH, LONE_LOW, "\u202E", "\u200B",
            "\"", "\\", "{", "}", "[", "]", "`", "```", "```json",
            "\n", "\r", "\t", " ", "../", "..\\", "<", ">", "&", "?", "#", "%2e%2e%2f",
            "a".repeat(64)
        )
    }
}
