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
        val target = point?.takeIf { it.x.isFinite() && it.y.isFinite() }
        finder.reset()
        tracker.reset()
        anchor = null
        direction = null
        pending = target
        next = 0
        mutable.value = mutable.value.copy(point = null, automatic = automatic, searching = target != null, event = null)
    }

    fun reminders(enabled: Boolean) {
        anchor = mutable.value.point
        direction = null
        mutable.value = mutable.value.copy(reminders = enabled, event = null)
    }

    fun sample(now: Long, pixels: () -> IntArray?) {
        val scanning = pending == null && !tracker.active
        if (throttled(now, next) || (scanning && !mutable.value.automatic)) return
        next = advance(now, if (scanning) 400 else 200)
        val frame = pixels() ?: return
        if (frame.size != RegionTracker.WIDTH * RegionTracker.HEIGHT) return
        val tap = if (scanning) finder.find(frame) ?: return else pending
        pending = null
        val point = if (tap != null) tracker.acquire(frame, tap) else tracker.follow(frame)
        val old = mutable.value
        if (point == null) {
            direction = null
            val lost = !tracker.active && tap == null
            if (lost) finder.reset()
            val notify = lost && old.reminders && !throttled(now, quietUntil)
            if (notify) quietUntil = advance(now, COOLDOWN)
            mutable.value = old.copy(point = null, searching = tracker.active, automatic = old.automatic && !lost,
                event = when { lost -> FocusEvent.LOST; tap != null -> FocusEvent.WEAK; else -> null },
                alert = if (notify) now else old.alert)
            return
        }
        next = advance(now, 200)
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
        val notify = movement != null && gap(now, movedAt) >= 400 && !throttled(now, quietUntil)
        if (notify) {
            quietUntil = advance(now, COOLDOWN)
            clearAt = advance(now, 2400)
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

    private fun advance(now: Long, delta: Long) =
        if (now > Long.MAX_VALUE - delta) Long.MAX_VALUE else now + delta

    private fun throttled(now: Long, until: Long) =
        now < until || (now == Long.MAX_VALUE && until == Long.MAX_VALUE)

    private fun gap(now: Long, then: Long): Long {
        val diff = now - then
        return when {
            now >= then && diff < 0 -> Long.MAX_VALUE
            now < then && diff >= 0 -> Long.MAX_VALUE
            else -> diff
        }
    }

    companion object { private const val COOLDOWN = 8_000L }
}
