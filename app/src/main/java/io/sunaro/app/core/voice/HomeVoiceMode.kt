// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

enum class VoicePhase {
    IDLE,
    LISTENING,
    TRANSCRIBING,
    THINKING,
    SPEAKING,
    PAUSED,
    ERROR
}

data class VoiceLiveState(
    val phase: VoicePhase = VoicePhase.IDLE,
    val micEnergy: Float = 0f,
    val userTranscript: String = "",
    val assistantTranscript: String = "",
    val statusHint: String = "",
    val muted: Boolean = false,
    val paused: Boolean = false,
    val fullDuplex: Boolean = false,
    val startedAtMs: Long = 0L
)

/** The camera borrows the live session. Mic ownership stays with VoiceLiveController / LiveVisionSession. */
@ConsistentCopyVisibility
internal data class HomeVoiceMode private constructor(
    val page: Page,
    val captions: Boolean,
    val typing: Boolean
) {
    enum class Page { IDLE, IN_HOME_VOICE, FULL_SCREEN_VIDEO }

    constructor() : this(Page.IDLE, captions = true, typing = false)

    fun start() = if (page == Page.IDLE) copy(page = Page.IN_HOME_VOICE) else this
    fun type(enabled: Boolean) = if (page == Page.IN_HOME_VOICE) copy(typing = enabled) else this
    fun captions(enabled: Boolean) = if (page == Page.IDLE) this else copy(captions = enabled)
    fun video() = if (page == Page.IN_HOME_VOICE) copy(page = Page.FULL_SCREEN_VIDEO, typing = false) else this
    fun home() = if (page == Page.FULL_SCREEN_VIDEO) copy(page = Page.IN_HOME_VOICE) else this
    fun end() = HomeVoiceMode()
}

internal fun VoiceLiveState.toggleMicrophone() = copy(muted = !muted, micEnergy = if (!muted) 0f else micEnergy)

internal fun VoiceLiveState.backToVoice(muted: Boolean, paused: Boolean) = copy(
    muted = muted, paused = paused, statusHint = "", micEnergy = 0f,
    userTranscript = "", assistantTranscript = "",
    phase = when {
        paused -> VoicePhase.PAUSED
        muted -> VoicePhase.IDLE
        else -> VoicePhase.LISTENING
    }
)

internal val VoiceLiveState.liveCaption: String
    get() = if (!paused && !muted && phase in setOf(
        VoicePhase.LISTENING, VoicePhase.TRANSCRIBING, VoicePhase.THINKING, VoicePhase.SPEAKING
    )) userTranscript else ""
