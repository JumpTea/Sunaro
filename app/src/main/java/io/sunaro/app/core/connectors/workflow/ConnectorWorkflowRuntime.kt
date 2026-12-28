// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.workflow

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow

internal class WorkflowRuntime(
    initial: WorkflowSnapshot,
    private val clock: () -> Long,
    private val maxEvents: Int
) {
    val flow = MutableStateFlow(initial)
    val jobs = HashMap<String, Job>()
    val tokens = HashMap<String, Long>()
    var nextToken = 1L
    var nextEvent = 0L

    fun completedStepLocked(
        snap: WorkflowSnapshot, step: WorkflowStep, result: WorkflowStepResult
    ): WorkflowSnapshot {
        val now = clock()
        val events = ArrayList<DraftEvent>(3)
        var nextState = snap.state
        var nextError = snap.error
        val updated: WorkflowStep
        when (result) {
            is WorkflowStepResult.Success -> {
                updated = step.copy(
                    state = WorkflowStepState.SUCCEEDED,
                    output = result.output,
                    error = "",
                    finishedAt = now
                )
                events += DraftEvent(WorkflowEventType.STEP_SUCCEEDED, step.id, result.output)
            }
            is WorkflowStepResult.Failure -> {
                val reason = result.reason.ifBlank { "Step failed" }
                updated = step.copy(
                    state = WorkflowStepState.FAILED,
                    error = reason,
                    finishedAt = now
                )
                events += DraftEvent(WorkflowEventType.STEP_FAILED, step.id, reason)
                if (snap.state != WorkflowState.CANCELLED && snap.state !in TERMINAL_STATES) {
                    nextState = WorkflowState.FAILED
                    nextError = reason
                    events += DraftEvent(WorkflowEventType.WORKFLOW_FAILED, null, reason)
                }
            }
            is WorkflowStepResult.Unknown -> {
                // UNKNOWN is never retried automatically, not even after resume or restore.
                val reason = result.reason.ifBlank { "Step outcome is UNKNOWN" }
                updated = step.copy(
                    state = WorkflowStepState.UNKNOWN,
                    error = reason,
                    finishedAt = now
                )
                events += DraftEvent(WorkflowEventType.STEP_UNKNOWN, step.id, reason)
                if (snap.state != WorkflowState.CANCELLED && snap.state !in TERMINAL_STATES) {
                    nextState = WorkflowState.BLOCKED
                    nextError = reason
                    events += DraftEvent(WorkflowEventType.WORKFLOW_BLOCKED, null, reason)
                }
            }
        }
        val next = snap.copy(
            steps = snap.steps.replace(updated),
            state = nextState,
            error = nextError
        )
        return emitLocked(next, *events.toTypedArray())
    }

    fun interruptedStepLocked(snap: WorkflowSnapshot, step: WorkflowStep): WorkflowSnapshot {
        val now = clock()
        val events = ArrayList<DraftEvent>(2)
        var nextState = snap.state
        var nextError = snap.error
        val updated: WorkflowStep
        if (step.requiresApproval) {
            val message = "External step was interrupted; outcome is UNKNOWN"
            updated = step.copy(
                state = WorkflowStepState.UNKNOWN,
                error = message,
                finishedAt = now
            )
            events += DraftEvent(WorkflowEventType.STEP_UNKNOWN, step.id, message)
            if (snap.state != WorkflowState.CANCELLED && snap.state !in TERMINAL_STATES) {
                nextState = WorkflowState.BLOCKED
                nextError = message
                events += DraftEvent(WorkflowEventType.WORKFLOW_BLOCKED, null, message)
            }
        } else if (snap.state == WorkflowState.CANCELLED) {
            updated = step.copy(state = WorkflowStepState.CANCELLED, finishedAt = now)
            events += DraftEvent(WorkflowEventType.STEP_CANCELLED, step.id, "Cancelled")
        } else {
            val message = "Read-only step was cancelled"
            updated = step.copy(state = WorkflowStepState.FAILED, error = message, finishedAt = now)
            events += DraftEvent(WorkflowEventType.STEP_FAILED, step.id, message)
            if (snap.state !in TERMINAL_STATES) {
                nextState = WorkflowState.FAILED
                nextError = message
                events += DraftEvent(WorkflowEventType.WORKFLOW_FAILED, null, message)
            }
        }
        val next = snap.copy(
            steps = snap.steps.replace(updated),
            state = nextState,
            error = nextError
        )
        return emitLocked(next, *events.toTypedArray())
    }

    fun emitLocked(snapshot: WorkflowSnapshot, vararg events: DraftEvent): WorkflowSnapshot {
        if (events.isEmpty()) return snapshot
        val now = clock()
        var revision = snapshot.revision
        val appended = ArrayList<WorkflowEvent>(events.size)
        for (event in events) {
            if (revision < Long.MAX_VALUE) revision += 1
            appended += WorkflowEvent(
                sequence = ++nextEvent,
                at = now,
                type = event.type,
                stepId = event.stepId,
                message = event.message
            )
        }
        val merged = snapshot.events + appended
        val bounded = if (merged.size > maxEvents) merged.takeLast(maxEvents) else merged
        return snapshot.copy(revision = revision, updatedAt = now, events = bounded)
    }
}

internal data class StepLaunch(
    val workflowId: String,
    val stepId: String,
    val token: Long,
    val payloadHash: String,
    val requiresApproval: Boolean,
    val context: WorkflowStepContext
)

internal data class DraftEvent(
    val type: WorkflowEventType,
    val stepId: String? = null,
    val message: String = ""
)

internal fun initialWorkflowSnapshot(definition: WorkflowDefinition, now: Long): WorkflowSnapshot {
    val steps = definition.steps.map { step ->
        WorkflowStep(
            id = step.id,
            connector = step.connector,
            action = step.action,
            title = step.title,
            dependsOn = step.dependsOn.toSet(),
            requiresApproval = step.requiresApproval,
            parameters = step.parameters.toMap()
        )
    }
    return WorkflowSnapshot(
        workflowId = definition.id,
        title = definition.title,
        state = WorkflowState.PENDING,
        revision = 0L,
        createdAt = now,
        updatedAt = now,
        steps = steps,
        events = emptyList(),
        error = ""
    )
}

internal fun restoredWorkflowSnapshot(original: WorkflowSnapshot, now: Long): WorkflowSnapshot {
    val restoredSteps = original.steps.map { step ->
        when (step.state) {
            WorkflowStepState.RUNNING -> when {
                step.requiresApproval -> step.copy(
                    state = WorkflowStepState.UNKNOWN,
                    approval = null,
                    error = "External step was running when the checkpoint was taken; outcome is UNKNOWN after restore",
                    finishedAt = now
                )
                original.state == WorkflowState.CANCELLED -> step.copy(
                    state = WorkflowStepState.CANCELLED,
                    approval = null,
                    finishedAt = now
                )
                else -> step.copy(
                    state = WorkflowStepState.PENDING,
                    approval = null,
                    approvedHash = "",
                    startedAt = null,
                    finishedAt = null,
                    output = "",
                    error = ""
                )
            }
            WorkflowStepState.PENDING, WorkflowStepState.WAITING_APPROVAL -> step.copy(
                approval = null,
                approvedHash = ""
            )
            else -> step.copy(approval = null)
        }
    }
    val hasUnknown = restoredSteps.any { it.state == WorkflowStepState.UNKNOWN }
    val hasFailed = restoredSteps.any { it.state == WorkflowStepState.FAILED }
    val allSucceeded = restoredSteps.all { it.state == WorkflowStepState.SUCCEEDED }
    val restoredState = when {
        original.state == WorkflowState.CANCELLED -> WorkflowState.CANCELLED
        hasUnknown -> WorkflowState.BLOCKED
        hasFailed -> WorkflowState.FAILED
        original.state == WorkflowState.BLOCKED -> WorkflowState.BLOCKED
        original.state == WorkflowState.FAILED -> WorkflowState.FAILED
        allSucceeded -> WorkflowState.COMPLETED
        original.state == WorkflowState.PAUSED -> WorkflowState.PAUSED
        original.state == WorkflowState.PENDING &&
            restoredSteps.all { it.state == WorkflowStepState.PENDING } -> WorkflowState.PENDING
        else -> WorkflowState.RUNNING
    }
    val restoredError = when {
        restoredState == WorkflowState.BLOCKED && hasUnknown ->
            restoredSteps.first { it.state == WorkflowStepState.UNKNOWN }.error
        restoredState == WorkflowState.FAILED && hasFailed ->
            restoredSteps.first { it.state == WorkflowStepState.FAILED }.error
        restoredState == WorkflowState.COMPLETED ||
            restoredState == WorkflowState.CANCELLED ||
            restoredState == WorkflowState.PAUSED ||
            restoredState == WorkflowState.PENDING -> ""
        else -> original.error
    }
    return original.copy(
        state = restoredState,
        steps = restoredSteps,
        error = restoredError,
        updatedAt = now
    )
}

internal fun List<WorkflowStep>.replace(step: WorkflowStep): List<WorkflowStep> =
    map { existing -> if (existing.id == step.id) step else existing }

internal fun validDefinition(definition: WorkflowDefinition): Boolean {
    if (definition.id.isBlank()) return false
    if (definition.steps.any { step ->
            step.connector.isBlank() || step.action.isBlank() || step.parameters.keys.any { it.isBlank() }
        }
    ) return false
    return validGraph(definition.steps.map { it.id to it.dependsOn })
}

internal fun validSnapshot(snapshot: WorkflowSnapshot, maxEvents: Int, maxSequence: Long): Boolean {
    if (snapshot.workflowId.isBlank()) return false
    if (snapshot.revision < 0L) return false
    if (snapshot.steps.any { step ->
            step.connector.isBlank() || step.action.isBlank() ||
                step.parameters.keys.any { it.isBlank() } || step.attempts < 0
        }
    ) return false
    if (snapshot.steps.any { it.state == WorkflowStepState.WAITING_APPROVAL && !it.requiresApproval }) return false
    if (snapshot.events.size > maxEvents) return false
    if (snapshot.events.any { it.sequence !in 1L..maxSequence }) return false
    if (snapshot.events.zipWithNext().any { it.first.sequence >= it.second.sequence }) return false
    return validGraph(snapshot.steps.map { it.id to it.dependsOn })
}

private fun validGraph(steps: List<Pair<String, Set<String>>>): Boolean {
    if (steps.isEmpty()) return false
    val ids = steps.map { it.first }
    if (ids.any { it.isBlank() } || ids.toSet().size != ids.size) return false
    val known = ids.toSet()
    val dependencies = steps.toMap()
    if (dependencies.entries.any { (id, deps) -> id in deps }) return false
    if (dependencies.values.any { deps -> deps.any { it.isBlank() || it !in known } }) return false
    val indegree = ids.associateWith { dependencies.getValue(it).size }.toMutableMap()
    val dependents = ids.associateWith { ArrayList<String>() }
    for (id in ids) {
        for (dependency in dependencies.getValue(id)) dependents.getValue(dependency) += id
    }
    val queue = ArrayDeque<String>()
    ids.filterTo(queue) { indegree.getValue(it) == 0 }
    var visited = 0
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        visited++
        for (next in dependents.getValue(current)) {
            val remaining = indegree.getValue(next) - 1
            indegree[next] = remaining
            if (remaining == 0) queue.addLast(next)
        }
    }
    return visited == ids.size
}

internal fun executorKey(connector: String, action: String): String = "$connector:$action"

internal val TERMINAL_STATES = setOf(
    WorkflowState.COMPLETED,
    WorkflowState.FAILED,
    WorkflowState.BLOCKED,
    WorkflowState.CANCELLED
)
