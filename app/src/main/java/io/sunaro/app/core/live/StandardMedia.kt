// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import android.content.Context
import android.media.AudioManager
import io.sunaro.app.core.brain.BrowserSignIn
import io.sunaro.app.core.voice.*
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Explicit ordinary-call mode. Never presented as live duplex or continuous vision. */
internal class StandardMedia(
    private val app: Context,
    private val voice: VoiceLiveController,
    private val plan: LiveSpeechPlan,
    private val nim: Boolean,
    private val events: LiveMediaEvents
) : AutoCloseable {
    private val focusState = MutableStateFlow(VoiceLiveState())
    private val local = SunaroNativeSpeech(app, communication = true, onDeviceOnly = true)
    private val audio = app.getSystemService(AudioManager::class.java)!!
    private val bargeInRecorder = VoiceAudioRecorder(app)
    private val preRollScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sharedPreRoll = PendingPreRoll<VoiceAudioRecorder.Input>(preRollScope)
    private val device = Mutex()
    private var scope: CoroutineScope? = null
    private var input: Job? = null
    private var output: Job? = null
    private var bargeInJob: Job? = null
    private var microphone: CameraSpeech? = null
    private var player: CameraSpeech? = null
    private var duplex = false
    private var playing = false
    private var muted = false
    private var closed = false
    private var sequence = 0L

    private fun resolveDuplex(): Boolean {
        val headphones = audio.usesHeadphones()
        val aec = runCatching { android.media.audiofx.AcousticEchoCanceler.isAvailable() }.getOrDefault(false)
        return VoiceLiveController.effectiveDuplex(plan.config, headphones, aec).fullDuplex
    }

    suspend fun run() = withContext(Dispatchers.Main.immediate + CallAudioScope) {
        try {
            VoiceAudioSession(app, audio, focusState) {
                pause()
                if (!closed) events.suspended()
            }.run {
                coroutineScope {
                    if (!events.allowed() || closed) return@coroutineScope
                    scope = this
                    try {
                        bargeInRecorder.resetRoute()
                        duplex = resolveDuplex()
                        events.connected(duplex)
                        listen()
                        awaitCancellation()
                    } finally { pause() }
                }
            }
            if (!closed && isActive && events.allowed()) {
                events.unavailable(
                    if (focusState.value.paused) LiveEvent.Fault.Reason.FOCUS
                    else LiveEvent.Fault.Reason.AUDIO
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (!closed && events.allowed()) events.unavailable(LiveEvent.Fault.Reason.AUDIO)
        }
    }

    private fun valid() = !closed && scope?.isActive == true && events.allowed()

    private fun listen() {
        val active = scope ?: return
        if (!valid() || muted || playing || input?.isActive == true) return
        stopBargeIn()
        input = active.launch {
            try {
                device.withLock {
                    val speech = voice.ordinarySpeech(
                        plan,
                        nim,
                        sharedPreRoll = sharedPreRoll,
                        previewSpeech = true,
                        current = ::valid
                    )
                    microphone = speech
                    try {
                        var text = ""
                        var energy = 0f
                        while (isActive && valid() && !muted && !playing) {
                            val id = UUID.randomUUID().toString()
                            val line = speech.listen(
                                level = { level ->
                                    active.launch {
                                        if (valid() && microphone === speech && !muted && !playing) {
                                            energy = level
                                            events.preview(text, energy)
                                        }
                                    }
                                },
                                partial = { partial ->
                                    active.launch {
                                        if (valid() && microphone === speech && !muted && !playing) {
                                            text = partial
                                            events.preview(text, energy)
                                        }
                                    }
                                },
                                onTranscribing = { busy ->
                                    active.launch {
                                        if (valid() && microphone === speech && !muted && !playing) {
                                            events.transcribing(busy)
                                        }
                                    }
                                }
                            )
                            ensureActive()
                            if (line.isNullOrBlank()) {
                                text = ""
                                events.transcribing(false)
                                events.preview("", 0f)
                                delay(140)
                                continue
                            }
                            if (valid() && !muted) {
                                playing = true
                                events.transcribing(false)
                                events.preview("", 0f)
                                events.heard(SpokenTurn(id, line))
                            }
                            break
                        }
                    } finally {
                        if (microphone === speech) microphone = null
                        speech.close()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isActive && valid()) events.unavailable(standardListenFault(error))
            }
        }
    }

    private fun startBargeIn(seq: Long) {
        val active = scope ?: return
        if (!duplex || muted || !valid() || !playing || sequence != seq) return
        if (bargeInJob?.isActive == true || !bargeInRecorder.hasRecordPermission()) return
        bargeInJob = active.launch {
            bargeInRecorder.monitorBargeIn(
                onEnergy = { level ->
                    active.launch {
                        if (valid() && playing && !muted && sequence == seq) events.preview("", level)
                    }
                },
                carry = sharedPreRoll
            ) { pcm ->
                if (valid() && playing && !muted && sequence == seq) {
                    sharedPreRoll.store(pcm, plan.config)
                    if (!valid() || !playing || muted || sequence != seq) {
                        sharedPreRoll.clear()
                    } else {
                        // Dispatched after monitorBargeIn calls carry.retain(pcm, input).
                        active.launch { handleBargeIn(seq) }
                    }
                } else {
                    pcm.fill(0)
                }
            }
        }
    }

    private fun handleBargeIn(seq: Long) {
        if (!valid() || !playing || muted || sequence != seq) {
            sharedPreRoll.clear()
            return
        }
        stopBargeIn()
        sequence++
        output?.cancel()
        output = null
        local.stopPlayback()
        player?.close()
        player = null
        playing = false
        events.interrupted()
        resume()
    }

    private fun stopBargeIn() {
        bargeInJob?.cancel()
        bargeInJob = null
    }

    fun mute(value: Boolean) {
        muted = value
        if (!value) {
            if (playing) startBargeIn(sequence) else listen()
        } else {
            stopInput()
            stopBargeIn()
            sharedPreRoll.clear()
        }
    }

    private fun stopInput() {
        input?.cancel()
        input = null
        microphone?.close()
        microphone = null
    }

    fun interrupt() {
        stopBargeIn()
        sharedPreRoll.clear()
        sequence++
        output?.cancel()
        output = null
        local.stopPlayback()
        player?.close()
        player = null
        playing = false
    }

    fun resume() {
        playing = false
        scope?.launch { yield(); listen() }
    }

    fun speak(words: String, personal: Boolean) {
        val active = scope ?: return
        interrupt()
        stopInput()
        playing = true
        val seq = sequence
        output = active.launch {
            try {
                val report: (String) -> Unit = { value ->
                    active.launch {
                        if (valid() && sequence == seq && playing) {
                            events.caption(value, false)
                            startBargeIn(seq)
                        }
                    }
                }
                if (personal) {
                    if (!local.readLocally(words, report) && valid() && seq == sequence) events.silent()
                } else {
                    val speech = voice.ordinarySpeech(plan, nim, previewSpeech = false, current = ::valid)
                    player = speech
                    try {
                        speech.speak(words, report) {}
                    } finally {
                        if (player === speech) player = null
                        speech.close()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the written reply available on a device without TTS.
            } finally {
                if (sequence == seq) stopBargeIn()
                if (sequence == seq && valid()) {
                    events.caption(words, true)
                    resume()
                }
            }
        }
    }

    suspend fun readSegments(segments: kotlinx.coroutines.channels.ReceiveChannel<String>, current: () -> Boolean) {
        val active = scope ?: return
        val seq = ++sequence
        stopInput()
        playing = true
        val speech = voice.ordinarySpeech(plan, nim, previewSpeech = false) { valid() && current() }
        player = speech
        val spoken = StringBuilder()
        try {
            for (part in segments) {
                if (!current() || !valid() || sequence != seq) return
                val segment = prepareSegment(part) ?: continue
                val prefix = spoken.toString() + segment.lead
                speech.speak(segment.spoken, { chunk ->
                    active.launch {
                        if (valid() && current() && seq == sequence) {
                            events.caption(prefix + chunk, false)
                            startBargeIn(seq)
                        }
                    }
                }) {}
                if (!valid() || !current() || sequence != seq) return
                spoken.append(segment.lead).append(segment.spoken).append(segment.trail)
                events.caption(spoken.toString(), false)
            }
            if (spoken.isNotEmpty() && current() && valid() && sequence == seq) {
                events.caption(spoken.toString(), true)
            }
        } finally {
            if (sequence == seq) stopBargeIn()
            if (player === speech) player = null
            speech.close()
            if (current() && valid() && sequence == seq) resume()
        }
    }

    private fun pause() {
        scope = null
        stopInput()
        interrupt()
    }

    override fun close() {
        closed = true
        scope?.cancel()
        pause()
        sharedPreRoll.clear()
        preRollScope.cancel()
        local.releaseAll()
    }
}

internal data class PreparedSegment(val lead: String, val spoken: String, val trail: String)

internal fun prepareSegment(part: String): PreparedSegment? {
    val cleaned = VoiceLiveController.cleanForTts(VoiceLiveController.cleanForTts(part))
    if (cleaned.isEmpty()) return null
    val lead = part.takeWhile { it.isWhitespace() }
    val trail = part.takeLastWhile { it.isWhitespace() }
    return PreparedSegment(lead, cleaned, trail)
}

internal fun standardListenFault(error: Throwable): LiveEvent.Fault.Reason {
    val msg = error.message.orEmpty()
    return when {
        error is BrowserSignIn.Denied ||
            "HTTP 401" in msg || "HTTP 403" in msg -> LiveEvent.Fault.Reason.AUTHORIZATION
        "HTTP 429" in msg -> LiveEvent.Fault.Reason.OVERLOAD
        error is IOException -> LiveEvent.Fault.Reason.NETWORK
        else -> LiveEvent.Fault.Reason.AUDIO
    }
}
