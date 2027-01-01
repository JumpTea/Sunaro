// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import org.junit.Assert.*
import org.junit.Test

import okhttp3.*
import okio.ByteString
import java.io.IOException

class LiveTransportTest {
    private class Socket(val req: Request, val events: WebSocketListener) : WebSocket {
        val writes = mutableListOf<String>()
        var queued = 0L
        var dead = false
        override fun request() = req
        override fun queueSize() = queued
        override fun send(text: String) = !dead && writes.add(text)
        override fun send(bytes: ByteString) = error("unexpected binary")
        override fun close(code: Int, reason: String?) = false
        override fun cancel() { dead = true }
        fun open() = events.onOpen(this, Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
            .code(101).message("switching").build())
        fun post(body: String) = events.onMessage(this, body)
    }
    private val connections = mutableListOf<Socket>()
    private val events = mutableListOf<LiveEvent>()
    private val endpoint = LiveEndpoint("unit-test", LiveRegion.BEIJING)
    private val wire = OmniProtocol("instructions", "Tina")
    private val transport = LiveTransport(wire, events::add, object : WebSocket.Factory {
        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket =
            Socket(request, listener).also { connections.add(it) }
    })

    @Test fun wrongRegionCredentialNeverOpensASocket() {
        transport.open(endpoint, endpoint.copy(region = LiveRegion.SINGAPORE).bound("fake"))
        assertTrue(connections.isEmpty())
        assertEquals(listOf(LiveEvent.Fault(LiveEvent.Fault.Reason.AUTHORIZATION)), events)
    }

    @Test fun bothConnectionsMustAcknowledgeAndASingleFailureEndsTheEntireSession() {
        transport.open(endpoint, endpoint.bound("fake"))
        assertEquals(2, connections.size)
        for (socket in connections) {
            assertEquals(endpoint.host, socket.req.url.host)
            assertEquals("Bearer " + "fake", socket.req.header("Authorization"))
            assertFalse(socket.req.url.toString().contains("fake"))
            socket.open()
            assertTrue("session.update" in socket.writes.single())
        }
        val (omni, asr) = connections
        omni.post("""{"type":"session.updated","session":{"turn_detection":null,"modalities":["text","audio"]}}""")
        assertTrue(events.isEmpty())
        asr.post("""{"type":"session.updated","session":{"turn_detection":{"type":"server_vad"}}}""")
        assertEquals(listOf(LiveEvent.Ready), events)
        assertTrue(transport.send(LiveSocket.ASR, "audio"))
        assertEquals("audio", asr.writes.last())
        assertEquals(1, omni.writes.size)
        omni.queued = 2_000_000L
        assertFalse(transport.send(LiveSocket.OMNI, "no more"))
        asr.events.onFailure(asr, IOException("sensitive"), null)
        assertTrue(connections.all { it.dead })
        omni.post("""{"type":"response.created","response":{"id":"expired"}}""")
        assertEquals(2, events.size)
        assertFalse(events.toString().contains("sensitive"))
        assertFalse(transport.send(LiveSocket.ASR, "late"))
    }

    @Test fun lockBeforeOpenMakesLateHandshakesAndFramesInert() {
        transport.open(endpoint, endpoint.bound("fake"))
        transport.close()
        connections.forEach {
            it.open()
            assertTrue(it.writes.isEmpty())
            assertTrue(it.dead)
        }
        assertTrue(events.isEmpty())
    }

    @Test fun aWriteRacingAClosedSocketReportsOneNetworkFailureAcrossBothLinks() {
        transport.open(endpoint, endpoint.bound("fake"))
        connections.forEach { it.open() }
        connections.first().dead = true
        assertFalse(transport.send(LiveSocket.OMNI, "audio"))
        connections.last().events.onFailure(connections.last(), IOException(), null)
        assertEquals(LiveEvent.Fault.Reason.NETWORK, transport.failure)
        assertEquals(listOf(LiveEvent.Fault(LiveEvent.Fault.Reason.NETWORK)), events)
        assertTrue(connections.all { it.dead })
    }

    @Test fun explicitMuteReplacesOnlyRecognitionAndFencesCallbacksFromTheOldSocket() {
        transport.open(endpoint, endpoint.bound("fake"))
        val (omni, old) = connections
        connections.forEach { it.open() }
        val ready = """{"type":"session.updated","session":{"turn_detection":{"type":"server_vad"}}}"""
        omni.post("""{"type":"session.updated","session":{"turn_detection":null,"modalities":["text","audio"]}}""")
        old.post(ready)
        assertEquals(listOf(LiveEvent.Ready), events)
        transport.pauseRecognition()
        transport.pauseRecognition()
        assertTrue(old.dead)
        assertFalse(omni.dead)
        assertFalse(transport.send(LiveSocket.ASR, "while muted"))
        omni.post("""{"type":"response.audio_transcript.delta","response_id":"r","delta":"ok"}""")
        assertEquals(LiveEvent.Caption("r", "ok"), events.last())
        val id = requireNotNull(transport.resumeRecognition())
        assertNull(transport.resumeRecognition())
        assertEquals(3, connections.size)
        old.post(ready)
        old.post("""{"type":"input_audio_buffer.speech_started","item_id":"old"}""")
        old.events.onClosing(old, 1001, "retired")
        old.events.onFailure(old, IOException(), null)
        assertNull(transport.failure)
        assertEquals(2, events.size)
        val fresh = connections.last()
        assertEquals(old.req.url, fresh.req.url)
        fresh.open()
        fresh.post(ready)
        fresh.post(ready)
        assertEquals(LiveEvent.RecognitionReady(id), events.last())
        assertEquals(3, events.size)
        assertTrue(transport.send(LiveSocket.ASR, "fresh"))
        assertEquals("fresh", fresh.writes.last())
        transport.pauseRecognition()
        transport.close()
        assertNull(transport.resumeRecognition())
    }
}
