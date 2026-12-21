// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.voice.AudioRecordGuard
import io.sunaro.app.core.voice.PcmCaptionClock
import io.sunaro.app.core.voice.RealtimeAudioCollector
import io.sunaro.app.core.voice.RealtimeTts
import io.sunaro.app.core.voice.RecordedSpeech
import io.sunaro.app.core.voice.SpokenPrefix
import io.sunaro.app.core.voice.SunaroNativeSpeech
import io.sunaro.app.core.voice.VoiceAudioRecorder
import io.sunaro.app.core.voice.VoiceConfig
import io.sunaro.app.core.voice.VoiceVendor
import io.sunaro.app.core.voice.captionAt
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.math.BigInteger
import java.util.Base64
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class Fuzz_T38_CoreVoice_1_Test {

    // ---------------------------------------------------------------------
    // 1. captionAt: bounds, monotonic progress, surrogate safety, overflow
    // ---------------------------------------------------------------------
    @Test
    fun fuzzCaptionAtBoundsMonotonicityAndOverflow() {
        val rnd = Random(0x38C1)
        val seeds = listOf(
            "", "a", "你好", "🌻你好", "a🌻b🌻c", "😀".repeat(12),
            "第一句，第二句。", "x".repeat(120), "e\u0301a", "𠮷野家", "\n\t "
        )

        repeat(300) {
            val text = rnd.mutatedString(seeds, ops = 2)
            assertTrue("mutation helper must keep well-formed UTF-16", isWellFormedUtf16(text))
            val total = when (rnd.nextInt(6)) {
                0 -> null
                1 -> 0L
                2 -> -1L
                3 -> Long.MIN_VALUE
                else -> rnd.nextLong(1, 1_000_000L)
            }
            val p1 = when (rnd.nextInt(8)) {
                0 -> 0L
                1 -> -1L
                2 -> Long.MIN_VALUE
                else -> rnd.nextLong(1, 500_000L)
            }
            val p2 = if (p1 < 0) rnd.nextLong(0, 500_000L) else p1 + rnd.nextLong(0, 500_000L)

            val first = captionAt(text, p1, total)
            val second = captionAt(text, p2, total)

            if (p1 <= 0 || text.isEmpty()) {
                assertEquals("played<=0 or empty text must produce empty caption", "", first)
            }
            if (p2 <= 0 || text.isEmpty()) {
                assertEquals("played<=0 or empty text must produce empty caption", "", second)
            }
            if (total != null && total > 0 && p1 >= total) {
                assertEquals("played>=total must produce full text", text, first)
            }
            assertTrue("caption must be a prefix of text: ${display(first)} vs ${display(text)}", text.startsWith(first))
            assertTrue("caption exceeded text length", first.length <= text.length)
            assertTrue("caption exceeded text length", second.length <= text.length)
            assertTrue("caption split a surrogate pair: ${display(first)}", isWellFormedUtf16(first))
            assertTrue("caption split a surrogate pair: ${display(second)}", isWellFormedUtf16(second))
            assertTrue(
                "caption moved backwards for p1=$p1 p2=$p2 total=$total text=${display(text)}: " +
                    "${display(first)} -> ${display(second)}",
                second.length >= first.length
            )
        }

        val failures = mutableListOf<String>()
        val knownText = "abcdef"
        val maxTotal = Long.MAX_VALUE
        val knownTriggers = listOf(
            // Mathematically: floor((played-1) * len / total) + 1
            // (Long.MAX-1)/2 = 4611686018427387903L, (played-1)*6 overflows Long.
            4_611_686_018_427_387_903L,
            Long.MAX_VALUE - 1L
        )
        for (played in knownTriggers) {
            val expected = expectedKnownCaption(knownText, played, maxTotal)
            val actual = captionAt(knownText, played, maxTotal)
            if (actual != expected) {
                failures += "known-total overflow: played=$played total=$maxTotal expected=${display(expected)} actual=${display(actual)}"
            }
        }

        // ((played - 1) / 4800 + 1) = 2_147_483_648 which truncates to Int.MIN_VALUE.
        val hugeUnknownPlayed = 4800L * Int.MAX_VALUE.toLong() + 1L
        val unknownActual = captionAt(knownText, hugeUnknownPlayed, null)
        if (unknownActual != knownText) {
            failures += "unknown-duration Int truncation: played=$hugeUnknownPlayed expected=${display(knownText)} actual=${display(unknownActual)}"
        }

        assertTrue(
            "captionAt overflow/truncation defects: ${failures.joinToString(" | ")}",
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 2. PcmCaptionClock: packet chunking, silence trimming, playback heads
    // ---------------------------------------------------------------------
    @Test
    fun fuzzPcmCaptionClockPacketsAndPlaybackHeads() {
        val rnd = Random(0x38C2)
        val textSeeds = listOf(
            "测试语音", "早上好呀", "第一句第二句", "🌻你好😀",
            "a🌻b🌻c🌻d", "x".repeat(80), ""
        )
        assertThrows(IllegalArgumentException::class.java) {
            PcmCaptionClock().feed(ByteArray(1).toByteString())
        }

        repeat(240) { round ->
            val frames = if (round == 0) 0 else rnd.nextInt(0, 2600)
            val pcm = randomPcm(rnd, frames)
            val text = rnd.mutatedString(textSeeds, ops = 1)
            val activeFrames = oracleActiveFrames(pcm)

            val chunks = mutableListOf<ByteString>()
            var off = 0
            while (off < pcm.size) {
                val maxBytes = minOf(pcm.size - off, rnd.nextInt(2, 700) * 2)
                val len = if (maxBytes < 2) 2 else rnd.nextInt(1, maxBytes / 2 + 1) * 2
                chunks += pcm.copyOfRange(off, off + len).toByteString()
                if (rnd.nextInt(12) == 0) chunks += ByteArray(0).toByteString()
                off += len
            }
            if (chunks.isEmpty()) chunks += ByteArray(0).toByteString()

            // Interleave packets and live caption queries on clock A.
            val live = PcmCaptionClock()
            var previousLiveLen = 0
            chunks.forEachIndexed { index, chunk ->
                live.feed(chunk)
                if (index % 2 == 0 || rnd.nextInt(4) == 0) {
                    val head = rnd.nextLong(-30, frames.toLong() + 80)
                    val shown = live.caption(text, head)
                    assertTrue("live caption must be prefix", text.startsWith(shown))
                    assertTrue("live caption surrogate split", isWellFormedUtf16(shown))
                    assertTrue(
                        "live caption shrank at frame index=$index head=$head: $previousLiveLen -> ${shown.length}",
                        shown.length >= previousLiveLen
                    )
                    previousLiveLen = shown.length
                }
            }
            live.finish()
            val liveEnd = live.caption(text, Long.MAX_VALUE)
            assertEquals(
                "finished caption at end must be full text iff active audio exists (active=$activeFrames)",
                if (activeFrames > 0) text else "",
                liveEnd
            )

            // Compare packetized and single-shot feeding with identical playback heads.
            val chunked = PcmCaptionClock()
            val single = PcmCaptionClock()
            chunks.forEach { chunked.feed(it) }
            single.feed(pcm.toByteString())
            chunked.finish()
            single.finish()

            val heads = mutableListOf(-10L, 0L)
            repeat(18) { heads += rnd.nextLong(0, frames.toLong() + 120) }
            heads += frames.toLong()
            heads.sort()
            var previousLen = 0
            for (head in heads) {
                val a = chunked.caption(text, head)
                val b = single.caption(text, head)
                assertEquals("packetization changed caption at head=$head", b, a)
                assertTrue("caption must be prefix", text.startsWith(a))
                assertTrue("caption surrogate split", isWellFormedUtf16(a))
                assertTrue("caption shrank at head=$head", a.length >= previousLen)
                previousLen = a.length
            }

            val endChunked = chunked.caption(text, Long.MAX_VALUE)
            val endSingle = single.caption(text, Long.MAX_VALUE)
            assertEquals("end caption differs by packetization", endSingle, endChunked)
            assertEquals(
                "finished end caption must match active audio",
                if (activeFrames > 0) text else "",
                endChunked
            )
            assertEquals(
                "captionAt must match clock end caption",
                captionAt(text, activeFrames.toLong(), if (activeFrames > 0) activeFrames.toLong() else 0L),
                endChunked
            )
        }
    }

    // ---------------------------------------------------------------------
    // 3. SpokenPrefix: streaming snapshots, delimiters, surrogate pairs
    // ---------------------------------------------------------------------
    @Test
    fun fuzzSpokenPrefixSnapshotStreaming() {
        val rnd = Random(0x38C3)
        val seeds = listOf(
            "", "短句", "今天阳光很好我们一起出去走走",
            "Hello, world! This is a longer sentence without a stop",
            "晚上好，今天开心吗？", "第一句。第二句！第三句？",
            "ab<world_action>x</world_action>cd",
            "前文[链接](https://example.com)后文",
            "代码`val x = 1`结束",
            "emoji 🌻😀 streaming test with punctuation, and more",
            "a\nb\nc", "x".repeat(200)
        )

        repeat(300) {
            val target = rnd.mutatedString(seeds, ops = 2)
            assertTrue("mutation helper must keep well-formed UTF-16", isWellFormedUtf16(target))
            val prefix = SpokenPrefix()
            var position = 0
            var previousText = ""
            var guard = 0
            while (position < target.length && guard++ < 400) {
                position = minOf(
                    target.length,
                    position + rnd.nextInt(1, 6)
                )
                position = normalizeBoundary(target, position)
                val snapshot = target.substring(0, position)

                val before = prefix.text
                val part = prefix.append(snapshot, final = false)
                assertEquals("text must append-only", before + part, prefix.text)
                assertTrue("prefix text must remain a prefix of target", target.startsWith(prefix.text))
                assertTrue("emitted part must be well-formed UTF-16: ${display(part)}", isWellFormedUtf16(part))
                assertTrue("prefix text must be well-formed UTF-16", isWellFormedUtf16(prefix.text))
                assertTrue("non-final part leaked markup delimiter: ${display(part)}", part.none { it == '<' || it == '`' || it == '[' })
                assertTrue("part longer than snapshot", part.length <= snapshot.length)

                // Repeated identical snapshot must not re-emit anything.
                val duplicate = prefix.append(snapshot, final = false)
                assertEquals("duplicate snapshot must emit nothing", "", duplicate)
                assertEquals("duplicate snapshot changed text", before + part, prefix.text)

                if (rnd.nextInt(6) == 0) {
                    val capHead = rnd.nextLong(0, 5000)
                    val capTotal = if (rnd.nextBoolean()) null else rnd.nextLong(1, 100_000)
                    assertEquals(captionAt(prefix.text, capHead, capTotal), prefix.caption(capHead, capTotal))
                }
                previousText = before
            }
            assertEquals("prefix text must be prefix of target before final", "", target.take(0))
            assertTrue(target.startsWith(prefix.text))

            val beforeFinal = prefix.text
            val finalPart = prefix.append(target, final = true)
            assertEquals("final text must equal target", target, prefix.text)
            assertEquals("final part must be the remaining tail", target.substring(beforeFinal.length), finalPart)
            assertTrue("final text must be well-formed UTF-16", isWellFormedUtf16(prefix.text))
            assertTrue("final part must be well-formed UTF-16", isWellFormedUtf16(finalPart))
            assertEquals("duplicate final must emit nothing", "", prefix.append(target, final = true))
            assertEquals("duplicate final changed text", target, prefix.text)
            assertTrue("previous text must have been consumed", previousText.length <= target.length)
        }
    }

    // ---------------------------------------------------------------------
    // 4. RealtimeTts JSON events + WAV encoder
    // ---------------------------------------------------------------------
    @Test
    fun fuzzRealtimeTtsJsonAndWavCodecs() {
        val rnd = Random(0x38C4)
        val audioTypes = listOf(
            RealtimeTts.AUDIO_OUTPUT_DELTA,
            RealtimeTts.AUDIO_LEGACY_DELTA
        )
        assertEquals(2, RealtimeTts.AUDIO_DELTA_EVENTS.size)
        assertTrue(RealtimeTts.AUDIO_DELTA_EVENTS.containsAll(audioTypes))

        val malformedJsonSeeds = listOf(
            "", " ", "{", "}", "[]", "null", "true", "\"text\"",
            "{\"type\":123,\"delta\":\"AAAA\"}",
            "{\"type\":null,\"delta\":\"AAAA\"}",
            "{\"delta\":\"AAAA\"}",
            "{\"type\":\"response.output_audio.delta\",\"delta\":null}",
            "{\"type\":\"response.output_audio.delta\",\"delta\":false}",
            "{\"type\":\"response.output_audio.delta\",\"delta\":{}}",
            "{\"type\":\"response.output_audio.delta\",\"delta\":[\"AAAA\"]}",
            "{\"type\":\"response.output_audio.delta\",\"delta\":\"%%%not-base64%%%\"}",
            "{\"type\":\"response.output_audio.delta\",\"delta\":\"AA==\\n\"}"
        )

        repeat(360) {
            val pcmLen = rnd.nextInt(0, 65)
            val pcm = rnd.nextBytes(pcmLen)
            val encoded = Base64.getEncoder().encodeToString(pcm)
            val kind = rnd.nextInt(8)
            val type = when (rnd.nextInt(5)) {
                0 -> audioTypes[0]
                1 -> audioTypes[1]
                2 -> "response.output_audio.done"
                3 -> "error"
                else -> ""
            }
            val deltaLiteral = when (kind) {
                0 -> "\"${encoded}\""
                1 -> "\"%%%not-base64%%%\""
                2 -> "123"
                3 -> "null"
                4 -> "false"
                5 -> "{}"
                6 -> "" // missing field
                else -> "\"${encoded}\\n\""
            }
            val json = buildString {
                append("{\"type\":${jsonQuote(type)}")
                if (deltaLiteral.isNotEmpty()) append(",\"delta\":").append(deltaLiteral)
                append("}")
            }
            val expected: ByteArray? = when {
                type !in RealtimeTts.AUDIO_DELTA_EVENTS -> null
                kind == 0 && pcmLen % 2 == 0 -> pcm
                else -> null
            }
            val actual = try {
                RealtimeTts.decodePcmDelta(json)
            } catch (t: Throwable) {
                fail("decodePcmDelta threw ${t.javaClass.name} on ${display(json)}: ${t.message}")
                return
            }
            if (expected == null) {
                assertNull("expected null decode for ${display(json)}", actual)
            } else {
                assertNotNull("expected decoded bytes for ${display(json)}", actual)
                assertArrayEquals("decoded PCM mismatch", expected, actual!!)
            }

            val doneJson = if (rnd.nextBoolean()) {
                "{\"type\":\"response.done\",\"response\":{\"status\":\"completed\"}}"
            } else {
                "{\"type\":\"response.audio.delta\",\"delta\":\"$encoded\"}"
            }
            assertEquals(doneJson.contains("\"response.done\""), RealtimeTts.isTerminalEvent(doneJson))
            if (doneJson.contains("response.done")) {
                assertTrue(RealtimeTts.isTerminalEvent("{\"type\":\"response.done\"}"))
            }

            // WAV wrapper invariants.
            val evenPcm = rnd.nextBytes(rnd.nextInt(0, 200) * 2)
            val wav = RealtimeTts.wavFromPcm16(evenPcm)
            assertEquals(44 + evenPcm.size, wav.size)
            assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
            assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
            assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
            assertEquals(36 + evenPcm.size, readIntLE(wav, 4))
            assertEquals(16, readIntLE(wav, 16))
            assertEquals(1, readUShortLE(wav, 20))
            assertEquals(1, readUShortLE(wav, 22))
            assertEquals(24000, readIntLE(wav, 24))
            assertEquals(48000, readIntLE(wav, 28))
            assertEquals(2, readUShortLE(wav, 32))
            assertEquals(16, readUShortLE(wav, 34))
            assertEquals(evenPcm.size, readIntLE(wav, 40))
            assertArrayEquals(evenPcm, wav.copyOfRange(44, wav.size))
            assertArrayEquals(wav, RealtimeTts.wrapPcmAsWav(evenPcm))
            val odd = rnd.nextBytes(rnd.nextInt(1, 30) * 2 + 1)
            assertThrows(IllegalArgumentException::class.java) { RealtimeTts.wavFromPcm16(odd) }

            val malformed = rnd.mutatedString(malformedJsonSeeds, ops = 1)
            val malformedOutcome = try {
                RealtimeTts.decodePcmDelta(malformed)
            } catch (t: Throwable) {
                fail("decodePcmDelta threw ${t.javaClass.name} on malformed ${display(malformed)}: ${t.message}")
                return
            }
            // A mutated string may still contain a valid audio delta, so only assert safety here.
            if (malformedOutcome != null) assertTrue(malformedOutcome.size % 2 == 0)
            assertFalse(RealtimeTts.isTerminalEvent(malformed) && !malformed.contains("response.done"))
        }
    }

    // ---------------------------------------------------------------------
    // 5. RealtimeTts error sanitizer + stream credential validation
    // ---------------------------------------------------------------------
    @Test
    fun fuzzRealtimeTtsSanitizerAndStreamValidation() {
        val rnd = Random(0x38C5)
        val messageSeeds = listOf(
            "", " ", "bad request", "Invalid API key provided",
            "Bearer abc.def", "Bearer \"abc.def\"", "api_key=secret123",
            "\"api_key\": \"secret123\"", "a".repeat(159) + "😀tail",
            "line1\nline2\tend", "demo-secret123456", "中文错误 😀", "\u0000\u0001"
        )
        val failures = mutableListOf<String>()

        repeat(260) {
            val message = rnd.mutatedString(messageSeeds, ops = 2)
            val type = when (rnd.nextInt(6)) {
                0 -> "error"
                1 -> "response.done"
                2 -> "session.created"
                3 -> "response.output_audio.delta"
                4 -> ""
                else -> "error"
            }
            val json = buildString {
                append("{\"type\":${jsonQuote(type)}")
                if (rnd.nextInt(4) != 0) {
                    append(",\"error\":{\"message\":${jsonQuote(message)}}")
                }
                append("}")
            }
            val out = try {
                RealtimeTts.extractErrorMessage(json)
            } catch (t: Throwable) {
                fail("extractErrorMessage threw ${t.javaClass.name} on ${display(json)}: ${t.message}")
                return
            }
            if (type == "error") {
                if (out == null) {
                    failures += "error event returned null: ${display(json)}"
                } else {
                    if (out.isEmpty()) failures += "sanitized message became empty for ${display(json)}"
                    if (out.length > 160) failures += "sanitized message exceeds 160: len=${out.length}"
                    if (out.contains('\n') || out.contains('\r') || out.contains('\t')) {
                        failures += "sanitized message kept control whitespace: ${display(out)}"
                    }
                    if (out != out.trim()) failures += "sanitized message not trimmed: ${display(out)}"
                    if (out.contains("  ")) failures += "sanitized message has repeated spaces: ${display(out)}"
                    if (!isWellFormedUtf16(out)) {
                        failures += "sanitized message split a surrogate pair: len=${out.length} tail=" +
                            out.takeLast(4).map { hex4(it.code) }
                    }
                }
            } else if (out != null) {
                failures += "non-error event returned message: type=$type out=${display(out)}"
            }

            if (rnd.nextBoolean()) {
                val token = "tk" + (0 until 10).joinToString("") { ('a' + rnd.nextInt(26)).toString() }
                val pattern = when (rnd.nextInt(7)) {
                    0 -> "Bearer $token"
                    1 -> "Bearer \"$token\""
                    2 -> "Bearer '$token'"
                    3 -> "api_key=$token"
                    4 -> "\"api_key\": \"$token\""
                    5 -> "api-key: '$token'"
                    else -> "sk-$token"
                }
                val injected = rnd.mutatedString(
                    listOf("prefix ", " error: ", "\n", "中文 "), ops = 1
                ) + pattern + rnd.mutatedString(listOf(" suffix", "。", ""), ops = 1)
                val secretEvent = "{\"type\":\"error\",\"error\":{\"message\":${jsonQuote(injected)}}}"
                val secretOut = RealtimeTts.extractErrorMessage(secretEvent)
                if (secretOut == null) {
                    failures += "secret error event returned null"
                } else if (secretOut.contains(token)) {
                    failures += "secret token leaked for pattern=${display(pattern)} out=${display(secretOut)}"
                }
            }
        }

        // Deterministic quoted-Bearer redaction check.
        val quotedToken = "tok-quoted-123456"
        val quotedRaw = "unauthorized Bearer \"$quotedToken\""
        val quotedEvent = "{\"type\":\"error\",\"error\":{\"message\":${jsonQuote(quotedRaw)}}}"
        val quotedOut = RealtimeTts.extractErrorMessage(quotedEvent)
        if (quotedOut != null && quotedOut.contains(quotedToken)) {
            failures += "quoted Bearer token not redacted: out=${display(quotedOut)}"
        }

        // Deterministic UTF-16 truncation check in sanitizeErrorMessage.take(160).
        val boundaryMessage = "a".repeat(159) + "😀tail"
        val boundaryEvent = "{\"type\":\"error\",\"error\":{\"message\":${jsonQuote(boundaryMessage)}}}"
        val boundaryOut = RealtimeTts.extractErrorMessage(boundaryEvent)
        if (boundaryOut == null || !isWellFormedUtf16(boundaryOut) || boundaryOut.length > 160) {
            failures += "take(160) produced malformed caption boundary: " +
                "len=${boundaryOut?.length} tail=${boundaryOut?.takeLast(4)?.map { hex4(it.code) }}"
        }

        // Stream must reject keys with characters outside 33..126 before opening a socket,
        // matching synthesize() (RealtimeTts.kt:44-49 vs :86).
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { throw AssertionError("network forbidden") }
            .build()
        val official = VoiceConfig(
            ttsVendor = VoiceVendor.OPENAI_COMPAT,
            ttsEndpoint = "https://api.openai.com/v1",
            boundVoiceKeys = true
        )
        val synth = runBlocking { RealtimeTts(fakeClient).synthesize("你好", official, "bad key") }
        assertTrue("synthesize must reject whitespace key", synth.isFailure)
        assertTrue(synth.exceptionOrNull() is IllegalArgumentException)
        val streamOutcome = runCatching {
            runBlocking {
                RealtimeTts(fakeClient).stream("你好", official, "bad key", caption = {})
            }
        }
        val streamError = streamOutcome.exceptionOrNull()
        if (streamError !is IllegalArgumentException || !streamError.message.orEmpty().contains("密钥")) {
            failures += "stream did not reject whitespace key early: " +
                "${streamError?.javaClass?.name}: ${streamError?.message}"
        }

        assertTrue(
            "RealtimeTts sanitizer/validation defects: ${failures.take(10).joinToString(" | ")}",
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 6. RealtimeAudioCollector: event state machine, byte cap, errors
    // ---------------------------------------------------------------------
    @Test
    fun fuzzRealtimeAudioCollectorEventSequences() {
        val rnd = Random(0x38C6)
        assertThrows(IllegalArgumentException::class.java) { RealtimeAudioCollector(-1) }
        val audioTypes = listOf(
            RealtimeTts.AUDIO_OUTPUT_DELTA,
            RealtimeTts.AUDIO_LEGACY_DELTA
        )

        repeat(280) {
            val maxBytes = when (rnd.nextInt(7)) {
                0 -> 0
                1 -> 1
                2 -> 2
                3 -> 8
                4 -> 16
                5 -> 64
                else -> rnd.nextInt(0, 257)
            }
            val collector = RealtimeAudioCollector(maxBytes)
            val expectedPcm = ByteArrayOutputStream()
            var expectedFinished = false

            repeat(rnd.nextInt(1, 18)) {
                val kind = rnd.nextInt(5)
                var pcmForDelta: ByteArray? = null
                var doneStatus: String? = null
                var doneIsMalformedStatus = false
                val json: String
                when (kind) {
                    0, 1 -> {
                        val len = rnd.nextInt(0, 16) * if (rnd.nextBoolean()) 1 else 2
                        val raw = rnd.nextBytes(len)
                        val effectiveLen = if (rnd.nextInt(5) == 0) len else len - (len % 2)
                        val pcm = raw.copyOf(effectiveLen)
                        val corrupt = rnd.nextInt(6)
                        json = when (corrupt) {
                            0 -> {
                                pcmForDelta = pcm
                                "{\"type\":\"${audioTypes[kind]}\",\"delta\":\"${Base64.getEncoder().encodeToString(pcm)}\"}"
                            }
                            1 -> {
                                val noisy = ByteArray(len + 1) { rnd.nextInt(256).toByte() }
                                if (noisy.size % 2 == 0) pcmForDelta = noisy
                                "{\"type\":\"${audioTypes[kind]}\",\"delta\":\"${Base64.getEncoder().encodeToString(noisy)}\"}"
                            }
                            2 -> "{\"type\":\"${audioTypes[kind]}\",\"delta\":\"%%%not-base64%%%\"}"
                            3 -> "{\"type\":\"${audioTypes[kind]}\"}"
                            4 -> "{\"type\":\"${audioTypes[kind]}\",\"delta\":\"\"}"
                            else -> {
                                pcmForDelta = pcm
                                "{\"type\":\"${audioTypes[kind]}\",\"delta\":\"${Base64.getEncoder().encodeToString(pcm)}\"}"
                            }
                        }
                    }
                    2 -> {
                        val statusChoice = rnd.nextInt(5)
                        val statusLiteral = when (statusChoice) {
                            0 -> "\"completed\""
                            1 -> "\"failed\""
                            2 -> "\"cancelled\""
                            3 -> "123"
                            else -> null
                        }
                        if (statusChoice == 0) doneStatus = "completed"
                        if (statusChoice == 1) doneStatus = "failed"
                        if (statusChoice == 2) doneStatus = "cancelled"
                        if (statusChoice == 3) doneIsMalformedStatus = true
                        json = if (statusLiteral == null) {
                            "{\"type\":\"response.done\",\"response\":{}}"
                        } else {
                            "{\"type\":\"response.done\",\"response\":{\"status\":$statusLiteral}}"
                        }
                    }
                    3 -> {
                        val msg = rnd.mutatedString(
                            listOf("", "bad", "key demo-secret123456", "Bearer tok.abc"),
                            ops = 1
                        )
                        json = "{\"type\":\"error\",\"error\":{\"message\":${jsonQuote(msg)}}}"
                    }
                    else -> {
                        json = when (rnd.nextInt(5)) {
                            0 -> "not json"
                            1 -> "[]"
                            2 -> "{\"type\":\"session.created\"}"
                            3 -> "{\"type\":123}"
                            else -> "{\"type\":\"response.output_audio.done\"}"
                        }
                    }
                }

                if (expectedFinished) {
                    val result = collector.accept(json)
                    assertTrue("accept after finished must return true", result)
                    assertEquals("finished collector must ignore events", expectedFinished, collector.finished)
                    assertArrayEquals(expectedPcm.toByteArray(), collector.pcmBytes())
                } else {
                    var expectedThrow = false
                    var expectedReturn = false
                    when (kind) {
                        0, 1 -> {
                            val pcm = pcmForDelta
                            if (pcm == null) {
                                // Odd/malformed frames can also decode to null; empty delta returns false.
                                expectedThrow = !json.contains("\"delta\":\"\"")
                                expectedReturn = false
                            } else if (pcm.isEmpty()) {
                                expectedReturn = false
                            } else if (pcm.size % 2 != 0) {
                                expectedThrow = true
                            } else if (pcm.size > maxBytes - expectedPcm.size()) {
                                expectedThrow = true
                            } else {
                                expectedPcm.write(pcm)
                                expectedReturn = false
                            }
                        }
                        2 -> {
                            val effectiveStatus = if (doneIsMalformedStatus) null else doneStatus
                            if (effectiveStatus != null && effectiveStatus != "completed") {
                                expectedThrow = true
                            } else {
                                expectedFinished = true
                                expectedReturn = true
                            }
                        }
                        3 -> expectedThrow = true
                        else -> expectedReturn = false
                    }
                    val thrown = try {
                        val result = collector.accept(json)
                        assertEquals("accept return mismatch for ${display(json)}", expectedReturn, result)
                        null
                    } catch (t: Throwable) {
                        t
                    }
                    if (expectedThrow) {
                        assertTrue(
                            "expected IOException for ${display(json)} but got ${thrown?.javaClass?.name}",
                            thrown is IOException
                        )
                        if (thrown is IOException) {
                            assertTrue("IOException message must not be empty", !thrown.message.isNullOrBlank())
                        }
                    } else {
                        assertNull("unexpected exception for ${display(json)}: ${thrown?.javaClass?.name}: ${thrown?.message}", thrown)
                    }
                    assertEquals("finished flag mismatch for ${display(json)}", expectedFinished, collector.finished)
                    assertArrayEquals(
                        "accumulated PCM mismatch for ${display(json)}",
                        expectedPcm.toByteArray(),
                        collector.pcmBytes()
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 7. RecordedSpeech framing + SunaroNativeSpeech.parsePcmWav
    // ---------------------------------------------------------------------
    @Test
    fun fuzzRecordedSpeechAndNativeWavParser() {
        val rnd = Random(0x38C7)

        // Invalid constructor arguments must be rejected.
        for ((rate, channels, bits) in listOf(
            Triple(3999, 1, 16), Triple(192001, 1, 16),
            Triple(24000, 0, 16), Triple(24000, 3, 16),
            Triple(24000, 1, 12), Triple(24000, 1, 24)
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                RecordedSpeech(rate, channels, bits) {}
            }
        }

        repeat(220) { round ->
            val rate = listOf(4000, 8000, 16000, 24000, 44100, 48000, 96000, 192000)[rnd.nextInt(8)]
            val channels = 1 + rnd.nextInt(2)
            val bits = listOf(8, 16, 32)[rnd.nextInt(3)]
            val frame = channels * bits / 8
            val isLarge = round % 55 == 0
            val dataSize = if (isLarge) {
                (RecordedSpeech.PART_SIZE + rnd.nextInt(-40, 41)).coerceAtLeast(0)
            } else {
                rnd.nextInt(0, 3000)
            }
            val data = rnd.nextBytes(dataSize)
            val original = data.copyOf()
            val events = mutableListOf<ByteArray>()
            val rec = RecordedSpeech(rate, channels, bits) { events += it }

            var pos = 0
            val chunkLimit = if (isLarge) 262_144 else 777
            while (pos < dataSize) {
                if (rnd.nextInt(12) == 0) {
                    val zeroOffset = rnd.nextInt(0, dataSize + 1)
                    rec.append(data, zeroOffset, 0)
                }
                val size = rnd.nextInt(1, minOf(dataSize - pos, chunkLimit) + 1)
                rec.append(data, pos, size)
                pos += size
            }
            rec.finish()
            rec.finish()
            rec.append(byteArrayOf(1, 2, 3, 4))
            if (dataSize > 0) rec.append(data, 0, minOf(2, dataSize))

            val aligned = data.size - data.size % frame
            val expectedChunks = mutableListOf<Int>()
            var remaining = aligned
            while (remaining >= RecordedSpeech.PART_SIZE) {
                expectedChunks += RecordedSpeech.PART_SIZE
                remaining -= RecordedSpeech.PART_SIZE
            }
            if (remaining > 0) expectedChunks += remaining
            assertEquals("flush count mismatch round=$round", expectedChunks.size, events.size)

            var sourceOffset = 0
            expectedChunks.forEachIndexed { index, len ->
                val wav = events[index]
                assertEquals("wav size mismatch", 44 + len, wav.size)
                assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
                assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
                assertEquals("WAVEfmt ", String(wav, 8, 8, Charsets.US_ASCII))
                assertEquals("RIFF size mismatch", 36 + len, readIntLE(wav, 4))
                assertEquals("fmt size mismatch", 16, readIntLE(wav, 16))
                assertEquals("format mismatch", if (bits == 32) 3 else 1, readUShortLE(wav, 20))
                assertEquals("channels mismatch", channels, readUShortLE(wav, 22))
                assertEquals("rate mismatch", rate, readIntLE(wav, 24))
                assertEquals("byteRate mismatch", rate * frame, readIntLE(wav, 28))
                assertEquals("blockAlign mismatch", frame, readUShortLE(wav, 32))
                assertEquals("bits mismatch", bits, readUShortLE(wav, 34))
                assertEquals("data marker mismatch", "data", String(wav, 36, 4, Charsets.US_ASCII))
                assertEquals("data size mismatch", len, readIntLE(wav, 40))
                assertArrayEquals(
                    "payload mismatch chunk=$index",
                    data.copyOfRange(sourceOffset, sourceOffset + len),
                    wav.copyOfRange(44, wav.size)
                )
                sourceOffset += len
            }
            assertEquals(aligned, sourceOffset)
            assertArrayEquals("append must not mutate input", original, data)
        }

        // parsePcmWav through reflection without constructing Android Framework objects.
        val native = allocateInstance(SunaroNativeSpeech::class.java)
        val parseMethod = SunaroNativeSpeech::class.java
            .getDeclaredMethod("parsePcmWav", ByteArray::class.java)
            .apply { isAccessible = true }
        repeat(220) { round ->
            if (round % 2 == 0) {
                val fixture = buildWavFixture(rnd)
                val parsed = invokeReflective(native, parseMethod, fixture.bytes)
                if (fixture.expectNull) {
                    assertNull("expected corrupt WAV fixture to be rejected", parsed)
                } else {
                    val expected = fixture.expected!!
                    assertNotNull("expected valid WAV fixture to parse", parsed)
                    val actual = parsed!!
                    assertEquals("sampleRate mismatch", expected.sampleRate, intField(actual, "sampleRate"))
                    assertEquals("channel mask mismatch", expected.channelMask, intField(actual, "channelOutMask"))
                    assertEquals("encoding mismatch", expected.encoding, intField(actual, "encoding"))
                    assertEquals("frameBytes mismatch", expected.frameBytes, intField(actual, "frameBytes"))
                    assertEquals("byteRate mismatch", expected.byteRate, intField(actual, "byteRate"))
                    assertEquals("dataOffset mismatch", expected.dataOffset, intField(actual, "dataOffset"))
                    assertEquals("dataLength mismatch", expected.dataLength, intField(actual, "dataLength"))
                    validateParsedWav(actual, fixture.bytes)
                }
            } else {
                val base = buildWavFixture(rnd, forceValid = true).bytes
                val bytes = when (rnd.nextInt(4)) {
                    0 -> base.copyOf().also { mutated ->
                        repeat(rnd.nextInt(1, 7)) {
                            if (mutated.isNotEmpty()) mutated[rnd.nextInt(mutated.size)] = rnd.nextInt(256).toByte()
                        }
                    }
                    1 -> base.copyOf(rnd.nextInt(0, base.size + 1))
                    2 -> base + rnd.nextBytes(rnd.nextInt(1, 31))
                    else -> rnd.nextBytes(rnd.nextInt(0, 220)).also { random ->
                        if (random.size >= 12 && rnd.nextBoolean()) {
                            putAscii(random, 0, "RIFF")
                            putAscii(random, 8, "WAVE")
                        }
                    }
                }
                val parsed = invokeReflective(native, parseMethod, bytes)
                if (parsed != null) validateParsedWav(parsed, bytes)
            }
        }
    }

    // ---------------------------------------------------------------------
    // 8. AudioRecordGuard + VoiceAudioRecorder pure math/helpers
    // ---------------------------------------------------------------------
    @Test
    fun fuzzAudioRecordGuardAndVoiceRecorderMath() {
        val rnd = Random(0x38C8)
        val recorder = allocateInstance(VoiceAudioRecorder::class.java)
        val computeRms = VoiceAudioRecorder::class.java
            .getDeclaredMethod("computeRms", ShortArray::class.java, Int::class.javaPrimitiveType!!)
            .apply { isAccessible = true }
        val toBytes = VoiceAudioRecorder::class.java
            .getDeclaredMethod("shortsToLittleEndianBytes", ShortArray::class.java, Int::class.javaPrimitiveType!!)
            .apply { isAccessible = true }
        val wrapHeader = VoiceAudioRecorder::class.java
            .getDeclaredMethod("wrapWavHeader", ByteArray::class.java)
            .apply { isAccessible = true }
        val failures = mutableListOf<String>()

        repeat(300) {
            // ---- AudioRecordGuard state machine with throwing callbacks ----
            val model = GuardModel()
            val throwStop = rnd.nextInt(7) == 0
            val throwRelease = rnd.nextInt(7) == 0
            var actualStops = 0
            var actualReleases = 0
            val guard = AudioRecordGuard(
                stopAction = {
                    actualStops++
                    if (throwStop) throw IllegalStateException("stop failure")
                },
                releaseAction = {
                    actualReleases++
                    if (throwRelease) throw IllegalStateException("release failure")
                }
            )
            repeat(rnd.nextInt(1, 20)) {
                val useStop = rnd.nextBoolean()
                val expected = if (useStop) model.stopOnce() else model.releaseOnce()
                val actual = try {
                    if (useStop) guard.stopOnce() else guard.releaseOnce()
                } catch (t: Throwable) {
                    fail("AudioRecordGuard leaked callback exception: ${t.javaClass.name}")
                    return
                }
                assertEquals("guard return mismatch", expected, actual)
            }
            assertEquals("stop invocation count mismatch", model.stops, actualStops)
            assertEquals("release invocation count mismatch", model.releases, actualReleases)
            assertTrue("stop must run at most once", actualStops <= 1)
            assertTrue("release must run at most once", actualReleases <= 1)
            assertTrue("release without stop", actualReleases <= actualStops)

            // ---- payloadBytes bounds with realistic non-negative inputs ----
            val size = rnd.nextInt(0, 200_000)
            val quiet = rnd.nextInt(0, 200_000)
            val payload = VoiceAudioRecorder.payloadBytes(size, quiet)
            val trim = maxOf(0L, quiet.toLong() - 6400L)
            val expectedPayload = (size.toLong() - trim)
                .coerceAtLeast(16_000L)
                .coerceAtMost(size.toLong())
                .toInt()
            assertEquals("payloadBytes mismatch size=$size quiet=$quiet", expectedPayload, payload)
            assertTrue("payloadBytes out of bounds size=$size quiet=$quiet result=$payload", payload in minOf(size, 16_000)..size)

            // ---- computeRms ----
            val samples = ShortArray(rnd.nextInt(0, 129)) { rnd.nextInt(-32768, 32768).toShort() }
            val count = rnd.nextInt(0, samples.size + 1)
            val actualRms = invokeReflective(recorder, computeRms, samples, count) as Float
            var sum = 0.0
            for (i in 0 until count) {
                val s = samples[i].toDouble()
                sum += s * s
            }
            val expectedRms = sqrt(sum / maxOf(1, count)).toFloat()
            assertTrue("computeRms must be finite", actualRms.isFinite())
            assertTrue(
                "computeRms mismatch count=$count expected=$expectedRms actual=$actualRms",
                abs(expectedRms - actualRms) <= 0.01f * maxOf(1f, expectedRms)
            )

            // ---- shortsToLittleEndianBytes ----
            val byteCount = rnd.nextInt(0, samples.size + 1)
            val actualBytes = invokeReflective(recorder, toBytes, samples, byteCount) as ByteArray
            val expectedBytes = ByteArray(byteCount * 2)
            for (i in 0 until byteCount) {
                val v = samples[i].toInt()
                expectedBytes[i * 2] = (v and 0xFF).toByte()
                expectedBytes[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
            }
            assertArrayEquals("shortsToLittleEndianBytes mismatch count=$byteCount", expectedBytes, actualBytes)

            // ---- wrapWavHeader ----
            val pcm = rnd.nextBytes(rnd.nextInt(0, 301))
            val pcmCopy = pcm.copyOf()
            val wav = invokeReflective(recorder, wrapHeader, pcm) as ByteArray
            assertArrayEquals("wrapWavHeader mutated input", pcmCopy, pcm)
            assertEquals("wrapped WAV size", 44 + pcm.size, wav.size)
            assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
            assertEquals("RIFF size", 36 + pcm.size, readIntLE(wav, 4))
            assertEquals("fmt size", 16, readIntLE(wav, 16))
            assertEquals("format", 1, readUShortLE(wav, 20))
            assertEquals("channels", 1, readUShortLE(wav, 22))
            assertEquals("rate", 16_000, readIntLE(wav, 24))
            assertEquals("byteRate", 32_000, readIntLE(wav, 28))
            assertEquals("blockAlign", 2, readUShortLE(wav, 32))
            assertEquals("bits", 16, readUShortLE(wav, 34))
            assertEquals("data marker", "data", String(wav, 36, 4, Charsets.US_ASCII))
            assertEquals("data size", pcm.size, readIntLE(wav, 40))
            assertArrayEquals(pcm, wav.copyOfRange(44, wav.size))
        }

        // Deterministic Int underflow check for payloadBytes(size, Int.MIN_VALUE):
        // mathematical quiet < 0 => no trim => 32000, but quiet - 6400 wraps to positive.
        val underflowActual = VoiceAudioRecorder.payloadBytes(32_000, Int.MIN_VALUE)
        if (underflowActual != 32_000) {
            failures += "payloadBytes(32000, Int.MIN_VALUE)=$underflowActual expected=32000 (Int underflow in quietBytes - 6400)"
        }
        assertTrue(
            "VoiceAudioRecorder.payloadBytes math defects: ${failures.joinToString(" | ")}",
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------
    private class GuardModel {
        private var stopped = false
        private var released = false
        var stops = 0
            private set
        var releases = 0
            private set

        fun stopOnce(): Boolean {
            if (stopped) return false
            stopped = true
            stops++
            return true
        }

        fun releaseOnce(): Boolean {
            if (!stopped) {
                stopped = true
                stops++
            }
            if (released) return false
            released = true
            releases++
            return true
        }
    }

    private data class WavExpect(
        val sampleRate: Int,
        val channelMask: Int,
        val encoding: Int,
        val frameBytes: Int,
        val byteRate: Int,
        val dataOffset: Int,
        val dataLength: Int
    )

    private data class WavFixture(
        val bytes: ByteArray,
        val expected: WavExpect?,
        val expectNull: Boolean
    )

    private fun randomPcm(rnd: Random, frames: Int): ByteArray {
        val out = ByteArray(frames * 2)
        val mode = rnd.nextInt(4)
        if (mode == 0) return out
        for (i in 0 until frames) {
            val sample = when {
                mode == 1 && rnd.nextInt(4) == 0 -> rnd.nextInt(-96, 97)
                rnd.nextInt(12) == 0 -> rnd.nextInt(-95, 96)
                else -> rnd.nextInt(-32768, 32768)
            }
            out[i * 2] = (sample and 0xFF).toByte()
            out[i * 2 + 1] = ((sample ushr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun oracleActiveFrames(pcm: ByteArray): Int {
        val totalFrames = pcm.size / 2
        var active = 0
        var windowStart = 0
        while (windowStart < totalFrames) {
            val windowEnd = minOf(windowStart + 480, totalFrames)
            var firstSound = -1
            for (f in windowStart until windowEnd) {
                val at = f * 2
                val sample = (pcm[at].toInt() and 255) or (pcm[at + 1].toInt() shl 8)
                if (sample !in -95..95) {
                    firstSound = f
                    break
                }
            }
            if (firstSound >= 0) active += windowEnd - firstSound
            windowStart = windowEnd
        }
        return active
    }

    private fun expectedKnownCaption(text: String, played: Long, total: Long): String {
        val count = BigInteger.valueOf(played - 1L)
            .multiply(BigInteger.valueOf(text.length.toLong()))
            .divide(BigInteger.valueOf(total))
            .toInt() + 1
        val end = count.coerceIn(1, text.length)
        return text.take(if (end < text.length && text[end - 1].isHighSurrogateChar()) end + 1 else end)
    }

    private fun buildWavFixture(rnd: Random, forceValid: Boolean = false): WavFixture {
        val invalidMode = if (forceValid) 0 else if (rnd.nextInt(4) == 0) rnd.nextInt(1, 5) else 0
        var audioFormat = if (rnd.nextBoolean()) 1 else 3
        var bits = if (audioFormat == 3) 32 else if (rnd.nextBoolean()) 16 else 8
        var channels = 1 + rnd.nextInt(2)
        var sampleRate = listOf(4000, 8000, 16000, 24000, 44100, 48000, 96000, 192000)[rnd.nextInt(8)]
        when (invalidMode) {
            1 -> sampleRate = listOf(3999, 192001, 0, -8000)[rnd.nextInt(4)]
            2 -> channels = listOf(0, 3, -1)[rnd.nextInt(3)]
            3 -> {
                audioFormat = 1
                bits = listOf(24, 0, 7, 15)[rnd.nextInt(4)]
            }
            4 -> {
                audioFormat = 2
                bits = 16
            }
        }

        val out = ByteArrayOutputStream()
        fun ascii(s: String) { out.write(s.toByteArray(Charsets.US_ASCII)) }
        fun u32(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        fun u16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        ascii("RIFF")
        u32(0)
        ascii("WAVE")

        if (rnd.nextBoolean()) {
            val id = if (rnd.nextBoolean()) "JUNK" else "LIST"
            val len = rnd.nextInt(0, 13)
            val payload = rnd.nextBytes(len)
            ascii(id)
            u32(len)
            out.write(payload)
            if (len % 2 == 1) out.write(rnd.nextInt(256))
        }

        val fmtSize = listOf(16, 18, 40, 17, 24)[rnd.nextInt(5)]
        val fmt = ByteArray(fmtSize)
        putShortLE(fmt, 0, audioFormat)
        putShortLE(fmt, 2, channels)
        putIntLE(fmt, 4, sampleRate)
        val safeFrame = channels.coerceAtLeast(0) * (bits.coerceAtLeast(0) / 8)
        putIntLE(fmt, 8, sampleRate * safeFrame)
        putShortLE(fmt, 12, safeFrame)
        putShortLE(fmt, 14, bits)
        for (i in 16 until fmtSize) fmt[i] = rnd.nextInt(256).toByte()
        ascii("fmt ")
        u32(fmtSize)
        out.write(fmt)
        if (fmtSize % 2 == 1) out.write(rnd.nextInt(256))

        val validConfig = invalidMode == 0
        val frame = channels * (bits / 8)
        val dataRawLen = if (validConfig) {
            val blocks = rnd.nextInt(1, 40)
            blocks * frame + rnd.nextInt(0, frame)
        } else {
            rnd.nextInt(0, 80)
        }
        val dataSizeField = if (validConfig) dataRawLen else rnd.nextInt(-1, dataRawLen + 20)
        val rawData = rnd.nextBytes(dataRawLen)
        ascii("data")
        u32(dataSizeField)
        val dataOffset = out.size()
        out.write(rawData)
        if (rnd.nextBoolean()) {
            val trailingLen = rnd.nextInt(0, 10)
            ascii(if (rnd.nextBoolean()) "LIST" else "JUNK")
            u32(trailingLen)
            out.write(rnd.nextBytes(trailingLen))
            if (trailingLen % 2 == 1) out.write(rnd.nextInt(256))
        }
        val bytes = out.toByteArray()
        if (!validConfig) return WavFixture(bytes, null, true)

        val encoding = when {
            audioFormat == 1 && bits == 16 -> 2
            audioFormat == 1 && bits == 8 -> 3
            audioFormat == 3 && bits == 32 -> 4
            else -> error("unexpected valid config")
        }
        val aligned = dataRawLen - dataRawLen % frame
        val expected = WavExpect(
            sampleRate = sampleRate,
            channelMask = if (channels == 1) 4 else 12,
            encoding = encoding,
            frameBytes = frame,
            byteRate = sampleRate * frame,
            dataOffset = dataOffset,
            dataLength = aligned
        )
        return WavFixture(bytes, expected, false)
    }

    private fun validateParsedWav(parsed: Any, bytes: ByteArray) {
        val sampleRate = intField(parsed, "sampleRate")
        val channelMask = intField(parsed, "channelOutMask")
        val encoding = intField(parsed, "encoding")
        val frameBytes = intField(parsed, "frameBytes")
        val byteRate = intField(parsed, "byteRate")
        val dataOffset = intField(parsed, "dataOffset")
        val dataLength = intField(parsed, "dataLength")
        assertTrue("sampleRate out of range: $sampleRate", sampleRate in 4000..192000)
        assertTrue("channelMask invalid: $channelMask", channelMask == 4 || channelMask == 12)
        assertTrue("encoding invalid: $encoding", encoding in 2..4)
        assertTrue("frameBytes must be positive: $frameBytes", frameBytes > 0)
        assertEquals("byteRate must match sampleRate*frameBytes", sampleRate.toLong() * frameBytes.toLong(), byteRate.toLong())
        assertTrue("dataOffset out of bounds: $dataOffset", dataOffset >= 0 && dataOffset <= bytes.size)
        assertTrue("dataLength must be positive: $dataLength", dataLength > 0)
        assertTrue("dataLength must align to frameBytes", dataLength % frameBytes == 0)
        assertTrue(
            "data range exceeds input: offset=$dataOffset length=$dataLength size=${bytes.size}",
            dataOffset.toLong() + dataLength.toLong() <= bytes.size.toLong()
        )
    }

    private fun intField(target: Any, name: String): Int {
        val field = target.javaClass.getDeclaredField(name).apply { isAccessible = true }
        return field.getInt(target)
    }

    private fun allocateInstance(cls: Class<*>): Any {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, cls)
    }

    private fun invokeReflective(target: Any, method: Method, vararg args: Any?): Any? {
        return try {
            method.invoke(target, *args)
        } catch (e: InvocationTargetException) {
            throw e.targetException ?: e
        }
    }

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

    private fun normalizeBoundary(s: String, index: Int): Int {
        if (index <= 0 || index >= s.length) return index.coerceIn(0, s.length)
        if (s[index - 1].isHighSurrogateChar() && s[index].isLowSurrogateChar()) return index + 1
        return index
    }

    private fun safeTakeWellFormed(s: String, max: Int): String {
        if (s.length <= max) return s
        var end = max
        if (end > 0 && s[end - 1].isHighSurrogateChar() && s[end].isLowSurrogateChar()) end--
        return s.substring(0, end)
    }

    private fun removeOneCodePoint(s: String, rnd: Random): String {
        if (s.isEmpty()) return s
        var start = rnd.nextInt(s.length)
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

    private fun insertAtCodePointBoundary(s: String, token: String, rnd: Random): String {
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
                3 -> s + safeTakeWellFormed(seeds[nextInt(seeds.size)], 12)
                4 -> insertAtCodePointBoundary(s, MUTATION_TOKENS[nextInt(MUTATION_TOKENS.size)], this)
                else -> removePrefixCodePoint(s)
            }
        }
        return s
    }

    private fun jsonQuote(s: String): String {
        val sb = StringBuilder(s.length + 8)
        sb.append('"')
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c.code < 0x20 || c.code > 0x7e -> sb.append("\\u").append(hex4(c.code))
                else -> sb.append(c)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private fun display(s: String): String {
        val prefix = s.take(100)
        val sb = StringBuilder()
        for (c in prefix) {
            when {
                c == '\u0000' -> sb.append("\\0")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c.code < 0x20 || c.code == 0x7f || c.code in 0xD800..0xDFFF ->
                    sb.append("\\u").append(hex4(c.code))
                else -> sb.append(c)
            }
        }
        if (s.length > 100) sb.append("...(len=").append(s.length).append(')')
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

    private fun putShortLE(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun getIntLE(src: ByteArray, offset: Int): Int =
        (src[offset].toInt() and 0xFF) or
            ((src[offset + 1].toInt() and 0xFF) shl 8) or
            ((src[offset + 2].toInt() and 0xFF) shl 16) or
            ((src[offset + 3].toInt() and 0xFF) shl 24)

    private fun readIntLE(src: ByteArray, offset: Int): Int = getIntLE(src, offset)

    private fun readUShortLE(src: ByteArray, offset: Int): Int =
        (src[offset].toInt() and 0xFF) or ((src[offset + 1].toInt() and 0xFF) shl 8)

    companion object {
        private val MUTATION_TOKENS = listOf(
            "\u0000", "\u0001", "\u001f", "\u007f", " ", "\t", "\n", "\r", "/", "\\", "..", "../",
            "?", "#", "&", "=", "%", "+", "@", ":", "[", "]", "<", ">", "*", "_", "`", "~",
            "😀", "中文", "\u200f", "\u202e", "https://", "http://", "\"", "'", "{", "}",
            "，", "。", "！", "？", "；", "、"
        )
    }
}
