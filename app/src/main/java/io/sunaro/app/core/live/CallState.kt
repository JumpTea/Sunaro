// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import io.sunaro.app.core.voice.LiveCallActionCard

internal enum class CallRole { CHAT, NIM }
internal enum class CallPhase { CONNECTING, LISTENING, THINKING, SPEAKING, WRITING, PAUSED, FAILED }
internal enum class CallProblem { SERVICE, AUTH, NETWORK, CAPACITY, PROTOCOL, AUDIO, CAMERA, VISION, FOCUS }

internal data class CallState(
    val id: String,
    val role: CallRole,
    val session: String,
    val video: Boolean,
    val camera: Boolean,
    val realtime: Boolean,
    val phase: CallPhase = CallPhase.CONNECTING,
    val startedAt: Long = 0L,
    val muted: Boolean = false,
    val locked: Boolean = false,
    val front: Boolean = false,
    val sharing: Boolean = false,
    val duplex: Boolean = false,
    val mode: LiveMode = LiveMode.SMART,
    val question: String = "",
    val partial: String = "",
    val caption: String = "",
    val detail: String = "",
    val hint: String = "",
    val editSuggestion: String? = null,
    val level: Float = 0f,
    val card: LiveCallActionCard? = null,
    val problem: CallProblem? = null,
    val transcribing: Boolean = false
) {
    val connected get() = when (phase) {
        CallPhase.LISTENING, CallPhase.THINKING, CallPhase.SPEAKING, CallPhase.WRITING -> true
        else -> false
    }
    val videoPaused get() = video && !camera && !sharing
    override fun toString() = "CallState($role, $phase)"
}

internal data class StartCall(val role: CallRole, val session: String, val video: Boolean)
internal data class CallOffer(val request: StartCall, val problem: CallProblem, val retry: Boolean = false)

/** No media is restored by background navigation, except the microphone after unlock. */
internal fun CallState.background() = copy(camera = false, level = 0f)
internal fun CallState.lock() = background().copy(locked = true, phase = CallPhase.PAUSED, editSuggestion = null,
    sharing = false, question = "", partial = "", caption = "", detail = "", hint = "", card = null,
    transcribing = false)
internal fun CallState.unlock() = if (!locked) this else copy(locked = false, phase = CallPhase.CONNECTING)
internal fun CallState.suspendMedia(phase: CallPhase, hint: String) = if (locked) this else copy(
    phase = phase, partial = "", level = 0f, question = "", caption = "", detail = "",
    card = null, editSuggestion = null, hint = hint, transcribing = false
)

internal fun CallState.liveUserCaption(transcribingLabel: String): String = when {
    locked || muted || !connected -> ""
    partial.isNotBlank() -> partial
    transcribing -> transcribingLabel
    phase in setOf(CallPhase.THINKING, CallPhase.SPEAKING, CallPhase.WRITING) &&
        question.isNotBlank() -> question
    else -> ""
}

internal fun CallState.status() = LiveCallStatus(
    id, muted, videoPaused,
    if (locked) "" else partial.ifBlank { hint.ifBlank { caption } }.takeLast(240),
    when {
        locked || phase == CallPhase.PAUSED -> LiveConnection.PAUSED
        phase == CallPhase.CONNECTING && startedAt != 0L -> LiveConnection.RECONNECTING
        phase == CallPhase.CONNECTING -> LiveConnection.CONNECTING
        else -> LiveConnection.ONLINE
    }
)
internal fun CallState.acceptFrame(id: String, screen: Boolean) =
    this.id == id && connected && !locked && if (screen) sharing else camera && !sharing
