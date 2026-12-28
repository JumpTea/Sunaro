// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

/** Structured breakdown of a long-running project's completed and remaining deliverable stages. */
internal data class StageProgressSnapshot(
    val totalStages: Int,
    val completedStages: List<String>,
    val remainingStages: List<String>,
    val nextStage: String?,
    val canResume: Boolean
) {
    fun formatSummary(): String {
        if (totalStages == 0) return ""
        return buildString {
            append("阶段进度 ${completedStages.size}/$totalStages")
            if (nextStage != null) append(" · 下一步「$nextStage」")
            else if (completedStages.size == totalStages) append(" · 全部阶段已完成")
            if (canResume) append(" · 可断点续跑")
        }
    }
}

/** Deterministic line-level diff summary between two source or deliverable revisions. */
internal data class TextDiffSummary(
    val addedLines: List<String>,
    val removedLines: List<String>,
    val unchangedCount: Int
) {
    val hasChanges: Boolean get() = addedLines.isNotEmpty() || removedLines.isNotEmpty()

    fun formatCompact(): String = when {
        !hasChanges -> "无文本变化"
        else -> buildString {
            if (addedLines.isNotEmpty()) append("+新增 ${addedLines.size} 处")
            if (addedLines.isNotEmpty() && removedLines.isNotEmpty()) append(" / ")
            if (removedLines.isNotEmpty()) append("-移除 ${removedLines.size} 处")
        }
    }
}

internal object ProjectStageDiff {
    private const val MAX_LINE_PREVIEW = 120

    fun snapshot(task: AgentTaskState): StageProgressSnapshot {
        val completed = task.plan.produced.map { cleanLetterText(it).trim() }.filter { it.isNotEmpty() }
        val remaining = task.plan.remaining.map { cleanLetterText(it).trim() }.filter { it.isNotEmpty() }
        val planned = completed.size + remaining.size
        val total = if (planned > 0) planned else if (task.cloud) task.maxSteps.coerceAtLeast(task.steps) else 0
        return StageProgressSnapshot(
            totalStages = total,
            completedStages = completed,
            remainingStages = remaining,
            nextStage = remaining.firstOrNull(),
            canResume = task.phase == TaskPhase.INTERRUPTED && (!task.cloud || task.reservedSteps < task.maxSteps)
        )
    }

    fun diffLines(before: String, after: String, maxLines: Int = 8): TextDiffSummary {
        val cleanBefore = cleanLetterText(before).lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val cleanAfter = cleanLetterText(after).lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val beforeSet = cleanBefore.toSet()
        val afterSet = cleanAfter.toSet()
        val added = cleanAfter.filter { it !in beforeSet }.distinct().take(maxLines).map {
            it.take(MAX_LINE_PREVIEW).dropLastWhile(Char::isHighSurrogate)
        }
        val removed = cleanBefore.filter { it !in afterSet }.distinct().take(maxLines).map {
            it.take(MAX_LINE_PREVIEW).dropLastWhile(Char::isHighSurrogate)
        }
        val unchanged = cleanAfter.count { it in beforeSet }
        return TextDiffSummary(addedLines = added, removedLines = removed, unchangedCount = unchanged)
    }

    fun sourceRevisionDiff(task: AgentTaskState): Pair<String, TextDiffSummary>? {
        val watch = task.watch?.takeIf { it.needsReview } ?: return null
        val updated = watch.changed ?: return null
        val label = cleanLetterText(updated.title).trim().ifBlank { cleanLetterText(updated.url).trim() }.take(60)
        val prior = watch.previous.values.firstOrNull {
            (updated.url.isNotBlank() && it.url == updated.url) ||
                (updated.title.isNotBlank() && it.title == updated.title)
        } ?: task.evidence.firstOrNull {
            (updated.url.isNotBlank() && it.url == updated.url) ||
                (updated.title.isNotBlank() && it.title == updated.title)
        } ?: return null
        val diff = diffLines(prior.excerpt, updated.excerpt)
        return if (diff.hasChanges) label to diff else null
    }

    fun stageDeliverableDiff(task: AgentTaskState): TextDiffSummary? {
        if (task.versions.size < 2) return null
        val previous = task.versions[task.versions.lastIndex - 1]
        val latest = task.versions.last()
        val diff = diffLines(previous, latest)
        return diff.takeIf { it.hasChanges }
    }
}
