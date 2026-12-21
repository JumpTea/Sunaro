// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonExtractor
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.store.StartupDns
import kotlinx.serialization.builtins.serializer
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.UnknownHostException
import java.nio.file.Files
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.random.Random

/**
 * Cycle 1 C2Early_T02_CoreStoreCipher_ReDoS_:
 * adversarial fuzzing focused on regex backtracking(ReDoS), very long repeated strings,
 * Unicode surrogate pairs, RTL bidi controls, and NUL/C0/C1/DEL control boundaries
 * for CoreHttp, HistoryCipher, JsonExtractor, JsonStore, SecretStore (static boundary
 * only because Android Framework is unavailable in pure JVM) and StartupDns.
 *
 * Adversarial regression tests covering boundary invariants for CoreHttp,
 * HistoryCipher, JsonExtractor, JsonStore, and StartupDns.
 */
class Fuzz_C2Early_T02_CoreStoreCipher_ReDoS__Test {

    // ---------------------------------------------------------------------
    // 0. JsonExtractor: ReDoS / long repetition / control & bidi boundaries
    // ---------------------------------------------------------------------

    @Test
    fun fuzzJsonExtractorReDoSAndControlBoundaries() {
        val rnd = Random(0x01D00 + 0)
        val tokens = listOf(
            "```json", "```", "json", "{", "}", "[", "]", "\"", "\\", ":", ",", " ",
            "\t", "\n", "\r", "\u000B", "\u000C", "\u0000", "\u0001", "\u001F",
            "\u007F", "\u0085", "\u009B", "\u202E", "\u2066", "\u2069", "\u200B",
            "😀", "𠮷", LONE_HIGH, LONE_LOW, "\uFFFD", "a".repeat(64)
        )
        val bases = listOf(
            "{\"a\":1}",
            "preface {\"msg\":\"hello } world\",\"nested\":{\"k\":\"v\"}} tail",
            "```json\n{\"ok\":true}\n```",
            "```\n{\"x\":1}\n```",
            "```json\u000B\u000C\r\n\t {\"ws\":1}```",
            "{\"rtl\":\"\u202Eabc\u2066\u2069\",\"nul\":\"\u0000\u0085\",\"emoji\":\"😀𠮷\"}",
            "```json\n{\"lone\":\"a\uD800b\",\"rev\":\"\uDC00\uD800\"}\n```",
            "text { not json } then {\"second\":1}",
            "{\"unterminated\":\"abc}",
            "{\"a\":1",
            "} {\"a\":1} {",
            "```json\n```",
            "{\"escaped\":\"\\\\\\\"\"}",
            "{",
            "}",
            "\"{\"",
            ""
        )

        var extracted = 0
        val totalStart = System.nanoTime()
        repeat(420) { round ->
            val raw = when (round % 7) {
                0 -> {
                    val marker = if (rnd.nextBoolean()) "```json" else "```"
                    val reps = rnd.nextInt(20, 120)
                    marker.repeat(reps) + mutateString(rnd, bases.random(rnd), tokens, 3)
                }
                1, 2 -> mutateString(rnd, bases.random(rnd), tokens, 6)
                3 -> randomNoisyString(rnd, tokens, 70)
                else -> mutateString(rnd, bases.random(rnd), tokens, 4)
            }
            val start = System.nanoTime()
            val out = try {
                JsonExtractor.extractFirstObject(raw)
            } catch (t: Throwable) {
                throw AssertionError(
                    "round=$round extractFirstObject threw ${t::class.java.name}: ${t.message}; raw=${preview(raw)}",
                    t
                )
            }
            val elapsedMs = (System.nanoTime() - start) / 1_000_000L
            assertTrue(
                "round=$round JsonExtractor exceeded linear-time budget: ${elapsedMs}ms rawLen=${raw.length}",
                elapsedMs < 3000L
            )
            if (out != null) {
                extracted++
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
        val totalMs = (System.nanoTime() - totalStart) / 1_000_000L
        assertTrue("420 JsonExtractor rounds took ${totalMs}ms (possible ReDoS)", totalMs < 20_000L)
        assertTrue("fuzz should extract at least one object", extracted > 0)

        // Pathological fence / repetition inputs that used to trigger quadratic regex scanning.
        val pathological: List<Pair<String, String?>> = listOf(
            "```json".repeat(4000) to null,
            "```".repeat(8000) to null,
            "```json" + " ".repeat(200_000) + "x" to null,
            "x".repeat(200_000) to null,
            "{\"" + "\\".repeat(100_000) to null
        )
        for ((raw, expected) in pathological) {
            val start = System.nanoTime()
            val out = try {
                JsonExtractor.extractFirstObject(raw)
            } catch (t: Throwable) {
                throw AssertionError("pathological extract threw ${t::class.java.name}: ${t.message}", t)
            }
            val elapsedMs = (System.nanoTime() - start) / 1_000_000L
            assertEquals("pathological rawLen=${raw.length}", expected, out)
            assertTrue(
                "pathological rawLen=${raw.length} took ${elapsedMs}ms (ReDoS candidate)",
                elapsedMs < 5000L
            )
        }

        val hugeValue = "a".repeat(100_000)
        val hugeObject = "{\"k\":\"$hugeValue\"}"
        val hugeFence = "```json\n$hugeObject\n```"
        val fenceOut = JsonExtractor.extractFirstObject(hugeFence)
        assertEquals("huge fenced object must be extracted intact", hugeObject, fenceOut)

        val deep = "{".repeat(50_000) + "}".repeat(50_000)
        val deepStart = System.nanoTime()
        assertEquals(deep, JsonExtractor.extractFirstObject(deep))
        val deepMs = (System.nanoTime() - deepStart) / 1_000_000L
        assertTrue("50k-deep extraction took ${deepMs}ms", deepMs < 5000L)

        val special = "{\"emoji\":\"😀𠮷\",\"lone\":\"a\uD800b\",\"rtl\":\"\u202E\u2066x\",\"nul\":\"\u0000\u0085\"}"
        assertEquals(special, JsonExtractor.extractFirstObject("preface \u0000\u202E\n```json\u000B\u000C\r\n\t $special\n``` tail"))
        assertEquals(special, JsonExtractor.extractFirstObject("\u0000\u202E$special\u0085"))

        // Previously fixed D03 behavior: inner/later balanced object must still be recoverable.
        assertEquals("{\"ok\":true}", JsonExtractor.extractFirstObject("preface { broken text then {\"ok\":true}"))
        assertEquals("{ \"inner\": 1 }", JsonExtractor.extractFirstObject("{ outer { \"inner\": 1 }"))
    }

    // ---------------------------------------------------------------------
    // 1. HistoryCipher: surrogate / control AAD separation (DEFECT EXPOSURE)
    // ---------------------------------------------------------------------

    @Test
    fun fuzzHistoryCipherSurrogateAndControlAad() {
        val rnd = Random(0x01D00 + 1)
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = HistoryCipher { key }
        val edgeNames = listOf(
            "",
            "session_1.json",
            "\u0000",
            "\u0001\u001F\u007F",
            "\u0085\u009B",
            "\u202E\u2066\u2069",
            "😀𠮷",
            LONE_HIGH,
            LONE_LOW,
            "\uDC00\uD800",
            "a".repeat(200),
            "a".repeat(1000)
        )
        val edgeSizes = listOf(0, 1, 15, 16, 31, 32, 64, 255, 1024, 4096)

        repeat(400) { round ->
            val name = when (round % 4) {
                0 -> edgeNames.random(rnd)
                1 -> randomTokenString(rnd, NAME_TOKENS, 14)
                2 -> "rec_${round}_" + randomTokenString(rnd, NAME_TOKENS, 10)
                else -> edgeNames.random(rnd) + "_${rnd.nextInt(0, 1000)}"
            }
            val size = if (round % 5 == 0) edgeSizes.random(rnd) else rnd.nextInt(0, 512)
            val plain = rnd.nextBytes(size)

            val sealed = cipher.seal(name, plain)
            assertEquals("round=$round envelope length", 4 + 12 + plain.size + 16, sealed.size)
            assertArrayEqualsChecked(plain, cipher.open(name, sealed), "round=$round roundtrip name=${preview(name)}")

            // A distinct ASCII name must not authenticate under the original envelope.
            assertHistoryOpenRejected(cipher, "wrong_${round}_name", sealed, "round=$round wrong-aad")

            if (round % 4 == 0) {
                val tampered = sealed.copyOf()
                val idx = rnd.nextInt(tampered.size)
                tampered[idx] = (tampered[idx].toInt() xor (1 + rnd.nextInt(255))).toByte()
                assertHistoryOpenRejected(cipher, name, tampered, "round=$round tamper-index=$idx")
            }
        }

        // NUL and RTL must remain distinct from empty/other names in AAD.
        val plain = "surrogate-aad-secret".toByteArray(Charsets.UTF_8)
        assertHistoryOpenRejected(cipher, "", cipher.seal("\u0000", plain), "nul-vs-empty")
        assertHistoryOpenRejected(cipher, "abc", cipher.seal("\u202Eabc", plain), "rtl-vs-plain")

        // DEFECT EXPOSURE (P2): UTF-8 encoding of unpaired surrogates is lossy, so
        // different record names collapse to the same AAD and can open each other's envelopes.
        val problems = mutableListOf<String>()
        val surrogateSealed = cipher.seal(LONE_HIGH, plain)
        for (alias in listOf(LONE_HIGH_2, LONE_LOW, "?", "\uFFFD")) {
            var accepted = false
            var opened: ByteArray? = null
            try {
                opened = cipher.open(alias, surrogateSealed)
                accepted = true
            } catch (_: IllegalArgumentException) {
                // Expected for a distinct AAD name.
            } catch (_: GeneralSecurityException) {
                // Expected for a distinct AAD name.
            } catch (t: Throwable) {
                problems += "open(alias=${preview(alias)}) threw unexpected ${t::class.java.name}: ${t.message}"
            }
            if (accepted) {
                problems += "HistoryCipher AAD collision: seal(${preview(LONE_HIGH)}) opened with different " +
                    "name ${preview(alias)}; bytes=${preview(String(opened ?: ByteArray(0), Charsets.UTF_8))}"
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 2. JsonStore: value round-trip under surrogate/RTL/NUL/long input
    // ---------------------------------------------------------------------

    @Test
    fun fuzzJsonStoreSurrogateRtlNulRoundTrip() {
        val rnd = Random(0x01D00 + 2)
        val ser = String.serializer()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = HistoryCipher { key }

        withTempDir("sunaro_fuzz_c2_store_values_") { base ->
            val root = File(base, "emanator").apply { mkdirs() }
            val store = JsonStore(root, cipher)
            val canonicalRoot = root.canonicalFile.toPath()

            repeat(320) { round ->
                val protected = round % 2 == 0
                val name = if (protected) {
                    "session_${round}_${rnd.nextInt(0, 1000)}"
                } else {
                    "cfg_${round}_${rnd.nextInt(0, 1000)}"
                }
                val value = if (round % 32 == 0) {
                    "x".repeat(rnd.nextInt(1024, 4096)) + randomTokenString(rnd, VALUE_TOKENS, 20)
                } else {
                    randomTokenString(rnd, VALUE_TOKENS, rnd.nextInt(0, 32))
                }
                assertTrue("round=$round write name=$name", store.write(name, ser, value))
                assertEquals("round=$round read-back name=$name value=${preview(value)}", value, store.read(name, ser))
                assertTrue(
                    "round=$round file must stay under root",
                    store.fileFor(name).canonicalFile.toPath().startsWith(canonicalRoot)
                )
                if (protected) {
                    val raw = store.fileFor(name).readBytes()
                    assertTrue(
                        "round=$round protected file magic missing",
                        raw.size >= 4 &&
                            raw[0] == 0x53.toByte() && raw[1] == 0x4E.toByte() &&
                            raw[2] == 0x52.toByte() && raw[3] == 1.toByte()
                    )
                } else {
                    val raw = store.fileFor(name).readText()
                    assertTrue("round=$round unprotected file should stay JSON text", raw.trimStart().startsWith("\""))
                }
                if (round % 11 == 0) {
                    assertTrue(store.delete(name))
                    assertNull(store.read(name, ser))
                    assertFalse(store.exists(name))
                }
            }

            val specialValues = listOf(
                "a\uD800b",
                "\uDC00",
                "\uD800",
                "x\uD83D\uDE00y",
                "\uDE00\uD83D",
                "\u0000\u0001\u001F\u007F\u0085",
                "\u202Eabc\u2066\u2069",
                "RTL\u202B\u202C\u202D",
                "中文😀𠮷",
                "\\\"{}\u0000\u202E"
            )
            specialValues.forEachIndexed { index, value ->
                val name = "session_special_$index"
                assertTrue("special value write index=$index", store.write(name, ser, value))
                assertEquals(
                    "special value roundtrip corrupted index=$index input=${preview(value)}",
                    value,
                    store.read(name, ser)
                )
            }
        }
    }

    // ---------------------------------------------------------------------
    // 3. JsonStore: filename RTL/C1/UTF-8-byte boundaries (DEFECT EXPOSURE)
    // ---------------------------------------------------------------------

    @Test
    fun fuzzJsonStoreNameControlBoundary() {
        val rnd = Random(0x01D00 + 3)
        val ser = String.serializer()
        val invalidFileName = "_invalid_name_.json"

        withTempDir("sunaro_fuzz_c2_store_names_") { base ->
            val root = File(base, "emanator").apply { mkdirs() }
            val store = JsonStore(root, null)
            val canonicalRoot = root.canonicalFile.toPath()

            val invalidNames = listOf(
                "", ".", "..", "a/b", "a\\b", "a:b", "<", ">", "|", "?", "*",
                "a\u0000b", "a\u0001b", "a\u001Fb", "a\u007Fb",
                "a\uD800b", "a\uDC00b", "\uD800", "\uDC00", "a\uD800",
                "a".repeat(201)
            )
            for (name in invalidNames) {
                assertEquals(
                    "invalid name=${preview(name)} must resolve to fallback file",
                    invalidFileName,
                    store.fileFor(name).name
                )
                assertFalse("invalid name=${preview(name)} write must fail", store.write(name, ser, "v"))
                assertFalse("invalid name=${preview(name)} exists must be false", store.exists(name))
                assertNull("invalid name=${preview(name)} read must be null", store.read(name, ser))
                assertFalse("invalid name=${preview(name)} delete must fail", store.delete(name))
            }

            val invalidTokens = listOf(
                "\u0000", "\u0001", "\u001F", "\u007F", "/", "\\", ":", "<", ">", "|", "?", "*",
                LONE_HIGH, LONE_LOW, "a".repeat(201)
            )
            repeat(340) { round ->
                val validName = buildSafeName(rnd)
                val injectInvalid = round % 3 == 0
                val name = if (injectInvalid) validName + invalidTokens.random(rnd) else validName
                if (injectInvalid) {
                    assertFalse("round=$round invalid name=${preview(name)} write must fail", store.write(name, ser, "v"))
                    assertEquals("round=$round invalid fallback", invalidFileName, store.fileFor(name).name)
                } else {
                    assertTrue("round=$round valid name=${preview(name)} write", store.write(name, ser, "ok-$round"))
                    assertEquals("round=$round read-back", "ok-$round", store.read(name, ser))
                    val target = store.fileFor(name)
                    assertTrue(
                        "round=$round canonical target escaped root",
                        target.canonicalFile.toPath().startsWith(canonicalRoot) &&
                            target.canonicalFile.parentFile.toPath() == canonicalRoot
                    )
                    assertTrue("round=$round delete", store.delete(name))
                }
            }

            // DEFECT EXPOSURE (P2): filename validation omits bidi format controls,
            // C1 controls, and UTF-8 byte length / appended ".json" on Android's 255-byte NAME_MAX.
            val problems = mutableListOf<String>()
            val rtlName = "session_\u202Egnp.exe"
            if (store.fileFor(rtlName).name != invalidFileName) {
                problems += "RTL bidi override accepted in file name: ${preview(rtlName)} -> " +
                    "fileFor=${preview(store.fileFor(rtlName).name)}"
            }
            val isolateName = "cfg_\u2066\u2069name"
            if (store.fileFor(isolateName).name != invalidFileName) {
                problems += "Unicode isolate controls accepted in file name: ${preview(isolateName)}"
            }
            val c1Name = "cfg_\u0085\u009Bname"
            if (store.fileFor(c1Name).name != invalidFileName) {
                problems += "C1 controls accepted in file name: ${preview(c1Name)}"
            }
            val emojiName = "😀".repeat(100) // 200 UTF-16 units, 405 UTF-8 bytes with ".json"
            val utf8Bytes = (emojiName + ".json").toByteArray(Charsets.UTF_8).size
            if (utf8Bytes > 255 && store.fileFor(emojiName).name != invalidFileName) {
                problems += "overlong UTF-8 surrogate-pair name accepted: utf16Len=${emojiName.length} " +
                    "utf8BytesWithExt=$utf8Bytes fileFor=${preview(store.fileFor(emojiName).name)}"
            }
            assertTrue(problems.joinToString("\n"), problems.isEmpty())
        }
    }

    // ---------------------------------------------------------------------
    // 4. CoreHttp: URL surrogate / RTL / control / long repetition boundaries
    // ---------------------------------------------------------------------

    @Test
    fun fuzzCoreHttpUnicodeControlOriginBoundaries() {
        val rnd = Random(0x01D00 + 4)
        val bases = listOf(
            "https://api.deepseek.com",
            "https://api.deepseek.com/v1/chat",
            "https://API.DeepSeek.COM:443/x?y=1#f",
            "http://api.deepseek.com",
            "https://api.deepseek.com@evil.example",
            "https://[::1]:443/",
            java.net.URI("https", "user:pass", "api.deepseek.com", -1, "/", null, null).toASCIIString(),
            "https://api.deepseek.com/%E0%A4%A",
            "wss://api.deepseek.com/ws"
        )
        val tokens = listOf(
            "https://", "http://", "wss://", ":", "@", "#", "?", "/", "\\", ".", "..", " ",
            "\t", "\r", "\n", "\u0000", "\u0001", "\u001F", "\u007F", "\u0085", "\u009B",
            "\u202E", "\u2066", "\u2069", "\u200B", "😀", "𠮷", LONE_HIGH, LONE_LOW,
            ":443", ":8443", "api.deepseek.com", "evil.com", "[::1]", "%2e", "xn--",
            "a".repeat(64)
        )

        val start = System.nanoTime()
        repeat(420) { round ->
            val a = mutateString(rnd, bases.random(rnd), tokens, 5)
            val b = if (round % 3 == 0) mutateString(rnd, bases.random(rnd), tokens, 5) else a
            val ab = sameOriginOrFail(a, b, "round=$round")
            val ba = sameOriginOrFail(b, a, "round=$round reversed")
            assertEquals(
                "sameSecureOrigin must be symmetric round=$round a=${preview(a)} b=${preview(b)}",
                ab,
                ba
            )
            if (ab) {
                assertTrue("true match must be reflexive a round=$round", sameOriginOrFail(a, a, "round=$round self-a"))
                assertTrue("true match must be reflexive b round=$round", sameOriginOrFail(b, b, "round=$round self-b"))
            }
        }
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L
        assertTrue("420 CoreHttp rounds took ${elapsedMs}ms", elapsedMs < 20_000L)

        val origin = "https://api.deepseek.com"
        val badHosts = listOf(
            "https://api.deepseek.com\u0000.evil.com",
            "https://api.deep\u0001seek.com",
            "https://api.deep\u007Fseek.com",
            "https://api.deep\u0085seek.com",
            "https://api.deep\u009Bseek.com",
            "https://api.deep\u202Eseek.com",
            "https://api.deep\u2066seek.com",
            "https://api.deep\uD800seek.com",
            "https://api.deep\uDC00seek.com",
            "https://api.deep\uD83D\uDE00seek.com",
            "https://api.deepseek.com\u200B.evil.com"
        )
        for (bad in badHosts) {
            assertFalse(
                "control/bidi/surrogate host must not match origin: ${preview(bad)}",
                sameOriginOrFail(origin, bad, "bad-host ${preview(bad)}")
            )
        }
        assertTrue(CoreHttp.sameSecureOrigin(origin, "https://api.deepseek.com/v1"))
        assertFalse(CoreHttp.sameSecureOrigin(origin, "http://api.deepseek.com/v1"))
        assertFalse(CoreHttp.sameSecureOrigin(origin, "https://api.deepseek.com.evil.com"))

        val longPathUrl = origin + "/" + "a".repeat(200_000)
        val longStart = System.nanoTime()
        assertTrue(
            "200k path must not change secure origin",
            sameOriginOrFail(longPathUrl, origin + "/x", "long-path")
        )
        val hugeHost = "https://" + "a".repeat(200_000) + ".com"
        sameOriginOrFail(hugeHost, hugeHost, "huge-host")
        val percentPath = origin + "/" + "%2e".repeat(100_000)
        assertTrue(
            "repeated percent-encoded path must keep origin",
            sameOriginOrFail(origin, percentPath, "percent-path")
        )
        val longMs = (System.nanoTime() - longStart) / 1_000_000L
        assertTrue("long URL parsing took ${longMs}ms", longMs < 5000L)
    }

    // ---------------------------------------------------------------------
    // 5. StartupDns: Unicode case-fold lookalikes + control/long hosts
    // ---------------------------------------------------------------------

    @Test
    fun fuzzStartupDnsUnicodeFoldAndLongHost() {
        val rnd = Random(0x01D00 + 5)
        val sentinel: List<InetAddress> = listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        val baseHosts = listOf(
            "api.deepseek.com",
            "API.DEEPSEEK.COM",
            "Api.DeepSeek.Com",
            "api.deepseek.com.",
            "api.deepseek.com.evil",
            "api.deep\u017Feek.com", // U+017F LATIN SMALL LETTER LONG S folds to S
            "ap\u0131.deepseek.com", // U+0131 LATIN SMALL LETTER DOTLESS I folds to I
            "api.deepsee\u212A.com", // U+212A KELVIN SIGN folds to K
            "a".repeat(1000),
            "\u0000api.deepseek.com",
            "\u202Eapi.deepseek.com"
        )
        val hostTokens = listOf(
            "", " ", "\t", "\n", "\u0000", "\u0001", "\u007F", "\u0085", "\u202E",
            "\u2066", "\u0131", "\u017F", "\u212A", "😀", LONE_HIGH, LONE_LOW,
            ".", "..", "-", "_", ":", "@", "/", "api.deepseek.com", "a".repeat(64)
        )
        val uptimes = listOf(0L, 1L, 5999L, 6000L, 6001L, 7000L, Long.MAX_VALUE, Long.MIN_VALUE, -1L)
        val problems = mutableListOf<String>()

        repeat(340) { round ->
            val host = mutateString(rnd, baseHosts.random(rnd), hostTokens, 4)
            val uptime = uptimes.random(rnd)
            // Only the ASCII host name (case-insensitive) is in retry scope.
            val expectedRetry = host.length == 16 &&
                host.all { it.code < 128 } &&
                host.equals("api.deepseek.com", ignoreCase = true) &&
                uptime <= 6000L

            val calls = mutableListOf<String>()
            val firstError = UnknownHostException("first-$round")
            val secondError = UnknownHostException("second-$round")
            val resolver = ScriptedDns { h, index ->
                calls.add(h)
                if (index == 1) throw firstError
                if (index == 2) sentinel else throw secondError
            }
            val waits = mutableListOf<Long>()
            val dns = StartupDns(resolver, { uptime }, { waits.add(it) })

            var result: List<InetAddress>? = null
            var caught: Throwable? = null
            try {
                result = dns.lookup(host)
            } catch (t: Throwable) {
                caught = t
            }
            val actualRetry = result != null
            if (actualRetry != expectedRetry) {
                if (problems.size < 12) {
                    problems += "round=$round host=${preview(host)} uptime=$uptime expectedRetry=$expectedRetry " +
                        "actualRetry=$actualRetry calls=${calls.size}"
                }
                return@repeat
            }
            if (expectedRetry) {
                assertSame("round=$round retry result", sentinel, result)
                assertEquals("round=$round calls", listOf(host, host), calls)
                assertEquals("round=$round wait", listOf(2200L), waits)
            } else {
                assertSame("round=$round first error", firstError, caught)
                assertEquals("round=$round calls", listOf(host), calls)
                assertTrue("round=$round waits", waits.isEmpty())
            }
        }

        // DEFECT EXPOSURE (P2): String.equals(..., ignoreCase = true) uses Unicode case
        // folding, so non-ASCII lookalike hosts trigger the 2.2s DeepSeek startup retry.
        for (lookalike in listOf(
            "api.deep\u017Feek.com",
            "ap\u0131.deepseek.com",
            "api.deepsee\u212A.com"
        )) {
            val calls = mutableListOf<String>()
            val resolver = ScriptedDns { h, index ->
                calls.add(h)
                if (index == 1) throw UnknownHostException("first-lookalike") else sentinel
            }
            val waits = mutableListOf<Long>()
            val dns = StartupDns(resolver, { 100L }, { waits.add(it) })
            val result = runCatching { dns.lookup(lookalike) }
            if (result.isSuccess || calls.size != 1) {
                problems += "StartupDns treated non-ASCII lookalike host=${preview(lookalike)} as " +
                    "api.deepseek.com: calls=${calls.size} waits=$waits result=${result.getOrNull()}"
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())

        // Sanity: ASCII mixed case still retries exactly once; overlong/NUL/RTL hosts do not.
        val okCalls = mutableListOf<String>()
        val okWaits = mutableListOf<Long>()
        val okDns = StartupDns(
            ScriptedDns { h, index -> okCalls.add(h); if (index == 1) throw UnknownHostException() else sentinel },
            { 0L },
            { okWaits.add(it) }
        )
        assertSame(sentinel, okDns.lookup("API.DeepSeek.Com"))
        assertEquals(listOf("API.DeepSeek.Com", "API.DeepSeek.Com"), okCalls)
        assertEquals(listOf(2200L), okWaits)

        for (host in listOf("a".repeat(200_000), "api.deepseek.com\u0000", "\u202Eapi.deepseek.com")) {
            val calls = mutableListOf<String>()
            val dns = StartupDns(
                ScriptedDns { h, index -> calls.add(h); if (index == 1) throw UnknownHostException("no-retry") else sentinel },
                { 100L },
                { fail("no retry wait expected for host=${preview(host)}") }
            )
            val error = runCatching { dns.lookup(host) }.exceptionOrNull()
            assertTrue("non-matching host must throw UnknownHostException: ${preview(host)}", error is UnknownHostException)
            assertEquals("non-matching host must not retry: ${preview(host)}", 1, calls.size)
        }
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private fun assertArrayEqualsChecked(expected: ByteArray, actual: ByteArray, context: String) {
        if (!expected.contentEquals(actual)) {
            throw AssertionError("$context bytes differ: expectedLen=${expected.size} actualLen=${actual.size}")
        }
    }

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

    private fun randomTokenString(rnd: Random, tokens: List<String>, maxTokens: Int): String {
        val count = rnd.nextInt(0, maxTokens + 1)
        return buildString { repeat(count) { append(tokens.random(rnd)) } }
    }

    private fun randomNoisyString(rnd: Random, tokens: List<String>, maxTokens: Int): String =
        randomTokenString(rnd, tokens, maxTokens)

    private fun buildSafeName(rnd: Random): String {
        val safeTokens = listOf(
            "a", "Z", "0", "_", "-", ".", "cfg", "session", "😀", "𠮷", "中文"
        )
        val len = rnd.nextInt(1, 21)
        return buildString {
            append((('a'.code + rnd.nextInt(26))).toChar())
            repeat(len) { append(safeTokens.random(rnd)) }
        }.take(80)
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

    private class ScriptedDns(
        private val behavior: (String, Int) -> List<InetAddress>
    ) : Dns {
        override fun lookup(hostname: String): List<InetAddress> = behavior(hostname, callCount(hostname))

        private val calls = mutableListOf<String>()

        private fun callCount(hostname: String): Int {
            calls.add(hostname)
            return calls.size
        }
    }

    companion object {
        private val LONE_HIGH = 0xD800.toChar().toString()
        private val LONE_HIGH_2 = 0xD801.toChar().toString()
        private val LONE_LOW = 0xDC00.toChar().toString()

        private val NAME_TOKENS = listOf(
            "a", "Z", "0", "_", "-", ".", "\u0000", "\u0001", "\u001F", "\u007F",
            "\u0085", "\u009B", "\u202E", "\u2066", "\u2069", "😀", "𠮷",
            LONE_HIGH, LONE_LOW, "a".repeat(128)
        )

        private val VALUE_TOKENS = listOf(
            "a", "Z", "0", " ", "\t", "\n", "\u0000", "\u0001", "\u001F", "\u007F",
            "\u0085", "\u009B", "\u202E", "\u2066", "\u2069", "\u200B", "\"", "\\",
            "{", "}", "[", "]", "😀", "𠮷", LONE_HIGH, LONE_HIGH_2, LONE_LOW,
            "\uDC00\uD800", "\uFFFD", "中文", "a".repeat(64)
        )
    }
}
