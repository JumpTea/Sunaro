// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

internal data class ProjectChangeItem(
    val id: String,
    val title: String,
    val changeSummary: String,
    val lastProgress: String,
    val sources: List<String>,
    val isMonitor: Boolean = false
)

internal data class ProjectChangeDigest(
    val meaningfulChanges: List<ProjectChangeItem>,
    val unchangedProjectCount: Int,
    val unchangedMonitorCount: Int
) {
    val hasMeaningfulChange: Boolean get() = meaningfulChanges.isNotEmpty()
}

internal sealed interface ContinuityCommand {
    data object ProjectUpdates : ContinuityCommand
    data object ReconcileSync : ContinuityCommand
}

internal object ProjectContinuity {
    private val reject = Regex("别|不要|不用|不想|如何|怎么|为什么")
    private val projectTriggers = setOf(
        "项目进展", "长期项目", "项目有什么变化", "查看项目变化", "查看项目进展", "项目更新", "长期项目进展", "查看长期项目进展"
    )
    private val syncTriggers = setOf(
        "核对跨设备进度", "跨设备接续", "重连核对进度", "核对同步进度", "同步核对进度", "跨设备核对"
    )

    fun parse(raw: String): ContinuityCommand? {
        val cleaned = raw.trim()
            .trimEnd('？', '?', '。', '！', '!')
            .removePrefix("请").trim()
            .removePrefix("帮我").trim()
        if (cleaned.isEmpty() || reject.containsMatchIn(cleaned)) return null
        return when (cleaned) {
            in projectTriggers -> ContinuityCommand.ProjectUpdates
            in syncTriggers -> ContinuityCommand.ReconcileSync
            else -> null
        }
    }

    fun lastProgressSummary(task: AgentTaskState): String = when {
        task.kind == TaskKind.CHECKLIST -> {
            val total = task.output.lineSequence().count { it.isNotBlank() }.coerceAtLeast(task.checked.size)
            "上次进度：已完成 ${task.checked.size}/$total 项"
        }
        task.cloud || task.plan.produced.isNotEmpty() || task.plan.remaining.isNotEmpty() -> {
            val produced = task.plan.produced.lastOrNull()
            val remaining = task.plan.remaining.firstOrNull()
            buildString {
                append("上次进度：第 ${task.steps}/${task.maxSteps} 步")
                if (!produced.isNullOrBlank()) append(" · 已完成「${cleanLetterText(produced).take(40)}」")
                if (!remaining.isNullOrBlank()) append(" · 待继续「${cleanLetterText(remaining).take(40)}」")
            }
        }
        else -> "上次进度：状态 ${task.phase.name}"
    }

    fun sourceLabels(task: AgentTaskState): List<String> {
        val all = buildList {
            task.watch?.changed?.let { add(it.title.ifBlank { it.url }) }
            task.evidence.forEach { add(it.title.ifBlank { it.url }) }
        }
        return all.map { cleanLetterText(it).trim().take(60) }
            .filter { it.isNotBlank() }
            .distinct()
            .take(3)
    }

    fun meaningfulChangeFor(task: AgentTaskState): String? {
        if (task.handled) return null
        if (task.watch?.needsReview == true) {
            val latest = task.watch.changed?.let { cleanLetterText(it.title.ifBlank { it.url }).take(60) }.orEmpty()
            return "引用来源有新版本更新${if (latest.isNotBlank()) "：$latest" else ""}"
        }
        if (task.phase == TaskPhase.DONE) return null
        if (task.phase == TaskPhase.REVIEW && !task.reviewed) {
            return "已有新阶段成果待核对（共 ${task.versions.size.coerceAtLeast(1)} 版）"
        }
        if (task.phase == TaskPhase.WAITING && task.plan.question.isNotBlank()) {
            return "等待你确认：${cleanLetterText(task.plan.question).take(60)}"
        }
        if (task.phase == TaskPhase.INTERRUPTED) {
            return "上次执行中断，已保留已完成进度，可从断点续跑"
        }
        return null
    }

    fun evaluate(box: Mailbox): ProjectChangeDigest {
        val items = mutableListOf<ProjectChangeItem>()
        var unchangedProjects = 0
        var unchangedMonitors = 0

        val projects = box.tasks.filter {
            it.cloud || it.watch != null || it.evidence.isNotEmpty() || it.plan.produced.isNotEmpty()
        }
        for (task in projects) {
            val delta = meaningfulChangeFor(task)
            if (delta != null) {
                items += ProjectChangeItem(
                    id = task.id,
                    title = cleanLetterText(task.goal).take(60),
                    changeSummary = delta,
                    lastProgress = lastProgressSummary(task),
                    sources = sourceLabels(task)
                )
            } else {
                unchangedProjects++
            }
        }

        for (monitor in box.monitors) {
            if (monitor.change.isNotEmpty()) {
                val change = if (monitor.change == "−") "跟踪内容已移除"
                    else "新变化：${cleanLetterText(monitor.change).take(80)}"
                val before = if (monitor.summary.before.isNotBlank()) {
                    "上次记录：${cleanLetterText(monitor.summary.before).take(60)}"
                } else {
                    "上次检查已建立基线"
                }
                items += ProjectChangeItem(
                    id = monitor.generation,
                    title = monitor.keyword.ifBlank { monitor.url }.take(60),
                    changeSummary = change,
                    lastProgress = before,
                    sources = listOf(monitor.url),
                    isMonitor = true
                )
            } else {
                unchangedMonitors++
            }
        }

        return ProjectChangeDigest(
            meaningfulChanges = items,
            unchangedProjectCount = unchangedProjects,
            unchangedMonitorCount = unchangedMonitors
        )
    }

    fun formatChangeDigest(box: Mailbox): String {
        val digest = evaluate(box)
        if (!digest.hasMeaningfulChange) {
            return "当前长期项目和页面跟踪暂无实质变化（静默保持 ${digest.unchangedProjectCount} 个项目、" +
                "${digest.unchangedMonitorCount} 个跟踪的上次进度与来源）。"
        }
        return buildString {
            append("长期项目有意义的变化（共 ${digest.meaningfulChanges.size} 项）")
            digest.meaningfulChanges.forEach { item ->
                append("\n• ${item.title}：${item.changeSummary}")
                append("\n  ${item.lastProgress}")
                val sourceText = if (item.sources.isEmpty()) "本机记录" else item.sources.joinToString("、")
                append("\n  来源：$sourceText")
            }
            if (digest.unchangedProjectCount > 0 || digest.unchangedMonitorCount > 0) {
                append("\n其余 ${digest.unchangedProjectCount} 个项目、${digest.unchangedMonitorCount} 个跟踪暂无实质变化，已静默保持上次进度。")
            }
        }
    }
}
