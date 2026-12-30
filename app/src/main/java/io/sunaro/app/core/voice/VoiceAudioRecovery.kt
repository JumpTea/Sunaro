// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** One instance per foreground session. Only transient loss permits an automatic restart. */
internal class VoiceAudioRecovery {
    enum class Event { GAIN, TRANSIENT, DUCK, LOSS, ROUTE_CHANGED }
    enum class Action { LISTEN, WAIT, PAUSE, REBIND, NONE }

    private var last = Action.NONE

    fun accept(event: Event): Action {
        if (last == Action.PAUSE) return Action.NONE
        val action = when (event) {
            Event.LOSS -> Action.PAUSE
            Event.TRANSIENT, Event.DUCK -> if (last == Action.WAIT) Action.NONE else Action.WAIT
            Event.GAIN -> if (last == Action.WAIT || last == Action.NONE) Action.LISTEN else Action.NONE
            Event.ROUTE_CHANGED -> if (last == Action.LISTEN) Action.REBIND else Action.NONE
        }
        if (action != Action.NONE && action != Action.REBIND) last = action
        return action
    }

    /** Drain the previous microphone/player before opening either on the new route. */
    suspend fun run(
        events: ReceiveChannel<Event>,
        change: (Action) -> Unit,
        listen: suspend () -> Unit
    ) = coroutineScope {
        var loop: Job? = null
        try {
            for (event in events) {
                ensureActive()
                val action = accept(event)
                if (action == Action.NONE) continue
                loop?.cancel()
                change(action)
                loop?.join()
                loop = null
                if (action == Action.PAUSE) break
                if (action != Action.WAIT) loop = launch { listen() }
            }
        } finally {
            loop?.cancel()
        }
    }
}

internal fun VoiceLiveState.interrupted(hint: String = "") = copy(
    phase = when {
        paused -> VoicePhase.PAUSED
        muted -> VoicePhase.IDLE
        else -> VoicePhase.LISTENING
    },
    assistantTranscript = "", micEnergy = 0f, statusHint = hint
)

internal fun VoiceLiveState.listening(duplex: Boolean) = copy(
    phase = VoicePhase.LISTENING, fullDuplex = duplex, assistantTranscript = "",
    // An interrupt has already moved to LISTENING. Keep its caption until ASR replaces it.
    userTranscript = if (phase == VoicePhase.LISTENING) userTranscript else ""
)
