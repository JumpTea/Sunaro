// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import io.sunaro.app.core.live.LiveEvent.Fault.Reason
import io.sunaro.app.core.voice.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow

internal interface LiveMediaEvents {
    fun allowed(): Boolean
    fun connected(duplex: Boolean)
    fun duplexChanged(duplex: Boolean)
    fun reconnecting()
    fun preview(text: String, energy: Float)
    fun transcribing(active: Boolean) {}
    fun heard(turn: SpokenTurn)
    fun interrupted() {}
    fun caption(text: String, finished: Boolean)
    fun speechFailed()
    fun unavailable(reason: Reason)
    fun suspended()
    fun silent()
}

/** One focus owner per call. A lock, focus loss or route change invalidates both sockets. */
internal class LiveMedia(
    private val context: Context,
    private val policy: LiveMediaPolicy,
    private val endpoint: LiveEndpoint,
    private val credentials: () -> String?,
    private val instructions: () -> String,
    private val voice: String,
    private val events: LiveMediaEvents
) : AutoCloseable {
    private val audio = context.getSystemService(AudioManager::class.java)!!
    private val recorder = VoiceAudioRecorder(context)
    private val native = SunaroNativeSpeech(context, communication = true, onDeviceOnly = true)
    private val focus = MutableStateFlow(VoiceLiveState())
    private var link: Link? = null
    private var closed = false
    private var owner: Job? = null
    val fullDuplex get() = policy.duplex()

    private val recovery = LiveRecovery()

    suspend fun run() = withContext(Dispatchers.Main.immediate + CallAudioScope) {
        if (closed || owner != null) return@withContext
        owner = currentCoroutineContext().job
        try {
            VoiceAudioSession(context, audio, focus) {
                disconnect()
                if (!closed) events.suspended()
            }.run {
                coroutineScope {
                    ensureActive()
                    if (closed || !events.allowed()) return@coroutineScope
                    policy.headset = audio.usesHeadphones()
                    policy.echoCancellation = false
                    while (!closed && isActive && events.allowed()) {
                        val key = withContext(Dispatchers.IO) { credentials() }
                        ensureActive()
                        if (closed || !events.allowed()) break
                        val active = Link(this)
                        link = active
                        val reason = try { active.listen(key) ?: Reason.AUDIO }
                        finally { if (link === active) disconnect() }
                        if (closed || !isActive || !events.allowed()) break
                        val backoff = recovery.retryAfter(reason, SystemClock.elapsedRealtime())
                        if (backoff == null) {
                            fail(reason)
                            break
                        }
                        events.reconnecting()
                        delay(backoff)
                    }
                }
            }
            if (!closed && isActive && events.allowed()) {
                fail(if (focus.value.paused) Reason.FOCUS else Reason.AUDIO)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (events.allowed()) fail(Reason.AUDIO)
        } finally {
            disconnect()
            owner = null
        }
    }

    fun mute(value: Boolean) {
        policy.muted = value
        link?.refresh()
    }

    fun mode(words: String): Boolean {
        val accepted = policy.accept(words)
        link?.refresh()
        return accepted
    }

    fun video(value: Boolean) {
        policy.video = value
        events.duplexChanged(policy.duplex())
        link?.refresh()
    }

    fun picture(base64: String, at: Long) =
        link?.takeIf { !closed && events.allowed() }?.exchange?.picture(base64, at, SystemClock.elapsedRealtime()) == true

    fun answer(id: String) { link?.exchange?.answer(id) }
    fun speak(text: String) { link?.speak(text) }

    suspend fun readSegments(segments: kotlinx.coroutines.channels.ReceiveChannel<String>, valid: () -> Boolean) {
        val current = link ?: return
        policy.playing = true
        current.refresh()
        val spoken = StringBuilder()
        var audible = true
        try {
            for (part in segments) {
                if (!valid() || link !== current) return
                val prefix = spoken.toString()
                if (audible) {
                    audible = native.readLocally(part) { chunk ->
                        if (valid() && link === current) current.postCaption(prefix + chunk)
                    }
                    if (!audible && valid() && link === current) events.silent()
                }
                if (!valid() || link !== current) return
                spoken.append(part)
                events.caption(spoken.toString(), false)
            }
            if (valid() && spoken.isNotEmpty()) events.caption(spoken.toString(), true)
        } finally {
            if (link === current && valid()) {
                current.exchange.playing = ""
                policy.playing = false
                current.refresh()
            }
        }
    }

    fun interrupt() {
        link?.run {
            exchange.interrupt()
            silence()
            refresh()
        }
    }

    private fun disconnect() {
        val old = link
        link = null
        policy.ready = false
        policy.playing = false
        policy.echoCancellation = false
        old?.dispose()
        recorder.stopPcm()
        native.stopPlayback()
    }

    private fun fail(reason: Reason) {
        if (closed) return
        close()
        events.unavailable(reason)
    }

    override fun close() {
        if (closed) return
        closed = true
        owner?.cancel()
        disconnect()
        native.releaseAll()
    }

    /** All mutation runs on Main. The OkHttp threads only post immutable, bounded events. */
    private inner class Link(private val scope: CoroutineScope) {
        private val inbound = Channel<LiveEvent>(192)
        private val protocol = OmniProtocol(instructions(), voice)
        private val connection = LiveTransport(protocol, { packet ->
            if (inbound.trySend(packet).isFailure) inbound.close(IllegalStateException("Live backlog"))
        })
        val exchange = DuplexExchange(protocol, connection::send, { turn ->
            silence()
            refresh()
            if (valid()) events.heard(turn)
        }, ::output)

        fun postCaption(text: String) {
            val seq = generation
            scope.launch(Dispatchers.Main.immediate) {
                if (valid() && seq == generation && policy.playing && text.length > exchange.playing.length) {
                    exchange.playing = text
                    events.caption(text, false)
                }
            }
        }

        private var mic: Job? = null
        private var speaker: Job? = null
        private var playback: LivePlayback? = null
        private var generation = 0L
        private var level = 0f
        private var lastLevelAt = 0L
        private val openingMic = LiveMicBuffer()
        private var terminalReason: Reason? = null
        private fun valid() = terminalReason == null && !closed && link === this && scope.isActive && events.allowed()

        suspend fun listen(key: String?): Reason? {
            connection.open(endpoint, key)
            val timeout = scope.launch {
                val opened = SystemClock.elapsedRealtime()
                while (isActive && valid()) {
                    delay(1_000)
                    val now = SystemClock.elapsedRealtime()
                    if (valid() && (!policy.ready && now - opened >= 20_000 || openingMic.expired(now)))
                        terminate(Reason.NETWORK)
                    else if (valid()) {
                        val before = exchange.partial
                        exchange.checkTimeout(now)
                        if (valid() && before != exchange.partial) events.preview(exchange.partial, level)
                    }
                }
            }
            try {
                for (packet in inbound) {
                    if (!valid()) break
                    val failure = connection.failure
                    if (failure != null) {
                        terminate(failure)
                        break
                    }
                    if (packet is LiveEvent.RecognitionReady) {
                        openingMic.complete(packet.generation) { bytes ->
                            if (valid() && policy.capture) {
                                exchange.mute(false)
                                for (i in bytes.indices step 3_200) {
                                    val chunk = bytes.copyOfRange(i, minOf(i + 3_200, bytes.size))
                                    try { if (!exchange.input(chunk)) break } finally { chunk.fill(0) }
                                }
                            }
                        }
                        refresh()
                        continue
                    }
                    val before = exchange.partial
                    exchange.receive(packet)
                    if (before != exchange.partial && valid()) events.preview(exchange.partial, level)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                terminate(Reason.PROTOCOL)
            } finally { timeout.cancel() }
            return terminalReason
        }

        fun refresh() {
            if (!valid()) return
            val active = policy.capture
            if (policy.ready && policy.muted) {
                openingMic.clear()
                connection.pauseRecognition()
            } else if (policy.ready && active) {
                connection.resumeRecognition()?.let { openingMic.start(it, SystemClock.elapsedRealtime()) }
            }
            exchange.mute(!active || openingMic.pending)
            if (!active) {
                openingMic.discardAudio()
                mic?.cancel()
                mic = null
                recorder.stopPcm()
                level = 0f
                events.preview("", level)
                return
            }
            if (mic?.isActive == true) return
            mic = scope.launch {
                try {
                    recorder.streamPcm(onStarted = { enabled ->
                        // Availability is only a device capability. Creation or
                        // activation can still fail for this AudioRecord session.
                        val headphones = audio.usesHeadphones()
                        withContext(Dispatchers.Main.immediate) {
                            if (valid()) {
                                policy.headset = headphones
                                policy.echoCancellation = enabled
                                events.duplexChanged(policy.duplex())
                                if (!policy.capture) refresh()
                            }
                        }
                    }) { pcm, rms ->
                        withContext(Dispatchers.Main.immediate) {
                            if (valid() && policy.capture) {
                                if (!openingMic.pending) exchange.input(pcm)
                                else if (!openingMic.append(pcm)) terminate(Reason.NETWORK)
                                level = rms
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastLevelAt >= 100) {
                                    lastLevelAt = now
                                    if (valid()) events.preview(exchange.partial, level)
                                }
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (isActive && valid()) fail(Reason.AUDIO)
                }
            }
        }

        private fun output(event: LiveEvent) {
            if (!valid()) return
            when (event) {
                LiveEvent.Ready -> {
                    recovery.connected(SystemClock.elapsedRealtime())
                    policy.ready = true
                    events.connected(policy.duplex())
                    refresh()
                }
                is LiveEvent.Fault -> terminate(connection.failure ?: event.reason)
                is LiveEvent.Created -> {
                    val output = LivePlayback(event.id)
                    playback = output
                    play { notify ->
                        output.play(notify)
                        output.words
                    }
                }
                is LiveEvent.Caption -> {
                    val current = playback ?: return
                    if (!current.append(event.text, event.final)) fail(Reason.OVERLOAD)
                }
                is LiveEvent.Pcm -> if (playback?.pcm(event.bytes) != true) fail(Reason.OVERLOAD)
                is LiveEvent.Done -> {
                    if (!event.success) {
                        // A failed response is terminal for its own turn only. Do not
                        // replay the question or cancel a healthy written stream.
                        silence()
                        events.speechFailed()
                        refresh()
                    } else if (playback?.finish() != true) {
                        // A service claiming success without both modalities is
                        // incompatible with the requested call.
                        fail(Reason.INCOMPATIBLE)
                    }
                }
                else -> Unit
            }
        }

        private fun play(block: suspend ((String) -> Unit) -> String) {
            val sequence = ++generation
            policy.playing = true
            refresh()
            speaker = scope.launch {
                try {
                    val result = block { caption ->
                        scope.launch(Dispatchers.Main.immediate) {
                            if (sequence == generation && valid() && caption.length > exchange.playing.length) {
                                exchange.playing = caption
                                events.caption(caption, false)
                            }
                        }
                    }
                    if (sequence == generation && valid()) {
                        generation++
                        exchange.playing = ""
                        playback = null
                        policy.playing = false
                        events.caption(result, true)
                        refresh()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (isActive && sequence == generation && valid()) fail(Reason.AUDIO)
                }
            }
        }

        fun speak(words: String) {
            if (!valid()) return
            silence()
            if (words.isBlank()) {
                events.caption("", true)
                refresh()
                return
            }
            play { notify ->
                // Private tool output must not be sent to a second speech service.
                if (!native.readLocally(words, notify) && valid()) events.silent()
                words
            }
        }

        fun silence() {
            generation++
            speaker?.cancel()
            speaker = null
            playback?.stop()
            playback = null
            native.stopPlayback()
            policy.playing = false
            exchange.playing = ""
        }

        fun dispose() {
            openingMic.clear()
            connection.close()
            exchange.close()
            inbound.cancel()
            mic?.cancel()
            silence()
        }

        private fun terminate(reason: Reason) {
            if (terminalReason != null) return
            terminalReason = reason
            connection.close()
            exchange.close()
            inbound.close()
        }
    }
}

internal suspend fun SunaroNativeSpeech.readLocally(words: String, progress: (String) -> Unit): Boolean = try {
    speakWithSystemTts(words, voiceCommMode = true, onProgress = progress)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    false
}
