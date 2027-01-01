// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LiveCallStatus(
    val sessionId: String,
    val muted: Boolean = false,
    val videoPaused: Boolean = false,
    val caption: String = "",
    val connection: LiveConnection = LiveConnection.ONLINE
) {
    override fun toString() = "LiveCallStatus($connection)"
}

enum class LiveConnection { CONNECTING, RECONNECTING, PAUSED, ONLINE }

data class LiveOverlayState(
    val call: LiveCallStatus? = null,
    val ready: Boolean = false,
    val locked: Boolean = true,
    val sharing: Boolean = false,
    val visible: Boolean = false,
    val controlsUnavailable: Boolean = false,
    val capturePending: Boolean = false
) {
    /** Eligibility only. Both surfaces still require their respective opt-in and overlay permission. */
    val showOrb get() = !visible && !locked && call == null
    val showPill get() = !visible && !locked && call != null && ready
}

enum class LiveCommand {
    READY, MUTE, UNMUTE, BACKGROUND, LOCK, UNLOCK, END, RETURN, START_CHAT,
    SHARING_STARTED, SHARING_STOPPED, FRAME_UNAVAILABLE
}

/** Confined to the main thread. Nothing here can restore a call or projection after process death. */
internal class LiveOverlaySession(
    private val onCommand: (String, LiveCommand) -> Unit,
    private val onFrame: (String, ByteArray, Long) -> Unit,
    private val onScreenshot: (String, ByteArray) -> Unit,
    private val closeCapture: () -> Unit,
    private val closeService: () -> Unit
) {
    private val current = MutableStateFlow(LiveOverlayState())
    val state = current.asStateFlow()
    private val id get() = current.value.call?.sessionId
    private val usable get() = current.value.ready && !current.value.locked

    var serviceToken = ""
        private set
    var controlToken = ""
        private set

    private enum class Stage { CONSENT, STARTING, CAPTURING }
    private class Capture(val single: Boolean) {
        val ticket = UUID.randomUUID().toString()
        var stage = Stage.CONSENT
        var dialogOpen = false
        var snapshot = false
    }
    private var capture: Capture? = null
    val consentTicket get() = capture?.takeIf { it.stage == Stage.CONSENT }?.ticket
    val captureTicket get() = capture?.ticket
    val singleCapture get() = capture?.single == true

    fun begin(status: LiveCallStatus): String? {
        if (status.sessionId.isBlank() || id != null || current.value.locked || !current.value.visible) return null
        serviceToken = UUID.randomUUID().toString()
        controlToken = UUID.randomUUID().toString()
        current.value = current.value.copy(call = status)
        return serviceToken
    }

    fun ready(token: String): Boolean {
        val active = id ?: return false
        if (token != serviceToken || current.value.ready || current.value.locked) return false
        current.value = current.value.copy(ready = true)
        onCommand(active, LiveCommand.READY)
        return true
    }

    fun update(status: LiveCallStatus) {
        if (id != status.sessionId || current.value.locked) return
        if (current.value.call?.muted != status.muted) controlToken = UUID.randomUUID().toString()
        current.value = current.value.copy(call = status)
    }

    fun controlsUnavailable(value: Boolean) {
        if (id != null) current.value = current.value.copy(controlsUnavailable = value)
    }

    fun visibility(visible: Boolean) {
        if (current.value.visible == visible) return
        current.value = current.value.copy(visible = visible)
        if (!visible) id?.let { onCommand(it, LiveCommand.BACKGROUND) }
    }

    /** A media callback can see screen-off before the broadcast. It may pause,
     * but only a fresh foreground or unlock event may resume the microphone. */
    fun checkDevice(unlocked: Boolean, allowUnlock: Boolean = false): Boolean {
        if (!unlocked || allowUnlock) lock(!unlocked)
        return unlocked && !current.value.locked
    }

    fun lock(locked: Boolean) {
        if (current.value.locked == locked) return
        val active = id
        controlToken = if (active == null) "" else UUID.randomUUID().toString()
        val clear = locked && capture != null
        val sharing = current.value.sharing
        if (clear) capture = null
        current.value = current.value.copy(
            locked = locked,
            call = current.value.call?.copy(caption = ""),
            sharing = false,
            capturePending = false
        )
        if (active == null) return
        if (locked && !current.value.ready) {
            end(active, notify = true)
            return
        }
        if (locked) {
            onCommand(active, LiveCommand.LOCK)
            if (clear) closeCapture()
            if (sharing) onCommand(active, LiveCommand.SHARING_STOPPED)
        } else if (current.value.ready) {
            onCommand(active, LiveCommand.UNLOCK)
        }
    }

    fun assist(): Boolean {
        if (id != null || current.value.locked || !current.value.visible) return false
        onCommand("", LiveCommand.START_CHAT)
        return true
    }

    fun control(token: String, action: LiveCommand): Boolean {
        val active = current.value.call ?: return false
        if (token != controlToken || !current.value.ready) return false
        when (action) {
            LiveCommand.END -> end(active.sessionId, notify = true)
            LiveCommand.MUTE, LiveCommand.UNMUTE, LiveCommand.RETURN -> {
                if (!usable || (action == LiveCommand.MUTE && active.muted) ||
                    (action == LiveCommand.UNMUTE && !active.muted)
                ) return false
                onCommand(active.sessionId, action)
            }
            else -> return false
        }
        return true
    }

    fun end(sessionId: String, notify: Boolean = false) {
        if (id != sessionId) return
        val sharing = current.value.sharing
        val clear = capture != null
        capture = null
        serviceToken = ""
        controlToken = ""
        current.value = LiveOverlayState(locked = current.value.locked, visible = current.value.visible)
        if (clear) closeCapture()
        closeService()
        if (notify) onCommand(sessionId, LiveCommand.END)
        if (sharing) onCommand(sessionId, LiveCommand.SHARING_STOPPED)
    }

    fun serviceLost(token: String) {
        if (token == serviceToken) id?.let { end(it, notify = true) }
    }

    fun request(sessionId: String, single: Boolean): String? {
        if (!usable || id != sessionId || capture != null) return null
        val request = Capture(single)
        capture = request
        current.value = current.value.copy(capturePending = true)
        return request.ticket
    }

    fun showConsent(ticket: String): Boolean {
        val request = capture ?: return false
        if (!usable || consentTicket != ticket || request.dialogOpen) return false
        request.dialogOpen = true
        return true
    }

    fun consumeConsent(ticket: String): Boolean {
        val request = capture ?: return false
        if (!usable || consentTicket != ticket || !request.dialogOpen) return false
        request.stage = Stage.STARTING
        return true
    }

    fun projecting(ticket: String): Boolean {
        val request = capture ?: return false
        if (!usable || request.ticket != ticket || request.stage != Stage.STARTING) return false
        request.stage = Stage.CAPTURING
        if (!request.single) {
            current.value = current.value.copy(sharing = true, capturePending = false)
            onCommand(requireNotNull(id), LiveCommand.SHARING_STARTED)
        }
        return true
    }

    fun snapshotNext(sessionId: String): Boolean {
        val request = capture ?: return false
        if (sessionId != id || !usable || !current.value.sharing || request.snapshot) return false
        request.snapshot = true
        current.value = current.value.copy(capturePending = true)
        return true
    }

    fun frame(ticket: String, jpeg: ByteArray, capturedAt: Long) {
        val active = id ?: return
        val request = capture ?: return
        if (!usable || request.ticket != ticket || request.stage != Stage.CAPTURING) return
        if (request.single) {
            revoked(ticket)
            if (active == id && usable) onScreenshot(active, jpeg)
            return
        }
        if (request.snapshot) {
            request.snapshot = false
            current.value = current.value.copy(capturePending = false)
            onScreenshot(active, jpeg.copyOf())
        }
        if (capture === request && usable) onFrame(active, jpeg, capturedAt)
    }

    fun unavailable(ticket: String) {
        val active = id ?: return
        val request = capture?.takeIf { it.ticket == ticket } ?: return
        if (request.single) revoked(ticket)
        else if (request.snapshot) {
            request.snapshot = false
            current.value = current.value.copy(capturePending = false)
        }
        if (active == id && usable) onCommand(active, LiveCommand.FRAME_UNAVAILABLE)
    }

    fun revoked(ticket: String) {
        val request = capture?.takeIf { it.ticket == ticket } ?: return
        capture = null
        val sharing = current.value.sharing
        current.value = current.value.copy(sharing = false, capturePending = false)
        if (request.stage != Stage.CONSENT) closeCapture()
        if (sharing) id?.let { onCommand(it, LiveCommand.SHARING_STOPPED) }
    }
}
