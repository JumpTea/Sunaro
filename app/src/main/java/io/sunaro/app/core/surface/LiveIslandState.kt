// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.surface

import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

enum class IslandActivityKind(val priority: Int) {
    VIDEO_CALL(60), VOICE_CALL(50), TOOL_RUNNING(40), WORKFLOW_PENDING(30), STREAMING_REPLY(20), MORNING_BRIEF(10)
}

data class IslandSatellite(
    val kind: IslandActivityKind,
    val badgeText: String,
    val safeTitle: String,
    val pendingCount: Int = 0
)

/** All call clocks use elapsed realtime, including across a microphone/camera handover. */
data class LiveIslandSnapshot(
    val active: Boolean = false,
    val kind: IslandActivityKind? = null,
    val title: String = "",
    val subtitle: String = "",
    val safeLockscreenTitle: String = "",
    val elapsedMs: Long = 0L,
    val startedAtMs: Long = 0L,
    val audioEnergy: Float = 0f,
    val muted: Boolean = false,
    val cameraOn: Boolean = false,
    val satellite: IslandSatellite? = null,
    val launchTarget: String? = null,
    val canToggleMute: Boolean = false,
    val canToggleCamera: Boolean = false,
    val canEndCall: Boolean = false
)

sealed interface IslandCommand {
    data object ExpandCall : IslandCommand
    data object ToggleMute : IslandCommand
    data object ToggleCamera : IslandCommand
    data object EndCall : IslandCommand
    data class OpenTarget(val target: String) : IslandCommand
}

data class IslandSlot(val slotId: String, val snapshot: LiveIslandSnapshot, val pendingCount: Int = 0)

/**
 * Only the host's fixed, localized activity labels may leave the app. Pattern redaction alone
 * cannot tell an ordinary mail subject from a safe label. A headless hub defaults to silence.
 */
class LiveIslandHub(private val publicLabel: (IslandActivityKind) -> String = { "" }) {
    private val slots = linkedMapOf<String, IslandSlot>()
    private val current = MutableStateFlow(LiveIslandSnapshot())
    private val events = MutableSharedFlow<IslandCommand>(extraBufferCapacity = 16)
    val state: StateFlow<LiveIslandSnapshot> = current.asStateFlow()
    val commands: SharedFlow<IslandCommand> = events.asSharedFlow()

    @Synchronized
    fun publish(
        slotId: String,
        kind: IslandActivityKind,
        title: String,
        subtitle: String = "",
        safeLockscreenTitle: String = "",
        startedAtMs: Long = 0L,
        elapsedMs: Long = 0L,
        audioEnergy: Float = 0f,
        muted: Boolean = false,
        cameraOn: Boolean = false,
        launchTarget: String? = null,
        pendingCount: Int = 0,
        canToggleMute: Boolean = false,
        canToggleCamera: Boolean = false,
        canEndCall: Boolean = false
    ) {
        val label = publicLabel(kind)
        val previous = slots[slotId]?.snapshot
        val snapshot = LiveIslandSnapshot(
            active = true, kind = kind, title = title,
            subtitle = if (previous?.subtitle == subtitle) subtitle else OutboundPrivacyGateway.redact(subtitle).text,
            safeLockscreenTitle = safeLockscreenTitle.takeIf { it == label }.orEmpty(),
            startedAtMs = startedAtMs.coerceAtLeast(0), elapsedMs = elapsedMs.coerceAtLeast(0),
            audioEnergy = if (audioEnergy.isFinite()) audioEnergy.coerceIn(0f, 1f) else 0f,
            muted = muted, cameraOn = cameraOn, launchTarget = launchTarget,
            canToggleMute = canToggleMute, canToggleCamera = canToggleCamera, canEndCall = canEndCall
        )
        slots[slotId] = IslandSlot(slotId, snapshot, pendingCount.coerceAtLeast(0))
        arbitrate()
    }

    @Synchronized
    fun clear(slotId: String) {
        if (slots.remove(slotId) != null) arbitrate()
    }

    @Synchronized
    fun clearAll() {
        slots.clear()
        current.value = LiveIslandSnapshot()
    }

    fun dispatch(command: IslandCommand) {
        events.tryEmit(command)
    }

    private fun arbitrate() {
        // Stable order means equal-priority calls never switch places on a microphone sample.
        val ranked = slots.values.sortedByDescending { it.snapshot.kind?.priority }
        val satellite = ranked.getOrNull(1)?.let { slot ->
            val count = slot.pendingCount
            IslandSatellite(
                requireNotNull(slot.snapshot.kind),
                when {
                    count > 99 -> "99+"
                    count > 0 -> count.toString()
                    else -> ""
                },
                slot.snapshot.safeLockscreenTitle, count
            )
        }
        current.value = ranked.firstOrNull()?.snapshot?.copy(satellite = satellite) ?: LiveIslandSnapshot()
    }
}
