// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

internal data class BusySlot(val start: Long, val end: Long) {
    fun contains(at: Long) = start <= at && at < end
}

internal data class HubContext(
    val calendarPermission: Boolean = false,
    val callPermission: Boolean = false,
    val slots: List<BusySlot>? = null,
    val missed: Int? = null
) {
    fun busyUntil(at: Long): Long? {
        val intervals = slots ?: return null
        var end = at
        for (slot in intervals.sortedBy { it.start }) {
            if (slot.start > end) break
            end = maxOf(end, slot.end)
        }
        return end.takeIf { it > at }
    }

    fun nextBoundary(at: Long) = slots?.flatMap { listOf(it.start, it.end) }?.filter { it > at }?.minOrNull()
}

internal interface ContextPort {
    val calendarPermission: Boolean get() = false
    val callPermission: Boolean get() = false
    fun read(config: HubConfig, now: Long): HubContext = HubContext()
    fun changes(calendar: Boolean, calls: Boolean): Flow<Unit> = emptyFlow()
}

internal enum class Playback { PAUSE, RESUME }

internal data class MediaRequest(val id: Long, val action: Playback, val elapsed: Long)
internal class PlayerReview {
    private var id = 0L
    private var pending: MediaRequest? = null

    fun ask(action: Playback, now: Long): MediaRequest {
        val request = MediaRequest(++id, action, now)
        pending = request
        return request
    }

    fun claim(request: MediaRequest, now: Long): Boolean {
        if (request != pending) return false
        pending = null
        if (now < request.elapsed) return false
        return request.elapsed > Long.MAX_VALUE - CLAIM_WINDOW ||
            now <= request.elapsed + CLAIM_WINDOW
    }

    fun cancel() { pending = null }

    private companion object { const val CLAIM_WINDOW = 30_000L }
}

internal suspend fun MobileHub.requestPlayback(action: Playback) = locked {
    if (!config.allows(Scene.MEDIA)) return@locked null
    player.ask(action, elapsed())
}

internal suspend fun MobileHub.cancelPlayback(request: MediaRequest) = locked {
    player.claim(request, elapsed())
}

internal suspend fun MobileHub.commitPlayback(request: MediaRequest) = locked {
    if (!player.claim(request, elapsed()) || !config.allows(Scene.MEDIA)) return@locked false
    val result = port.playback(request.action)
    log(if (result) Outcome.MEDIA_SENT else Outcome.MEDIA_UNAVAILABLE)
    result
}

internal fun MobileHub.updateContext() {
    val permission = config
    val revokeCalendar = permission.allows(Scene.CALENDAR) && !context.calendarPermission
    val revokeCalls = permission.allows(Scene.MISSED) && !context.callPermission
    if (revokeCalendar || revokeCalls) {
        var updated = permission
        if (revokeCalendar) {
            updated = updated.setScene(Scene.CALENDAR, false, now())
                ?: updated.copy(grants = updated.grants - Scene.CALENDAR)
        }
        if (revokeCalls) {
            updated = updated.setScene(Scene.MISSED, false, now())
                ?: updated.copy(grants = updated.grants - Scene.MISSED)
        }
        save(updated, revoke = true)
    }
    val before = contextState
    val fresh = context.read(config, now())
    contextState = fresh
    if (before.slots != null && fresh.slots != null && wasBusy && fresh.busyUntil(now()) == null) {
        log(Outcome.FREE_AGAIN)
    }
    wasBusy = fresh.busyUntil(now()) != null
}
