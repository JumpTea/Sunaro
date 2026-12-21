// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.proactive

import java.math.BigInteger
import java.time.Instant
import java.time.ZoneId

/**
 * Local, offline proactive follow-up orchestrator.
 *
 * Safety contract (hard invariants):
 * - Input is metadata-only. [EmailSummarySignal] intentionally has no body field, so raw mail bodies
 *   can never enter or leave this engine.
 * - The engine performs no network, mail-send or calendar-write operations. It only returns
 *   suggestions whose [FollowupSuggestion.requiresUserConfirm] is always `true` and whose status is
 *   always [SuggestionStatus.PENDING_USER_CONFIRM].
 * - During [QuietHours] suggestions are silently buffered and never surfaced immediately.
 * - Ignored / handled items are remembered and are never suggested again; snoozed items wait until
 *   the requested time.
 * - A batch is capped at [ProactiveConfig.maxSuggestions] (hard maximum 3).
 */
class ProactiveFollowupEngine(
    private val config: ProactiveConfig = ProactiveConfig(),
) {
    private val suppressed = mutableSetOf<String>()
    private val snoozedUntil = mutableMapOf<String, Long>()
    private val buffer = linkedMapOf<String, FollowupSuggestion>()
    private var lastQuietHours: QuietHours? = null
    private var lastZone: ZoneId? = null

    /**
     * Evaluates the current signals and returns suggestions that are safe to surface.
     *
     * While quiet hours are active, [ProactiveFollowupResult.suggestions] is empty and candidates
     * are kept in [ProactiveFollowupResult.buffered] until quiet hours end or [drainBuffered] is
     * called. Outside quiet hours previously buffered suggestions are merged with fresh candidates,
     * revalidated and capped.
     */
    @Synchronized
    fun evaluate(input: ProactiveInput): ProactiveFollowupResult {
        lastQuietHours = input.quietHours
        lastZone = input.zone
        snoozedUntil.entries.removeAll { it.value <= input.now }
        pruneBuffer(input.now, input)

        val quiet = input.quietHours.isQuiet(input.now, input.zone)
        val fresh = buildCandidates(input)

        if (quiet) {
            for (suggestion in fresh) {
                if (!isExpired(suggestion, input.now)) buffer[suggestion.id] = suggestion
            }
            keepTopBuffered()
            return ProactiveFollowupResult(
                suggestions = emptyList(),
                buffered = orderedBuffer(),
                quietHoursActive = true,
                deliverAt = input.quietHours.nextEnd(input.now, input.zone),
            )
        }

        // Outside quiet hours: release buffered items together with fresh candidates.
        val merged = linkedMapOf<String, FollowupSuggestion>()
        for ((id, suggestion) in buffer) merged[id] = suggestion
        for (suggestion in fresh) merged[suggestion.id] = suggestion
        buffer.clear()

        val delivered = merged.values
            .filter { !isSuppressed(it.id, it.sourceId, input) && !isSnoozed(it.id, it.sourceId, input.now) }
            .filter { !isExpired(it, input.now) }
            .sortedWith(SUGGESTION_ORDER)
            .take(config.maxSuggestions)

        return ProactiveFollowupResult(
            suggestions = delivered,
            buffered = emptyList(),
            quietHoursActive = false,
            deliverAt = null,
        )
    }

    /**
     * Releases silently buffered suggestions once quiet hours have ended.
     * Entries whose slot or reply deadline has expired while buffered are discarded, never pushed.
     */
    @Synchronized
    fun drainBuffered(
        now: Long,
        zone: ZoneId = lastZone ?: ZoneId.systemDefault(),
        quietHours: QuietHours = lastQuietHours ?: QuietHours(),
    ): ProactiveFollowupResult {
        lastZone = zone
        lastQuietHours = quietHours
        snoozedUntil.entries.removeAll { it.value <= now }
        pruneBuffer(now, null)

        if (quietHours.isQuiet(now, zone)) {
            return ProactiveFollowupResult(
                suggestions = emptyList(),
                buffered = orderedBuffer(),
                quietHoursActive = true,
                deliverAt = quietHours.nextEnd(now, zone),
            )
        }

        val delivered = orderedBuffer()
            .filter { !isSuppressed(it.id, it.sourceId, null) && !isSnoozed(it.id, it.sourceId, now) }
            .filter { !isExpired(it, now) }
            .take(config.maxSuggestions)
        buffer.clear()
        return ProactiveFollowupResult(
            suggestions = delivered,
            buffered = emptyList(),
            quietHoursActive = false,
            deliverAt = null,
        )
    }

    /** Permanently suppresses one suggestion (accepts a suggestion id or a raw source id). */
    @Synchronized
    fun markIgnored(suggestionId: String) = suppress(suggestionId)

    @Synchronized
    fun markIgnored(suggestion: FollowupSuggestion) = suppress(suggestion.id)

    /** Permanently suppresses one suggestion as already handled. */
    @Synchronized
    fun markHandled(suggestionId: String) = suppress(suggestionId)

    @Synchronized
    fun markHandled(suggestion: FollowupSuggestion) = suppress(suggestion.id)

    /** Defers one suggestion until [until] (epoch millis). It can resurface at or after that time. */
    @Synchronized
    fun snooze(suggestionId: String, until: Long) {
        if (suggestionId.isBlank() || until <= 0L) return
        snoozedUntil[suggestionId] = until
        removeFromBuffer(suggestionId)
    }

    @Synchronized
    fun snooze(suggestion: FollowupSuggestion, until: Long) = snooze(suggestion.id, until)

    private fun suppress(id: String) {
        if (id.isBlank()) return
        suppressed.add(id)
        snoozedUntil.keys.removeAll { it == id || it == "email:$id" || it == "todo:$id" }
        removeFromBuffer(id)
    }

    private fun removeFromBuffer(id: String) {
        buffer.entries.removeAll { it.key == id || it.value.sourceId == id }
    }

    private fun pruneBuffer(now: Long, input: ProactiveInput?) {
        val iterator = buffer.entries.iterator()
        while (iterator.hasNext()) {
            val suggestion = iterator.next().value
            val drop = isSuppressed(suggestion.id, suggestion.sourceId, input) ||
                isSnoozed(suggestion.id, suggestion.sourceId, now) ||
                isExpired(suggestion, now)
            if (drop) iterator.remove()
        }
    }

    private fun keepTopBuffered() {
        val kept = orderedBuffer().take(config.maxBufferedSuggestions)
        buffer.clear()
        for (suggestion in kept) buffer[suggestion.id] = suggestion
    }

    private fun orderedBuffer(): List<FollowupSuggestion> =
        buffer.values.sortedWith(SUGGESTION_ORDER)

    private fun isSuppressed(key: String, sourceId: String, input: ProactiveInput?): Boolean {
        if (key in suppressed || sourceId in suppressed) return true
        if (input == null) return false
        return key in input.ignoredIds || sourceId in input.ignoredIds ||
            key in input.handledIds || sourceId in input.handledIds
    }

    private fun isSnoozed(key: String, sourceId: String, now: Long): Boolean {
        val keyUntil = snoozedUntil[key] ?: 0L
        val sourceUntil = snoozedUntil[sourceId] ?: 0L
        return keyUntil > now || sourceUntil > now
    }

    private fun isExpired(suggestion: FollowupSuggestion, now: Long): Boolean {
        val validUntil = suggestion.validUntil
        if (validUntil != null && validUntil <= now) return true
        val gap = suggestion.matchedGap
        if (gap != null && gap.endAt <= now) return true
        return false
    }

    private fun saturatingAdd(a: Long, b: Long): Long {
        val result = a + b
        if (((a xor result) and (b xor result)) < 0) {
            return if (a >= 0L) Long.MAX_VALUE else Long.MIN_VALUE
        }
        return result
    }

    private fun exceedsHorizon(deadline: Long, now: Long, horizonMillis: Long): Boolean =
        BigInteger.valueOf(deadline)
            .subtract(BigInteger.valueOf(now))
            .compareTo(BigInteger.valueOf(horizonMillis)) > 0

    private fun remainingMillis(deadline: Long, now: Long): Long {
        val diff = BigInteger.valueOf(deadline).subtract(BigInteger.valueOf(now))
        if (diff.signum() <= 0) return 0L
        return if (diff > BIG_LONG_MAX) Long.MAX_VALUE else diff.toLong()
    }

    private fun differenceAtLeast(a: Long, b: Long, threshold: Long): Boolean =
        BigInteger.valueOf(a)
            .subtract(BigInteger.valueOf(b))
            .compareTo(BigInteger.valueOf(threshold)) >= 0

    private fun buildCandidates(input: ProactiveInput): List<FollowupSuggestion> {
        val out = mutableListOf<FollowupSuggestion>()
        val seen = mutableSetOf<String>()

        for (signal in input.emailSignals) {
            if (signal.id.isBlank()) continue
            val key = emailKey(signal.id)
            if (!seen.add(key)) continue
            if (isBlocked(key, signal.id, input)) continue
            buildEmailSuggestion(signal, input)?.let { out.add(it) }
        }

        for (todo in input.todos) {
            if (todo.id.isBlank()) continue
            val key = todoKey(todo.id)
            if (!seen.add(key)) continue
            if (isBlocked(key, todo.id, input)) continue
            buildTodoSuggestion(todo, input)?.let { out.add(it) }
        }
        return out
    }

    private fun isBlocked(key: String, sourceId: String, input: ProactiveInput): Boolean =
        isSuppressed(key, sourceId, input) || isSnoozed(key, sourceId, input.now)

    private fun buildEmailSuggestion(
        signal: EmailSummarySignal,
        input: ProactiveInput,
    ): FollowupSuggestion? = when (signal.kind) {
        EmailSignalKind.INVITATION -> buildInvitationSuggestion(signal, input)
        EmailSignalKind.DEADLINE -> buildDeadlineEmailSuggestion(signal, input)
        EmailSignalKind.GENERAL -> null
    }

    private fun buildInvitationSuggestion(
        signal: EmailSummarySignal,
        input: ProactiveInput,
    ): FollowupSuggestion? {
        if (!signal.needsReply || signal.replied || signal.handled) return null
        val now = input.now
        val proposedStart = signal.proposedStartAt
        val durationMs = invitationDurationMs(signal)
        val proposedEnd = proposedStart?.let { start ->
            val explicitEnd = signal.proposedEndAt
            if (explicitEnd != null && explicitEnd > start) explicitEnd else saturatingAdd(start, durationMs)
        }

        // A meeting that already started, or an RSVP deadline that has passed, is expired.
        if (proposedStart != null && proposedStart <= now) return null
        if (proposedEnd != null && proposedEnd <= now) return null
        val hardDeadline = listOfNotNull(signal.deadlineAt, proposedStart).minOrNull()
        if (hardDeadline != null && hardDeadline <= now) return null
        val replyDeadline = hardDeadline ?: saturatingAdd(signal.receivedAt, config.invitationReplyWindowMillis)
        if (replyDeadline <= now) return null
        if (exceedsHorizon(replyDeadline, now, config.horizonMillis)) return null

        val match = if (proposedStart != null && proposedEnd != null && proposedEnd > proposedStart) {
            val covered = findCoveringGap(input.calendarGaps, now, proposedStart, proposedEnd)
            if (covered != null) {
                GapMatch(covered, CalendarGap(proposedStart, proposedEnd))
            } else {
                // Suggest an alternative free slot that does not collide with the proposed meeting.
                findSlotInGaps(
                    gaps = input.calendarGaps,
                    now = now,
                    requiredMs = durationMs,
                    deadline = saturatingAdd(now, config.horizonMillis),
                    avoidStart = proposedStart,
                    avoidEnd = proposedEnd,
                )
            }
        } else {
            findSlotInGaps(
                gaps = input.calendarGaps,
                now = now,
                requiredMs = durationMs,
                deadline = saturatingAdd(now, config.horizonMillis),
            )
        }

        val urgency = urgencyFor(hardDeadline, now, signal.receivedAt)
        val slot = match?.slot
        val validUntil = listOfNotNull(replyDeadline, slot?.endAt).minOrNull()
        val reason = when {
            match == null -> "未回复邀约临近，当前没有合适空档；建议查看原信后起草回复。"
            proposedStart != null && slot?.startAt == proposedStart ->
                "未回复邀约的提议时段落在空闲窗口中，建议起草回复确认。"
            proposedStart != null ->
                "原提议时段与日程冲突，已匹配另一段空闲窗口，建议起草回复改约。"
            else -> "未回复邀约尚未安排，已匹配可用空档，建议起草回复提议时间。"
        }
        return FollowupSuggestion(
            id = emailKey(signal.id),
            sourceId = signal.id,
            source = FollowupSource.EMAIL,
            title = signal.subject.ifBlank { signal.sender.ifBlank { "未回复邀约" } },
            reason = reason,
            urgency = urgency,
            score = scoreFor(urgency, hardDeadline, now, match != null, FollowupSource.EMAIL),
            action = FollowupAction.DRAFT_REPLY,
            availableActions = ALL_ACTIONS,
            deadlineAt = hardDeadline,
            matchedGap = match?.matchedGap,
            suggestedSlot = slot,
            validUntil = validUntil,
        )
    }

    private fun buildDeadlineEmailSuggestion(
        signal: EmailSummarySignal,
        input: ProactiveInput,
    ): FollowupSuggestion? {
        if (signal.handled) return null
        val deadline = signal.deadlineAt ?: return null
        val now = input.now
        if (deadline <= now) return null
        if (exceedsHorizon(deadline, now, config.horizonMillis)) return null

        val requiredMs = config.deadlineWorkMinutes.toLong() * MILLIS_PER_MINUTE
        val match = findSlotInGaps(input.calendarGaps, now, requiredMs, deadline)
        val slot = match?.slot
        val urgency = urgencyFor(deadline, now)
        val action = if (match != null) FollowupAction.ADD_CALENDAR_DRAFT else FollowupAction.VIEW_ORIGINAL
        val reason = if (match != null) {
            "临近截止的邮件任务已匹配截止前的空闲窗口，建议加入日历草稿预留处理时间。"
        } else {
            "临近截止的邮件任务在截止前没有足够空档，建议查看原信安排处理。"
        }
        return FollowupSuggestion(
            id = emailKey(signal.id),
            sourceId = signal.id,
            source = FollowupSource.EMAIL,
            title = signal.subject.ifBlank { signal.sender.ifBlank { "临近截止任务" } },
            reason = reason,
            urgency = urgency,
            score = scoreFor(urgency, deadline, now, match != null, FollowupSource.EMAIL),
            action = action,
            availableActions = ALL_ACTIONS,
            deadlineAt = deadline,
            matchedGap = match?.matchedGap,
            suggestedSlot = slot,
            validUntil = listOfNotNull(deadline, slot?.endAt).minOrNull(),
        )
    }

    private fun buildTodoSuggestion(
        todo: FollowupTodo,
        input: ProactiveInput,
    ): FollowupSuggestion? {
        if (todo.done || todo.handled) return null
        val now = input.now
        if (todo.dueAt <= now) return null
        if (exceedsHorizon(todo.dueAt, now, config.horizonMillis)) return null

        val minutes = if (todo.estimatedMinutes > 0) todo.estimatedMinutes else config.deadlineWorkMinutes
        val requiredMs = minutes.toLong() * MILLIS_PER_MINUTE
        val match = findSlotInGaps(input.calendarGaps, now, requiredMs, todo.dueAt)
        val slot = match?.slot
        val urgency = urgencyFor(todo.dueAt, now)
        val action = when {
            match != null -> FollowupAction.ADD_CALENDAR_DRAFT
            todo.linkedEmailId != null -> FollowupAction.VIEW_ORIGINAL
            else -> FollowupAction.SNOOZE
        }
        val reason = when {
            match != null -> "临近截止的任务已匹配截止前的空闲窗口，建议加入日历草稿预留 $minutes 分钟。"
            todo.linkedEmailId != null -> "临近截止的任务在截止前没有足够空档，建议查看关联原信后处理。"
            else -> "临近截止的任务在截止前没有足够空档，建议延后提醒或调整安排。"
        }
        return FollowupSuggestion(
            id = todoKey(todo.id),
            sourceId = todo.id,
            source = FollowupSource.TODO,
            title = todo.title.ifBlank { "临近截止任务" },
            reason = reason,
            urgency = urgency,
            score = scoreFor(urgency, todo.dueAt, now, match != null, FollowupSource.TODO),
            action = action,
            availableActions = ALL_ACTIONS,
            deadlineAt = todo.dueAt,
            matchedGap = match?.matchedGap,
            suggestedSlot = slot,
            validUntil = listOfNotNull(todo.dueAt, slot?.endAt).minOrNull(),
        )
    }

    private fun invitationDurationMs(signal: EmailSummarySignal): Long {
        val start = signal.proposedStartAt
        val end = signal.proposedEndAt
        if (start != null && end != null && end > start) {
            val diff = BigInteger.valueOf(end).subtract(BigInteger.valueOf(start))
            return if (diff > BIG_LONG_MAX) Long.MAX_VALUE else diff.toLong()
        }
        return config.invitationMinutes.toLong() * MILLIS_PER_MINUTE
    }

    private fun urgencyFor(deadline: Long?, now: Long, receivedAt: Long? = null): FollowupUrgency {
        if (deadline == null) {
            return if (
                receivedAt != null &&
                BigInteger.valueOf(now).subtract(BigInteger.valueOf(receivedAt))
                    .compareTo(BigInteger.valueOf(config.highWithinMillis)) >= 0
            ) {
                FollowupUrgency.HIGH
            } else {
                FollowupUrgency.NORMAL
            }
        }
        val remaining = BigInteger.valueOf(deadline).subtract(BigInteger.valueOf(now))
        return when {
            remaining <= BigInteger.valueOf(config.urgentWithinMillis) -> FollowupUrgency.CRITICAL
            remaining <= BigInteger.valueOf(config.highWithinMillis) -> FollowupUrgency.HIGH
            else -> FollowupUrgency.NORMAL
        }
    }

    private fun scoreFor(
        urgency: FollowupUrgency,
        deadline: Long?,
        now: Long,
        hasGap: Boolean,
        source: FollowupSource,
    ): Double {
        val base = when (urgency) {
            FollowupUrgency.CRITICAL -> 300.0
            FollowupUrgency.HIGH -> 200.0
            FollowupUrgency.NORMAL -> 100.0
        }
        val gapBonus = if (hasGap) 15.0 else 0.0
        val sourceBonus = if (source == FollowupSource.EMAIL) 2.0 else 0.0
        val remainingHours = deadline
            ?.let { remainingMillis(it, now) / MILLIS_PER_HOUR.toDouble() }
            ?: 72.0
        return base + gapBonus + sourceBonus - remainingHours.coerceAtMost(168.0) * 0.05
    }

    private data class GapMatch(val matchedGap: CalendarGap, val slot: CalendarGap)

    /** Future-only, valid, noise-filtered gaps, sorted by earliest availability. */
    private fun effectiveGaps(gaps: List<CalendarGap>, now: Long): List<CalendarGap> {
        val minLength = config.minimumGapMinutes * MILLIS_PER_MINUTE
        return gaps.asSequence()
            .map { gap -> CalendarGap(maxOf(gap.startAt, now), gap.endAt) }
            .filter { it.endAt > it.startAt && differenceAtLeast(it.endAt, it.startAt, minLength) }
            .sortedWith(compareBy<CalendarGap> { it.startAt }.thenBy { it.endAt })
            .toList()
    }

    private fun findCoveringGap(
        gaps: List<CalendarGap>,
        now: Long,
        start: Long,
        end: Long,
    ): CalendarGap? = effectiveGaps(gaps, now)
        .filter { it.startAt <= start && it.endAt >= end }
        .minWithOrNull(compareBy<CalendarGap> { it.startAt }.thenBy { it.endAt })

    /**
     * Finds the earliest future slot of [requiredMs] that fits inside a calendar gap, finishes no
     * later than [deadline] (when given) and does not overlap an avoided interval.
     */
    private fun findSlotInGaps(
        gaps: List<CalendarGap>,
        now: Long,
        requiredMs: Long,
        deadline: Long?,
        avoidStart: Long? = null,
        avoidEnd: Long? = null,
    ): GapMatch? {
        if (requiredMs <= 0L) return null
        val maxSafeStart = Long.MAX_VALUE - requiredMs
        for (gap in effectiveGaps(gaps, now)) {
            val candidates = mutableListOf(gap.startAt)
            if (avoidStart != null && avoidEnd != null && avoidEnd > avoidStart) {
                val gapStartEnd = if (gap.startAt > maxSafeStart) Long.MAX_VALUE else gap.startAt + requiredMs
                val overlapsAvoid = gap.startAt < avoidEnd && gapStartEnd > avoidStart
                if (overlapsAvoid) candidates.add(maxOf(gap.startAt, avoidEnd))
            }
            for (start in candidates) {
                if (start < now) continue
                // Reject slots whose end would overflow Long instead of wrapping into an inverted gap.
                if (start > maxSafeStart) continue
                val end = start + requiredMs
                if (end > gap.endAt) continue
                if (deadline != null && end > deadline) continue
                if (avoidStart != null && avoidEnd != null && avoidEnd > avoidStart &&
                    start < avoidEnd && end > avoidStart
                ) {
                    continue
                }
                return GapMatch(gap, CalendarGap(start, end))
            }
        }
        return null
    }

    companion object {
        const val HARD_MAX_SUGGESTIONS = 3
        const val EMAIL_PREFIX = "email:"
        const val TODO_PREFIX = "todo:"

        private const val MILLIS_PER_MINUTE = 60_000L
        private const val MILLIS_PER_HOUR = 3_600_000L
        private val BIG_LONG_MAX: BigInteger = BigInteger.valueOf(Long.MAX_VALUE)

        private val ALL_ACTIONS = listOf(
            FollowupAction.VIEW_ORIGINAL,
            FollowupAction.DRAFT_REPLY,
            FollowupAction.ADD_CALENDAR_DRAFT,
            FollowupAction.SNOOZE,
            FollowupAction.IGNORE,
        )

        private val SUGGESTION_ORDER: Comparator<FollowupSuggestion> =
            compareBy<FollowupSuggestion> { it.urgency.ordinal }
                .thenByDescending { it.score }
                .thenBy { it.deadlineAt ?: Long.MAX_VALUE }
                .thenBy { if (it.matchedGap == null) 1 else 0 }
                .thenBy { it.id }

        fun emailKey(id: String): String = EMAIL_PREFIX + id

        fun todoKey(id: String): String = TODO_PREFIX + id
    }
}

/** Tunable limits. [maxSuggestions] can never exceed the hard cap of 3. */
data class ProactiveConfig(
    val maxSuggestions: Int = ProactiveFollowupEngine.HARD_MAX_SUGGESTIONS,
    val maxBufferedSuggestions: Int = 12,
    val horizonMillis: Long = 7L * 24 * 60 * 60 * 1000,
    val urgentWithinMillis: Long = 6L * 60 * 60 * 1000,
    val highWithinMillis: Long = 24L * 60 * 60 * 1000,
    val invitationMinutes: Int = 60,
    val deadlineWorkMinutes: Int = 30,
    val minimumGapMinutes: Int = 5,
    val invitationReplyWindowMillis: Long = 7L * 24 * 60 * 60 * 1000,
) {
    init {
        require(maxSuggestions in 1..ProactiveFollowupEngine.HARD_MAX_SUGGESTIONS) {
            "maxSuggestions must be between 1 and ${ProactiveFollowupEngine.HARD_MAX_SUGGESTIONS}"
        }
        require(maxBufferedSuggestions >= maxSuggestions) {
            "maxBufferedSuggestions must be at least maxSuggestions"
        }
        require(horizonMillis > 0L) { "horizonMillis must be positive" }
        require(urgentWithinMillis in 1..highWithinMillis) {
            "urgentWithinMillis must be positive and no larger than highWithinMillis"
        }
        require(invitationMinutes > 0) { "invitationMinutes must be positive" }
        require(deadlineWorkMinutes > 0) { "deadlineWorkMinutes must be positive" }
        require(minimumGapMinutes > 0) { "minimumGapMinutes must be positive" }
        require(invitationReplyWindowMillis > 0L) { "invitationReplyWindowMillis must be positive" }
    }
}

enum class EmailSignalKind { INVITATION, DEADLINE, GENERAL }

enum class FollowupSource { EMAIL, TODO }

enum class FollowupUrgency { CRITICAL, HIGH, NORMAL }

/**
 * Suggested user action. The engine never executes any of these on its own; they are offers that
 * require explicit confirmation.
 */
enum class FollowupAction {
    VIEW_ORIGINAL,
    DRAFT_REPLY,
    ADD_CALENDAR_DRAFT,
    SNOOZE,
    IGNORE,
}

enum class SuggestionStatus { PENDING_USER_CONFIRM }

/**
 * Metadata-only email signal. There is no message body field by design; callers pass only the
 * short local summary and timing metadata needed for matching.
 */
data class EmailSummarySignal(
    val id: String,
    val sender: String,
    val subject: String,
    val summary: String,
    val kind: EmailSignalKind,
    val receivedAt: Long,
    val deadlineAt: Long? = null,
    val proposedStartAt: Long? = null,
    val proposedEndAt: Long? = null,
    val needsReply: Boolean = false,
    val replied: Boolean = false,
    val handled: Boolean = false,
)

data class FollowupTodo(
    val id: String,
    val title: String,
    val dueAt: Long,
    val estimatedMinutes: Int = 30,
    val done: Boolean = false,
    val handled: Boolean = false,
    val linkedEmailId: String? = null,
)

/** A future free window on the local calendar. Equality is based on the time range. */
data class CalendarGap(
    val startAt: Long,
    val endAt: Long,
)

/**
 * Daily quiet-hours window in the given time zone, expressed as minutes from local midnight.
 * [startMinuteOfDay] is inclusive and [endMinuteOfDay] is exclusive. Windows may cross midnight
 * (for example 22:00–07:00). Setting both to the same value disables quiet hours.
 */
data class QuietHours(
    val startMinuteOfDay: Int = 22 * 60,
    val endMinuteOfDay: Int = 7 * 60,
) {
    init {
        require(startMinuteOfDay in 0 until MINUTES_PER_DAY) { "Invalid quiet-hours start minute" }
        require(endMinuteOfDay in 0 until MINUTES_PER_DAY) { "Invalid quiet-hours end minute" }
    }

    fun isQuiet(at: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (startMinuteOfDay == endMinuteOfDay) return false
        val local = Instant.ofEpochMilli(at).atZone(zone).toLocalTime()
        val minute = local.hour * 60 + local.minute
        return if (startMinuteOfDay < endMinuteOfDay) {
            minute >= startMinuteOfDay && minute < endMinuteOfDay
        } else {
            minute >= startMinuteOfDay || minute < endMinuteOfDay
        }
    }

    /** The next local end boundary of quiet hours at or after [at]. */
    fun nextEnd(at: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        val zoned = Instant.ofEpochMilli(at).atZone(zone)
        var end = zoned.toLocalDate()
            .atTime(endMinuteOfDay / 60, endMinuteOfDay % 60)
            .atZone(zone)
        if (end.isBefore(zoned)) end = end.plusDays(1)
        val millis = try {
            end.toInstant().toEpochMilli()
        } catch (_: ArithmeticException) {
            Long.MAX_VALUE
        }
        return maxOf(millis, at)
    }

    companion object {
        private const val MINUTES_PER_DAY = 24 * 60
        val DISABLED = QuietHours(0, 0)
    }
}

/** Input snapshot for one local evaluation. */
data class ProactiveInput(
    val now: Long,
    val emailSignals: List<EmailSummarySignal> = emptyList(),
    val calendarGaps: List<CalendarGap> = emptyList(),
    val todos: List<FollowupTodo> = emptyList(),
    val quietHours: QuietHours = QuietHours(),
    val zone: ZoneId = ZoneId.systemDefault(),
    val ignoredIds: Set<String> = emptySet(),
    val handledIds: Set<String> = emptySet(),
)

/** A pending, user-confirmable suggestion. It can never be pre-approved or auto-executed. */
data class FollowupSuggestion(
    val id: String,
    val sourceId: String,
    val source: FollowupSource,
    val title: String,
    val reason: String,
    val urgency: FollowupUrgency,
    val score: Double,
    val action: FollowupAction,
    val availableActions: List<FollowupAction>,
    val deadlineAt: Long?,
    val matchedGap: CalendarGap?,
    val suggestedSlot: CalendarGap?,
    val validUntil: Long?,
) {
    /** Hard safety invariant: every suggestion stays in the pending-confirmation state. */
    val requiresUserConfirm: Boolean get() = true

    val status: SuggestionStatus get() = SuggestionStatus.PENDING_USER_CONFIRM

    init {
        require(action in availableActions) { "Primary action must be offered as an available action" }
        require(availableActions.isNotEmpty()) { "At least one action must be available" }
    }
}

data class ProactiveFollowupResult(
    val suggestions: List<FollowupSuggestion> = emptyList(),
    val buffered: List<FollowupSuggestion> = emptyList(),
    val quietHoursActive: Boolean = false,
    val deliverAt: Long? = null,
) {
    val bufferedCount: Int get() = buffered.size
    val hasSuggestions: Boolean get() = suggestions.isNotEmpty()
}
