// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

internal sealed interface ErrandAction {
    data object Done : ErrandAction
    data object Undo : ErrandAction
    data object Later : ErrandAction
    data object CheckLater : ErrandAction
    data object StopCheck : ErrandAction
    data class Toggle(val index: Int) : ErrandAction
}

internal fun AgentTaskState.checklistText(marked: Set<Int> = checked) =
    DraftProtocol.pendingItems(goal).mapIndexed { index, item ->
        if (index in marked) "✓ $item" else "□ $item"
    }.joinToString("\n")

internal fun Mailbox.withReceipt(task: AgentTaskState, at: Long): Mailbox {
    val body = if (task.phase == TaskPhase.DONE) task.output else task.goal
    return copy(pending = null).append(listOf(Letter(body.take(600).dropLastWhile(Char::isHighSurrogate),
        at, taskId = task.id, scheduledFor = task.due)))
}

private fun saturatingAdd(now: Long, delay: Long): Long =
    if (now > Long.MAX_VALUE - delay) Long.MAX_VALUE else now + delay

/** A tap applies only to the most recent completed one-off, never a different run of a recurring job. */
internal fun AgentTaskState.edited(action: ErrandAction, now: Long): AgentTaskState? {
    if (cloud || offline || phase != TaskPhase.DONE || repeatDays != 0 ||
        latestReportAt <= 0 || latestReportAt > now) return null
    if (version == Long.MAX_VALUE) return null
    val next = copy(version = version + 1)
    if (kind == TaskKind.CHECKLIST) {
        val count = DraftProtocol.pendingItems(goal).size
        if (action == ErrandAction.StopCheck && checklistCheckAt > 0) return next.copy(checklistCheckAt = 0L)
        if (action == ErrandAction.CheckLater && !handled && checked.size < count && checklistCheckAt == 0L) {
            return next.copy(checklistCheckAt = saturatingAdd(now, 10 * LetterPolicy.MINUTE))
        }
        if (action !is ErrandAction.Toggle || action.index !in 0 until count) return null
        val marked = if (action.index in checked) checked - action.index else checked + action.index
        return next.copy(checked = marked, handled = marked.size == count, output = checklistText(marked),
            checklistCheckAt = if (marked.size == count) 0L else checklistCheckAt)
    }
    if (kind != TaskKind.REMINDER) return null
    return when (action) {
        ErrandAction.Done -> next.copy(handled = true).takeUnless { handled }
        ErrandAction.Undo -> next.copy(handled = false).takeIf { handled }
        ErrandAction.Later -> {
            if (handled) return null
            val at = saturatingAdd(now, 10 * LetterPolicy.MINUTE)
            transition(now, TaskPhase.QUEUED, TaskEvent.RESUMED).copy(
                scheduled = at, due = at, latestReportAt = 0L
            )
        }
        else -> null
    }
}

internal fun AgentTaskState.remainingForCheck(now: Long): List<String> {
    if (phase != TaskPhase.DONE || kind != TaskKind.CHECKLIST || repeatDays != 0 ||
        handled || offline || checklistCheckAt <= 0L || now < checklistCheckAt ||
        now - checklistCheckAt > 30 * LetterPolicy.MINUTE)
        return emptyList()
    return DraftProtocol.pendingItems(goal).filterIndexed { index, _ -> index !in checked }
}

/** Hide the scheduling placeholder once the corresponding actual report has arrived. */
internal fun List<Letter>.visibleReceipts(): List<Letter> {
    val seen = mutableSetOf<String>()
    return asReversed().filter { line ->
        line.taskId.isBlank() || line.checklistCheck || seen.add(line.taskId) || line.scheduledFor == 0L
    }.asReversed()
}
