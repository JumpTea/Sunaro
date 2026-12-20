// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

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
