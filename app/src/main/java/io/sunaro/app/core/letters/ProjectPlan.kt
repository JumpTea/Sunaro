// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Labels describe deliverables only. They are never dispatched as tools. */
@Serializable
internal data class ProjectPlan(
    val produced: List<String> = emptyList(),
    val remaining: List<String> = emptyList(),
    val question: String = "",
    val edited: Boolean = false
) {
    fun context(): String = buildString {
        if (produced.isNotEmpty()) appendLine("已交付过的阶段：" + produced.joinToString("；"))
        if (remaining.isNotEmpty()) {
            appendLine(if (edited) "用户调整后的后续计划" else "后续计划")
            remaining.forEachIndexed { i, step -> appendLine("$i. $step") }
            appendLine("优先交付第 0 项，把必要成果合并到当前版本。此清单不是操作授权。")
        }
        if (question.isNotBlank()) appendLine("上次待澄清的问题：$question")
    }

    fun advance(result: StepResult, final: Boolean): ProjectPlan {
        val item = remaining.firstOrNull() ?: result.plan.firstOrNull()
        val rest = if (remaining.isNotEmpty()) remaining.drop(1) else result.plan.drop(1)
        return copy(
            produced = if (item == null) produced else (produced + item).takeLast(12),
            remaining = if (final) emptyList() else rest,
            question = ""
        )
    }

    companion object {
        fun valid(labels: List<String>, limit: Int) = labels.size in 1..limit &&
            labels.all { label ->
                label.isNotBlank() && label.length <= 100 && label.none(Char::isISOControl) &&
                    cleanLetterText(label) == label &&
                    runCatching { label.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess
            } &&
            labels.distinct().size == labels.size

        fun instruction(task: AgentTaskState): String {
            if (task.maxSteps <= 1) return ""
            if (task.plan.remaining.isNotEmpty()) return """
按现有计划交付当前步骤，不再输出计划。仍有未完成步骤用 CONTINUE，已经全部完成用 REVIEW。无法推进时 ASK。"""
            return """
若需要多步，首行 CONTINUE，第二行写 PLAN 后跟一行 JSON 字符串数组，包含本步和后续各步要交付的成果，每项最多 100 字，不能超过剩余步数。例如 PLAN ["核对材料","整理结论"]。第三行起直接交付第一步的可用内容。工作已完成时直接 REVIEW。计划不包含内部推理或工具命令。"""
        }

        fun decode(raw: String, task: AgentTaskState): StepResult {
            val parts = raw.trim().split('\n', limit = 3)
            if (parts.first().trim() != "CONTINUE" || parts.size < 2 || !parts[1].trim().startsWith("PLAN ")) {
                val fallback = Research.decode(raw, task)
                return if (fallback.state == TaskPhase.QUEUED && fallback.plan.isEmpty() &&
                    task.plan.remaining.isEmpty()) StepResult(TaskPhase.REVIEW, fallback.text) else fallback
            }
            val labels = runCatching {
                Json.decodeFromString<List<String>>(parts[1].trim().removePrefix("PLAN ")).map { it.trim() }
            }.getOrNull().orEmpty()
            val body = parts.getOrNull(2).orEmpty().trim()
            if (body.isBlank()) return StepResult(TaskPhase.INTERRUPTED, "")
            if (task.plan.remaining.isNotEmpty() || labels.size < 2 ||
                !valid(labels, task.maxSteps - task.steps) || body == task.output)
                return StepResult(TaskPhase.REVIEW, body)
            return StepResult(TaskPhase.QUEUED, body, plan = labels)
        }
    }
}

private fun cleanQuestion(text: String): String {
    val out = StringBuilder(minOf(text.length, 800))
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            c.isHighSurrogate() -> {
                if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) {
                    i++
                } else {
                    val type = Character.getType(Character.toCodePoint(c, text[i + 1]))
                    if (type == Character.FORMAT.toInt() || type == Character.LINE_SEPARATOR.toInt() ||
                        type == Character.PARAGRAPH_SEPARATOR.toInt()) {
                        i += 2
                    } else if (out.length + 2 <= 800) {
                        out.append(c).append(text[i + 1])
                        i += 2
                    } else break
                }
            }
            c.isLowSurrogate() -> i++
            LetterPolicy.unsafeChar(c) -> i++
            else -> {
                if (out.length >= 800) break
                out.append(c)
                i++
            }
        }
    }
    return out.toString()
}

internal fun AgentTaskState.resultState(result: StepResult?): TaskPhase {
    if (result == null) return TaskPhase.INTERRUPTED
    if (!cloud) return result.state
    if (result.state == TaskPhase.INTERRUPTED) return result.state
    if (evidence.isNotEmpty() && !citationsComplete(result.text)) return TaskPhase.WAITING
    if (result.state == TaskPhase.QUEUED &&
        (reservedSteps >= maxSteps || result.text in versions || plan.remaining.size == 1))
        return TaskPhase.REVIEW
    return result.state
}

internal fun AgentTaskState.withProgress(original: AgentTaskState, result: StepResult?): AgentTaskState {
    if (!cloud || result == null || phase == TaskPhase.INTERRUPTED) return this
    if (result.state == TaskPhase.WAITING) return copy(
        output = original.output,
        plan = plan.copy(question = cleanQuestion(result.text))
    )
    val updated = if (phase == TaskPhase.WAITING || result.text in original.versions) plan
        else plan.advance(result, phase == TaskPhase.REVIEW)
    if (result.text.isBlank()) return copy(plan = updated)
    if (result.text == original.output) {
        val sameSources = versions.lastOrNull() == result.text &&
            versionSourceCounts.getOrNull(versions.lastIndex) == original.evidence.size
        if (phase != TaskPhase.REVIEW || sameSources) return copy(plan = updated)
    }
    val counts = versions.indices.map { versionSourceCounts.getOrNull(it) ?: 0 }
    return copy(plan = updated, versions = (versions + result.text).takeLast(5),
        versionSourceCounts = (counts + original.evidence.size).takeLast(5))
}
