// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.mail.MailIntake
import io.sunaro.app.core.mail.quickBlocked
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class AgendaTaskStamp(
    val id: String,
    val version: Long,
    val checked: Set<Int>,
    val handled: Boolean,
    val phase: TaskPhase,
    val due: Long
)

internal sealed interface AgendaBuildResult {
    class Ready(val snapshot: AgendaSnapshot) : AgendaBuildResult
    data object Empty : AgendaBuildResult
    data object Blocked : AgendaBuildResult
}

internal data class AgendaSnapshot(
    val stamps: List<AgendaTaskStamp>,
    val itemCount: Int,
    val taskCount: Int,
    val title: String,
    val text: String
) {
    fun matches(tasks: List<AgentTaskState>): Boolean = stamps == stampsOf(tasks)

    companion object {
        private val titleDate = DateTimeFormatter.ofPattern("M月d日", Locale.SIMPLIFIED_CHINESE)
        private val dueDate = DateTimeFormatter.ofPattern("uuuu年M月d日 HH:mm", Locale.SIMPLIFIED_CHINESE)

        fun stampsOf(tasks: List<AgentTaskState>): List<AgendaTaskStamp> =
            NimAgenda.pending(tasks).map {
                AgendaTaskStamp(it.id, it.version, it.checked, it.handled, it.phase, it.due)
            }

        fun build(
            tasks: List<AgentTaskState>,
            now: Long,
            zone: ZoneId = ZoneId.systemDefault()
        ): AgendaBuildResult {
            val pending = NimAgenda.pending(tasks)
            val lines = mutableListOf<String>()
            for (task in pending) {
                if (task.kind == TaskKind.CHECKLIST) {
                    val unchecked = DraftProtocol.pendingItems(task.goal)
                        .filterIndexed { index, _ -> index !in task.checked }
                    for (item in unchecked) {
                        lines += "- [ ] $item"
                    }
                } else if (task.kind == TaskKind.REMINDER) {
                    val label = task.goal.trim().replace(Regex("[\\r\\n]+"), " ")
                    if (label.isNotEmpty()) {
                        val deadline = task.due.takeIf { it > 0L } ?: task.scheduled.takeIf { it > 0L }
                        val line = if (deadline != null) {
                            val stamp = Instant.ofEpochMilli(deadline).atZone(zone).format(dueDate)
                            "$label（$stamp）"
                        } else label
                        lines += "- [ ] $line"
                    }
                }
            }
            if (lines.isEmpty()) return AgendaBuildResult.Empty
            val title = "未完成待办 · " + Instant.ofEpochMilli(now).atZone(zone).format(titleDate)
            val body = lines.joinToString("\n")
            if (body.length > MailIntake.LIMIT || quickBlocked(body) != null || quickBlocked(title) != null) {
                return AgendaBuildResult.Blocked
            }
            val stamps = pending.map {
                AgendaTaskStamp(it.id, it.version, it.checked, it.handled, it.phase, it.due)
            }
            return AgendaBuildResult.Ready(AgendaSnapshot(stamps, lines.size, pending.size, title, body))
        }
    }
}

/** Only a direct question may open this view. It never becomes a model prompt or a new task. */
internal object NimAgenda {
    private val ask = Regex(
        "^(?:帮我|给我)?(?:看看|查查|看一下|查一下|列一下)?(?:我)?(?:还有什么没做|还有什么没办|还有哪些事没做|" +
            "还有哪些事没办|还有什么要做|还有哪些事要做|有什么待办|未完成的事|我的待办|待办事项|我的提醒|" +
            "提醒和清单|清单还剩什么|还差什么没带|还有什么事没做)(?:吗|呢)?[？?。！!]*$"
    )

    private val english = Regex("""(?i)(?:please +)?(?:(?:show(?: +me)?|list|check) +)?(?:my +)?(?:to-?dos|tasks|reminders|pending +tasks|to-?do +list)[?.!]?""")

    fun requested(input: String): Boolean =
        input.length <= 50 && (ask.matches(input.trim().replace(" ", "")) || english.matches(input.trim()))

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
