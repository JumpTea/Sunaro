// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vision

import io.sunaro.app.core.brain.VisionTarget

internal enum class LivePhase { STARTING, WATCHING, LISTENING, SUPERVISING, ANSWERING, TOOL_RUNNING, SPEAKING, ENDED }
internal enum class LiveSpeaker { USER, ASSISTANT }
internal enum class LiveEntry { PERMISSION, MODEL, START }

internal fun liveEntry(cameraAllowed: Boolean, target: VisionTarget?, whale: Boolean) = when {
    !cameraAllowed -> LiveEntry.PERMISSION
    target == null || whale && !target.isAccount -> LiveEntry.MODEL
    else -> LiveEntry.START
}

internal enum class LiveFault { CAMERA, DESTINATION, RESPONSE, TIMEOUT, MICROPHONE, SPEECH }

internal data class LiveStatus(
    val phase: LivePhase = LivePhase.STARTING,
    val question: String = "",
    val speaker: LiveSpeaker = LiveSpeaker.USER,
    val caption: String = "",
    val requests: Int = 0,
    val images: Int = 0,
    val pinnedAt: Int? = null,
    val muted: Boolean = true,
    val voiceFault: LiveFault? = null,
    val fault: LiveFault? = null,
    val lensMode: OmnimodalLensMode = OmnimodalLensMode.COMPANION,
    val frozenFrame: Boolean = false,
    val activeToolStatus: String = "",
    val observation: String = "",
    val level: Float = 0f
) {
    val transcript get() = if (speaker == LiveSpeaker.USER) question else caption

    fun hearing(text: String) = if (text.isBlank()) this else copy(speaker = LiveSpeaker.USER, question = text)
    fun answering(text: String) = if (text.isBlank()) this else copy(speaker = LiveSpeaker.ASSISTANT, caption = text)
}

internal interface LiveSpeech {
    // A cloud recognizer can be recording or transcribing before it has any text to show.
    val inputActive: Boolean get() = false
    suspend fun listen(level: (Float) -> Unit): String?
    suspend fun listen(level: (Float) -> Unit, partial: (String) -> Unit): String? = listen(level)
    suspend fun speak(text: String, caption: (String) -> Unit, interrupt: () -> Unit)
    fun close()
}
