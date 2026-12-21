// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
internal enum class StepEvent { GRANTED, REVOKED, RESERVED, UNAVAILABLE, VERIFIED, NOT_DONE, CANCELLED }

@Serializable
internal data class ToolRecord(val tool: NimTool, val event: StepEvent, val at: Long)

/** The reservation survives process death. An Android activity result is not a delivery receipt. */
@Serializable
internal data class ToolWorkflow(
    val steps: List<AppStep> = emptyList(),
    val reservation: String = "",
    val identity: String = "",
    val revision: Long = 0,
    val history: List<ToolRecord> = emptyList(),
    val template: List<NimTool> = emptyList(),
    val recent: List<NimTool> = emptyList(),
    val previous: List<NimTool> = emptyList(),
    val defaults: Map<ChoiceKind, LocalDefault> = emptyMap(),
    val learning: Boolean = false
) {
    val pending get() = reservation.isNotEmpty()
    private val incrementedRevision: Long
        get() = if (revision == Long.MAX_VALUE) revision else revision + 1
    // Use the first two repetitions to propose, then validate on a later, disjoint sequence.
    val suggestion: List<NimTool> get() {
        if (!learning || recent.size < 6) return emptyList()
        for (length in minOf(5, recent.size / 3) downTo 2) {
            val training = recent.dropLast(length).takeLast(length * 2)
            val candidate = training.take(length)
            if (candidate.distinct().size < 2 || candidate == template || training.drop(length) != candidate) continue
            if (recent.takeLast(length) == candidate) return candidate
        }
        return emptyList()
    }

    fun record(tool: NimTool, event: StepEvent, now: Long) = copy(
        revision = incrementedRevision, history = (history + ToolRecord(tool, event, now)).takeLast(24)
    )

    private fun ordered(items: List<AppStep>) = items.size <= 5 &&
        items.withIndex().all { (index, step) -> step.valid() && step.requires.all { it in 1..index } } &&
        items.distinctBy { it.copy(requires = emptySet(), mailVersion = null) }.size == items.size

    fun edit(index: Int, text: String, requires: Set<Int>): ToolWorkflow? {
        if (pending || index !in steps.indices) return null
        val updated = steps.toMutableList()
        updated[index] = steps[index].copy(text = text, requires = requires)
        if (!ordered(updated) || updated == steps) return null
        return copy(steps = updated, revision = incrementedRevision)
    }

    fun enqueue(additions: List<AppStep>): ToolWorkflow? {
        if (pending || additions.isEmpty() || !ordered(steps + additions)) return null
        return copy(steps = steps + additions, revision = incrementedRevision,
            identity = if (steps.isEmpty()) UUID.randomUUID().toString() else identity)
    }

    fun move(index: Int, to: Int): ToolWorkflow? {
        if (pending || index !in steps.indices || to !in steps.indices || index == to) return null
        val order = steps.indices.toMutableList()
        order.add(to, order.removeAt(index))
        if (!ordered(steps)) return null
        val reordered = order.map { old ->
            steps[old].copy(requires = steps[old].requires.map { order.indexOf(it - 1) + 1 }.toSet())
        }
        if (!ordered(reordered)) return null
        return copy(steps = reordered, revision = incrementedRevision)
    }

    fun transition(action: WorkflowAction, now: Long): ToolWorkflow? {
        val head = steps.firstOrNull()
        val changed = copy(revision = incrementedRevision)
        return when (action) {
            WorkflowAction.REMOVE -> if (!pending && head != null && steps.size <= 6)
                changed.copy(steps = steps.dropLast(1)) else null
            WorkflowAction.RESERVE -> if (!pending && head != null && ordered(steps) && (head.start == null || head.start > now))
                record(head.tool, StepEvent.RESERVED, now).copy(reservation = UUID.randomUUID().toString()) else null
            WorkflowAction.VERIFY -> if (pending && head != null && ordered(steps))
                record(head.tool, StepEvent.VERIFIED, now).copy(steps = steps.drop(1).map { step ->
                    step.copy(requires = step.requires.filter { it > 1 }.map { it - 1 }.toSet())
                }, reservation = "",
                    recent = if (learning) (recent + head.tool).takeLast(15) else emptyList()) else null
            WorkflowAction.UNAVAILABLE, WorkflowAction.NOT_DONE -> if (pending && head != null && steps.size <= 5)
                record(head.tool, if (action == WorkflowAction.UNAVAILABLE) StepEvent.UNAVAILABLE else StepEvent.NOT_DONE,
                    now).copy(reservation = "") else null
            WorkflowAction.CANCEL -> when {
                head != null -> record(head.tool, StepEvent.CANCELLED, now)
                    .copy(steps = emptyList(), reservation = "")
                pending -> changed.copy(steps = emptyList(), reservation = "")
                else -> null
            }
            WorkflowAction.DISMISS -> if (steps.size <= 5) changed.copy(recent = emptyList()) else null
            WorkflowAction.LEARN -> if (steps.size <= 5) changed.copy(learning = !learning, recent = emptyList(),
                defaults = defaults.mapValues { it.value.copy(samples = emptyList()) }) else null
            WorkflowAction.ACCEPT -> if (steps.size <= 5 && suggestion.isNotEmpty())
                changed.copy(template = suggestion, previous = template, recent = emptyList()) else null
            WorkflowAction.ROLLBACK -> if (steps.size <= 5)
                changed.copy(template = previous, previous = emptyList(), recent = emptyList()) else null
            WorkflowAction.FORGET -> if (steps.size <= 5)
                changed.copy(history = emptyList(), recent = emptyList(), defaults = emptyMap(),
                    template = emptyList(), previous = emptyList(), learning = false,
                    reservation = if (head == null) "" else reservation) else null
        }
    }
}

internal enum class WorkflowAction { REMOVE, RESERVE, VERIFY, UNAVAILABLE, NOT_DONE, CANCEL, LEARN, DISMISS, ACCEPT, ROLLBACK, FORGET }
