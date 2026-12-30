// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/** A permission dialog can pause the host. Leaving the screen invalidates its pending action. */
internal class VoicePermission(openOnEntry: Boolean = false) {
    enum class Action { NONE, REQUEST, OPEN }
    private enum class Pending { INITIAL, RESULT, RESUME, NONE }
    private var pending = if (openOnEntry) Pending.INITIAL else Pending.NONE
    val awaitingResult get() = pending == Pending.RESULT
    var foreground = false
        private set

    fun resume(allowed: Boolean): Action {
        foreground = true
        return when (pending) {
            Pending.INITIAL -> request(allowed)
            Pending.RESUME -> {
                pending = Pending.NONE
                if (allowed) Action.OPEN else Action.NONE
            }
            else -> Action.NONE
        }
    }

    fun request(allowed: Boolean): Action {
        if (!foreground || awaitingResult) return Action.NONE
        pending = if (allowed) Pending.NONE else Pending.RESULT
        return if (allowed) Action.OPEN else Action.REQUEST
    }

    fun result(allowed: Boolean): Action {
        if (!awaitingResult) return Action.NONE
        pending = if (allowed && !foreground) Pending.RESUME else Pending.NONE
        return if (allowed && foreground) Action.OPEN else Action.NONE
    }

    fun pause() { foreground = false }

    fun stop() {
        pause()
        pending = Pending.NONE
    }
}

/**
 * Waits for an explicit permission refresh, mute, or pause instead of polling the microphone
 * permission in a timed loop.
 */
internal class VoicePermissionWatch {
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    fun notifyChanged() {
        _revision.update { it + 1 }
    }

    suspend fun awaitChange(state: StateFlow<VoiceLiveState>, seen: Long) {
        combine(state, _revision) { current, version ->
            version != seen || current.muted || current.paused
        }.first { it }
    }
}
