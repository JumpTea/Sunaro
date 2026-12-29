// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.voice.BargeInDetector
import io.sunaro.app.core.voice.VoiceCapture
import io.sunaro.app.core.voice.VoiceChannel
import io.sunaro.app.core.voice.VoiceCloudClient
import io.sunaro.app.core.voice.VoiceConfig
import io.sunaro.app.core.voice.VoiceEndpoints
import io.sunaro.app.core.voice.VoiceFeedback
import io.sunaro.app.core.voice.VoiceLiveController
import io.sunaro.app.core.voice.VoiceLiveState
import io.sunaro.app.core.voice.VoicePermission
import io.sunaro.app.core.voice.VoicePhase
import io.sunaro.app.core.voice.VoiceTransport
import io.sunaro.app.core.voice.VoiceVendor
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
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

class Fuzz_T39_CoreVoice_2_Test {

    // ---------------------------------------------------------------------
    // 1. VoiceConfig: routing, pause clamping, serialization round-trip
    // ---------------------------------------------------------------------
    @Test
    fun fuzzVoiceConfigRoutingAndPauseInvariants() {
        val rnd = Random(0x39A1)
        val vendors = VoiceVendor.values()
        val weird = listOf(
            "", " ", "\t\n", "\u0000", "../v1", "中文😀", "https://api.openai.com/v1",
            "https://api.example.com/v1", "x".repeat(300)
        )
        val endpoints = weird + listOf(
            VoiceConfig.DEFAULT_DEEPSEEK_ASR,
            VoiceConfig.DEFAULT_DEEPSEEK_TTS,
            VoiceEndpoints.OPENAI_V1
        )

        repeat(320) {
            val cfg = VoiceConfig(
                asrVendor = vendors[rnd.nextInt(vendors.size)],
                asrEndpoint = if (rnd.nextInt(3) == 0) VoiceConfig.DEFAULT_DEEPSEEK_ASR else endpoints[rnd.nextInt(endpoints.size)],
                asrModel = endpoints[rnd.nextInt(endpoints.size)],
                ttsVendor = vendors[rnd.nextInt(vendors.size)],
                ttsEndpoint = if (rnd.nextInt(3) == 0) VoiceConfig.DEFAULT_DEEPSEEK_TTS else endpoints[rnd.nextInt(endpoints.size)],
                ttsVoice = endpoints[rnd.nextInt(endpoints.size)],
                ttsModel = endpoints[rnd.nextInt(endpoints.size)],
                ttsRealtimeModel = endpoints[rnd.nextInt(endpoints.size)],
                fullDuplex = rnd.nextBoolean(),
                smartDuplex = rnd.nextBoolean(),
                vadSilenceMs = when (rnd.nextInt(7)) {
                    0 -> Int.MIN_VALUE
                    1 -> -1
                    2 -> 0
                    3 -> 499
                    4 -> 500
                    5 -> Int.MAX_VALUE
                    else -> rnd.nextInt()
                },
                autoFallbackSystem = rnd.nextBoolean(),
                accountVoice = rnd.nextInt(5) == 0,
                quickReply = rnd.nextBoolean(),
                boundVoiceKeys = rnd.nextInt(5) == 0,
                preferAccount = rnd.nextBoolean()
            )

            val expectedPause = if (cfg.quickReply) 500 else cfg.vadSilenceMs.coerceIn(500, 3000)
            assertEquals("endPauseMs mismatch for vad=${cfg.vadSilenceMs}, quick=${cfg.quickReply}", expectedPause, cfg.endPauseMs)
            assertTrue(cfg.endPauseMs in 500..3000)
            assertEquals(
                VoiceEndpoints.ttsTransport(cfg) == VoiceTransport.OPENAI_REALTIME,
                cfg.usesOfficialOpenAiTts
            )

            val encoded = Json.encodeToString(cfg)
            assertEquals("serialization round-trip failed", cfg, Json.decodeFromString<VoiceConfig>(encoded))

            val named = cfg.accountVoice || cfg.boundVoiceKeys ||
                cfg.asrVendor != VoiceVendor.DEEPSEEK ||
                cfg.ttsVendor != VoiceVendor.DEEPSEEK ||
                cfg.asrEndpoint != VoiceConfig.DEFAULT_DEEPSEEK_ASR ||
                cfg.ttsEndpoint != VoiceConfig.DEFAULT_DEEPSEEK_TTS

            for (accountReady in listOf(false, true)) {
                for (officialOpenAi in listOf(false, true)) {
                    val expected = when {
                        named -> cfg
                        accountReady && cfg.preferAccount -> cfg.copy(accountVoice = true)
                        officialOpenAi -> cfg.copy(
                            asrVendor = VoiceVendor.OPENAI_COMPAT,
                            ttsVendor = VoiceVendor.OPENAI_COMPAT,
                            asrEndpoint = VoiceEndpoints.OPENAI_V1,
                            ttsEndpoint = VoiceEndpoints.OPENAI_V1,
                            asrModel = VoiceEndpoints.DEFAULT_OPENAI_ASR_MODEL,
                            ttsModel = "gpt-4o-mini-tts",
                            ttsRealtimeModel = VoiceEndpoints.DEFAULT_OPENAI_REALTIME_MODEL,
                            ttsVoice = VoiceEndpoints.DEFAULT_OPENAI_VOICE,
                            boundVoiceKeys = true
                        )
                        else -> cfg
                    }
                    val routed = cfg.routed(accountReady, officialOpenAi)
                    assertEquals("routed(accountReady=$accountReady, official=$officialOpenAi)", expected, routed)
                    assertEquals("routed must be idempotent", routed, routed.routed(accountReady, officialOpenAi))
                    if (expected.accountVoice && !named) {
                        assertFalse(routed.boundVoiceKeys)
                        assertEquals(cfg.asrVendor, routed.asrVendor)
                        assertEquals(cfg.ttsVendor, routed.ttsVendor)
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 2. VoiceCredentials / VoiceChannel: URL, origin binding, key validation
    // ---------------------------------------------------------------------
    @Test
    fun fuzzVoiceChannelCredentialsAndOriginBinding() {
        val rnd = Random(0x39A2)
        val vendors = VoiceVendor.values()
        val endpoints = listOf(
            "", " ", "\t", "\n", "\u0000", "../outside", "[bad", "😀",
            "https://api.deepseek.com/v1/tools/asr",
            "https://api.deepseek.com/v1/tools/tts",
            "https://api.openai.com", "https://api.openai.com/",
            "https://api.openai.com/v1", "https://api.openai.com/v1/",
            "https://api.openai.com/v1/audio/speech",
            "https://api.openai.com/v1/audio/transcriptions",
            "https://api.openai.com/v1/realtime",
            "https://api.openai.com/v1/other",
            "  https://api.openai.com/v1/audio/speech/  ",
            "http://api.openai.com/v1",
            java.net.URI("https", "user:pass", "api.example.com", -1, "/v1", null, null).toASCIIString(),
            "https://api.example.com/v1?x=1",
            "https://api.example.com/v1#frag",
            "https://api.example.com/custom/audio/speech",
            "https://api.example.com/custom/audio/transcriptions",
            "https://api.example.com:8443/base",
            "https://",
            "https://api.example.com\\@evil.com/v1",
            "https://例子.测试/v1",
            "https://api.example.com/" + "p".repeat(600)
        )
        val storedSeeds = listOf(
            "", " ", "\n", "\nkey", "key\n", "https://api.example.com/\nabc",
            "https://api.openai.com/\nabc", "https://api.openai.com/\n",
            "https://api.openai.com/\na b", "https://api.openai.com/\nabc\ndef",
            "https://api.openai.com/\n" + "k".repeat(200),
            "https://api.openai.com/\n\u0000", "https://api.openai.com/\n\u00e9",
            "\u0000\nkey", "https://api.openai.com/\r\nkey", "abc", "abc\nabc"
        )
        val keyInputSeeds = listOf(
            "", " ", "\t\n", "abc", " abc ", "a b", "key\n", "\u0000", "\u007f",
            "!~", "x".repeat(200), "中文", "😀", "abc\u0000"
        )

        repeat(400) {
            val cfg = randomConfig(rnd, vendors, endpoints)
            val next = randomConfig(rnd, vendors, endpoints)
            val input = rnd.mutatedString(keyInputSeeds, ops = 2)
            val stored = if (rnd.nextInt(5) == 0) null else rnd.mutatedString(storedSeeds, ops = 2)

            for (channel in listOf(VoiceChannel.LISTEN, VoiceChannel.SPEAK)) {
                val vendor = if (channel == VoiceChannel.LISTEN) cfg.asrVendor else cfg.ttsVendor
                val nextVendor = if (channel == VoiceChannel.LISTEN) next.asrVendor else next.ttsVendor
                val rawEndpoint = if (channel == VoiceChannel.LISTEN) cfg.asrEndpoint else cfg.ttsEndpoint

                val url = try {
                    channel.url(cfg)
                } catch (t: Throwable) {
                    fail("VoiceChannel.url threw ${t.javaClass.name} on ${display(rawEndpoint)}: ${t.message}")
                    return
                }
                val origin = try {
                    channel.origin(cfg)
                } catch (t: Throwable) {
                    fail("VoiceChannel.origin threw ${t.javaClass.name} on ${display(rawEndpoint)}: ${t.message}")
                    return
                }

                when (vendor) {
                    VoiceVendor.SYSTEM_NATIVE -> {
                        assertEquals("", url)
                        assertNull(origin)
                    }
                    VoiceVendor.DEEPSEEK -> {
                        if (rawEndpoint.trim().trimEnd('/').isEmpty()) {
                            val expected = if (channel == VoiceChannel.LISTEN) VoiceConfig.DEFAULT_DEEPSEEK_ASR else VoiceConfig.DEFAULT_DEEPSEEK_TTS
                            assertEquals(expected, url)
                        }
                    }
                    VoiceVendor.OPENAI_COMPAT -> {
                        val baseRaw = rawEndpoint.trim().trimEnd('/')
                        val base = baseRaw.ifBlank { VoiceEndpoints.OPENAI_V1 }
                        if (VoiceEndpoints.isOfficialOpenAiBase(base)) {
                            if (channel == VoiceChannel.LISTEN) {
                                assertTrue("official ASR URL must end with transcriptions: $url", url.endsWith(VoiceEndpoints.OPENAI_ASR_SUFFIX))
                            } else {
                                assertEquals(VoiceEndpoints.OPENAI_ORIGIN + VoiceEndpoints.OPENAI_REALTIME_PATH, url)
                            }
                        } else {
                            val suffix = if (channel == VoiceChannel.LISTEN) "/audio/transcriptions" else "/audio/speech"
                            assertTrue("compat URL must end with $suffix: $url", url.endsWith(suffix))
                        }
                    }
                }

                if (origin != null) {
                    assertTrue("origin must be https: $origin", origin.startsWith("https://"))
                    assertTrue("origin must end with slash: $origin", origin.endsWith("/"))
                    val authority = origin.removePrefix("https://").substringBefore('/')
                    assertFalse("origin kept userinfo: $origin", authority.contains('@'))
                    assertFalse("origin kept query: $origin", origin.contains('?'))
                    assertFalse("origin kept fragment: $origin", origin.contains('#'))
                }

                val validInput = rnd.mutatedString(keyInputSeeds, ops = 2)
                val expectedValid = if (vendor == VoiceVendor.SYSTEM_NATIVE) {
                    validInput.isBlank()
                } else {
                    origin != null && (validInput.isBlank() || isStrictKey(validInput.trim()))
                }
                assertEquals(
                    "valid mismatch vendor=$vendor origin=$origin input=${display(validInput)}",
                    expectedValid,
                    channel.valid(cfg, validInput)
                )

                val expectedDedicated = if (origin == null || stored.isNullOrBlank()) {
                    null
                } else {
                    val bound = if ('\n' in stored) {
                        stored.substringBefore('\n')
                    } else if (!cfg.boundVoiceKeys && vendor != VoiceVendor.SYSTEM_NATIVE) {
                        origin
                    } else {
                        null
                    }
                    val key = stored.substringAfter('\n')
                    if (bound == origin && isStrictKey(key)) key else null
                }
                assertEquals(
                    "dedicated mismatch stored=${display(stored.orEmpty())} origin=$origin bound=${cfg.boundVoiceKeys}",
                    expectedDedicated,
                    channel.dedicated(cfg, stored)
                )

                val nextOrigin = channel.origin(next)
                val validNext = if (nextVendor == VoiceVendor.SYSTEM_NATIVE) {
                    input.isBlank()
                } else {
                    nextOrigin != null && (input.isBlank() || isStrictKey(input.trim()))
                }
                var sawExpectedIae = false
                val replacement = try {
                    channel.replacement(cfg, next, input, stored)
                } catch (e: IllegalArgumentException) {
                    assertTrue(
                        "unexpected IllegalArgumentException input=${display(input)} nextOrigin=$nextOrigin nextVendor=$nextVendor",
                        input.isNotBlank() && !validNext
                    )
                    sawExpectedIae = true
                    null
                }

                if (input.isNotBlank()) {
                    if (!validNext) {
                        assertTrue("invalid key input must be rejected by require()", sawExpectedIae)
                    } else {
                        assertFalse("valid key input threw", sawExpectedIae)
                        assertEquals(
                            "replacement must bind key to exact next origin",
                            nextOrigin!! + "\n" + input.trim(),
                            replacement
                        )
                    }
                } else {
                    assertFalse("blank input must not throw", sawExpectedIae)
                    if (stored.isNullOrBlank() || !isStrictKey(stored)) {
                        assertNull(replacement)
                    } else if (cfg.boundVoiceKeys) {
                        assertNull("bound config must never rebind an old bare key", replacement)
                    } else if (vendor == VoiceVendor.SYSTEM_NATIVE) {
                        if (replacement != null) {
                            val split = replacement.split("\n", limit = 2)
                            assertEquals(2, split.size)
                            assertTrue(split[0].startsWith("https://"))
                            assertTrue(split[0].endsWith("/"))
                            assertEquals(stored, split[1])
                        }
                    } else {
                        if (origin == null) {
                            assertNull(replacement)
                        } else {
                            assertEquals(origin + "\n" + stored, replacement)
                        }
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 3. VoiceEndpoints: official URL classifier, transports, realtime protocol
    // ---------------------------------------------------------------------
    @Test
    fun fuzzOfficialOpenAiTransportAndRealtimeProtocol() {
        val rnd = Random(0x39A3)
        val fixedClassifierCases = listOf(
            "https://api.openai.com/v1" to true,
            "https://api.openai.com/v1/" to true,
            "  https://api.openai.com/v1  " to true,
            "https://api.openai.com/v1/audio/speech" to true,
            "https://api.openai.com/v1/audio/transcriptions/" to true,
            "https://api.openai.com/v1/realtime////" to true,
            "http://api.openai.com/v1" to false,
            "https://api.openai.com/v2" to false,
            "https://api.openai.com/" to false,
            "https://api.openai.com" to false,
            "https://api.openai.com/v1/audio/speech/extra" to false,
            "https://api.openai.com/v1?x=1" to false,
            "https://api.openai.com/v1#frag" to false,
            "https://user@api.openai.com/v1" to false,
            "https://@api.openai.com/v1" to false,
            "https://api.openai.com:444/v1" to false,
            "https://api.openai.com.evil.example/v1" to false,
            "https://api.openai.com/v1\\evil" to false,
            "https://api.openai.com/v1%2Faudio%2Fspeech" to false,
            "https://api.openai.com/v1/audio/spe%65ch" to false,
            "" to false,
            "https://" to false,
            "https://api.openai.com/v1\u0000" to false
        )
        for ((raw, expected) in fixedClassifierCases) {
            assertEquals("isOfficialOpenAiBase(${display(raw)})", expected, VoiceEndpoints.isOfficialOpenAiBase(raw))
            assertEquals("isOfficialOpenAiEndpoint(${display(raw)})", expected, VoiceEndpoints.isOfficialOpenAiEndpoint(raw))
        }

        val classifierSeeds = fixedClassifierCases.map { it.first } + listOf(
            "https://API.OPENAI.COM/v1",
            "https://api.openai.com:443/v1",
            "https://api.openai.com/v1/audio/speech/../speech",
            "https://api.openai.com/v1/../v1"
        )
        val vendors = VoiceVendor.values()
        val endpointSeeds = listOf(
            "", " ", "https://api.openai.com/v1", "https://api.openai.com/v1/",
            "https://api.openai.com/v1/audio/speech", "http://api.openai.com/v1",
            "https://api.example.com/v1", "https://user@api.openai.com/v1",
            "https://api.openai.com/v1?x=1", "https://api.openai.com/v1\\x"
        )
        val modelSeeds = listOf(
            "", " ", "gpt-realtime", "中文😀", "a b&c=d#e?f+g%h", "\u0000\u001f",
            "m".repeat(3000), "https://x.y?model=evil"
        )
        val voiceSeeds = listOf(
            "", " ", "alloy", "中文😀", "voice\u0000name", "v".repeat(400), "\"\\\n\t"
        )
        val textSeeds = listOf(
            "", " ", "你好", "Hello 😀", "<world_action>x</world_action>",
            "[a](https://b.c)", "https://x.y/z", "<mood: happy>",
            "a".repeat(180), "😀".repeat(60)
        )

        repeat(400) {
            val raw = rnd.mutatedString(classifierSeeds, ops = 3)
            val official = try {
                VoiceEndpoints.isOfficialOpenAiBase(raw)
            } catch (t: Throwable) {
                fail("isOfficialOpenAiBase threw ${t.javaClass.name} on ${display(raw)}: ${t.message}")
                return
            }
            val lower = raw.lowercase()
            if (lower.contains('\\') || lower.trim().startsWith("http://") || lower.contains('?') ||
                lower.contains('#') || raw.contains('\u0000')
            ) {
                assertFalse("classifier must reject ${display(raw)}", official)
            }
            if (official) {
                assertTrue("official URL must target api.openai.com: ${display(raw)}", lower.contains("api.openai.com"))
                val authority = raw.substringAfter("://", "").substringBefore('/')
                assertFalse("official URL must not include userinfo: ${display(raw)}", authority.contains('@'))
            }

            val baseRaw = rnd.mutatedString(listOf("", " ", "///", " https://api.openai.com/v1/ ", "https://x.y/a//", "https://api.example.com"), ops = 2)
            val defaultBase = rnd.mutatedString(listOf("https://api.openai.com/v1/", "https://default.example.com/base//", " "), ops = 1)
            val normalized = VoiceEndpoints.normalizeBase(baseRaw, defaultBase)
            val expectedNormalized = baseRaw.trim().trimEnd('/').ifEmpty { defaultBase.trim().trimEnd('/') }
            assertEquals("normalizeBase(${display(baseRaw)}, ${display(defaultBase)})", expectedNormalized, normalized)
            assertFalse("normalizeBase must trim trailing slashes", normalized.endsWith("/"))

            val cfg = VoiceConfig(
                asrVendor = vendors[rnd.nextInt(vendors.size)],
                ttsVendor = vendors[rnd.nextInt(vendors.size)],
                ttsEndpoint = rnd.mutatedString(endpointSeeds, ops = 2),
                ttsRealtimeModel = rnd.mutatedString(modelSeeds, ops = 2),
                ttsVoice = rnd.mutatedString(voiceSeeds, ops = 2)
            )
            val expectedAsrTransport = when (cfg.asrVendor) {
                VoiceVendor.DEEPSEEK -> VoiceTransport.DEEPSEEK_TOOL
                VoiceVendor.OPENAI_COMPAT -> VoiceTransport.OPENAI_COMPAT_HTTP
                VoiceVendor.SYSTEM_NATIVE -> VoiceTransport.SYSTEM_NATIVE
            }
            val expectedTtsTransport = when (cfg.ttsVendor) {
                VoiceVendor.DEEPSEEK -> VoiceTransport.DEEPSEEK_TOOL
                VoiceVendor.SYSTEM_NATIVE -> VoiceTransport.SYSTEM_NATIVE
                VoiceVendor.OPENAI_COMPAT -> {
                    val base = VoiceEndpoints.normalizeBase(cfg.ttsEndpoint, VoiceEndpoints.OPENAI_V1)
                    if (VoiceEndpoints.isOfficialOpenAiBase(base)) VoiceTransport.OPENAI_REALTIME else VoiceTransport.OPENAI_COMPAT_HTTP
                }
            }
            assertEquals(expectedAsrTransport, VoiceEndpoints.asrTransport(cfg))
            assertEquals(expectedTtsTransport, VoiceEndpoints.ttsTransport(cfg))
            assertEquals(expectedTtsTransport == VoiceTransport.OPENAI_REALTIME, cfg.usesOfficialOpenAiTts)

            val realtimeUrl = try {
                VoiceEndpoints.realtimeHttpRequestUrl(cfg)
            } catch (t: Throwable) {
                fail("realtimeHttpRequestUrl threw ${t.javaClass.name} on model=${display(cfg.ttsRealtimeModel)}: ${t.message}")
                return
            }
            assertEquals("https", realtimeUrl.scheme)
            assertEquals("api.openai.com", realtimeUrl.host)
            assertEquals(443, realtimeUrl.port)
            assertEquals("/v1/realtime", realtimeUrl.encodedPath)
            val expectedModel = cfg.ttsRealtimeModel.trim().ifEmpty { VoiceEndpoints.DEFAULT_OPENAI_REALTIME_MODEL }
            assertEquals("model query parameter must round-trip", expectedModel, realtimeUrl.queryParameter("model"))

            val sessionRaw = VoiceEndpoints.realtimeSessionUpdate(cfg)
            val sessionRoot = Json.parseToJsonElement(sessionRaw).jsonObject
            assertEquals("session.update", sessionRoot["type"]!!.jsonPrimitive.content)
            val session = sessionRoot["session"]!!.jsonObject
            assertEquals("realtime", session["type"]!!.jsonPrimitive.content)
            val expectedVoice = cfg.ttsVoice.trim().ifEmpty { VoiceEndpoints.DEFAULT_OPENAI_VOICE }
            val audio = session["audio"]!!.jsonObject["output"]!!.jsonObject
            assertEquals(expectedVoice, audio["voice"]!!.jsonPrimitive.content)
            val format = audio["format"]!!.jsonObject
            assertEquals("audio/pcm", format["type"]!!.jsonPrimitive.content)
            assertEquals(24000, format["rate"]!!.jsonPrimitive.content.toInt())

            val text = rnd.mutatedString(textSeeds, ops = 2)
            val events = VoiceEndpoints.realtimeInputEvents(text)
            val expectedSpoken = VoiceLiveController.cleanForTts(text)
            if (expectedSpoken.isEmpty()) {
                assertTrue("empty cleaned text must not emit realtime events", events.isEmpty())
            } else {
                assertEquals(2, events.size)
                val create = Json.parseToJsonElement(events[0]).jsonObject
                assertEquals("conversation.item.create", create["type"]!!.jsonPrimitive.content)
                val content = create["item"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject
                assertEquals("input_text", content["type"]!!.jsonPrimitive.content)
                assertEquals("realtime input text must match cleanForTts", expectedSpoken, content["text"]!!.jsonPrimitive.content)
                val response = Json.parseToJsonElement(events[1]).jsonObject
                assertEquals("response.create", response["type"]!!.jsonPrimitive.content)
            }
        }
    }

    // ---------------------------------------------------------------------
    // 4. VoiceLiveController.cleanForTts: Markdown/tag stripping invariants
    // ---------------------------------------------------------------------
    @Test
    fun fuzzCleanForTtsInvariants() {
        val rnd = Random(0x39A4)
        assertEquals("", VoiceLiveController.cleanForTts("<world_action>secret</world_action>"))
        assertEquals("", VoiceLiveController.cleanForTts("<mood: happy>"))
        assertEquals("OpenAI", VoiceLiveController.cleanForTts("[OpenAI](https://openai.com)"))
        assertEquals("看 这里", VoiceLiveController.cleanForTts("看 https://example.com/x 这里"))
        assertEquals("a d", VoiceLiveController.cleanForTts("a ```x y``` d"))
        assertEquals("hi x", VoiceLiveController.cleanForTts("**hi** [x]"))
        assertEquals("", VoiceLiveController.cleanForTts("https://example.com/a?b=c"))

        val seeds = listOf(
            "", " ", "\t\n\r", "\u0000\u0001\u001f\u007f", "普通中文语音", "Hello, world!",
            "😀🚀👨‍👩‍👧‍👦", "\u200F\u202Eabc\u202C", "\uD800", "\uDC00",
            "*bold* _em_ `code` #tag ~tilde~ >quote [link]",
            "[OpenAI](https://openai.com/path)", "[bad](not a url)", "[x](y",
            "https://example.com/a?b=c#d", "看 https://example.com/x 这里",
            "```fun main() = runBlocking { println(1) }```", "```unclosed code",
            "<world_action>{\"x\":1}</world_action>", "<WORLD_ACTION>a</WORLD_ACTION>",
            "<world_action>unclosed", "<mood: happy>", "<mood:123>", "<mood: sad >",
            "<note_draft>draft</note_draft>", "<gallery_filter>img</gallery_filter>",
            "<memory_story title=\"a\">story</memory_story>", "<memory_story>story</memory_story>",
            "a".repeat(1499) + "😀tail", "a".repeat(1499), "a".repeat(1500), "x".repeat(4000),
            "\u00A0\u3000\u2028\u2029", "<world_action>".repeat(40), "[".repeat(100)
        )

        var firstRandomSurrogateFailure: String? = null
        repeat(420) {
            val raw = rnd.mutatedString(seeds, ops = 2)
            val out = try {
                VoiceLiveController.cleanForTts(raw)
            } catch (t: Throwable) {
                fail("cleanForTts threw ${t.javaClass.name} on ${display(raw)}: ${t.message}")
                return
            }
            assertTrue("output exceeds 1500: len=${out.length} rawLen=${raw.length}", out.length <= 1500)
            assertEquals("output must be trimmed", out.trim(), out)
            assertFalse("output still contains newline: ${display(out)}", out.contains('\n'))
            assertFalse("output still contains CR: ${display(out)}", out.contains('\r'))
            assertFalse("output still contains TAB: ${display(out)}", out.contains('\t'))
            assertFalse("ASCII whitespace not collapsed: ${display(out)}", out.contains("  "))
            if (isWellFormedUtf16(raw) && !isWellFormedUtf16(out) && firstRandomSurrogateFailure == null) {
                firstRandomSurrogateFailure =
                    "rawLen=${raw.length} outLen=${out.length} outTail=${out.takeLast(8).map { hex4(it.code) }}"
            }
        }

        // Deterministic UTF-16 boundary: 1499 'a' + 2-code-unit emoji => take(1500) cuts the pair.
        val boundaryRaw = "a".repeat(1499) + "\uD83D\uDE00tail"
        val boundaryOut = VoiceLiveController.cleanForTts(boundaryRaw)
        val boundaryWellFormed = isWellFormedUtf16(boundaryOut)
        val boundaryInfo =
            "outLen=${boundaryOut.length} lastCode=${boundaryOut.lastOrNull()?.let { hex4(it.code) }}"
        assertTrue(
            "cleanForTts produced unpaired surrogate from well-formed input. random=$firstRandomSurrogateFailure boundary=$boundaryInfo",
            firstRandomSurrogateFailure == null && boundaryWellFormed
        )
    }

    // ---------------------------------------------------------------------
    // 5. VoiceCloudClient WAV header validation & streaming header patch
    // ---------------------------------------------------------------------
    @Test
    fun fuzzWavHeaderPatchInvariants() {
        val rnd = Random(0x39A5)

        repeat(500) {
            val size = rnd.nextInt(8, 260)
            val input = rnd.nextBytes(size)
            val mode = rnd.nextInt(4)
            if (size >= 44 && mode == 0) {
                putAscii(input, 0, "RIFF")
                putAscii(input, 8, "WAVE")
                putIntLE(input, 4, if (rnd.nextBoolean()) 0 else rnd.nextInt())
                val pos = rnd.nextInt(12, size - 7)
                putAscii(input, pos, "data")
                putIntLE(input, pos + 4, rnd.nextInt())
            } else if (size >= 20 && mode == 1) {
                putAscii(input, 0, "RIFF")
                putAscii(input, 8, "WAVE")
                putIntLE(input, 4, rnd.nextInt())
                val pos = rnd.nextInt(12, size - 7)
                when (rnd.nextInt(3)) {
                    0 -> {
                        putAscii(input, pos, "fmt ")
                        putIntLE(input, pos + 4, 16)
                    }
                    1 -> {
                        putAscii(input, pos, "data")
                        putIntLE(input, pos + 4, rnd.nextInt())
                    }
                    else -> {
                        putAscii(input, pos, "junk")
                        putIntLE(input, pos + 4, rnd.nextInt(0, 40))
                    }
                }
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
            assertArrayEquals("patchStreamedWavHeader must not mutate input", original, input)
            assertEquals("patched size must be preserved", input.size, patched.size)
            assertEquals("RIFF size must equal bytes.size - 8", input.size - 8, getIntLE(patched, 4))
        }

        // Crafted chunk layout: fmt(16) then data, with bogus sizes that must be repaired.
        val crafted = ByteArray(64)
        putAscii(crafted, 0, "RIFF")
        putAscii(crafted, 8, "WAVE")
        putIntLE(crafted, 4, 0)
        putAscii(crafted, 12, "fmt ")
        putIntLE(crafted, 16, 16)
        putAscii(crafted, 36, "data")
        putIntLE(crafted, 40, Int.MAX_VALUE)
        for (i in 44 until crafted.size) crafted[i] = i.toByte()
        assertTrue(VoiceCloudClient.isValidWavHeader(crafted))
        val patchedCrafted = VoiceCloudClient.patchStreamedWavHeader(crafted)
        assertEquals(56, getIntLE(patchedCrafted, 4))
        assertEquals(20, getIntLE(patchedCrafted, 40))

        // Negative chunk size must stop chunk walking without corrupting later bytes.
        val negativeChunk = ByteArray(64)
        putAscii(negativeChunk, 0, "RIFF")
        putAscii(negativeChunk, 8, "WAVE")
        putIntLE(negativeChunk, 4, 0)
        putAscii(negativeChunk, 12, "fmt ")
        putIntLE(negativeChunk, 16, -5)
        putAscii(negativeChunk, 20, "data")
        putIntLE(negativeChunk, 24, 99)
        val patchedNegative = VoiceCloudClient.patchStreamedWavHeader(negativeChunk)
        assertEquals(56, getIntLE(patchedNegative, 4))
        assertEquals(99, getIntLE(patchedNegative, 24))

        val firstEight = ByteArray(8)
        assertArrayEquals(firstEight, VoiceCloudClient.patchStreamedWavHeader(firstEight))

        // Expose short-input crash after all invariant fuzzing has completed.
        val shortFailures = mutableListOf<String>()
        for (n in 0..7) {
            val thrown = try {
                VoiceCloudClient.patchStreamedWavHeader(ByteArray(n))
                null
            } catch (t: Throwable) {
                t
            }
            if (thrown != null) {
                shortFailures += "ByteArray($n)->${thrown.javaClass.simpleName}"
            }
        }
        assertTrue("patchStreamedWavHeader crashes on short inputs: $shortFailures", shortFailures.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 6. VoicePermission: state machine transitions under random call order
    // ---------------------------------------------------------------------
    @Test
    fun fuzzVoicePermissionStateMachine() {
        val rnd = Random(0x39A6)

        repeat(420) {
            val openOnEntry = rnd.nextBoolean()
            val perm = VoicePermission(openOnEntry)
            val oracle = PermissionOracle(openOnEntry)

            repeat(rnd.nextInt(1, 30)) {
                val allowed = rnd.nextBoolean()
                when (rnd.nextInt(6)) {
                    0 -> assertEquals("resume($allowed)", oracle.resume(allowed), perm.resume(allowed))
                    1, 2 -> assertEquals("request($allowed)", oracle.request(allowed), perm.request(allowed))
                    3, 4 -> assertEquals("result($allowed)", oracle.result(allowed), perm.result(allowed))
                    else -> {
                        if (rnd.nextBoolean()) {
                            perm.pause()
                            oracle.pause()
                        } else {
                            perm.stop()
                            oracle.stop()
                        }
                    }
                }
                assertEquals("foreground divergence", oracle.foreground, perm.foreground)
                assertEquals("awaitingResult divergence", oracle.awaitingResult, perm.awaitingResult)
            }
        }

        // Deterministic transition sequences (not relying on oracle alignment above).
        val fresh = VoicePermission(openOnEntry = true)
        assertEquals(VoicePermission.Action.NONE, fresh.request(false))
        assertEquals(VoicePermission.Action.REQUEST, fresh.resume(false))
        assertTrue(fresh.awaitingResult)
        assertEquals(VoicePermission.Action.NONE, fresh.resume(true))
        assertTrue(fresh.awaitingResult)
        assertEquals(VoicePermission.Action.OPEN, fresh.result(true))
        assertFalse(fresh.awaitingResult)

        val pausedDialog = VoicePermission(openOnEntry = true)
        assertEquals(VoicePermission.Action.REQUEST, pausedDialog.resume(false))
        pausedDialog.pause()
        assertEquals(VoicePermission.Action.NONE, pausedDialog.result(true))
        assertFalse("allowed result while backgrounded moves to RESUME, not awaiting RESULT", pausedDialog.awaitingResult)
        assertEquals(VoicePermission.Action.OPEN, pausedDialog.resume(true))

        val stopped = VoicePermission(openOnEntry = true)
        stopped.resume(false)
        stopped.stop()
        assertFalse(stopped.foreground)
        assertFalse(stopped.awaitingResult)
        assertEquals(VoicePermission.Action.NONE, stopped.result(true))
        assertEquals(VoicePermission.Action.NONE, stopped.request(true))
        assertEquals(VoicePermission.Action.NONE, stopped.resume(true))
    }

    // ---------------------------------------------------------------------
    // 7. VoiceCapture cancellation/replacement & VoiceFeedback gating
    // ---------------------------------------------------------------------
    @Test
    fun fuzzVoiceCaptureAndFeedback() = runTest {
        val rnd = Random(0x39A7)
        val texts = listOf("", " ", "hello", "中文😀", "\u0000", "x".repeat(500), "\u202Eabc")

        repeat(250) {
            val capture = VoiceCapture()
            val raw = rnd.mutatedString(texts, ops = 2)
            val allowFirst = rnd.nextBoolean()
            val allowSecond = rnd.nextBoolean()
            var allowedCalls = 0
            var captureCalls = 0
            val result = capture.listen(
                allowed = { if (allowedCalls++ == 0) allowFirst else allowSecond }
            ) {
                captureCalls++
                raw
            }
            if (!allowFirst) {
                assertNull("disallowed listen must return null", result)
                assertEquals("capture must not run when initially disallowed", 0, captureCalls)
            } else {
                assertEquals(1, captureCalls)
                if (allowSecond) assertEquals(raw, result) else assertNull("final permission revoke must drop text", result)
            }

            var secondGateCalls = 0
            val revoked = capture.listen(allowed = { secondGateCalls++ == 0 }) { raw }
            assertNull("permission revoked before return must yield null", revoked)
            assertEquals("capture would run once then text dropped", raw, capture.listen(allowed = { true }) { raw })
        }

        val capture = VoiceCapture()
        val gate = CompletableDeferred<String?>()
        val started = CompletableDeferred<Unit>()
        val cancelJob = launch {
            val value = capture.listen({ true }) {
                started.complete(Unit)
                gate.await()
            }
            assertNull("cancel must resolve in-flight listen to null", value)
        }
        started.await()
        capture.cancel()
        cancelJob.join()
        gate.complete("late")

        val gate1 = CompletableDeferred<String?>()
        val started1 = CompletableDeferred<Unit>()
        val first = async {
            capture.listen({ true }) {
                started1.complete(Unit)
                gate1.await()
            }
        }
        started1.await()
        val second = capture.listen({ true }) { "second" }
        assertEquals("new listen must supersede old capture", "second", second)
        assertNull("superseded listen must return null", first.await())
        gate1.complete("late1")

        val phases = VoicePhase.values()
        repeat(250) {
            val state = VoiceLiveState(
                phase = phases[rnd.nextInt(phases.size)],
                micEnergy = rnd.nextFloat() * 2f - 0.5f,
                userTranscript = rnd.mutatedString(texts, ops = 1),
                assistantTranscript = rnd.mutatedString(texts, ops = 1),
                statusHint = rnd.mutatedString(texts, ops = 1),
                muted = rnd.nextBoolean(),
                paused = rnd.nextBoolean(),
                fullDuplex = rnd.nextBoolean()
            )
            val next = VoiceLiveState(
                phase = phases[rnd.nextInt(phases.size)],
                micEnergy = rnd.nextFloat(),
                userTranscript = "next",
                assistantTranscript = "next",
                statusHint = "next",
                muted = !state.muted,
                paused = !state.paused,
                fullDuplex = !state.fullDuplex
            )
            val mic = rnd.nextBoolean()
            val flow = MutableStateFlow(state)
            VoiceFeedback(flow, Job(), microphone = mic).update { next }
            val expected = if (state.paused || (mic && state.muted)) state else next
            assertEquals("VoiceFeedback gating mismatch state=$state mic=$mic", expected, flow.value)

            val before = flow.value
            VoiceFeedback(flow, Job().apply { cancel() }, microphone = mic).update { next }
            assertEquals("cancelled job must not mutate feedback state", before, flow.value)
        }
    }

    // ---------------------------------------------------------------------
    // 8. BargeInDetector: sample accumulation math and reset behavior
    // ---------------------------------------------------------------------
    @Test
    fun fuzzBargeInDetectorMath() {
        val rnd = Random(0x39A8)
        val threshold = 16_000 * 180 / 1000
        repeat(300) {
            val detector = BargeInDetector()
            var accumulated = 0L
            var dip = 0L
            repeat(rnd.nextInt(1, 25)) {
                val samples = rnd.nextInt(-10, 4096)
                // Probe guaranteed speech/quiet bands independently of EMA implementation.
                val rms = when (rnd.nextInt(6)) {
                    0 -> rnd.nextFloat() * 750f
                    1 -> 1900f
                    2 -> Float.NaN
                    3 -> Float.POSITIVE_INFINITY
                    4 -> 0f
                    else -> 2000f + rnd.nextFloat() * 3000f
                }
                val detected = detector.accept(rms, samples)
                if (!rms.isFinite() || samples <= 0) {
                    assertFalse(detected)
                } else {
                    if (rms >= 1900f) {
                        accumulated += samples
                        dip = 0
                    } else {
                        dip += samples
                        if (dip > 1280) accumulated = 0
                    }
                    assertEquals("rms=$rms samples=$samples", accumulated >= threshold, detected)
                }
            }
            assertFalse(detector.accept(0f, 100_000))
            assertFalse("quiet input must reset loud sample count", detector.accept(2000f, threshold - 1))
        }

        val failures = mutableListOf<String>()
        val overflow = BargeInDetector()
        if (!overflow.accept(2000f, Int.MAX_VALUE)) failures += "Int.MAX_VALUE did not reach threshold"
        if (!overflow.accept(2000f, 1)) failures += "Int overflow flipped achieved latch back to false"
        val negative = BargeInDetector()
        negative.accept(2000f, -3840)
        if (!negative.accept(2000f, 3840)) failures += "negative samples corrupted accumulator (3840 loud samples after -3840 returned false)"
        assertTrue("BargeInDetector math robustness defects: $failures", failures.isEmpty())
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------
    private class PermissionOracle(openOnEntry: Boolean) {
        private enum class Pending { INITIAL, RESULT, RESUME, NONE }

        private var pending = if (openOnEntry) Pending.INITIAL else Pending.NONE
        var foreground = false
            private set
        val awaitingResult get() = pending == Pending.RESULT

        fun resume(allowed: Boolean): VoicePermission.Action {
            foreground = true
            return when (pending) {
                Pending.INITIAL -> request(allowed)
                Pending.RESUME -> {
                    pending = Pending.NONE
                    if (allowed) VoicePermission.Action.OPEN else VoicePermission.Action.NONE
                }
                else -> VoicePermission.Action.NONE
            }
        }

        fun request(allowed: Boolean): VoicePermission.Action {
            if (!foreground || awaitingResult) return VoicePermission.Action.NONE
            pending = if (allowed) Pending.NONE else Pending.RESULT
            return if (allowed) VoicePermission.Action.OPEN else VoicePermission.Action.REQUEST
        }

        fun result(allowed: Boolean): VoicePermission.Action {
            if (!awaitingResult) return VoicePermission.Action.NONE
            pending = if (allowed && !foreground) Pending.RESUME else Pending.NONE
            return if (allowed && foreground) VoicePermission.Action.OPEN else VoicePermission.Action.NONE
        }

        fun pause() {
            foreground = false
        }

        fun stop() {
            pause()
            pending = Pending.NONE
        }
    }

    private fun randomConfig(rnd: Random, vendors: Array<VoiceVendor>, endpoints: List<String>): VoiceConfig =
        VoiceConfig(
            asrVendor = vendors[rnd.nextInt(vendors.size)],
            asrEndpoint = endpoints[rnd.nextInt(endpoints.size)],
            asrModel = endpoints[rnd.nextInt(endpoints.size)],
            ttsVendor = vendors[rnd.nextInt(vendors.size)],
            ttsEndpoint = endpoints[rnd.nextInt(endpoints.size)],
            ttsVoice = endpoints[rnd.nextInt(endpoints.size)],
            ttsModel = endpoints[rnd.nextInt(endpoints.size)],
            ttsRealtimeModel = endpoints[rnd.nextInt(endpoints.size)],
            fullDuplex = rnd.nextBoolean(),
            smartDuplex = rnd.nextBoolean(),
            vadSilenceMs = when (rnd.nextInt(4)) {
                0 -> Int.MIN_VALUE
                1 -> Int.MAX_VALUE
                2 -> 0
                else -> rnd.nextInt()
            },
            autoFallbackSystem = rnd.nextBoolean(),
            accountVoice = rnd.nextInt(4) == 0,
            quickReply = rnd.nextBoolean(),
            boundVoiceKeys = rnd.nextBoolean(),
            preferAccount = rnd.nextBoolean()
        )

    private fun isStrictKey(value: String): Boolean =
        value.isNotEmpty() && value.all { it.code in 33..126 }

    private fun isWellFormedUtf16(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogateChar()) {
                if (i + 1 >= s.length || !s[i + 1].isLowSurrogateChar()) return false
                i += 2
            } else if (c.isLowSurrogateChar()) {
                return false
            } else {
                i++
            }
        }
        return true
    }

    private fun Char.isHighSurrogateChar(): Boolean = code in 0xD800..0xDBFF
    private fun Char.isLowSurrogateChar(): Boolean = code in 0xDC00..0xDFFF

    private fun safeTake(s: String, max: Int): String {
        if (s.length <= max) return s
        var end = max
        if (end > 0 && s[end - 1].isHighSurrogateChar() && s[end].isLowSurrogateChar()) end--
        return s.substring(0, end)
    }

    private fun removeOneCodePoint(s: String, rnd: Random): String {
        if (s.isEmpty()) return s
        val raw = rnd.nextInt(s.length)
        var start = raw
        if (start > 0 && s[start].isLowSurrogateChar() && s[start - 1].isHighSurrogateChar()) start--
        val cp = s.codePointAt(start)
        val len = Character.charCount(cp)
        return s.removeRange(start, minOf(s.length, start + len))
    }

    private fun removePrefixCodePoint(s: String): String {
        if (s.isEmpty()) return s
        val cp = s.codePointAt(0)
        return s.substring(Character.charCount(cp))
    }

    private fun insertTokenAtCodePointBoundary(s: String, token: String, rnd: Random): String {
        if (s.isEmpty()) return token
        var idx = rnd.nextInt(s.length + 1)
        if (idx == s.length) return s + token
        if (idx > 0 && s[idx].isLowSurrogateChar() && s[idx - 1].isHighSurrogateChar()) idx--
        return s.substring(0, idx) + token + s.substring(idx)
    }

    private fun Random.mutatedString(seeds: List<String>, ops: Int = 3): String {
        var s = seeds[nextInt(seeds.size)]
        repeat(nextInt(0, ops + 1)) {
            s = when (nextInt(6)) {
                0 -> s + MUTATION_TOKENS[nextInt(MUTATION_TOKENS.size)]
                1 -> MUTATION_TOKENS[nextInt(MUTATION_TOKENS.size)] + s
                2 -> removeOneCodePoint(s, this)
                3 -> s + safeTake(seeds[nextInt(seeds.size)], 12)
                4 -> insertTokenAtCodePointBoundary(s, MUTATION_TOKENS[nextInt(MUTATION_TOKENS.size)], this)
                else -> removePrefixCodePoint(s)
            }
        }
        return s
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
            "\u0000", "\u0001", "\u001f", "\u007f", " ", "\t", "\n", "\r", "/", "\\", "..", "../",
            "?", "#", "&", "=", "%", "+", "@", ":", "[", "]", "<", ">", "*", "_", "`", "~",
            "😀", "中文", "\u200f", "\u202e", "https://", "http://", "\"", "'", "{", "}"
        )
    }
}
