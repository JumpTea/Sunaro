// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

internal data class ProjectChangeItem(
    val id: String,
    val title: String,
    val changeSummary: String,
    val lastProgress: String,
    val sources: List<String>,
    val isMonitor: Boolean = false,
    val stageProgress: String = "",
    val diffPreview: String = ""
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
    private val spaces = Regex("""[\s\p{Z}]+""")
    private val citation = Regex("""\[S[1-6]\]""")
    private val citationGroup = Regex(""" ?\[S[1-6]\](?:[ ,，、]*+\[S[1-6]\])*+""")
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
        when (cleaned.lowercase().removePrefix("please ").removeSuffix(".")) {
            "project updates", "show project updates", "what changed in projects", "what changed in my projects" ->
                return ContinuityCommand.ProjectUpdates
            "check sync progress", "reconcile sync" -> return ContinuityCommand.ReconcileSync
        }
        return when (cleaned) {
            in projectTriggers -> ContinuityCommand.ProjectUpdates
            in syncTriggers -> ContinuityCommand.ReconcileSync
            else -> null
        }
    }

    private fun String.oneLine() = cleanLetterText(this).replace(spaces, " ").trim()

    private fun String.preview(limit: Int) = take(limit).dropLastWhile(Char::isHighSurrogate).trimEnd()

    private fun Evidence.label() = title.oneLine().ifBlank { url.oneLine() }.preview(60)

    private fun Evidence.normalized() = copy(
        title = title.oneLine(), excerpt = excerpt.oneLine(), url = url.oneLine(), origin = null
    )

    fun lastProgressSummary(task: AgentTaskState): String = when {
        task.kind == TaskKind.CHECKLIST -> {
            val total = task.output.lineSequence().count { it.isNotBlank() }.coerceAtLeast(task.checked.size)
            "上次进度：已完成 ${task.checked.size}/$total 项"
        }
        task.cloud || task.plan.produced.isNotEmpty() || task.plan.remaining.isNotEmpty() -> {
            val produced = task.plan.produced.asReversed().asSequence().map { it.oneLine() }.firstOrNull { it.isNotEmpty() }
            val remaining = task.plan.remaining.asSequence().map { it.oneLine() }.firstOrNull { it.isNotEmpty() }
            buildString {
                append("上次进度：第 ${task.steps}/${task.maxSteps} 步")
                if (produced != null) append(" · 已完成「${produced.preview(40)}」")
                if (remaining != null) append(" · 待继续「${remaining.preview(40)}」")
            }
        }
        else -> "上次进度：状态 ${task.phase.name}"
    }

    fun sourceLabels(task: AgentTaskState): List<String> {
        val all = buildList {
            task.watch?.let { watch ->
                watch.changed?.let { add(it) }
                addAll(watch.previous.toSortedMap().values)
            }
            for (ref in task.referencesAt(task.versions.lastIndex).sorted()) add(task.evidence[ref - 1])
            addAll(task.evidence)
        }
        return all.map { it.label() }.filter { it.isNotEmpty() }.distinct().take(3)
    }

    private fun AgentTaskState.pendingSource(): Evidence? {
        val pending = watch?.takeIf { it.needsReview } ?: return null
        val update = pending.changed?.normalized() ?: return null
        if (update.title.isEmpty() && update.url.isEmpty() && update.excerpt.isEmpty()) return null
        val revision = RevisionSource.from(update)
        // A second citation of the same source may already have delivered this revision.
        for (item in evidence + pending.previous.values) {
            val known = item.normalized()
            if (known == update || revision?.accepts(known) == true) return null
        }
        return update
    }

    private fun AgentTaskState.reportChanged(): Boolean {
        val last = versions.lastIndex
        if ((versions.lastOrNull() ?: output).oneLine().isEmpty()) return false
        if (last < 1) return true
        fun report(index: Int): Pair<String, Set<Evidence>> {
            // A draft owns only its saved evidence prefix. Give repeated sources their first ID.
            val count = versionSourceCounts.getOrNull(index)?.takeIf { it in 1..evidence.size } ?: 0
            val sources = evidence.take(count).map { it.normalized() }
            val ids = sources.map { "[S${sources.indexOf(it) + 1}]" }
            // Sort within each claim, so moving a citation between claims still counts.
            val text = versions[index].oneLine().replace(citationGroup) { group ->
                citation.findAll(group.value).map { ids.getOrNull(it.value[2] - '1') ?: it.value }
                    .toSortedSet().joinToString("")
            }
            return text to sources.toSet()
        }
        return report(last) != report(last - 1)
    }

    fun meaningfulChangeFor(task: AgentTaskState): String? {
        if (task.handled || task.offline) return null
        task.pendingSource()?.let {
            val latest = it.label()
            return "引用来源有新版本更新${if (latest.isNotBlank()) "：$latest" else ""}"
        }
        if (task.phase == TaskPhase.DONE || task.reviewed) return null
        if (task.phase == TaskPhase.REVIEW && task.reportChanged()) {
            return "已有新阶段成果待核对（共 ${task.versions.size.coerceAtLeast(1)} 版）"
        }
        if (task.phase == TaskPhase.QUEUED && task.timeline.lastOrNull()?.event == TaskEvent.PROGRESS) {
            val steps = task.plan.produced.map { it.oneLine() }.filter { it.isNotEmpty() }
            if (task.reportChanged() || steps.isNotEmpty() && steps.last() !in steps.dropLast(1)) {
                return "已完成新阶段，项目将继续执行"
            }
        }
        if (task.phase == TaskPhase.WAITING) {
            val question = task.plan.question.oneLine()
            if (question.isNotEmpty()) return "等待你确认：${question.preview(60)}"
            // A draft with missing citations is paused by resultState without an explicit ASK.
            if (task.cloud && task.timeline.lastOrNull()?.event == TaskEvent.QUESTION &&
                task.evidence.isNotEmpty() && task.output.oneLine().isNotEmpty() && !task.citationsComplete(task.output)
            ) return "引用不完整，等待核对"
        }
        if (task.phase == TaskPhase.INTERRUPTED) {
            if (task.cloud && task.reservedSteps >= task.maxSteps) return "上次执行中断，已保留进度，当前步数已用完"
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
                val stageInfo = ProjectStageDiff.snapshot(task).formatSummary()
                val diffInfo = ProjectStageDiff.sourceRevisionDiff(task)?.second?.formatCompact()
                    ?: ProjectStageDiff.stageDeliverableDiff(task)?.formatCompact().orEmpty()
                items += ProjectChangeItem(
                    id = task.id,
                    title = task.goal.oneLine().preview(60),
                    changeSummary = delta,
                    lastProgress = lastProgressSummary(task),
                    sources = sourceLabels(task),
                    stageProgress = stageInfo,
                    diffPreview = diffInfo
                )
            } else {
                unchangedProjects++
            }
        }

        for (monitor in box.monitors) {
            val sample = monitor.change.oneLine()
            val previous = monitor.summary.before.oneLine()
            if (!monitor.failed && sample.isNotEmpty() && sample != previous) {
                val change = if (sample == "−") "跟踪内容已移除"
                    else "新变化：${sample.preview(80)}"
                val before = if (previous.isNotEmpty()) {
                    "上次记录：${previous.preview(60)}"
                } else {
                    "上次检查已建立基线"
                }
                items += ProjectChangeItem(
                    id = monitor.generation,
                    title = monitor.keyword.oneLine().ifBlank { monitor.url.oneLine() }.preview(60),
                    changeSummary = change,
                    lastProgress = before,
                    sources = listOf(monitor.url.oneLine()).filter { it.isNotEmpty() },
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
                if (item.stageProgress.isNotBlank()) append("\n  ${item.stageProgress}")
                if (item.diffPreview.isNotBlank()) append("\n  差异：${item.diffPreview}")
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
