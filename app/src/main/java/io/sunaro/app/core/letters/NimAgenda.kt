// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

/** Only a direct question may open this view. It never becomes a model prompt or a new task. */
internal object NimAgenda {
    private val ask = Regex(
        "^(?:帮我|给我)?(?:看看|查查|看一下|查一下|列一下)?(?:我)?(?:还有什么没做|还有什么没办|还有哪些事没做|" +
            "还有哪些事没办|还有什么要做|还有哪些事要做|有什么待办|未完成的事|我的待办|待办事项|我的提醒|" +
            "提醒和清单|清单还剩什么|还差什么没带|还有什么事没做)(?:吗|呢)?[？?。！!]*$"
    )

    fun requested(input: String): Boolean =
        input.length <= 50 && ask.matches(input.trim().replace(" ", ""))

    fun pending(tasks: List<AgentTaskState>): List<AgentTaskState> = tasks.asSequence()
        .filter { task -> task.awaitsUser || (!task.offline && !task.handled && task.kind == TaskKind.REMINDER &&
            task.phase in setOf(TaskPhase.QUEUED, TaskPhase.RUNNING)) }
        .sortedWith(compareBy<AgentTaskState> { it.phase != TaskPhase.DONE }.thenBy { it.due })
        .toList()
}

/** The scheduler finishes when a reminder or checklist arrives. Only the person can finish the errand. */
internal val AgentTaskState.awaitsUser: Boolean
    get() = !offline && !cloud && !handled && phase == TaskPhase.DONE && latestReportAt > 0L &&
        repeatDays == 0 && (kind == TaskKind.REMINDER ||
            DraftProtocol.pendingItems(goal).indices.any { it !in checked })

internal val AgentTaskState.inProgress: Boolean
    get() = phase != TaskPhase.DONE || needsDecision || watch?.active == true || awaitsUser
