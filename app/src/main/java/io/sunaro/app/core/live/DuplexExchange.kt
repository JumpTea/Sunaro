// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import io.sunaro.app.core.voice.PcmPreRoll

/**
 * One event loop owns both streams. ASR has its own segmentation. A complete user
 * utterance freezes the current Omni input before async tool routing begins.
 * A cancelled response may still have no server ID, so keep it in the queue until
 * response.done. Never attribute a late packet to the next turn.
 */
internal class DuplexExchange(
    private val wire: OmniProtocol,
    private val send: (LiveSocket, String) -> Boolean,
    private val onTurn: (SpokenTurn) -> Unit,
    private val onOutput: (LiveEvent) -> Unit
) {
    private class Reply(var id: String? = null, var cancelled: Boolean = false, var idleSince: Long? = null)

    private val speech = LiveUtterances()
    private val commits = ArrayDeque<String>()
    private val accepted = mutableSetOf<String>()
    private val responses = mutableSetOf<String>()
    private var committedSince: Long? = null
    private var reply: Reply? = null
    private var candidate: String? = null
    private var next: String? = null
    private var live = false
    private var closed = false
    private var muted = false
    private var hasAudio = false
    private var hasImage = false
    private var lastFrame: Long? = null
    private var silentBytes = 0
    private var mutedFrames = 0
    private val leadIn = PcmPreRoll(25_600) // 800 ms at 16 kHz. ASR onset travels over a second socket.
    var playing: String = ""
        set(value) {
            if (!closed && value.isEmpty() && field.isNotEmpty()) speech.playbackEnded(field)
            field = value
        }
    val partial get() = speech.partial

    private fun write(message: String, socket: LiveSocket = LiveSocket.OMNI): Boolean {
        if (!live || closed) return false
        if (send(socket, message)) return true
        fault(LiveEvent.Fault(LiveEvent.Fault.Reason.OVERLOAD))
        return false
    }

    fun input(bytes: ByteArray): Boolean {
        if (!live || closed || muted || bytes.isEmpty()) return false
        val encoded = wire.audio(bytes)
        if (!write(encoded) || !write(encoded, LiveSocket.ASR)) return false
        hasAudio = true
        if (speech.pending) {
            silentBytes = 0
        } else {
            leadIn.append(bytes)
            silentBytes += bytes.size
            // With live vision, rotate immediately BEFORE the next picture. A
            // clear immediately after a frame can leave the next spoken request
            // without its image. Bound the wait if the visual source disappears.
            if (silentBytes >= if (hasImage) MAX_WAIT_BYTES else ROLLOVER_BYTES) rollAudio()
        }
        return !closed
    }

    fun picture(base64: String, capturedAt: Long, now: Long): Boolean {
        if (!live || closed || now - capturedAt !in 0L..1_500L ||
            base64.length !in 1..OmniProtocol.MAX_IMAGE_CHARS ||
            lastFrame?.let { capturedAt - it < 1_000L } == true) return false
        // Muted video transmits no microphone samples. The server requires PCM
        // before a frame, so supply generated silence when the mic is closed.
        if (muted && mutedFrames >= 12) clearBuffer()
        if (!muted && !speech.pending && silentBytes >= ROLLOVER_BYTES) rollAudio()
        if (!hasAudio) {
            if (!muted || !write(wire.audio(ByteArray(3_200)))) return false
            hasAudio = true
        }
        if (!write(wire.image(base64))) return false
        hasImage = true
        if (muted) mutedFrames++
        lastFrame = capturedAt
        return true
    }

    fun mute(value: Boolean) {
        if (closed || value == muted) return
        muted = value
        speech.reset()
        clearBuffer()
    }

    private fun rollAudio() {
        // VAD onset can arrive after the first audible word. Re-send this
        // short prefix to manual Omni input only, never to ASR.
        val tail = leadIn.snapshot()
        clearBuffer()
        try { hasAudio = tail.isNotEmpty() && write(wire.audio(tail)) }
        finally { tail.fill(0) }
    }

    private fun clearBuffer() {
        if (live && !closed && hasAudio) write(wire.clear())
        hasAudio = false
        hasImage = false
        leadIn.clear()
        mutedFrames = 0
        silentBytes = 0
    }

    fun receive(event: LiveEvent) {
        if (closed) return
        when (event) {
            is LiveEvent.Fault -> fault(event)
            LiveEvent.Ready -> if (!live) {
                live = true
                onOutput(event)
            }
            else -> if (live) process(event)
        }
    }

    private fun process(event: LiveEvent) {
        val current = reply
        when (event) {
            is LiveEvent.InputAccepted -> if (commits.isNotEmpty() && accepted.add(event.id)) {
                commits.removeFirst()
                committedSince = null
                flush()
            }
            is LiveEvent.Created -> if (current != null && current.id == null && responses.add(event.id)) {
                current.id = event.id
                if (current.cancelled) write(wire.cancel()) else deliver(current, event)
            }
            is LiveEvent.Pcm -> if (current?.id == event.id && !current.cancelled) deliver(current, event)
            is LiveEvent.Caption -> if (current?.id == event.id && !current.cancelled) deliver(current, event)
            is LiveEvent.Done -> if (current?.id == event.id) {
                reply = null
                if (!current.cancelled) onOutput(event)
                flush()
            }
            is LiveEvent.Onset -> if (!muted) {
                speech.started(event.id, playing)
                leadIn.clear()
            }
            is LiveEvent.Preview -> if (!muted) speech.preview(event.id, event.text)
            is LiveEvent.Boundary -> if (!muted && speech.expectsCommit(event.id)) {
                dispatch(speech.committed(event.id, playing))
            }
            is LiveEvent.Transcribed -> if (!muted && speech.expectsFinal(event.id)) {
                dispatch(speech.completed(event.id, event.text, playing))
            }
            else -> Unit
        }
    }

    private fun dispatch(turn: SpokenTurn?) {
        if (turn == null) {
            if (!speech.pending) clearBuffer()
            return
        }
        interrupt()
        if (commits.size >= 12) return fault(LiveEvent.Fault(LiveEvent.Fault.Reason.NETWORK))
        commits.addLast(turn.id)
        if (!write(wire.commit())) return
        silentBytes = 0
        hasAudio = false
        hasImage = false
        leadIn.clear()
        candidate = turn.id
        onTurn(turn)
    }

    private fun deliver(current: Reply, event: LiveEvent) {
        current.idleSince = null
        onOutput(event)
    }

    /** A healthy WebSocket can still lose response.done. Do not replay a turn
     * or let an unacknowledged cancel permanently block the next reply. */
    fun checkTimeout(now: Long) {
        if (closed) return
        when (speech.checkTimeout(now)) {
            LiveUtterances.Timeout.STALLED -> return fault(LiveEvent.Fault(LiveEvent.Fault.Reason.NETWORK))
            LiveUtterances.Timeout.ABANDONED -> clearBuffer()
            LiveUtterances.Timeout.NONE -> Unit
        }
        if (commits.isNotEmpty()) {
            val first = committedSince ?: now.also { committedSince = it }
            if (now - first >= 8_000L) return fault(LiveEvent.Fault(LiveEvent.Fault.Reason.NETWORK))
        }
        val pending = reply ?: return
        val since = pending.idleSince ?: now.also { pending.idleSince = it }
        val limit = if (pending.cancelled) 6_000L else 30_000L
        if (now - since >= limit) fault(LiveEvent.Fault(LiveEvent.Fault.Reason.NETWORK))
    }

    fun interrupt() {
        candidate = null
        next = null
        reply?.takeUnless { it.cancelled }?.let {
            it.cancelled = true
            it.idleSince = null
            // The provider rejects cancellation before a response exists.
            // Suppress playback immediately and cancel on response.created.
            if (it.id != null) write(wire.cancel())
        }
    }

    fun answer(turnId: String) {
        if (closed || !live || candidate != turnId) return
        candidate = null
        next = turnId
        flush()
    }

    private fun flush() {
        if (next == null || reply != null || commits.isNotEmpty() || closed) return
        next = null
        reply = Reply()
        write(wire.respond())
    }

    private fun fault(failure: LiveEvent.Fault) {
        if (closed) return
        close()
        onOutput(failure)
    }

    fun close() {
        closed = true
        live = false
        leadIn.clear()
        speech.reset()
        playing = ""
        commits.clear()
        accepted.clear()
        responses.clear()
        candidate = null
        reply = null
        next = null
    }

    private companion object {
        const val ROLLOVER_BYTES = 32_000 * 12
        const val MAX_WAIT_BYTES = ROLLOVER_BYTES + 32_000 * 2
    }
}
