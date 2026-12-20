// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.proactive.CalendarGap
import io.sunaro.app.core.connectors.proactive.EmailSignalKind
import io.sunaro.app.core.connectors.proactive.EmailSummarySignal
import io.sunaro.app.core.connectors.proactive.FollowupAction
import io.sunaro.app.core.connectors.proactive.FollowupSource
import io.sunaro.app.core.connectors.proactive.FollowupSuggestion
import io.sunaro.app.core.connectors.proactive.FollowupTodo
import io.sunaro.app.core.connectors.proactive.FollowupUrgency
import io.sunaro.app.core.connectors.proactive.ProactiveFollowupEngine
import io.sunaro.app.core.connectors.proactive.ProactiveInput
import io.sunaro.app.core.connectors.proactive.QuietHours
import io.sunaro.app.core.connectors.proactive.SuggestionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class ProactiveFollowupEngineTest {

    private val zone: ZoneId = ZoneId.of("UTC")
    private val quiet = QuietHours(22 * 60, 7 * 60)
    private val activeHours = QuietHours.DISABLED

    private fun at(day: Int, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(2026, 6, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun invitation(
        id: String,
        now: Long,
        proposedStartAt: Long? = null,
        proposedEndAt: Long? = null,
        deadlineAt: Long? = null,
        needsReply: Boolean = true,
        replied: Boolean = false,
        handled: Boolean = false,
        receivedAt: Long = now - 60_000L,
        kind: EmailSignalKind = EmailSignalKind.INVITATION,
    ) = EmailSummarySignal(
        id = id,
        sender = "Alice",
        subject = "项目评审邀约",
        summary = "想约一个时间评审方案",
        kind = kind,
        receivedAt = receivedAt,
        deadlineAt = deadlineAt,
        proposedStartAt = proposedStartAt,
        proposedEndAt = proposedEndAt,
        needsReply = needsReply,
        replied = replied,
        handled = handled,
    )

    private fun deadlineEmail(
        id: String,
        now: Long,
        deadlineAt: Long?,
        handled: Boolean = false,
        replied: Boolean = false,
    ) = EmailSummarySignal(
        id = id,
        sender = "Finance",
        subject = "报销材料截止提醒",
        summary = "请在截止前提交材料",
        kind = EmailSignalKind.DEADLINE,
        receivedAt = now - 60_000L,
        deadlineAt = deadlineAt,
        replied = replied,
        handled = handled,
    )

    private fun todo(
        id: String,
        dueAt: Long,
        estimatedMinutes: Int = 30,
        done: Boolean = false,
        handled: Boolean = false,
        linkedEmailId: String? = null,
        title: String = "提交季度报告",
    ) = FollowupTodo(
        id = id,
        title = title,
        dueAt = dueAt,
        estimatedMinutes = estimatedMinutes,
        done = done,
        handled = handled,
        linkedEmailId = linkedEmailId,
    )

    private fun input(
        now: Long,
        signals: List<EmailSummarySignal> = emptyList(),
        gaps: List<CalendarGap> = emptyList(),
        todos: List<FollowupTodo> = emptyList(),
        quietHours: QuietHours = activeHours,
        ignoredIds: Set<String> = emptySet(),
        handledIds: Set<String> = emptySet(),
    ) = ProactiveInput(
        now = now,
        emailSignals = signals,
        calendarGaps = gaps,
        todos = todos,
        quietHours = quietHours,
        zone = zone,
        ignoredIds = ignoredIds,
        handledIds = handledIds,
    )

    private fun assertPendingConfirmation(suggestion: FollowupSuggestion) {
        assertTrue(suggestion.requiresUserConfirm)
        assertEquals(SuggestionStatus.PENDING_USER_CONFIRM, suggestion.status)
        assertTrue(suggestion.availableActions.contains(FollowupAction.SNOOZE))
        assertTrue(suggestion.availableActions.contains(FollowupAction.IGNORE))
    }

    @Test
    fun unansweredInvitationMatchesCoveringGapAndStaysPendingConfirmation() {
        val now = at(15, 9)
        val gap = CalendarGap(at(15, 14), at(15, 16))
        val engine = ProactiveFollowupEngine()
        val result = engine.evaluate(
            input(
                now = now,
                signals = listOf(
                    invitation(
                        "inv-1",
                        now,
                        proposedStartAt = at(15, 14),
                        proposedEndAt = at(15, 15),
                    )
                ),
                gaps = listOf(gap),
            )
        )

        assertEquals(1, result.suggestions.size)
        assertFalse(result.quietHoursActive)
        val suggestion = result.suggestions.single()
        assertEquals("email:inv-1", suggestion.id)
        assertEquals("inv-1", suggestion.sourceId)
        assertEquals(FollowupSource.EMAIL, suggestion.source)
        assertEquals(FollowupUrgency.CRITICAL, suggestion.urgency)
        assertEquals(FollowupAction.DRAFT_REPLY, suggestion.action)
        assertEquals(gap, suggestion.matchedGap)
        assertEquals(CalendarGap(at(15, 14), at(15, 15)), suggestion.suggestedSlot)
        assertEquals(at(15, 14), suggestion.deadlineAt)
        assertPendingConfirmation(suggestion)
        assertTrue(
            suggestion.availableActions.containsAll(
                listOf(
                    FollowupAction.VIEW_ORIGINAL,
                    FollowupAction.DRAFT_REPLY,
                    FollowupAction.ADD_CALENDAR_DRAFT,
                    FollowupAction.SNOOZE,
                    FollowupAction.IGNORE,
                )
            )
        )
    }

    @Test
    fun deadlineTodoMatchesEarliestFittingGapBeforeDue() {
        val now = at(15, 9)
        val gaps = listOf(
            CalendarGap(at(15, 9), at(15, 9, 20)), // too short for 45 minutes
            CalendarGap(at(15, 10), at(15, 11)),
            CalendarGap(at(15, 13), at(15, 14, 30)),
        )
        val engine = ProactiveFollowupEngine()
        val result = engine.evaluate(
            input(
                now = now,
                gaps = gaps,
                todos = listOf(todo("t1", dueAt = at(15, 16), estimatedMinutes = 45)),
            )
        )

        val suggestion = result.suggestions.single()
        assertEquals("todo:t1", suggestion.id)
        assertEquals(FollowupSource.TODO, suggestion.source)
        assertEquals(FollowupUrgency.HIGH, suggestion.urgency)
        assertEquals(FollowupAction.ADD_CALENDAR_DRAFT, suggestion.action)
        assertEquals(CalendarGap(at(15, 10), at(15, 11)), suggestion.matchedGap)
        assertEquals(CalendarGap(at(15, 10), at(15, 10, 45)), suggestion.suggestedSlot)
        assertPendingConfirmation(suggestion)
    }

    @Test
    fun invitationWithTimeConflictGetsAlternativeFreeSlot() {
        val now = at(15, 9)
        val engine = ProactiveFollowupEngine()
        val result = engine.evaluate(
            input(
                now = now,
                signals = listOf(
                    invitation(
                        "inv-conflict",
                        now,
                        proposedStartAt = at(15, 14),
                        proposedEndAt = at(15, 15),
                    )
                ),
                gaps = listOf(CalendarGap(at(15, 15), at(15, 17))),
            )
        )

        val suggestion = result.suggestions.single()
        assertEquals(FollowupAction.DRAFT_REPLY, suggestion.action)
        assertEquals(CalendarGap(at(15, 15), at(15, 17)), suggestion.matchedGap)
        assertEquals(CalendarGap(at(15, 15), at(15, 16)), suggestion.suggestedSlot)
        assertTrue(suggestion.reason.contains("改约"))
        assertPendingConfirmation(suggestion)
    }

    @Test
    fun urgencyRankingAndHardLimitOfThreeSuggestions() {
        val now = at(15, 9)
        val gaps = listOf(
            CalendarGap(at(15, 9), at(15, 18)),
            CalendarGap(at(16, 9), at(16, 18)),
            CalendarGap(at(17, 9), at(17, 18)),
        )
        val engine = ProactiveFollowupEngine()
        val result = engine.evaluate(
            input(
                now = now,
                signals = listOf(deadlineEmail("e-high", now, deadlineAt = at(15, 18))),
                gaps = gaps,
                todos = listOf(
                    todo("crit", dueAt = at(15, 11), title = "最紧急任务"),
                    todo("high-near", dueAt = at(15, 16), title = "较紧急任务"),
                    todo("high-later", dueAt = at(16, 5), title = "今晚任务"),
                    todo("normal", dueAt = at(17, 9), title = "两天后任务"),
                ),
            )
        )

        assertEquals(3, result.suggestions.size)
        assertEquals(ProactiveFollowupEngine.HARD_MAX_SUGGESTIONS, result.suggestions.size)
        assertEquals("todo:crit", result.suggestions.first().id)
        assertEquals(FollowupUrgency.CRITICAL, result.suggestions.first().urgency)
        assertTrue(result.suggestions.none { it.urgency == FollowupUrgency.NORMAL })
        assertTrue(result.suggestions.none { it.id == "todo:normal" })
        val ranks = result.suggestions.map { it.urgency.ordinal }
        assertEquals(ranks.sorted(), ranks)
        assertEquals(3, result.suggestions.map { it.id }.toSet().size)
        result.suggestions.forEach { assertPendingConfirmation(it) }
    }

    @Test
    fun primaryActionsCoverReplyCalendarViewAndSnoozeBranches() {
        val now = at(15, 9)

        val invite = ProactiveFollowupEngine().evaluate(
            input(
                now = now,
                signals = listOf(
                    invitation(
                        "inv",
                        now,
                        proposedStartAt = at(15, 14),
                        proposedEndAt = at(15, 15),
                    )
                ),
                gaps = listOf(CalendarGap(at(15, 14), at(15, 16))),
            )
        ).suggestions.single()
        assertEquals(FollowupAction.DRAFT_REPLY, invite.action)

        val deadlineWithGap = ProactiveFollowupEngine().evaluate(
            input(
                now = now,
                signals = listOf(deadlineEmail("deadline-gap", now, deadlineAt = at(15, 15))),
                gaps = listOf(CalendarGap(at(15, 14), at(15, 16))),
            )
        ).suggestions.single()
        assertEquals(FollowupAction.ADD_CALENDAR_DRAFT, deadlineWithGap.action)
        assertNotNull(deadlineWithGap.suggestedSlot)

        val deadlineWithoutGap = ProactiveFollowupEngine().evaluate(
            input(
                now = now,
                signals = listOf(deadlineEmail("deadline-nogap", now, deadlineAt = at(15, 15))),
            )
        ).suggestions.single()
        assertEquals(FollowupAction.VIEW_ORIGINAL, deadlineWithoutGap.action)
        assertNull(deadlineWithoutGap.matchedGap)
        assertNull(deadlineWithoutGap.suggestedSlot)

        val todoWithoutGap = ProactiveFollowupEngine().evaluate(
            input(
                now = now,
                todos = listOf(todo("todo-nogap", dueAt = at(15, 15), estimatedMinutes = 30)),
            )
        ).suggestions.single()
        assertEquals(FollowupAction.SNOOZE, todoWithoutGap.action)
        assertNull(todoWithoutGap.matchedGap)
    }

    @Test
    fun quietHoursBufferSilentlyAndReleaseAfterQuietEnds() {
        val night = at(15, 23)
        val gap = CalendarGap(at(16, 7, 30), at(16, 9))
        val engine = ProactiveFollowupEngine()
        val nightInput = input(
            now = night,
            gaps = listOf(gap),
            todos = listOf(todo("night-task", dueAt = at(16, 12), estimatedMinutes = 60)),
            quietHours = quiet,
        )

        val buffered = engine.evaluate(nightInput)
        assertTrue(buffered.quietHoursActive)
        assertTrue(buffered.suggestions.isEmpty())
        assertEquals(1, buffered.bufferedCount)
        assertEquals(at(16, 7), buffered.deliverAt)
        assertEquals("todo:night-task", buffered.buffered.single().id)
        assertPendingConfirmation(buffered.buffered.single())

        // Still inside quiet hours: silent buffer is retained, nothing is surfaced.
        val stillQuiet = engine.drainBuffered(at(16, 6), zone, quiet)
        assertTrue(stillQuiet.quietHoursActive)
        assertTrue(stillQuiet.suggestions.isEmpty())
        assertEquals(1, stillQuiet.bufferedCount)
        assertEquals(at(16, 7), stillQuiet.deliverAt)

        // Quiet hours end at 07:00; the buffered item is still valid at 07:05.
        val released = engine.drainBuffered(at(16, 7, 5), zone, quiet)
        assertFalse(released.quietHoursActive)
        assertTrue(released.buffered.isEmpty())
        assertEquals(1, released.suggestions.size)
        val suggestion = released.suggestions.single()
        assertEquals("todo:night-task", suggestion.id)
        assertEquals(CalendarGap(at(16, 7, 30), at(16, 9)), suggestion.matchedGap)
        assertEquals(CalendarGap(at(16, 7, 30), at(16, 8, 30)), suggestion.suggestedSlot)
        assertPendingConfirmation(suggestion)

        // Buffer is drained once; a subsequent drain does not replay it.
        assertTrue(engine.drainBuffered(at(16, 7, 10), zone, quiet).suggestions.isEmpty())
    }

    @Test
    fun evaluateOutsideQuietHoursAutomaticallyReleasesBuffer() {
        val night = at(15, 23)
        val morning = at(16, 7, 5)
        val engine = ProactiveFollowupEngine()
        val base = input(
            now = night,
            gaps = listOf(CalendarGap(at(16, 7, 30), at(16, 9))),
            todos = listOf(todo("auto-release", dueAt = at(16, 12), estimatedMinutes = 60)),
            quietHours = quiet,
        )

        val buffered = engine.evaluate(base)
        assertEquals(1, buffered.bufferedCount)
        assertTrue(buffered.suggestions.isEmpty())

        val released = engine.evaluate(base.copy(now = morning))
        assertFalse(released.quietHoursActive)
        assertEquals(1, released.suggestions.size)
        assertEquals("todo:auto-release", released.suggestions.single().id)
        assertTrue(engine.drainBuffered(at(16, 7, 10), zone, quiet).suggestions.isEmpty())
    }

    @Test
    fun bufferedSuggestionWhoseWindowExpiresIsNeverPushed() {
        val night = at(15, 23)
        val engine = ProactiveFollowupEngine()
        val nightInput = input(
            now = night,
            gaps = listOf(CalendarGap(at(16, 7), at(16, 8))),
            todos = listOf(todo("expiring", dueAt = at(16, 9), estimatedMinutes = 60)),
            quietHours = quiet,
        )

        val buffered = engine.evaluate(nightInput)
        assertTrue(buffered.quietHoursActive)
        assertEquals(1, buffered.bufferedCount)

        // Quiet hours are over, but the matched slot (07:00-08:00) already expired by 08:05.
        val late = engine.drainBuffered(at(16, 8, 5), zone, quiet)
        assertFalse(late.quietHoursActive)
        assertTrue(late.suggestions.isEmpty())
        assertTrue(late.buffered.isEmpty())
    }

    @Test
    fun quietHoursWrapAcrossMidnightAndAreExclusiveAtEnd() {
        assertTrue(quiet.isQuiet(at(15, 23), zone))
        assertTrue(quiet.isQuiet(at(16, 0, 30), zone))
        assertTrue(quiet.isQuiet(at(16, 6, 59), zone))
        assertFalse(quiet.isQuiet(at(16, 7), zone))
        assertFalse(quiet.isQuiet(at(16, 12), zone))
        assertEquals(at(16, 7), quiet.nextEnd(at(15, 23), zone))
        assertEquals(at(16, 7), quiet.nextEnd(at(16, 1), zone))

        val daytime = QuietHours(12 * 60, 14 * 60)
        assertTrue(daytime.isQuiet(at(15, 12), zone))
        assertTrue(daytime.isQuiet(at(15, 13, 59), zone))
        assertFalse(daytime.isQuiet(at(15, 14), zone))
        assertEquals(at(15, 14), daytime.nextEnd(at(15, 12, 30), zone))
        assertFalse(QuietHours.DISABLED.isQuiet(at(15, 23), zone))
    }

    @Test
    fun ignoredAndHandledSuggestionsAreDeduplicatedAcrossEvaluations() {
        val now = at(15, 9)
        val engine = ProactiveFollowupEngine()
        val snapshot = input(
            now = now,
            gaps = listOf(CalendarGap(at(15, 9, 30), at(15, 15))),
            todos = listOf(
                todo("t1", dueAt = at(15, 11), title = "任务一"),
                todo("t2", dueAt = at(15, 12), title = "任务二"),
            ),
        )

        val first = engine.evaluate(snapshot)
        assertEquals(setOf("todo:t1", "todo:t2"), first.suggestions.map { it.id }.toSet())

        val t1 = first.suggestions.first { it.id == "todo:t1" }
        engine.markIgnored(t1)
        val afterIgnore = engine.evaluate(snapshot)
        assertEquals(listOf("todo:t2"), afterIgnore.suggestions.map { it.id })

        engine.markHandled("todo:t2")
        assertTrue(engine.evaluate(snapshot).suggestions.isEmpty())
    }

    @Test
    fun repliedDoneHandledAndInputDismissedItemsAreExcluded() {
        val now = at(15, 9)
        val engine = ProactiveFollowupEngine()
        val gaps = listOf(CalendarGap(at(15, 10), at(15, 15)))
        val result = engine.evaluate(
            input(
                now = now,
                gaps = gaps,
                signals = listOf(
                    invitation("replied", now, proposedStartAt = at(15, 14), replied = true),
                    invitation("handled", now, proposedStartAt = at(15, 14), handled = true),
                    invitation("no-reply-needed", now, proposedStartAt = at(15, 14), needsReply = false),
                    deadlineEmail("handled-deadline", now, deadlineAt = at(15, 14), handled = true),
                    EmailSummarySignal(
                        id = "general",
                        sender = "News",
                        subject = "普通通知",
                        summary = "无需跟进",
                        kind = EmailSignalKind.GENERAL,
                        receivedAt = now - 60_000L,
                    ),
                    deadlineEmail("input-handled-email", now, deadlineAt = at(15, 14)),
                ),
                todos = listOf(
                    todo("done", dueAt = at(15, 12), done = true),
                    todo("handled-todo", dueAt = at(15, 12), handled = true),
                    todo("ignored-input", dueAt = at(15, 12)),
                    todo("raw-ignored-input", dueAt = at(15, 12)),
                ),
                ignoredIds = setOf("todo:ignored-input", "raw-ignored-input"),
                handledIds = setOf("input-handled-email"),
            )
        )

        assertTrue(result.suggestions.isEmpty())
    }

    @Test
    fun snoozedSuggestionReturnsOnlyAfterSnoozeExpires() {
        val now = at(15, 9)
        val engine = ProactiveFollowupEngine()
        val snapshot = input(
            now = now,
            gaps = listOf(CalendarGap(at(15, 10), at(15, 12))),
            todos = listOf(todo("snoozy", dueAt = at(15, 14))),
        )

        val suggestion = engine.evaluate(snapshot).suggestions.single()
        engine.snooze(suggestion, at(15, 9, 30))
        assertTrue(engine.evaluate(snapshot).suggestions.isEmpty())
        assertTrue(engine.evaluate(snapshot.copy(now = at(15, 9, 29))).suggestions.isEmpty())

        val resurfaced = engine.evaluate(snapshot.copy(now = at(15, 9, 30)))
        assertEquals(1, resurfaced.suggestions.size)
        assertEquals("todo:snoozy", resurfaced.suggestions.single().id)
    }

    @Test
    fun expiredProposalsDeadlinesAndPastGapsAreNeverSuggested() {
        val now = at(15, 12)
        val engine = ProactiveFollowupEngine()
        val result = engine.evaluate(
            input(
                now = now,
                gaps = listOf(
                    CalendarGap(at(15, 9), at(15, 11)), // already ended
                    CalendarGap(at(15, 11, 30), at(15, 12)), // ends exactly now
                ),
                signals = listOf(
                    invitation(
                        "past-proposal",
                        now,
                        proposedStartAt = at(15, 11),
                        proposedEndAt = at(15, 12),
                    ),
                    invitation(
                        "past-rsvp",
                        now,
                        proposedStartAt = at(15, 15),
                        deadlineAt = at(15, 11),
                    ),
                    deadlineEmail("past-deadline", now, deadlineAt = at(15, 11, 30)),
                    deadlineEmail("deadline-now", now, deadlineAt = now),
                ),
                todos = listOf(
                    todo("past-due", dueAt = at(15, 11)),
                    todo("due-now", dueAt = now),
                ),
            )
        )

        assertTrue(result.suggestions.isEmpty())
        assertTrue(result.buffered.isEmpty())
    }

    @Test
    fun elapsedGapIsClippedToFutureAndTinyGapsAreIgnored() {
        val now = at(15, 12)
        val engine = ProactiveFollowupEngine()
        val result = engine.evaluate(
            input(
                now = now,
                gaps = listOf(
                    CalendarGap(at(15, 11, 30), at(15, 12, 40)), // 40 future minutes from now
                    CalendarGap(at(15, 13), at(15, 13, 3)), // only 3 minutes: below minimum gap
                ),
                todos = listOf(
                    todo("fits-remaining", dueAt = at(15, 14), estimatedMinutes = 30),
                ),
            )
        )

        assertEquals(1, result.suggestions.size)
        val fits = result.suggestions.first { it.id == "todo:fits-remaining" }
        assertEquals(FollowupAction.ADD_CALENDAR_DRAFT, fits.action)
        assertEquals(CalendarGap(now, at(15, 12, 40)), fits.matchedGap)
        assertEquals(CalendarGap(now, at(15, 12, 30)), fits.suggestedSlot)
        assertTrue(fits.matchedGap!!.startAt >= now)

        val tinyOnly = engine.evaluate(
            input(
                now = now,
                gaps = listOf(CalendarGap(at(15, 13), at(15, 13, 3))), // only 3 minutes: below minimum gap
                todos = listOf(todo("tiny-gap-only", dueAt = at(15, 14), estimatedMinutes = 3)),
            )
        )
        val noFit = tinyOnly.suggestions.first { it.id == "todo:tiny-gap-only" }
        assertEquals(FollowupAction.SNOOZE, noFit.action)
        assertNull(noFit.matchedGap)
        assertNull(noFit.suggestedSlot)
    }
}
