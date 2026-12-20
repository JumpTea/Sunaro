// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vision

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

internal enum class FocusEvent { WEAK, LOST, LEFT, RIGHT, UP, DOWN }
internal data class FocusState(
    val point: FocusPoint? = null,
    val automatic: Boolean = true,
    val searching: Boolean = false,
    val reminders: Boolean = false,
    val event: FocusEvent? = null,
    val alert: Long = 0L
)

/** Independent of network backpressure. No timers, frame history or model calls. */
internal class LiveFocus {
    private val finder = AutoSubject()
    private val tracker = RegionTracker()
    private val mutable = MutableStateFlow(FocusState())
    val state = mutable.asStateFlow()
    private var pending: FocusPoint? = null
    private var anchor: FocusPoint? = null
    private var direction: FocusEvent? = null
    private var movedAt = 0L
    private var next = 0L
    private var quietUntil = 0L
    private var clearAt = 0L

    fun select(point: FocusPoint?, automatic: Boolean = false) {
        finder.reset()
        tracker.reset()
        anchor = null
        direction = null
        pending = point
        next = 0
        mutable.value = mutable.value.copy(point = null, automatic = automatic, searching = point != null, event = null)
    }

    fun reminders(enabled: Boolean) {
        anchor = mutable.value.point
        direction = null
        mutable.value = mutable.value.copy(reminders = enabled, event = null)
    }

    fun sample(now: Long, pixels: () -> IntArray?) {
        val scanning = pending == null && !tracker.active
        if (now < next || (scanning && !mutable.value.automatic)) return
        next = now + if (scanning) 400 else 200
        val frame = pixels() ?: return
        val tap = if (scanning) finder.find(frame) ?: return else pending
        pending = null
        val point = if (tap != null) tracker.acquire(frame, tap) else tracker.follow(frame)
        val old = mutable.value
        if (point == null) {
            direction = null
            val lost = !tracker.active && tap == null
            if (lost) finder.reset()
            val notify = lost && old.reminders && now >= quietUntil
            if (notify) quietUntil = now + COOLDOWN
            mutable.value = old.copy(point = null, searching = tracker.active, automatic = old.automatic && !lost,
                event = when { lost -> FocusEvent.LOST; tap != null -> FocusEvent.WEAK; else -> null },
                alert = if (notify) now else old.alert)
            return
        }
        next = now + 200
        if (scanning) finder.reset()
        val start = anchor ?: point.also { anchor = it }
        val dx = point.x - start.x
        val dy = point.y - start.y
        val movement = when {
            !old.reminders || maxOf(abs(dx), abs(dy)) < 0.17f -> null
            abs(dx) > abs(dy) -> if (dx > 0) FocusEvent.RIGHT else FocusEvent.LEFT
            else -> if (dy > 0) FocusEvent.DOWN else FocusEvent.UP
        }
        if (direction != movement) {
            direction = movement
            movedAt = now
        }
        val notify = movement != null && now - movedAt >= 400 && now >= quietUntil
        if (notify) {
            quietUntil = now + COOLDOWN
            clearAt = now + 2400
            anchor = point
            direction = null
        }
        mutable.value = old.copy(point = point, searching = false,
            event = if (notify) movement else old.event?.takeIf { now < clearAt },
            alert = if (notify) now else old.alert)
    }

    fun clear() {
        select(null)
        mutable.value = FocusState(automatic = false)
        quietUntil = 0
        clearAt = 0
    }

    companion object { private const val COOLDOWN = 8_000L }
}
