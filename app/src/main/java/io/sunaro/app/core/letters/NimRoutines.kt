// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import kotlinx.serialization.Serializable
import java.text.DateFormat
import java.util.Date
import java.util.UUID

@Serializable
internal enum class RoutineSchedule(val label: String) {
    WEEKDAY_MORNING("工作日早晨 08:30"),
    DAILY_MORNING("每天早晨 08:30"),
    DAILY_EVENING("每天傍晚 18:30"),
    MANUAL_ONLY("仅手动触发")
}

@Serializable
internal enum class RoutineStepKind(val label: String, val autoRunnable: Boolean) {
    READ_CALENDAR("读取当日会议与忙闲", true),
    READ_PENDING_TASKS("汇总未完成待办与提醒", true),
    READ_MAIL_SUMMARY("汇总未读邮件摘要", true),
    READ_MONITORS("检查已跟踪的变化", true),
    CREATE_NOTE_DRAFT("整理为本地笔记草稿", false),
    OPEN_CALENDAR_DRAFT("安排空档并打开日历草稿", false),
    SEND_MAIL_DRAFT("生成邮件回复草稿", false),
    CONTROL_HOME_DEVICE("控制智能家居设备", false)
}

@Serializable
internal data class RoutineStep(
    val kind: RoutineStepKind,
    val allowAutoRun: Boolean = kind.autoRunnable
) {
    /** Write and external steps may never auto-run, even if persisted JSON requests it. */
    val effectiveAutoRun: Boolean get() = kind.autoRunnable && allowAutoRun

    fun normalized(): RoutineStep = copy(allowAutoRun = effectiveAutoRun)

    fun policyLabel(): String = if (effectiveAutoRun) "允许自动执行（只读）" else "需逐次确认（写入/外部操作）"
}

@Serializable
internal enum class RoutineRunMode(val label: String) {
    DRY_RUN("试跑"),
    EXECUTE("执行")
}

@Serializable
internal data class RoutineRunRecord(
    val at: Long,
    val mode: RoutineRunMode,
    val summary: String,
    val autoSteps: Int,
    val confirmationSteps: Int,
    val pausedBlocked: Boolean = false
)

@Serializable
internal data class NimRoutine(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val schedule: RoutineSchedule = RoutineSchedule.WEEKDAY_MORNING,
    val steps: List<RoutineStep>,
    val paused: Boolean = false,
    val createdAt: Long = 0L,
    val lastRunAt: Long = 0L,
    val history: List<RoutineRunRecord> = emptyList()
) {
    val autoSteps: List<RoutineStep> get() = steps.filter { it.effectiveAutoRun }
    val confirmSteps: List<RoutineStep> get() = steps.filterNot { it.effectiveAutoRun }

    fun valid(): Boolean {
        val clean = title.trim()
        return clean.length in 1..60 &&
            clean.none(LetterPolicy::unsafeChar) &&
            LetterPolicy.wellFormed(clean) &&
            !LetterPolicy.sensitive(clean) &&
            steps.isNotEmpty() &&
            steps.size <= 6 &&
            steps.distinctBy { it.kind }.size == steps.size
    }

    fun normalized(): NimRoutine = copy(
        title = title.trim(),
        steps = steps.map(RoutineStep::normalized)
    )
}

internal data class RoutineDryRunReport(
    val routineId: String,
    val title: String,
    val scheduleLabel: String,
    val paused: Boolean,
    val autoPreviewLines: List<String>,
    val confirmStepLabels: List<String>,
    val summaryLine: String
) {
    fun formatText(): String = buildString {
        append("试跑结果 · $title（$scheduleLabel")
        if (paused) append(" · 当前已暂停")
        append("）")
        append("\n允许自动执行（只读）")
        if (autoPreviewLines.isEmpty()) {
            append("\n• 无自动只读步骤")
        } else {
            autoPreviewLines.forEach { append("\n• $it") }
        }
        append("\n仍需逐次确认的步骤")
        if (confirmStepLabels.isEmpty()) {
            append("\n• 无写入步骤")
        } else {
            confirmStepLabels.forEach { append("\n• $it") }
        }
        append("\n本次试跑未执行任何写入、发信、改日历或设备控制操作。")
    }
}

internal sealed interface RoutineCommand {
    data object OpenPanel : RoutineCommand
    data class SaveRule(val title: String, val schedule: RoutineSchedule, val steps: List<RoutineStep>) : RoutineCommand
    data class DryRun(val query: String) : RoutineCommand
    data class TogglePause(val pause: Boolean, val query: String) : RoutineCommand
    data object History : RoutineCommand
}

internal object NimRoutines {
    const val LIMIT = 8
    const val HISTORY_LIMIT = 12

    private val panelTriggers = setOf(
        "例行任务", "管理例行任务", "查看例行任务", "我的例行任务", "管理规则", "我的规则", "查看规则", "查看我的规则"
    )
    private val historyTriggers = setOf(
        "例行任务记录", "查看例行任务记录", "规则记录", "规则执行记录", "查看规则记录"
    )
    private val questionOrNegation = Regex("吗|？|\\?|如何|怎么|为什么|不要|别|不用|不想")
    private val savePrefix = Regex("^(?:保存|新建|创建|添加)(?:一条|一个)?(?:例行任务|例行规则|规则)[：: ]*(.+)$")
    private val saveWrap = Regex("^把(.+?)(?:保存|存)(?:为|成)(?:例行任务|例行规则|规则)$")
    private val dryRunRegex = Regex("^(?:试跑|预览)(?:例行任务|规则)?[：: ]*(.*)$")
    private val pauseRegex = Regex("^(暂停|恢复)(?:例行任务|规则)[：: ]*(.*)$")

    fun weekdayMorningPreset(now: Long): NimRoutine = NimRoutine(
        title = "工作日早晨汇总会议和待办",
        schedule = RoutineSchedule.WEEKDAY_MORNING,
        steps = listOf(
            RoutineStep(RoutineStepKind.READ_CALENDAR),
            RoutineStep(RoutineStepKind.READ_PENDING_TASKS),
            RoutineStep(RoutineStepKind.READ_MONITORS),
            RoutineStep(RoutineStepKind.CREATE_NOTE_DRAFT, allowAutoRun = false)
        ),
        createdAt = now
    )

    fun mailTodoSlotPreset(now: Long): NimRoutine = NimRoutine(
        title = "来信待办整理与空档建议",
        schedule = RoutineSchedule.DAILY_MORNING,
        steps = listOf(
            RoutineStep(RoutineStepKind.READ_MAIL_SUMMARY),
            RoutineStep(RoutineStepKind.READ_PENDING_TASKS),
            RoutineStep(RoutineStepKind.OPEN_CALENDAR_DRAFT, allowAutoRun = false)
        ),
        createdAt = now
    )

    fun eveningWrapUpPreset(now: Long): NimRoutine = NimRoutine(
        title = "傍晚复盘未完成待办",
        schedule = RoutineSchedule.DAILY_EVENING,
        steps = listOf(
            RoutineStep(RoutineStepKind.READ_PENDING_TASKS),
            RoutineStep(RoutineStepKind.READ_MONITORS),
            RoutineStep(RoutineStepKind.CREATE_NOTE_DRAFT, allowAutoRun = false)
        ),
        createdAt = now
    )

    fun dryRun(
        routine: NimRoutine,
        box: Mailbox,
        now: Long,
        calendarNote: String = "需读取已授权系统日历忙闲",
        mailNote: String = "需读取已验证邮箱摘要"
    ): RoutineDryRunReport {
        val normalized = routine.normalized()
        val autoLines = mutableListOf<String>()
        val confirmLines = mutableListOf<String>()
        for (step in normalized.steps) {
            if (step.effectiveAutoRun) {
                val preview = when (step.kind) {
                    RoutineStepKind.READ_PENDING_TASKS ->
                        DayBriefRanker.formatTasksSummary(box, now).lines().take(2).joinToString(" / ")
                    RoutineStepKind.READ_MONITORS ->
                        "已跟踪页面 ${box.monitors.size} 项（有变化 ${box.monitors.count { it.change.isNotEmpty() }} 项）"
                    RoutineStepKind.READ_CALENDAR -> calendarNote
                    RoutineStepKind.READ_MAIL_SUMMARY -> mailNote
                    else -> step.kind.label
                }
                autoLines += "${step.kind.label}：$preview"
            } else {
                confirmLines += "${step.kind.label}（实际运行时需逐次确认）"
            }
        }
        val summary = "自动只读 ${autoLines.size} 步 · 需逐次确认 ${confirmLines.size} 步" +
            if (normalized.paused) "（规则已暂停）" else ""
        return RoutineDryRunReport(
            routineId = normalized.id,
            title = normalized.title,
            scheduleLabel = normalized.schedule.label,
            paused = normalized.paused,
            autoPreviewLines = autoLines,
            confirmStepLabels = confirmLines,
            summaryLine = summary
        )
    }

    fun parse(raw: String): RoutineCommand? {
        val input = raw.trim().trimEnd('。', '！', '!')
        if (input.isEmpty() || input.length > 120) return null
        if (input.any(LetterPolicy::unsafeChar) || !LetterPolicy.wellFormed(input)) return null
        if (questionOrNegation.containsMatchIn(input)) return null

        val cleaned = input.removePrefix("请").trim().removePrefix("帮我").trim()
        if (cleaned in panelTriggers) return RoutineCommand.OpenPanel
        if (cleaned in historyTriggers) return RoutineCommand.History

        val saveBody = savePrefix.matchEntire(cleaned)?.groupValues?.get(1)?.trim()
            ?: saveWrap.matchEntire(cleaned)?.groupValues?.get(1)?.trim()
        if (saveBody != null) {
            val title = saveBody.trimEnd('。', '！', '!', '，', ',').take(60).trim()
            if (title.isEmpty() || LetterPolicy.sensitive(title)) return null
            val schedule = inferSchedule(title)
            val steps = inferSteps(title)
            return RoutineCommand.SaveRule(title, schedule, steps)
        }

        dryRunRegex.matchEntire(cleaned)?.let { match ->
            val query = match.groupValues[1].trim()
            if (query.isEmpty() && !cleaned.contains("例行任务") && !cleaned.contains("规则")) return null
            return RoutineCommand.DryRun(query)
        }

        pauseRegex.matchEntire(cleaned)?.let { match ->
            return RoutineCommand.TogglePause(
                pause = match.groupValues[1] == "暂停",
                query = match.groupValues[2].trim()
            )
        }

        return null
    }

    fun matchRoutine(routines: List<NimRoutine>, query: String): NimRoutine? {
        val target = query.trim()
        if (target.isEmpty()) return routines.singleOrNull()
        routines.firstOrNull { it.title.equals(target, ignoreCase = true) }?.let { return it }
        return routines.filter { it.title.contains(target, ignoreCase = true) }.singleOrNull()
    }

    fun formatSavedReply(routine: NimRoutine): String = buildString {
        append("已保存例行任务「${routine.title}」（${routine.schedule.label}）")
        routine.steps.forEach { step ->
            append("\n• ${step.kind.label} · ${step.policyLabel()}")
        }
        append("\n你可以说「试跑${routine.title}」预览结果，或说「管理例行任务」暂停、恢复和查看记录。")
    }

    fun formatHistoryReply(routines: List<NimRoutine>): String {
        val all = routines.flatMap { r -> r.history.map { r.title to it } }
            .sortedByDescending { it.second.at }
            .take(8)
        if (all.isEmpty()) {
            return "目前还没有例行任务运行或试跑记录。可以说「管理例行任务」添加或试跑。"
        }
        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        return buildString {
            append("最近例行任务记录（共 ${all.size} 条）")
            all.forEach { (title, record) ->
                append("\n• ${fmt.format(Date(record.at))} · ${record.mode.label} · $title")
                append("\n  ${record.summary}")
            }
        }
    }

    private fun inferSchedule(text: String): RoutineSchedule = when {
        text.contains("工作日") -> RoutineSchedule.WEEKDAY_MORNING
        Regex("每天早晨|每天早上|每日早晨").containsMatchIn(text) -> RoutineSchedule.DAILY_MORNING
        Regex("傍晚|晚上|每晚").containsMatchIn(text) -> RoutineSchedule.DAILY_EVENING
        Regex("早晨|早上").containsMatchIn(text) -> RoutineSchedule.WEEKDAY_MORNING
        else -> RoutineSchedule.MANUAL_ONLY
    }

    private fun inferSteps(text: String): List<RoutineStep> {
        val steps = mutableListOf<RoutineStep>()
        fun add(kind: RoutineStepKind) {
            if (steps.none { it.kind == kind }) steps += RoutineStep(kind, allowAutoRun = kind.autoRunnable)
        }
        if (Regex("会议|日程|日历").containsMatchIn(text)) add(RoutineStepKind.READ_CALENDAR)
        if (Regex("待办|提醒|清单").containsMatchIn(text)) add(RoutineStepKind.READ_PENDING_TASKS)
        if (Regex("邮件|来信|收件").containsMatchIn(text)) add(RoutineStepKind.READ_MAIL_SUMMARY)
        if (Regex("监测|跟踪|变化").containsMatchIn(text)) add(RoutineStepKind.READ_MONITORS)
        if (Regex("笔记|存成笔记|存笔记|记录到笔记").containsMatchIn(text)) add(RoutineStepKind.CREATE_NOTE_DRAFT)
        if (Regex("空档|排日程|加日历|安排时间").containsMatchIn(text)) add(RoutineStepKind.OPEN_CALENDAR_DRAFT)
        if (Regex("回复|发信|发邮件").containsMatchIn(text)) add(RoutineStepKind.SEND_MAIL_DRAFT)
        if (Regex("家居|灯光|开灯|关灯|设备").containsMatchIn(text)) add(RoutineStepKind.CONTROL_HOME_DEVICE)
        if (steps.isEmpty()) {
            add(RoutineStepKind.READ_CALENDAR)
            add(RoutineStepKind.READ_PENDING_TASKS)
        }
        return steps.take(6)
    }
}
