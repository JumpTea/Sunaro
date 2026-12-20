// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.voice.RealtimeAudioCollector
import io.sunaro.app.core.voice.RealtimeTts
import io.sunaro.app.core.voice.VoiceChannel
import io.sunaro.app.core.voice.VoiceConfig
import io.sunaro.app.core.voice.VoiceEndpoints
import io.sunaro.app.core.voice.VoiceTransport
import io.sunaro.app.core.voice.VoiceVendor
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceRealtimeTransportTest {
    private fun official(
        endpoint: String = VoiceEndpoints.OPENAI_V1,
        voice: String = VoiceEndpoints.DEFAULT_OPENAI_VOICE,
        realtimeModel: String = VoiceEndpoints.DEFAULT_OPENAI_REALTIME_MODEL
    ) = VoiceConfig(
        asrVendor = VoiceVendor.OPENAI_COMPAT,
        asrEndpoint = endpoint,
        asrModel = VoiceEndpoints.DEFAULT_OPENAI_ASR_MODEL,
        ttsVendor = VoiceVendor.OPENAI_COMPAT,
        ttsEndpoint = endpoint,
        ttsVoice = voice,
        ttsRealtimeModel = realtimeModel,
        boundVoiceKeys = true
    )

    private fun thirdParty(endpoint: String = "https://voice.example.invalid/v1") = VoiceConfig(
        asrVendor = VoiceVendor.OPENAI_COMPAT,
        asrEndpoint = endpoint,
        ttsVendor = VoiceVendor.OPENAI_COMPAT,
        ttsEndpoint = endpoint,
        boundVoiceKeys = true
    )

    @Test fun officialOpenAiBaseAcceptsOnlyExactHttpsOfficialPaths() {
        val valid = listOf(
            "https://api.openai.com/v1",
            "https://api.openai.com/v1/",
            " https://api.openai.com/v1 ",
            "https://api.openai.com:443/v1",
            "https://API.OPENAI.COM/v1/audio/speech",
            "https://api.openai.com/v1/audio/transcriptions",
            "https://api.openai.com/v1/realtime"
        )
        for (raw in valid) {
            assertTrue("expected official: $raw", VoiceEndpoints.isOfficialOpenAiBase(raw))
            assertTrue("expected official endpoint: $raw", VoiceEndpoints.isOfficialOpenAiEndpoint(raw))
        }
        val rejected = listOf(
            "",
            "api.openai.com/v1",
            "http://api.openai.com/v1",
            "http://api.openai.com/v1/audio/speech",
            "https://api.openai.com.evil/v1",
            "https://evil.example/api.openai.com/v1",
            "https://api.openai.com/proxy",
            "https://api.openai.com/v1/proxy",
            "https://api.openai.com/v1/audio/speech/extra",
            "https://api.openai.com/v2",
            "https://api.openai.com/v1/audio/speech?x=1",
            "https://api.openai.com/v1#fragment",
            "https://user@api.openai.com/v1",
            "https://" + "user" + ":" + "pass@api.openai.com/v1",
            "https://@api.openai.com/v1",
            "https://api.openai.com:8443/v1",
            "ftp://api.openai.com/v1",
            "https://api.openai.com/v1\\..\\proxy"
        )
        for (raw in rejected) {
            assertFalse("expected rejected: $raw", VoiceEndpoints.isOfficialOpenAiBase(raw))
            assertFalse("expected rejected endpoint: $raw", VoiceEndpoints.isOfficialOpenAiEndpoint(raw))
        }
    }

    @Test fun transportDispatchSeparatesOfficialRealtimeThirdPartyHttpAndLocal() {
        val officialConfig = official()
        assertEquals(VoiceTransport.OPENAI_REALTIME, VoiceEndpoints.ttsTransport(officialConfig))
        assertEquals(VoiceTransport.OPENAI_COMPAT_HTTP, VoiceEndpoints.asrTransport(officialConfig))
        assertTrue(officialConfig.usesOfficialOpenAiTts)

        val compat = thirdParty()
        assertEquals(VoiceTransport.OPENAI_COMPAT_HTTP, VoiceEndpoints.ttsTransport(compat))
        assertEquals(VoiceTransport.OPENAI_COMPAT_HTTP, VoiceEndpoints.asrTransport(compat))
        assertFalse(compat.usesOfficialOpenAiTts)

        // A blank OpenAI-compatible endpoint defaults to the official OpenAI base.
        val blankCompat = VoiceConfig(ttsVendor = VoiceVendor.OPENAI_COMPAT, ttsEndpoint = " ")
        assertEquals(VoiceTransport.OPENAI_REALTIME, VoiceEndpoints.ttsTransport(blankCompat))
        assertTrue(blankCompat.usesOfficialOpenAiTts)

        for (endpoint in listOf(
            "http://api.openai.com/v1",
            "https://api.openai.com.evil/v1",
            "https://api.openai.com/proxy",
            "https://id@api.openai.com/v1",
            "https://api.openai.com/v1?x=1",
            "https://api.openai.com/v1#frag"
        )) {
            val malicious = official(endpoint = endpoint)
            assertEquals("endpoint: $endpoint", VoiceTransport.OPENAI_COMPAT_HTTP,
                VoiceEndpoints.ttsTransport(malicious))
            assertFalse(malicious.usesOfficialOpenAiTts)
        }

        val deepSeek = VoiceConfig()
        assertEquals(VoiceTransport.DEEPSEEK_TOOL, VoiceEndpoints.ttsTransport(deepSeek))
        assertEquals(VoiceTransport.DEEPSEEK_TOOL, VoiceEndpoints.asrTransport(deepSeek))
        assertFalse(deepSeek.usesOfficialOpenAiTts)

        val system = VoiceConfig(asrVendor = VoiceVendor.SYSTEM_NATIVE, ttsVendor = VoiceVendor.SYSTEM_NATIVE)
        assertEquals(VoiceTransport.SYSTEM_NATIVE, VoiceEndpoints.ttsTransport(system))
        assertEquals(VoiceTransport.SYSTEM_NATIVE, VoiceEndpoints.asrTransport(system))
        assertFalse(system.usesOfficialOpenAiTts)
    }

    @Test fun normalizeBaseTrimsAndFallsBack() {
        assertEquals("https://api.openai.com/v1",
            VoiceEndpoints.normalizeBase(" https://api.openai.com/v1/ ", VoiceEndpoints.OPENAI_V1))
        assertEquals(VoiceEndpoints.OPENAI_V1, VoiceEndpoints.normalizeBase("  ", VoiceEndpoints.OPENAI_V1))
        assertEquals("https://voice.example.invalid/v1",
            VoiceEndpoints.normalizeBase("https://voice.example.invalid/v1//", "ignored"))
    }

    @Test fun configSerializationStaysBackwardCompatibleAndAddsRealtimeModel() {
        val old = Json.decodeFromString<VoiceConfig>("""{"vadSilenceMs":950}""")
        assertEquals(VoiceEndpoints.DEFAULT_OPENAI_REALTIME_MODEL, old.ttsRealtimeModel)
        assertEquals(950, old.endPauseMs)

        val encoded = CoreJson.encodeToString(VoiceConfig.serializer(), VoiceConfig())
        assertTrue(encoded.contains("ttsRealtimeModel"))
        val decoded = CoreJson.decodeFromString(VoiceConfig.serializer(), encoded)
        assertEquals(VoiceConfig(), decoded)
        assertEquals("gpt-realtime", decoded.ttsRealtimeModel)
    }

    @Test fun routedOfficialBranchSelectsOfficialRealtimeDefaults() {
        val auto = VoiceConfig()
        val officialRouted = auto.routed(accountReady = false, officialOpenAi = true)
        assertEquals(VoiceVendor.OPENAI_COMPAT, officialRouted.asrVendor)
        assertEquals(VoiceVendor.OPENAI_COMPAT, officialRouted.ttsVendor)
        assertEquals(VoiceEndpoints.OPENAI_V1, officialRouted.asrEndpoint)
        assertEquals(VoiceEndpoints.OPENAI_V1, officialRouted.ttsEndpoint)
        assertEquals(VoiceEndpoints.DEFAULT_OPENAI_ASR_MODEL, officialRouted.asrModel)
        assertEquals(VoiceEndpoints.DEFAULT_OPENAI_REALTIME_MODEL, officialRouted.ttsRealtimeModel)
        assertEquals(VoiceEndpoints.DEFAULT_OPENAI_VOICE, officialRouted.ttsVoice)
        assertTrue(officialRouted.boundVoiceKeys)
        assertEquals(VoiceTransport.OPENAI_REALTIME, VoiceEndpoints.ttsTransport(officialRouted))
        assertTrue(officialRouted.usesOfficialOpenAiTts)

        assertTrue(auto.routed(accountReady = true).accountVoice)
        val local = auto.copy(asrVendor = VoiceVendor.SYSTEM_NATIVE)
        assertSame(local, local.routed(true, true))
        val custom = auto.copy(ttsEndpoint = "https://speech.example.org", boundVoiceKeys = true)
        assertSame(custom, custom.routed(true, true))
    }

    @Test fun voiceChannelOfficialUsesRealtimeSpeakUrlAndPreservesOriginKeyBinding() {
        val cfg = official()
        assertEquals("https://api.openai.com/v1/audio/transcriptions", VoiceChannel.LISTEN.url(cfg))
        assertEquals("https://api.openai.com/v1/realtime", VoiceChannel.SPEAK.url(cfg))
        assertEquals("https://api.openai.com/", VoiceChannel.LISTEN.origin(cfg))
        assertEquals("https://api.openai.com/", VoiceChannel.SPEAK.origin(cfg))

        // Old full /audio/speech official URLs are still recognized and never sent to /audio/speech again.
        val oldSpeak = official(endpoint = "https://api.openai.com/v1/audio/speech")
        assertEquals("https://api.openai.com/v1/realtime", VoiceChannel.SPEAK.url(oldSpeak))
        assertEquals("https://api.openai.com/", VoiceChannel.SPEAK.origin(oldSpeak))
        assertEquals("https://api.openai.com/v1/audio/transcriptions", VoiceChannel.LISTEN.url(oldSpeak))

        val sampleOfficialKey = "fixture-official-key"
        val bound = requireNotNull(VoiceChannel.SPEAK.replacement(cfg, cfg, sampleOfficialKey, null))
        assertEquals(sampleOfficialKey, VoiceChannel.SPEAK.dedicated(cfg, bound))
        assertEquals(sampleOfficialKey, VoiceChannel.SPEAK.dedicated(
            cfg.copy(ttsEndpoint = "https://api.openai.com/v1/", ttsRealtimeModel = "gpt-realtime-2"), bound))

        val migrated = requireNotNull(VoiceChannel.SPEAK.replacement(oldSpeak.copy(boundVoiceKeys = false), cfg, "", "legacy-key"))
        assertEquals("legacy-key", VoiceChannel.SPEAK.dedicated(cfg, migrated))
    }

    @Test fun voiceChannelThirdPartyKeepsCompatibilityHttpEndpoints() {
        val cfg = thirdParty()
        assertEquals("https://voice.example.invalid/v1/audio/transcriptions", VoiceChannel.LISTEN.url(cfg))
        assertEquals("https://voice.example.invalid/v1/audio/speech", VoiceChannel.SPEAK.url(cfg))
        assertEquals("https://voice.example.invalid/", VoiceChannel.SPEAK.origin(cfg))
        assertEquals("https://voice.example.invalid/v1/audio/speech",
            VoiceChannel.SPEAK.url(thirdParty("https://voice.example.invalid/v1/audio/speech")))

        val http = thirdParty("http://voice.example.invalid/v1")
        assertNull(VoiceChannel.SPEAK.origin(http))
        assertFalse(VoiceChannel.SPEAK.valid(http, "fixture"))
        val userinfo = thirdParty("https://id@voice.example.invalid/v1")
        assertNull(VoiceChannel.SPEAK.origin(userinfo))
    }

    @Test fun realtimeRequestUrlAndSessionUpdateMatchContract() {
        val tts = RealtimeTts()
        val cfg = official()
        val url = tts.requestUrl(cfg)
        assertEquals("https", url.scheme)
        assertEquals("api.openai.com", url.host)
        assertEquals(443, url.port)
        assertEquals("/v1/realtime", url.encodedPath)
        assertEquals("gpt-realtime", url.queryParameter("model"))
        assertEquals("https://api.openai.com/v1/realtime?model=gpt-realtime", url.toString())
        assertFalse(url.toString().contains("/audio/speech"))

        val customModel = tts.requestUrl(official(realtimeModel = "gpt-realtime-mini"))
        assertEquals("gpt-realtime-mini", customModel.queryParameter("model"))
        val defaultModel = tts.requestUrl(official(realtimeModel = " "))
        assertEquals("gpt-realtime", defaultModel.queryParameter("model"))

        val session = Json.parseToJsonElement(tts.sessionUpdateJson(cfg)).jsonObject
        assertEquals("session.update", session["type"]?.jsonPrimitive?.contentOrNull)
        val payload = session["session"]!!.jsonObject
        assertEquals("realtime", payload["type"]?.jsonPrimitive?.contentOrNull)
        val modalities = payload["output_modalities"]!!.jsonArray
        assertTrue(modalities.any { (it as? JsonPrimitive)?.contentOrNull == "audio" })
        val output = payload["audio"]!!.jsonObject["output"]!!.jsonObject
        assertEquals("alloy", output["voice"]?.jsonPrimitive?.contentOrNull)
        val format = output["format"]!!.jsonObject
        assertEquals("audio/pcm", format["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals(24000, format["rate"]?.jsonPrimitive?.contentOrNull?.toInt())
        val instructions = payload["instructions"]?.jsonPrimitive?.contentOrNull.orEmpty()
        assertTrue(instructions.contains("逐字朗读"))
        assertTrue(instructions.contains("不回答"))
        assertTrue(instructions.contains("verbatim"))
        assertTrue(instructions.contains("Do not answer"))

        val customVoice = Json.parseToJsonElement(tts.sessionUpdateJson(official(voice = "marin"))).jsonObject
        assertEquals("marin", customVoice["session"]!!.jsonObject["audio"]!!.jsonObject["output"]!!
            .jsonObject["voice"]?.jsonPrimitive?.contentOrNull)
    }

    @Test fun realtimeInputEventsSendCleanedInputTextThenResponseCreate() {
        val tts = RealtimeTts()
        val events = tts.inputEventsJson("请[查看文档](https://example.com/guide) <mood:warm> **你好**")
        assertEquals(2, events.size)
        val item = Json.parseToJsonElement(events[0]).jsonObject
        assertEquals("conversation.item.create", item["type"]?.jsonPrimitive?.contentOrNull)
        val message = item["item"]!!.jsonObject
        assertEquals("message", message["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals("user", message["role"]?.jsonPrimitive?.contentOrNull)
        val content = message["content"]!!.jsonArray.single().jsonObject
        assertEquals("input_text", content["type"]?.jsonPrimitive?.contentOrNull)
        val sent = content["text"]?.jsonPrimitive?.contentOrNull
        assertEquals("请查看文档 你好", sent)
        assertFalse(sent!!.contains("https://"))
        assertFalse(sent.contains("mood"))

        val create = Json.parseToJsonElement(events[1]).jsonObject
        assertEquals("response.create", create["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals(events, VoiceEndpoints.realtimeInputEvents("请[查看文档](https://example.com/guide) <mood:warm> **你好**"))
    }

    @Test fun decodePcmDeltaHandlesBothEventNamesAndRejectsBadFrames() {
        val pcm = byteArrayOf(1, 2, 3, 4, 5, 6)
        val encoded = Base64.getEncoder().encodeToString(pcm)
        val current = """{"type":"response.output_audio.delta","delta":"$encoded"}"""
        val legacy = """{"type":"response.audio.delta","delta":"$encoded"}"""
        assertArrayEquals(pcm, RealtimeTts.decodePcmDelta(current))
        assertArrayEquals(pcm, RealtimeTts.decodePcmDelta(legacy))

        // Odd byte length cannot be PCM16.
        val odd = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3))
        assertNull(RealtimeTts.decodePcmDelta("""{"type":"response.output_audio.delta","delta":"$odd"}"""))

        assertNull(RealtimeTts.decodePcmDelta("""{"type":"response.audio.done"}"""))
        assertNull(RealtimeTts.decodePcmDelta("""{"type":"response.output_audio.delta","delta":"%%%not-base64%%%"}"""))
        assertNull(RealtimeTts.decodePcmDelta("""{"type":"response.output_audio.delta"}"""))
        assertNull(RealtimeTts.decodePcmDelta("not json"))
        assertNull(RealtimeTts.decodePcmDelta("""{"type":"response.output_audio.delta","delta":123}"""))
    }

    @Test fun terminalAndErrorEventsAreParsedAndErrorsAreRedacted() {
        assertTrue(RealtimeTts.isTerminalEvent("""{"type":"response.done"}"""))
        assertFalse(RealtimeTts.isTerminalEvent("""{"type":"response.output_audio.delta","delta":""}"""))
        assertFalse(RealtimeTts.isTerminalEvent("""{"type":"error"}"""))
        assertFalse(RealtimeTts.isTerminalEvent("not json"))

        val fakeSecret = "sk-" + "secret123456"
        val error = RealtimeTts.extractErrorMessage(
            """{"type":"error","error":{"message":"Incorrect API key provided: $fakeSecret (Bearer abc.def)"}}"""
        )
        assertNotNull(error)
        assertTrue(error!!.contains("Incorrect API key provided"))
        assertFalse(error.contains(fakeSecret))
        assertFalse(error.contains("abc.def"))
        assertTrue(error.contains("[redacted]"))

        assertNull(RealtimeTts.extractErrorMessage("""{"type":"response.done"}"""))
        assertNull(RealtimeTts.extractErrorMessage("not json"))
        assertEquals("实时语音服务返回错误", RealtimeTts.extractErrorMessage("""{"type":"error"}"""))
    }

    @Test fun audioLimitAndWavWrapperAreSafe(): Unit = runBlocking {
        assertEquals(4 * 1024 * 1024, RealtimeTts.MAX_AUDIO_BYTES)

        val pcm = byteArrayOf(0, 1, 2, 3)
        val wav = RealtimeTts.wavFromPcm16(pcm)
        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals(44 + pcm.size - 8, readIntLE(wav, 4))
        assertEquals(24000, readIntLE(wav, 24))
        assertEquals(pcm.size, readIntLE(wav, 40))
        assertArrayEquals(pcm, wav.copyOfRange(44, wav.size))
        assertThrows(IllegalArgumentException::class.java) {
            RealtimeTts.wavFromPcm16(byteArrayOf(1, 2, 3))
        }
        Unit
    }

    @Test fun realtimeAdapterRefusesNonOfficialOrMissingCredentialsWithoutNetwork() = runBlocking {
        val nonOfficial = thirdParty()
        val rejected = RealtimeTts().synthesize("你好", nonOfficial, "sk-test")
        assertTrue(rejected.isFailure)
        assertTrue(rejected.exceptionOrNull() is IllegalArgumentException)

        val missingKey = RealtimeTts().synthesize("你好", official(), "  ")
        assertTrue(missingKey.isFailure)
        assertTrue(missingKey.exceptionOrNull() is IllegalStateException)

        val blank = RealtimeTts().synthesize("  <mood:warm> ", official(), "sk-test")
        assertTrue(blank.isFailure)
        assertTrue(blank.exceptionOrNull() is IllegalStateException)
    }

    @Test fun realtimeCollector_accumulatesBothDeltaNamesAndRejectsOverflowOrBadFrames() {
        fun delta(type: String, pcm: ByteArray): String {
            val encoded = Base64.getEncoder().encodeToString(pcm)
            return """{"type":"$type","delta":"$encoded"}"""
        }
        val collector = RealtimeAudioCollector(maxBytes = 8)
        assertFalse(collector.accept(delta("response.output_audio.delta", byteArrayOf(1, 2, 3, 4))))
        assertFalse(collector.accept("""{"type":"response.output_audio.done","delta":""}"""))
        assertFalse(collector.accept(delta("response.audio.delta", byteArrayOf(5, 6, 7, 8))))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), collector.pcmBytes())
        // Any additional byte (even a valid even-sized frame) exceeds the cap.
        val over = assertThrows(java.io.IOException::class.java) {
            collector.accept(delta("response.output_audio.delta", byteArrayOf(9, 10)))
        }
        assertTrue(over.message.orEmpty().contains("上限"))
        assertFalse(collector.finished)

        // Odd-length PCM, malformed base64 and missing delta are rejected as audio errors.
        val odd = RealtimeAudioCollector()
        assertThrows(java.io.IOException::class.java) {
            odd.accept(delta("response.output_audio.delta", byteArrayOf(1, 2, 3)))
        }
        assertThrows(java.io.IOException::class.java) {
            odd.accept("""{"type":"response.audio.delta","delta":"%%%"}""")
        }
        assertThrows(java.io.IOException::class.java) {
            odd.accept("""{"type":"response.audio.delta"}""")
        }
        assertEquals(0, odd.pcmBytes().size)

        // Error events fail with redacted details; failed response.done never completes.
        val failed = RealtimeAudioCollector()
        val sampleKey = "sk-" + "secret123456"
        val error = assertThrows(java.io.IOException::class.java) {
            failed.accept("""{"type":"error","error":{"message":"bad key $sampleKey"}}""")
        }
        assertFalse(error.message.orEmpty().contains(sampleKey))
        assertThrows(java.io.IOException::class.java) {
            failed.accept("""{"type":"response.done","response":{"status":"failed"}}""")
        }
        assertFalse(failed.finished)
        assertTrue(collector.accept("""{"type":"response.done","response":{"status":"completed"}}"""))
        assertTrue(collector.finished)
    }

    private fun readIntLE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
