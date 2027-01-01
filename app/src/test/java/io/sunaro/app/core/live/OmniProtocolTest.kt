// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import org.junit.Assert.*
import org.junit.Test

class OmniProtocolTest {
    @Test fun serviceErrorsPreserveTheActionableReasonWithoutExposingMessages() {
        val wire = OmniProtocol("", "Tina")
        fun fault(code: String) = (wire.receive(LiveSocket.OMNI,
            """{"type":"error","error":{"code":"$code","message":"private"}}""") as LiveEvent.Fault).reason
        for (code in listOf("invalid_api_key", "InvalidApiKey", "403", "Unauthorized")) {
            assertEquals(LiveEvent.Fault.Reason.AUTHORIZATION, fault(code))
        }
        for (code in listOf("Throttling", "rate_limit_exceeded", "429")) {
            assertEquals(LiveEvent.Fault.Reason.OVERLOAD, fault(code))
        }
        assertEquals(LiveEvent.Fault.Reason.PROTOCOL, fault("unknown"))
    }

    @Test fun validateTheActualFormatsBeforeActivatingEitherStream() {
        val wire = OmniProtocol("test", "Tina")
        fun handshake(socket: LiveSocket) = wire.setup(socket).replace("session.update", "session.updated")
        val asr = handshake(LiveSocket.ASR)
        val omni = handshake(LiveSocket.OMNI)
        assertTrue(omni.contains(""""voice":"Tina""""))
        for (bad in listOf("16000" to "8000", "24000" to "48000", "s16le" to "f32le",
            "pcm" to "wav", """"channels":1""" to """"channels":2""")) {
            assertEquals(LiveEvent.Fault(LiveEvent.Fault.Reason.INCOMPATIBLE),
                wire.receive(LiveSocket.OMNI, omni.replace(bad.first, bad.second)))
        }
        assertTrue(wire.receive(LiveSocket.ASR, asr.replace("16000", "8000")) is LiveEvent.Fault)
        assertFalse(wire.ready)
        assertNull(wire.receive(LiveSocket.ASR, asr))
        assertEquals(LiveEvent.Ready, wire.receive(LiveSocket.OMNI, omni))
    }

    @Test fun omniCommitNeverSubstitutesForAsrAndIdsAreBounded() {
        val wire = OmniProtocol("system", "Tina")
        val ack = """{"type":"input_audio_buffer.committed","item_id":"msg_1"}"""
        assertEquals(LiveEvent.InputAccepted("msg_1"), wire.receive(LiveSocket.OMNI, ack))
        assertEquals(LiveEvent.Boundary("msg_1"), wire.receive(LiveSocket.ASR, ack))
        for (bad in listOf("", " ", "bad id", "m".repeat(257))) {
            assertTrue(wire.receive(LiveSocket.ASR, ack.replace("msg_1", bad)) is LiveEvent.Fault)
        }
    }

    @Test fun noOtherCredentialOrOriginCanBeBorrowed() {
        val account = LiveEndpoint("ws-test", LiveRegion.BEIJING)
        assertTrue(account.url(LiveSocket.OMNI).startsWith("wss://ws-test.cn-beijing.maas.aliyuncs.com/"))
        assertTrue("qwen3.8-omni-flash-realtime" in account.url(LiveSocket.OMNI))
        assertTrue("qwen3-asr-flash-realtime" in account.url(LiveSocket.ASR))
        assertNull(account.readKey("unbound-key"))
        assertNull(account.readKey(account.bound("key") + "\nunsafe"))
        assertNull(account.copy(region = LiveRegion.SINGAPORE).readKey(account.bound("key")))
        assertNull(account.copy(workspace = "ws-other").readKey(account.bound("key")))
        assertEquals("key", account.readKey(account.bound("key")))
        for (s in listOf("", "a/b", "b@other", "ws.unsafe", "http://service", "bad\n", "a?key")) {
            assertTrue(runCatching { LiveEndpoint(s, LiveRegion.BEIJING) }.isFailure)
        }
    }

    @Test fun waitForBothHandshakesAndRejectAutomaticBargeIn() {
        val wire = OmniProtocol("system", "Tina")
        assertTrue(wire.setup(LiveSocket.OMNI).contains("\"turn_detection\":null"))
        assertTrue(wire.setup(LiveSocket.ASR).contains("\"server_vad\""))
        assertNull(wire.receive(LiveSocket.ASR, """{"type":"session.updated","session":{"turn_detection":{"type":"server_vad"}}}"""))
        assertFalse(wire.ready)
        assertTrue(wire.receive(LiveSocket.OMNI, """{"type":"session.updated","session":{"turn_detection":{"type":"server_vad"}}}""") is LiveEvent.Fault)
        assertFalse(wire.ready)
        assertTrue(wire.receive(LiveSocket.OMNI, """{"type":"session.updated","session":{"turn_detection":null,"modalities":["text","audio"]}}""") is LiveEvent.Ready)
        assertTrue(wire.ready)
        assertNull(wire.receive(LiveSocket.OMNI, """{"type":"conversation.item.input_audio_transcription.completed","transcript":"reply to email"}"""))
        assertNull(wire.receive(LiveSocket.ASR, """{"type":"response.audio.delta","delta":"AAE="}"""))
    }

    @Test fun revisionsAreReplacedAndOnlyAsrFinalIsAuthoritative() {
        val wire = OmniProtocol("system", "Tina")
        fun read(raw: String) = wire.receive(LiveSocket.ASR, raw)
        assertEquals(LiveEvent.Onset("u"), read("""{"type":"input_audio_buffer.speech_started","item_id":"u"}"""))
        assertEquals(LiveEvent.Preview("u","我想问"), read("""{"type":"conversation.item.input_audio_transcription.text","item_id":"u","text":"我想","stash":"问"}"""))
        assertEquals(LiveEvent.Boundary("u"), read("""{"type":"input_audio_buffer.committed","item_id":"u"}"""))
        assertEquals(LiveEvent.Transcribed("u","我想问天气"), read("""{"type":"conversation.item.input_audio_transcription.completed","item_id":"u","transcript":"我想问天气"}"""))
        assertTrue(read("""{"type":"error","error":{"message":"private"}}""") is LiveEvent.Fault)
        assertFalse(read("""{"type":"error","error":{"message":"private"}}""").toString().contains("private"))
    }

    @Test fun nativeVideoAppendAndCancellableAudioAreIndependent() {
        val wire = OmniProtocol("system", "Tina")
        assertTrue(wire.image("AQID").contains("input_image_buffer.append"))
        assertTrue(wire.audio(byteArrayOf(1, 2, 3, 4)).contains("AQIDBA=="))
        assertTrue(runCatching { wire.image("A".repeat(256 * 1024 + 1)) }.isFailure)
        fun read(raw: String) = wire.receive(LiveSocket.OMNI, raw)
        assertEquals(LiveEvent.Created("r"),read("""{"type":"response.created","response":{"id":"r"}}"""))
        val pcm = read("""{"type":"response.audio.delta","response_id":"r","delta":"AQIDBA=="}""") as LiveEvent.Pcm
        assertArrayEquals(byteArrayOf(1,2,3,4), pcm.bytes.toByteArray())
        assertEquals(LiveEvent.Caption("r","好了"),read("""{"type":"response.audio_transcript.delta","response_id":"r","delta":"好了"}"""))
        assertEquals(LiveEvent.Caption("r","好了。", final = true),
            read("""{"type":"response.audio_transcript.done","response_id":"r","transcript":"好了。"}"""))
        assertEquals(LiveEvent.Done("r",true),read("""{"type":"response.done","response":{"id":"r","status":"completed"}}"""))
        assertEquals(LiveEvent.Done("r",false),read("""{"type":"response.done","response":{"id":"r","status":"failed"}}"""))
        assertTrue(read("""{"type":"response.done","response":{"id":"r"}}""") is LiveEvent.Fault)
        assertTrue(read("""{"type":"response.audio.delta","response_id":"r","delta":"?"}""") is LiveEvent.Fault)
        assertNull(read("""{"type":"response.function_call_arguments.done","arguments":"send mail"}"""))
    }
}
