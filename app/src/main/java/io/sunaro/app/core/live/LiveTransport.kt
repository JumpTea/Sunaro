// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import io.sunaro.app.core.store.CoreHttp
import java.util.EnumMap
import java.util.concurrent.TimeUnit
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/** A wire pair belongs to a single unlocked media epoch. No retries or redirected credentials. */
internal class LiveTransport(
    private val protocol: OmniProtocol,
    private val deliver: (LiveEvent) -> Unit,
    private val factory: WebSocket.Factory = CoreHttp.shared.newBuilder()
        .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
        .pingInterval(15, TimeUnit.SECONDS).build()
) : AutoCloseable {
    private val sockets = EnumMap<LiveSocket, WebSocket>(LiveSocket::class.java)
    private var closed = false
    private var opened = false
    private var pausedRecognition: Request? = null
    private var recognitionGeneration = 0L
    @Volatile var failure: LiveEvent.Fault.Reason? = null
        private set

    @Synchronized fun open(endpoint: LiveEndpoint, bound: String?) {
        if (closed || opened) return
        opened = true
        val key = endpoint.readKey(bound) ?: return fail(LiveEvent.Fault.Reason.AUTHORIZATION)
        try {
            for (stream in LiveSocket.entries) {
                if (closed) return
                val request = Request.Builder()
                    .url(endpoint.url(stream))
                    .header("Authorization", "Bearer $key")
                    .build()
                val socket = factory.newWebSocket(request, Listener(stream))
                if (closed) socket.cancel() else sockets[stream] = socket
            }
        } catch (_: Exception) {
            fail(LiveEvent.Fault.Reason.NETWORK)
        }
    }

    @Synchronized fun send(stream: LiveSocket, message: String): Boolean {
        if (closed) return false
        val socket = sockets[stream] ?: return false
        // Do not deliver minutes-old input after a network stall.
        if (socket.queueSize() > 512L * 1024) return false
        if (socket.send(message)) return true
        fail(LiveEvent.Fault.Reason.NETWORK)
        return false
    }

    /** The VAD service does not offer a buffer-clear event. Retire only that socket
     * on explicit mute so an unfinished instruction cannot survive unmuting. */
    @Synchronized fun pauseRecognition() {
        if (closed) return
        val previous = sockets.remove(LiveSocket.ASR) ?: return
        recognitionGeneration++
        pausedRecognition = previous.request()
        protocol.resetRecognition()
        previous.cancel()
    }

    @Synchronized fun resumeRecognition(): Long? {
        val request = pausedRecognition ?: return null
        if (closed) return null
        pausedRecognition = null
        try {
            val fresh = factory.newWebSocket(request, Listener(LiveSocket.ASR))
            if (closed) fresh.cancel() else sockets[LiveSocket.ASR] = fresh
        } catch (_: Exception) {
            fail(LiveEvent.Fault.Reason.NETWORK)
        }
        return recognitionGeneration
    }

    private inner class Listener(private val socket: LiveSocket) : WebSocketListener() {
        private val generation = recognitionGeneration
        private fun current() = !closed && (socket != LiveSocket.ASR || generation == recognitionGeneration)
        private fun failed(reason: LiveEvent.Fault.Reason) = synchronized(this@LiveTransport) {
            if (current()) fail(reason)
        }

        override fun onOpen(webSocket: WebSocket, response: Response) {
            synchronized(this@LiveTransport) {
                if (!current()) return
                if (!webSocket.send(protocol.setup(socket))) fail(LiveEvent.Fault.Reason.NETWORK)
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            synchronized(this@LiveTransport) {
                if (!current()) return
                when (val event = protocol.receive(socket, text)) {
                    null -> Unit
                    is LiveEvent.Fault -> fail(event.reason)
                    LiveEvent.Ready -> deliver(if (generation == 0L) event else LiveEvent.RecognitionReady(generation))
                    else -> deliver(event)
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (bytes.size > 2 * 1024 * 1024) failed(LiveEvent.Fault.Reason.OVERLOAD)
            else onMessage(webSocket, bytes.utf8())
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            failed(when (response?.code) {
                401, 403 -> LiveEvent.Fault.Reason.AUTHORIZATION
                400, 404 -> LiveEvent.Fault.Reason.INCOMPATIBLE
                429 -> LiveEvent.Fault.Reason.OVERLOAD
                else -> LiveEvent.Fault.Reason.NETWORK
            })
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) =
            failed(LiveEvent.Fault.Reason.NETWORK)

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) =
            failed(LiveEvent.Fault.Reason.NETWORK)
    }

    @Synchronized private fun fail(reason: LiveEvent.Fault.Reason) {
        if (closed) return
        failure = reason
        close()
        deliver(LiveEvent.Fault(reason))
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        pausedRecognition = null
        sockets.values.forEach { it.cancel() }
        sockets.clear()
    }
}
