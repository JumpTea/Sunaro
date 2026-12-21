// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.voice.VoiceChannel
import io.sunaro.app.core.voice.VoiceCloudClient
import io.sunaro.app.core.voice.VoiceConfig
import io.sunaro.app.core.voice.VoiceEndpoints
import io.sunaro.app.core.voice.VoiceLiveController
import io.sunaro.app.core.voice.VoiceVendor
import kotlin.random.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Cycle 1 专项：ReDoS/正则回溯、超长重复串、Unicode 代理对、RTL 双向控制符、NUL/控制字节边界。
 * 仅调用纯 JVM 可运行的 public/internal API。
 */
class Fuzz_C2Early_T39_CoreVoice_2_ReDoS__Test {

    // ---------------------------------------------------------------------
    // 1. ReDoS/回溯：内联 action 标签线性化实现中的 <memory_story 二次扫描
    // ---------------------------------------------------------------------
    @Test
    fun cleanForTtsMemoryStoryBacktrackingAndRegexFuzz() {
        val rnd = Random(0x01D00 + 1)
        val regexSeeds = listOf(
            "<memory_story ", "<memory_story\t", "<memory_story\n",
            "<memory_story\u000B", "<memory_story\u000C", "<memory_story\r",
            "<memory_story>", "<memory_story title=\"x\">body</memory_story>",
            "<world_action>", "<world_action>x</world_action>",
            "<note_draft>", "<gallery_filter>", "<mood:", "<mood: happy>",
            "```", "[", "](", "https://", "http://", "a["
        )

        repeat(420) {
            val seed = regexSeeds[rnd.nextInt(regexSeeds.size)]
            val reps = 1 + rnd.nextInt(18)
            var raw = seed.repeat(reps)
            if (rnd.nextBoolean()) raw = rnd.mutatedString(listOf(raw), ops = 1)
            val out = try {
                VoiceLiveController.cleanForTts(raw)
            } catch (t: Throwable) {
                fail("cleanForTts threw ${t.javaClass.name} on ${display(raw)}: ${t.message}")
                return
            }
            assertCleanOutputInvariants(raw, out, "regex-fuzz seed=${display(seed)} reps=$reps")
        }

        // 确定性缩放探针：重复的未终止 "<memory_story " 会让 actionOpenEnd 在
        // VoiceLiveController.kt:645-647 反复扫描到串尾（源代码未缓存无 '>' 的失败结果）。
        val unit = "<memory_story "
        repeat(3) { VoiceLiveController.cleanForTts(unit.repeat(200)) }
        val smallInput = unit.repeat(3000)
        val largeInput = unit.repeat(6000)
        val smallNs = minTimeNs(3) { VoiceLiveController.cleanForTts(smallInput) }
        val largeNs = minTimeNs(3) { VoiceLiveController.cleanForTts(largeInput) }
        val ratio = largeNs.toDouble() / smallNs.coerceAtLeast(1L)
        assertTrue(
            "cleanForTts quadratic scan on unterminated '<memory_story ' (ReDoS): " +
                "input1=cleanForTts(\"<memory_story \".repeat(3000)) len=${smallInput.length} took ${smallNs}ns; " +
                "input2=cleanForTts(\"<memory_story \".repeat(6000)) len=${largeInput.length} took ${largeNs}ns; " +
                "double-length ratio=$ratio (linear expected <=3.0, quadratic ~4.0). " +
                "Root cause: VoiceLiveController.kt:645-647 rescans to end for every opener because " +
                "actionOpenEnd returns -1 when no '>' exists, so stripActionTags cache at :694 is never armed.",
            ratio <= 3.0
        )
    }

    // ---------------------------------------------------------------------
    // 2. 超长重复串：cleanForTts 无长度上限前处理、截断与良构性
    // ---------------------------------------------------------------------
    @Test
    fun cleanForTtsSuperlongRepeatedStringsFuzz() {
        val rnd = Random(0x01D00 + 2)
        val repeatTokens = listOf(
            "a", "中", "😀", "\uD83D", "\uDE00", "\u202E", "\u200F", "\u2066",
            "\u0000", "\u001B", "\u007F", " ", "\n", "\t", "*", "_", "`", "#", "~",
            ">", "[", "]", "\\", "https://x.y/z", "```", "<mood: happy>",
            "<world_action>x</world_action>", "<memory_story title=\"x\">y</memory_story>",
            "\u00A0", "\u3000", "\u2028"
        )

        repeat(350) {
            val token = repeatTokens[rnd.nextInt(repeatTokens.size)]
            val reps = 400 + rnd.nextInt(3600)
            val prefix = if (rnd.nextInt(4) == 0) "\u202E" else ""
            val suffix = if (rnd.nextInt(4) == 0) "\u0000" else ""
            val raw = prefix + token.repeat(reps) + suffix
            val out = try {
                VoiceLiveController.cleanForTts(raw)
            } catch (t: Throwable) {
                fail("cleanForTts threw ${t.javaClass.name} on long token=${display(token)} reps=$reps: ${t.message}")
                return
            }
            assertCleanOutputInvariants(raw, out, "superlong token=${display(token)} reps=$reps")
        }

        val deterministic = listOf(
            "a".repeat(120_000),
            "😀".repeat(30_000),
            "\u202E".repeat(20_000) + "ok",
            "\u0000\u001F".repeat(20_000) + "ok",
            "```" + "x".repeat(60_000),
            "<memory_story " + "x".repeat(60_000),
            "[" + "]".repeat(60_000)
        )
        for (raw in deterministic) {
            val out = try {
                VoiceLiveController.cleanForTts(raw)
            } catch (t: Throwable) {
                fail("cleanForTts threw ${t.javaClass.name} on deterministic len=${raw.length}: ${t.message}")
                return
            }
            assertCleanOutputInvariants(raw, out, "superlong deterministic len=${raw.length}")
        }

        val boundary = "a".repeat(1499) + "\uD83D\uDE00tail"
        val boundaryOut = VoiceLiveController.cleanForTts(boundary)
        assertTrue("1500 boundary must not split surrogate pair", isWellFormedUtf16(boundaryOut))
        assertTrue("1500 boundary output too long: ${boundaryOut.length}", boundaryOut.length <= 1500)
    }

    // ---------------------------------------------------------------------
    // 3. Unicode 代理对：1500 截断边界、Realtime JSON、凭据密钥边界
    // ---------------------------------------------------------------------
    @Test
    fun surrogatePairBoundaryAndRealtimeJsonFuzz() {
        val rnd = Random(0x01D00 + 3)
        val tokens = listOf(
            "a", "中", "😀", "👨‍👩‍👧‍👦", "\uD800", "\uDC00",
            "\uD83D\uDE00", "\uD83D", "\uDE00", "\u202E", "\u0000", " ", "\n"
        )
        val surrogateSeeds = listOf(
            "", " ", "alloy", "a".repeat(1599) + "😀", "😀".repeat(800),
            "voice\uD83D\uDE00", "bad\uD800tail", "bad\uDC00head", "\u202Evoice", "v\u0000x"
        )

        repeat(400) {
            val targetLen = 1488 + rnd.nextInt(25)
            val sb = StringBuilder()
            while (sb.length < targetLen) {
                sb.append(tokens[rnd.nextInt(tokens.size)])
            }
            val raw = sb.toString() + if (rnd.nextBoolean()) "😀tail" else "tail"
            val out = try {
                VoiceLiveController.cleanForTts(raw)
            } catch (t: Throwable) {
                fail("cleanForTts threw ${t.javaClass.name} near 1500 target=$targetLen: ${t.message}")
                return
            }
            assertTrue("output exceeds 1500: ${out.length}", out.length <= 1500)
            if (isWellFormedUtf16(raw)) {
                assertTrue(
                    "cleanForTts split surrogate pair near 1500: rawLen=${raw.length} outLen=${out.length} " +
                        "outTail=${out.takeLast(8).map { hex4(it.code) }}",
                    isWellFormedUtf16(out)
                )
            }

            val expectedSpoken = VoiceLiveController.cleanForTts(raw)
            val events = try {
                VoiceEndpoints.realtimeInputEvents(raw)
            } catch (t: Throwable) {
                fail("realtimeInputEvents threw ${t.javaClass.name} near 1500: ${t.message}")
                return
            }
            if (expectedSpoken.isEmpty()) {
                assertTrue("empty cleaned text must emit no realtime events", events.isEmpty())
            } else {
                assertEquals(2, events.size)
                if (isWellFormedUtf16(expectedSpoken)) {
                    val create = Json.parseToJsonElement(events[0]).jsonObject
                    val content = create["item"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject
                    assertEquals("realtime input text must match cleanForTts", expectedSpoken, content["text"]!!.jsonPrimitive.content)
                }
                val response = Json.parseToJsonElement(events[1]).jsonObject
                assertEquals("response.create", response["type"]!!.jsonPrimitive.content)
            }

            val voice = rnd.mutatedString(surrogateSeeds, ops = 2)
            val model = rnd.mutatedString(surrogateSeeds, ops = 2)
            val cfg = VoiceConfig(
                ttsVendor = VoiceVendor.OPENAI_COMPAT,
                ttsEndpoint = VoiceEndpoints.OPENAI_V1,
                ttsVoice = voice,
                ttsRealtimeModel = model
            )
            val sessionRaw = try {
                VoiceEndpoints.realtimeSessionUpdate(cfg)
            } catch (t: Throwable) {
                fail("realtimeSessionUpdate threw ${t.javaClass.name} voice=${display(voice)} model=${display(model)}: ${t.message}")
                return
            }
            val expectedVoice = voice.trim().ifEmpty { VoiceEndpoints.DEFAULT_OPENAI_VOICE }
            val expectedModel = model.trim().ifEmpty { VoiceEndpoints.DEFAULT_OPENAI_REALTIME_MODEL }
            if (isWellFormedUtf16(voice) && isWellFormedUtf16(model)) {
                val root = Json.parseToJsonElement(sessionRaw).jsonObject
                assertEquals("session.update", root["type"]!!.jsonPrimitive.content)
                val audio = root["session"]!!.jsonObject["audio"]!!.jsonObject["output"]!!.jsonObject
                assertEquals(expectedVoice, audio["voice"]!!.jsonPrimitive.content)
            }
            val realtimeUrl = try {
                VoiceEndpoints.realtimeHttpRequestUrl(cfg)
            } catch (t: Throwable) {
                fail("realtimeHttpRequestUrl threw ${t.javaClass.name} model=${display(model)}: ${t.message}")
                return
            }
            assertEquals("https", realtimeUrl.scheme)
            assertEquals("api.openai.com", realtimeUrl.host)
            assertEquals("/v1/realtime", realtimeUrl.encodedPath)
            if (isWellFormedUtf16(expectedModel)) {
                assertEquals(expectedModel, realtimeUrl.queryParameter("model"))
            }
        }

        for (prefixLen in 1488..1512) {
            val raw = "a".repeat(prefixLen) + "\uD83D\uDE00tail"
            val out = VoiceLiveController.cleanForTts(raw)
            assertCleanOutputInvariants(raw, out, "surrogate boundary prefix=$prefixLen")
        }

        val loneSurrogates = listOf(
            "\uD800", "\uDC00", "a".repeat(1499) + "\uD83D",
            "\uDE00".repeat(2000), "head\uD800\uD800tail", "x\uDC00"
        )
        for (raw in loneSurrogates) {
            val out = try {
                VoiceLiveController.cleanForTts(raw)
            } catch (t: Throwable) {
                fail("cleanForTts threw ${t.javaClass.name} on lone surrogate len=${raw.length}: ${t.message}")
                return
            }
            assertTrue("lone surrogate output exceeds 1500", out.length <= 1500)
        }

        val cfg = VoiceConfig(asrVendor = VoiceVendor.OPENAI_COMPAT, asrEndpoint = "https://api.example.com/v1")
        assertFalse("surrogate key must be rejected", VoiceChannel.LISTEN.valid(cfg, "abc😀def"))
        assertFalse("lone high surrogate key must be rejected", VoiceChannel.LISTEN.valid(cfg, "abc\uD800def"))
        assertNull(
            "surrogate dedicated key must be rejected",
            VoiceChannel.LISTEN.dedicated(cfg, "https://api.example.com/\n" + "k".repeat(5) + "😀")
        )
    }

    // ---------------------------------------------------------------------
    // 4. RTL 双向控制符 / NUL / C0/C1 控制字节边界
    // ---------------------------------------------------------------------
    @Test
    fun cleanForTtsBidiAndNulControlBoundaryFuzz() {
        val rnd = Random(0x01D00 + 4)
        val bidiChars = listOf(
            "\u200E", "\u200F", "\u202A", "\u202B", "\u202C", "\u202D", "\u202E",
            "\u2066", "\u2067", "\u2068", "\u2069", "\u061C"
        )
        val controlChars = listOf(
            "\u0000", "\u0001", "\u0007", "\u0008", "\u001B", "\u001F",
            "\u007F", "\u0080", "\u0085", "\u009F"
        )
        val allSpecials = bidiChars + controlChars
        val violations = linkedSetOf<String>()

        repeat(400) {
            val core = when (rnd.nextInt(4)) {
                0 -> "hello"
                1 -> "你好"
                2 -> "<world_action>x</world_action>"
                else -> "a https://example.com/x b"
            }
            val ctrl = allSpecials[rnd.nextInt(allSpecials.size)]
            val pad = rnd.nextInt(0, 5)
            val raw = ctrl.repeat(pad) + core + ctrl + "tail\uD83D\uDE00"
            val out = try {
                VoiceLiveController.cleanForTts(raw)
            } catch (t: Throwable) {
                fail("cleanForTts threw ${t.javaClass.name} on bidi/control ${hex4(ctrl[0].code)}: ${t.message}")
                return
            }
            assertCleanOutputInvariants(raw, out, "bidi-control ${hex4(ctrl[0].code)}")

            for (b in bidiChars) {
                if (out.contains(b)) violations += "bidi-retained:${hex4(b[0].code)}"
            }
            for (c in controlChars) {
                if (out.contains(c)) violations += "control-retained:${hex4(c[0].code)}"
            }

            val events = try {
                VoiceEndpoints.realtimeInputEvents(raw)
            } catch (t: Throwable) {
                fail("realtimeInputEvents threw ${t.javaClass.name} on bidi/control ${hex4(ctrl[0].code)}: ${t.message}")
                return
            }
            if (out.isEmpty()) {
                assertTrue(events.isEmpty())
            } else {
                assertEquals(2, events.size)
                val create = Json.parseToJsonElement(events[0]).jsonObject
                val content = create["item"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject
                if (isWellFormedUtf16(out)) {
                    assertEquals(out, content["text"]!!.jsonPrimitive.content)
                }
            }

            val cfg = VoiceConfig(asrVendor = VoiceVendor.OPENAI_COMPAT, asrEndpoint = "https://api.example.com/v1")
            assertFalse(
                "VoiceChannel.valid accepted control char ${hex4(ctrl[0].code)} inside key",
                VoiceChannel.LISTEN.valid(cfg, "abc" + ctrl + "def")
            )
        }

        for (bad in listOf("\u0000", "\u001B", "\u0085", "\u202E", "\u200F")) {
            val rawUrl = "https://api.openai.com/v1$bad"
            assertFalse(
                "official OpenAI classifier accepted control/bidi ${hex4(bad[0].code)} in URL",
                VoiceEndpoints.isOfficialOpenAiBase(rawUrl)
            )
        }

        val controlOut = VoiceLiveController.cleanForTts("hello\u0000\u0001\u001Bworld")
        val bidiOut = VoiceLiveController.cleanForTts("hello\u202Eworld\u202C")
        val retainedBidi = bidiChars.filter { bidiOut.contains(it) }
        val retainedControls = controlChars.filter { controlOut.contains(it) }
        assertTrue(
            "cleanForTts retained RTL/bidi controls: input=\"hello\\u202Eworld\\u202C\" -> " +
                "codes=${retainedBidi.map { hex4(it[0].code) }} randomKeys=${violations.filter { it.startsWith("bidi-") }.take(8)}",
            retainedBidi.isEmpty() && violations.none { it.startsWith("bidi-retained") }
        )
        assertTrue(
            "cleanForTts retained NUL/C0/C1 controls: input=\"hello\\u0000\\u0001\\u001Bworld\" -> " +
                "codes=${retainedControls.map { hex4(it[0].code) }} randomKeys=${violations.filter { it.startsWith("control-") }.take(8)}",
            retainedControls.isEmpty() && violations.none { it.startsWith("control-retained") }
        )
    }

    // ---------------------------------------------------------------------
    // 5. 官方 URL 分类器 / Realtime 协议的正则与超长重复攻击
    // ---------------------------------------------------------------------
    @Test
    fun voiceEndpointsRealtimeRegexAndLongInputFuzz() {
        val rnd = Random(0x01D00 + 5)
        val urlSeeds = listOf(
            "https://api.openai.com/v1",
            "https://api.openai.com/v1/",
            "https://api.openai.com/v1/audio/speech",
            "https://api.openai.com/v1/audio/transcriptions",
            "https://api.openai.com/v1/realtime",
            "https://api.openai.com/v1?x=1",
            "https://api.openai.com/v1#frag",
            "https://user@api.openai.com/v1",
            "https://api.openai.com\\@evil/v1",
            "http://api.openai.com/v1",
            "https://api.openai.com:8443/v1",
            "https://api.openai.com/" + "a".repeat(2000),
            "https://api.openai.com/v1/" + "/".repeat(1500),
            "https://api.openai.com/v1\u0000",
            "https://api.openai.com/v1\u202E"
        )
        val modelSeeds = listOf(
            "", " ", "gpt-realtime", "a".repeat(3000), "m\u0000\u001f",
            "\u202Em", "😀".repeat(400), "\uD800x", "a b&c=d#e?f+g%h"
        )
        val voiceSeeds = listOf(
            "", " ", "alloy", "v".repeat(2000), "voice\u0000name",
            "\u202Evoice", "😀".repeat(300), "bad\uDC00voice", "\"\\\n\t"
        )
        val textSeeds = listOf(
            "", " ", "你好", "Hello 😀", "<world_action>x</world_action>",
            "[a](https://b.c)", "https://x.y/z", "<mood: happy>",
            "a".repeat(180), "😀".repeat(60), "\u202Ehello\u202C", "a\u0000b"
        )

        repeat(400) {
            val rawUrl = rnd.mutatedString(urlSeeds, ops = 2)
            val official = try {
                VoiceEndpoints.isOfficialOpenAiBase(rawUrl)
            } catch (t: Throwable) {
                fail("isOfficialOpenAiBase threw ${t.javaClass.name} on ${display(rawUrl)}: ${t.message}")
                return
            }
            if (rawUrl.contains('\\') || rawUrl.contains('\u0000') ||
                rawUrl.trim().startsWith("http://", ignoreCase = true)
            ) {
                assertFalse("classifier must reject ${display(rawUrl)}", official)
            }
            assertEquals(
                "isOfficialOpenAiEndpoint mismatch on ${display(rawUrl)}",
                official,
                VoiceEndpoints.isOfficialOpenAiEndpoint(rawUrl)
            )
            if (official) {
                assertTrue(
                    "official URL must target api.openai.com: ${display(rawUrl)}",
                    rawUrl.contains("api.openai.com", ignoreCase = true)
                )
                val authority = rawUrl.substringAfter("://", "").substringBefore('/')
                assertFalse("official URL kept userinfo: ${display(rawUrl)}", authority.contains('@'))
            }

            val normalized = VoiceEndpoints.normalizeBase(rawUrl, VoiceEndpoints.OPENAI_V1)
            assertFalse("normalizeBase must trim trailing slashes: ${display(normalized)}", normalized.endsWith("/"))

            val model = rnd.mutatedString(modelSeeds, ops = 2)
            val voice = rnd.mutatedString(voiceSeeds, ops = 2)
            val cfg = VoiceConfig(
                ttsVendor = VoiceVendor.OPENAI_COMPAT,
                ttsEndpoint = rawUrl,
                ttsRealtimeModel = model,
                ttsVoice = voice
            )
            try {
                VoiceEndpoints.ttsTransport(cfg)
            } catch (t: Throwable) {
                fail("ttsTransport threw ${t.javaClass.name} on endpoint=${display(rawUrl)}: ${t.message}")
                return
            }

            val realtimeUrl = try {
                VoiceEndpoints.realtimeHttpRequestUrl(cfg)
            } catch (t: Throwable) {
                fail("realtimeHttpRequestUrl threw ${t.javaClass.name} model=${display(model)}: ${t.message}")
                return
            }
            assertEquals("https", realtimeUrl.scheme)
            assertEquals("api.openai.com", realtimeUrl.host)
            assertEquals(443, realtimeUrl.port)
            assertEquals("/v1/realtime", realtimeUrl.encodedPath)
            val expectedModel = model.trim().ifEmpty { VoiceEndpoints.DEFAULT_OPENAI_REALTIME_MODEL }
            if (isWellFormedUtf16(expectedModel)) {
                assertEquals(
                    "model query parameter must round-trip",
                    expectedModel,
                    realtimeUrl.queryParameter("model")
                )
            }

            val sessionRaw = try {
                VoiceEndpoints.realtimeSessionUpdate(cfg)
            } catch (t: Throwable) {
                fail("realtimeSessionUpdate threw ${t.javaClass.name} voice=${display(voice)}: ${t.message}")
                return
            }
            val expectedVoice = voice.trim().ifEmpty { VoiceEndpoints.DEFAULT_OPENAI_VOICE }
            if (isWellFormedUtf16(voice)) {
                val root = Json.parseToJsonElement(sessionRaw).jsonObject
                val audio = root["session"]!!.jsonObject["audio"]!!.jsonObject["output"]!!.jsonObject
                assertEquals(expectedVoice, audio["voice"]!!.jsonPrimitive.content)
            }

            val text = rnd.mutatedString(textSeeds, ops = 2)
            val cleaned = try {
                VoiceLiveController.cleanForTts(text)
            } catch (t: Throwable) {
                fail("cleanForTts threw ${t.javaClass.name} on realtime text ${display(text)}: ${t.message}")
                return
            }
            val events = try {
                VoiceEndpoints.realtimeInputEvents(text)
            } catch (t: Throwable) {
                fail("realtimeInputEvents threw ${t.javaClass.name} on ${display(text)}: ${t.message}")
                return
            }
            if (cleaned.isEmpty()) {
                assertTrue("empty cleaned text must emit no events", events.isEmpty())
            } else {
                assertEquals(2, events.size)
                if (isWellFormedUtf16(cleaned)) {
                    val create = Json.parseToJsonElement(events[0]).jsonObject
                    val content = create["item"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject
                    assertEquals(cleaned, content["text"]!!.jsonPrimitive.content)
                }
                val response = Json.parseToJsonElement(events[1]).jsonObject
                assertEquals("response.create", response["type"]!!.jsonPrimitive.content)
            }
        }
    }

    // ---------------------------------------------------------------------
    // 6. NUL/控制字节边界：WAV 头校验与流式补丁的字节级边界
    // ---------------------------------------------------------------------
    @Test
    fun controlByteWavHeaderBoundaryFuzz() {
        val rnd = Random(0x01D00 + 6)

        val shortFailures = mutableListOf<String>()
        for (n in 0..7) {
            val input = ByteArray(n) { i -> if (i % 2 == 0) 0 else 0x7F.toByte() }
            val original = input.copyOf()
            try {
                val patched = VoiceCloudClient.patchStreamedWavHeader(input)
                assertArrayEquals("short input mutated for n=$n", original, patched)
            } catch (t: Throwable) {
                shortFailures += "ByteArray($n)->${t.javaClass.name}"
            }
        }
        assertTrue("patchStreamedWavHeader crashes on short inputs: $shortFailures", shortFailures.isEmpty())

        repeat(400) {
            val size = when (rnd.nextInt(5)) {
                0 -> rnd.nextInt(0, 12)
                1 -> rnd.nextInt(8, 64)
                2 -> rnd.nextInt(44, 160)
                3 -> rnd.nextInt(160, 300)
                else -> rnd.nextInt(0, 300)
            }
            val input = rnd.nextBytes(size)
            val mode = rnd.nextInt(5)
            if (size >= 44 && mode == 0) {
                putAscii(input, 0, "RIFF")
                putAscii(input, 8, "WAVE")
                putIntLE(input, 4, when (rnd.nextInt(4)) {
                    0 -> 0
                    1 -> -1
                    2 -> Int.MIN_VALUE
                    else -> rnd.nextInt()
                })
                val pos = rnd.nextInt(12, size - 7)
                putAscii(input, pos, if (rnd.nextBoolean()) "data" else "fmt ")
                putIntLE(input, pos + 4, when (rnd.nextInt(5)) {
                    0 -> 0
                    1 -> -1
                    2 -> Int.MAX_VALUE
                    3 -> Int.MIN_VALUE
                    else -> rnd.nextInt()
                })
            } else if (size >= 16 && mode == 1) {
                putAscii(input, 0, "RIFF")
                putAscii(input, 8, "WAVE")
                putIntLE(input, 12, 0x00000000)
                putAscii(input, 12, "da\u0000a")
            }

            val original = input.copyOf()
            val expectedHeader = input.size >= 44 &&
                input[0].toInt() == 'R'.code &&
                input[1].toInt() == 'I'.code &&
                input[2].toInt() == 'F'.code &&
                input[3].toInt() == 'F'.code &&
                input[8].toInt() == 'W'.code &&
                input[9].toInt() == 'A'.code &&
                input[10].toInt() == 'V'.code &&
                input[11].toInt() == 'E'.code
            assertEquals("isValidWavHeader mismatch size=$size", expectedHeader, VoiceCloudClient.isValidWavHeader(input))

            val patched = try {
                VoiceCloudClient.patchStreamedWavHeader(input)
            } catch (t: Throwable) {
                fail("patchStreamedWavHeader threw ${t.javaClass.name} size=$size mode=$mode: ${t.message}")
                return
            }
            assertArrayEquals("patchStreamedWavHeader must not mutate input size=$size", original, input)
            assertEquals("patched size changed", input.size, patched.size)
            if (size >= 8) {
                assertEquals("RIFF size must equal bytes.size - 8", size - 8, getIntLE(patched, 4))
            } else {
                assertArrayEquals("bytes < 8 must be returned unchanged", original, patched)
            }
        }

        val crafted = ByteArray(80) { i -> if (i % 3 == 0) 0 else 0x7F.toByte() }
        putAscii(crafted, 0, "RIFF")
        putAscii(crafted, 8, "WAVE")
        putIntLE(crafted, 4, Int.MIN_VALUE)
        putAscii(crafted, 12, "fmt ")
        putIntLE(crafted, 16, 16)
        putAscii(crafted, 36, "data")
        putIntLE(crafted, 40, Int.MAX_VALUE)
        val craftedOriginal = crafted.copyOf()
        assertTrue(VoiceCloudClient.isValidWavHeader(crafted))
        val patchedCrafted = VoiceCloudClient.patchStreamedWavHeader(crafted)
        assertEquals(72, getIntLE(patchedCrafted, 4))
        assertEquals(36, getIntLE(patchedCrafted, 40))
        assertArrayEquals("crafted input mutated", craftedOriginal, crafted)
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------
    private fun assertCleanOutputInvariants(raw: String, out: String, context: String) {
        assertTrue("$context: output exceeds 1500 (${out.length}) rawLen=${raw.length}", out.length <= 1500)
        assertEquals("$context: output must be trimmed", out.trim(), out)
        assertFalse("$context: output still contains newline", out.contains('\n'))
        assertFalse("$context: output still contains CR", out.contains('\r'))
        assertFalse("$context: output still contains TAB", out.contains('\t'))
        assertFalse("$context: ASCII whitespace not collapsed", out.contains("  "))
        if (isWellFormedUtf16(raw)) {
            assertTrue(
                "$context: cleanForTts produced unpaired surrogate from well-formed input " +
                    "(outLen=${out.length} tail=${out.takeLast(8).map { hex4(it.code) }})",
                isWellFormedUtf16(out)
            )
        }
    }

    private inline fun minTimeNs(runs: Int, block: () -> Unit): Long {
        var best = Long.MAX_VALUE
        repeat(runs) {
            val start = System.nanoTime()
            block()
            val elapsed = System.nanoTime() - start
            if (elapsed < best) best = elapsed
        }
        return best
    }

    private fun isWellFormedUtf16(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.code in 0xD800..0xDBFF) {
                if (i + 1 >= s.length || s[i + 1].code !in 0xDC00..0xDFFF) return false
                i += 2
            } else if (c.code in 0xDC00..0xDFFF) {
                return false
            } else {
                i++
            }
        }
        return true
    }

    private fun Random.mutatedString(seeds: List<String>, ops: Int = 2): String {
        var s = seeds[nextInt(seeds.size)]
        repeat(nextInt(0, ops + 1)) {
            s = when (nextInt(7)) {
                0 -> s + MUTATION_TOKENS[nextInt(MUTATION_TOKENS.size)]
                1 -> MUTATION_TOKENS[nextInt(MUTATION_TOKENS.size)] + s
                2 -> if (s.isEmpty()) s else {
                    val idx = nextInt(s.length)
                    s.removeRange(idx, idx + 1)
                }
                3 -> s + safeTake(seeds[nextInt(seeds.size)], 12)
                4 -> if (s.isEmpty()) {
                    MUTATION_TOKENS[nextInt(MUTATION_TOKENS.size)]
                } else {
                    val idx = nextInt(s.length + 1)
                    s.substring(0, idx) + MUTATION_TOKENS[nextInt(MUTATION_TOKENS.size)] + s.substring(idx)
                }
                5 -> if (s.isEmpty()) s else s.substring(Character.charCount(s.codePointAt(0)))
                else -> s + MUTATION_TOKENS[nextInt(MUTATION_TOKENS.size)] +
                    MUTATION_TOKENS[nextInt(MUTATION_TOKENS.size)]
            }
        }
        return s
    }

    private fun safeTake(s: String, max: Int): String {
        if (s.length <= max) return s
        var end = max
        if (end > 0 && s[end - 1].code in 0xD800..0xDBFF && s[end].code in 0xDC00..0xDFFF) end--
        return s.substring(0, end)
    }

    private fun display(s: String): String {
        val prefix = s.take(80)
        val sb = StringBuilder()
        for (c in prefix) {
            when {
                c == '\u0000' -> sb.append("\\0")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c.code < 0x20 || c.code == 0x7f -> sb.append("\\u").append(hex4(c.code))
                else -> sb.append(c)
            }
        }
        if (s.length > 80) sb.append("...(len=").append(s.length).append(')')
        return sb.toString()
    }

    private fun hex4(code: Int): String = code.toString(16).padStart(4, '0')

    private fun putAscii(dst: ByteArray, offset: Int, text: String) {
        for (i in text.indices) dst[offset + i] = text[i].code.toByte()
    }

    private fun putIntLE(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun getIntLE(src: ByteArray, offset: Int): Int =
        (src[offset].toInt() and 0xFF) or
            ((src[offset + 1].toInt() and 0xFF) shl 8) or
            ((src[offset + 2].toInt() and 0xFF) shl 16) or
            ((src[offset + 3].toInt() and 0xFF) shl 24)

    companion object {
        private val MUTATION_TOKENS = listOf(
            "\u0000", "\u0001", "\u001B", "\u001F", "\u007F", "\u0085", "\u009F",
            " ", "\t", "\n", "\r", "/", "\\", "..", "../", "?", "#", "&", "=", "%",
            "+", "@", ":", "[", "]", "<", ">", "*", "_", "`", "~", "(", ")",
            "😀", "中文", "\uD83D\uDE00", "\uD800", "\uDC00",
            "\u200E", "\u200F", "\u202E", "\u2066", "\u2069", "\u061C", "\uFEFF",
            "https://", "http://", "\"", "'", "{", "}", "<memory_story ", "<world_action>", "```"
        )
    }
}
