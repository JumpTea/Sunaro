// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

internal val AgentTaskState.needsDecision: Boolean
    get() = watch?.needsReview == true || phase == TaskPhase.REVIEW || phase == TaskPhase.WAITING || phase == TaskPhase.INTERRUPTED

internal data class ActivityEntry(
    val time: Long,
    val id: String,
    val title: String,
    val event: TaskEvent? = null,
    val stage: ThoughtStage? = null
)

/** Project logs and latest thought states live in their owning records. No extra copies on disk. */
internal fun Mailbox.activities(decisions: Boolean): List<ActivityEntry> = buildList {
    for (task in tasks) {
        if (decisions && !task.needsDecision) continue
        val logs = task.timeline.asReversed()
        val title = task.goal.take(100).dropLastWhile(Char::isHighSurrogate)
        if (logs.isEmpty()) add(ActivityEntry(task.scheduled, task.id, title, TaskEvent.CREATED))
        for (log in if (decisions) logs.take(1) else logs)
            add(ActivityEntry(log.time, task.id, title, log.event))
    }
    for (item in thoughts) {
        if (decisions && item.stage !in setOf(ThoughtStage.WAITING, ThoughtStage.INTERRUPTED)) continue
        add(ActivityEntry(item.updated, item.id, item.text, stage = item.stage))
    }
}.sortedByDescending { it.time }
