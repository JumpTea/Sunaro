// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.connectors.proactive.CalendarGap
import io.sunaro.app.core.connectors.proactive.FollowupTodo
import io.sunaro.app.core.connectors.proactive.ProactiveConfig
import io.sunaro.app.core.connectors.proactive.ProactiveFollowupEngine
import io.sunaro.app.core.connectors.proactive.ProactiveInput
import io.sunaro.app.core.connectors.proactive.QuietHours
import io.sunaro.app.core.hub.BusySlot
import io.sunaro.app.core.hub.CalendarRead
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal data class FollowupItem(val task: AgentTaskState, val slot: CalendarGap? = null) {
    val title: String get() = if (task.kind == TaskKind.CHECKLIST) {
        DraftProtocol.pendingItems(task.goal).filterIndexed { i, _ -> i !in task.checked }.joinToString("、")
    } else task.goal

    fun current(box: Mailbox, now: Long): Boolean = !box.paused && task in box.tasks &&
        (if (task.awaitsUser) task.latestReportAt <= now else task.due > now) &&
        (slot == null || slot.startAt > now && slot.endAt <= task.due)

    fun stillFree(box: Mailbox, now: Long, busy: List<BusySlot>?): Boolean =
        slot != null && current(box, now) && calendar() != null && busy != null &&
            busy.size < CalendarRead.MAX_SLOTS && busy.none { it.end <= it.start } &&
            !CalendarRead.busy(busy, slot.startAt, slot.endAt)

    fun calendar(): AppStep? {
        val start = slot?.startAt ?: return null
        val duration = ((slot.endAt - start) / LetterPolicy.MINUTE).toInt()
        if (duration !in 15..240 || slot.endAt - start != duration * LetterPolicy.MINUTE ||
            task.awaitsUser || task.due < slot.endAt
        ) return null
        val text = calendarTitle(title)
        if (text != title.trim() || text.length > 90 || LetterPolicy.sensitive(text)) return null
        return AppStep(NimTool.CALENDAR, "", text, start, durationMinutes = duration)
            .takeIf { it.valid() && !hasForbiddenText(text) }
    }
}

/** Foreground suggestions use local tasks only. An automatic hint neither reads a calendar nor creates work. */
internal object NimFollowups {
    private const val MINUTE = LetterPolicy.MINUTE
    private val horizon = ProactiveConfig().horizonMillis
    private val quiet = QuietHours(22 * 60, 8 * 60)
    private val format = DateTimeFormatter.ofPattern("M月d日 HH:mm")
    fun time(at: Long, zone: ZoneId = ZoneId.systemDefault()) = Instant.ofEpochMilli(at).atZone(zone).format(format)

    fun automatic(box: Mailbox, level: Int?, now: Long, zone: ZoneId = ZoneId.systemDefault()): FollowupItem? {
        if (level != 2 || box.paused || box.meeting != null || quiet.isQuiet(now, zone)) return null
        return box.tasks.filter { task ->
            task.awaitsUser && !task.followupDismissed && task.checklistCheckAt == 0L &&
                now - task.latestReportAt in 10 * MINUTE until 24 * 60 * MINUTE
        }.maxByOrNull { it.latestReportAt }?.let { FollowupItem(it) }
    }

    fun dayEnd(now: Long, zone: ZoneId) = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        .plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    /** Skip provider access if even an empty calendar could not yield a usable draft. */
    fun canSuggestSlot(box: Mailbox, now: Long, zone: ZoneId, query: SlotQuery? = null): Boolean {
        if (box.paused) return false
        val start = query?.start ?: now
        val end = query?.end ?: dayEnd(now, zone)
        val duration = query?.durationMinutes ?: 60
        val earliest = gapsInWindow(now, start, end, duration, emptyList()).firstOrNull()?.startAt ?: return false
        val slot = CalendarGap(earliest, earliest + duration * MINUTE)
        return NimAgenda.pending(box.tasks).any {
            it.runnable && it.due >= slot.endAt && it.due - now <= horizon && FollowupItem(it, slot).calendar() != null
        }
    }

    /** Round up, leave time for review and combine overlaps. Missing data can never imply free time. */
    fun gapsInWindow(
        now: Long,
        windowStart: Long,
        windowEnd: Long,
        durationMinutes: Int,
        busy: List<BusySlot>?
    ): List<CalendarGap> {
        if (busy == null || busy.size >= CalendarRead.MAX_SLOTS || busy.any { it.end <= it.start }) return emptyList()
        if (durationMinutes !in 15..240 || windowEnd <= windowStart) return emptyList()
        val required = durationMinutes * MINUTE
        fun rounded(at: Long) = Math.floorDiv(at + 5 * MINUTE - 1, 5 * MINUTE) * 5 * MINUTE
        var cursor = rounded(maxOf(now + 5 * MINUTE, windowStart))
        val result = mutableListOf<CalendarGap>()
        for (slot in busy.sortedBy { it.start }) {
            if (cursor >= windowEnd || slot.start >= windowEnd) break
            if (slot.end <= cursor) continue
            if (slot.start - cursor >= required) result += CalendarGap(cursor, slot.start)
            cursor = rounded(minOf(windowEnd, slot.end))
        }
        if (windowEnd - cursor >= required) result += CalendarGap(cursor, windowEnd)
        return result
    }

    fun gaps(now: Long, zone: ZoneId, busy: List<BusySlot>?): List<CalendarGap> {
        val day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val start = day.atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        val end = day.atTime(22, 0).atZone(zone).toInstant().toEpochMilli()
        return gapsInWindow(now, start, end, 60, busy)
    }

    fun firstSlot(
        now: Long,
        query: SlotQuery,
        busy: List<BusySlot>?,
        deadline: Long? = null,
        excludeStarts: Set<Long> = emptySet()
    ): CalendarGap? {
        val durMs = query.durationMinutes * MINUTE
        val stepMs = minOf(30, query.durationMinutes) * MINUTE
        for (gap in gapsInWindow(now, query.start, query.end, query.durationMinutes, busy)) {
            var candidate = gap.startAt
            while (candidate <= Long.MAX_VALUE - durMs &&
                candidate + durMs <= gap.endAt &&
                (deadline == null || candidate + durMs <= deadline)
            ) {
                if (candidate !in excludeStarts) return CalendarGap(candidate, candidate + durMs)
                candidate += stepMs
            }
        }
        return null
    }

    fun slotStillFree(now: Long, slot: CalendarGap, busy: List<BusySlot>?): Boolean =
        slot.startAt > now && slot.endAt > slot.startAt && busy != null &&
            busy.size < CalendarRead.MAX_SLOTS && busy.none { it.end <= it.start } &&
            !CalendarRead.busy(busy, slot.startAt, slot.endAt)

    /** A direct question can be answered during quiet hours. Never enqueue a future nudge here. */
    fun requested(engine: ProactiveFollowupEngine, box: Mailbox, now: Long, zone: ZoneId,
        busy: List<BusySlot>? = null, calendar: Boolean = false, query: SlotQuery? = null): List<FollowupItem> {
        if (box.paused) return emptyList()
        val tasks = NimAgenda.pending(box.tasks)
        val waiting = tasks.filter { it.awaitsUser && it.latestReportAt <= now }
            .sortedByDescending { it.latestReportAt }.map { FollowupItem(it) }
        val upcoming = tasks.filter { it.runnable && it.due > now }.associateBy { it.id }
        val durationMinutes = query?.durationMinutes ?: 60
        val availableGaps = when {
            !calendar -> emptyList()
            query != null -> gapsInWindow(now, query.start, query.end, query.durationMinutes, busy)
            else -> gaps(now, zone, busy)
        }
        // Keep titles out of the shared engine. It orders opaque task ids by urgency.
        val ranked = engine.evaluate(ProactiveInput(now, zone = zone, quietHours = QuietHours.DISABLED,
            todos = upcoming.values.map { FollowupTodo(it.id, "", it.due, estimatedMinutes = durationMinutes) },
            calendarGaps = availableGaps)).suggestions
        val due = ranked.mapNotNull { suggestion ->
            val task = upcoming[suggestion.sourceId] ?: return@mapNotNull null
            FollowupItem(task, suggestion.suggestedSlot.takeIf { calendar })
        }
        // One proposed time at a time. A fresh calendar read is required before proposing another.
        val chosen = if (calendar) due.firstOrNull { it.calendar() != null } else null
        return (listOfNotNull(chosen) + waiting + due.filter { it != chosen }.map { it.copy(slot = null) })
            .take(ProactiveFollowupEngine.HARD_MAX_SUGGESTIONS)
    }
}
