// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.workflow

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest

/** JSON codec for workflow checkpoints. Unknown future fields are ignored, defaults are written. */
val ConnectorWorkflowJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    isLenient = true
}

const val WORKFLOW_DRAFT_PARAMETER: String = "draft"

@Serializable
enum class WorkflowState {
    PENDING,
    RUNNING,
    WAITING_APPROVAL,
    PAUSED,
    COMPLETED,
    FAILED,
    BLOCKED,
    CANCELLED
}

@Serializable
enum class WorkflowStepState {
    PENDING,
    RUNNING,
    WAITING_APPROVAL,
    SUCCEEDED,
    FAILED,
    UNKNOWN,
    CANCELLED
}

@Serializable
enum class WorkflowEventType {
    WORKFLOW_CREATED,
    WORKFLOW_STARTED,
    WORKFLOW_RUNNING,
    WORKFLOW_WAITING_APPROVAL,
    WORKFLOW_PAUSED,
    WORKFLOW_RESUMED,
    WORKFLOW_COMPLETED,
    WORKFLOW_FAILED,
    WORKFLOW_BLOCKED,
    WORKFLOW_CANCELLED,
    WORKFLOW_RESTORED,
    STEP_STARTED,
    STEP_WAITING_APPROVAL,
    STEP_SUCCEEDED,
    STEP_FAILED,
    STEP_UNKNOWN,
    STEP_CANCELLED,
    STEP_PARAMETERS_UPDATED,
    APPROVAL_GRANTED
}

/**
 * A single DAG node. Steps without [requiresApproval] are read-only and may run concurrently
 * whenever all of their [dependsOn] steps have succeeded.
 */
@Serializable
data class WorkflowStepDefinition(
    val id: String,
    val connector: String,
    val action: String,
    val title: String = "",
    val dependsOn: Set<String> = emptySet(),
    val requiresApproval: Boolean = false,
    val parameters: Map<String, String> = emptyMap()
)

@Serializable
data class WorkflowDefinition(
    val id: String,
    val title: String = "",
    val steps: List<WorkflowStepDefinition> = emptyList()
) {
    companion object {
        /** Wires the steps into a sequential chain, each step depending on the previous one. */
        fun sequential(id: String, title: String = "", steps: List<WorkflowStepDefinition>): WorkflowDefinition =
            WorkflowDefinition(
                id = id,
                title = title,
                steps = steps.mapIndexed { index, step ->
                    step.copy(dependsOn = if (index == 0) emptySet() else setOf(steps[index - 1].id))
                }
            )
    }
}

/**
 * Explicit user approval bound to the exact workflow, step and payload revision that was shown.
 * Changing any parameter changes [WorkflowStep.payloadHash], so an old grant can never match.
 */
@Serializable
data class StepApproval(
    val workflowId: String,
    val stepId: String,
    val payloadHash: String,
    val approvedAt: Long
) {
    fun matches(workflowId: String, stepId: String, payloadHash: String): Boolean =
        this.workflowId == workflowId && this.stepId == stepId && this.payloadHash == payloadHash
}

@Serializable
data class WorkflowApprovalRequest(
    val workflowId: String,
    val stepId: String,
    val payloadHash: String,
    val title: String = "",
    val connector: String = "",
    val action: String = "",
    val parameters: Map<String, String> = emptyMap()
)

@Serializable
data class WorkflowStep(
    val id: String,
    val connector: String,
    val action: String,
    val title: String = "",
    val dependsOn: Set<String> = emptySet(),
    val requiresApproval: Boolean = false,
    val parameters: Map<String, String> = emptyMap(),
    val state: WorkflowStepState = WorkflowStepState.PENDING,
    val attempts: Int = 0,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    val output: String = "",
    val error: String = "",
    val approval: StepApproval? = null,
    val approvedHash: String = ""
) {
    /** Canonical content hash of everything this step would send outside the engine. */
    val payloadHash: String
        get() = WorkflowPayloads.hash(id, connector, action, requiresApproval, parameters)

    fun hasApprovalFor(workflowId: String): Boolean {
        if (!requiresApproval || state != WorkflowStepState.PENDING) return false
        val grant = approval ?: return false
        return grant.matches(workflowId, id, payloadHash)
    }
}

object WorkflowPayloads {
    fun hash(step: WorkflowStep): String =
        hash(step.id, step.connector, step.action, step.requiresApproval, step.parameters)

    fun hash(step: WorkflowStepDefinition): String =
        hash(step.id, step.connector, step.action, step.requiresApproval, step.parameters)

    fun hash(
        stepId: String,
        connector: String,
        action: String,
        requiresApproval: Boolean,
        parameters: Map<String, String>
    ): String {
        // Length-prefixed fields and sorted keys make the digest unambiguous and deterministic.
        val canonical = buildString {
            append("sunaro-workflow-payload-v1\n")
            appendField(stepId)
            appendField(connector)
            appendField(action)
            appendField(if (requiresApproval) "approval" else "read-only")
            append(parameters.size).append('\n')
            parameters.toSortedMap().forEach { (key, value) ->
                appendField(key)
                appendField(value)
            }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        val digits = "0123456789abcdef"
        val out = CharArray(digest.size * 2)
        for (index in digest.indices) {
            val value = digest[index].toInt() and 0xff
            out[index * 2] = digits[value ushr 4]
            out[index * 2 + 1] = digits[value and 0x0f]
        }
        return String(out)
    }

    private fun StringBuilder.appendField(value: String) {
        append(value.length).append(':').append(value).append('\n')
    }
}

@Serializable
sealed interface WorkflowStepResult {
    @Serializable
    @SerialName("success")
    data class Success(val output: String = "") : WorkflowStepResult

    @Serializable
    @SerialName("failure")
    data class Failure(val reason: String = "") : WorkflowStepResult

    /**
     * The external effect may or may not have happened. The engine marks the step UNKNOWN and
     * permanently blocks the workflow: no resume, approval replay or restore may execute it again.
     */
    @Serializable
    @SerialName("unknown")
    data class Unknown(val reason: String = "") : WorkflowStepResult
}

data class WorkflowStepContext(
    val workflowId: String,
    val stepId: String,
    val connector: String,
    val action: String,
    val parameters: Map<String, String>,
    val payloadHash: String,
    val dependencyOutputs: Map<String, String>,
    val attempt: Int,
    val approved: Boolean
)

fun interface WorkflowStepExecutor {
    suspend fun execute(context: WorkflowStepContext): WorkflowStepResult
}

@Serializable
data class WorkflowEvent(
    val sequence: Long,
    val at: Long,
    val type: WorkflowEventType,
    val stepId: String? = null,
    val message: String = ""
)

/**
 * Immutable progress snapshot published on every fine-grained transition. A StateFlow per
 * workflow lets concurrent status capsules subscribe without observing other workflows.
 */
@Serializable
data class WorkflowSnapshot(
    val workflowId: String,
    val title: String = "",
    val state: WorkflowState = WorkflowState.PENDING,
    val revision: Long = 0L,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val steps: List<WorkflowStep> = emptyList(),
    val events: List<WorkflowEvent> = emptyList(),
    val error: String = ""
) {
    val isTerminal: Boolean
        get() = state == WorkflowState.COMPLETED || state == WorkflowState.FAILED ||
            state == WorkflowState.BLOCKED || state == WorkflowState.CANCELLED

    val activeStepIds: Set<String>
        get() = steps.asSequence().filter { it.state == WorkflowStepState.RUNNING }.map { it.id }.toSet()

    val waitingApprovalStepIds: Set<String>
        get() = steps.asSequence().filter { it.state == WorkflowStepState.WAITING_APPROVAL }.map { it.id }.toSet()

    val pendingApprovals: List<WorkflowApprovalRequest>
        get() = steps.filter { it.state == WorkflowStepState.WAITING_APPROVAL }.map { step ->
            WorkflowApprovalRequest(
                workflowId = workflowId,
                stepId = step.id,
                payloadHash = step.payloadHash,
                title = step.title,
                connector = step.connector,
                action = step.action,
                parameters = step.parameters
            )
        }

    val pendingApproval: WorkflowApprovalRequest?
        get() = pendingApprovals.firstOrNull()

    fun step(id: String): WorkflowStep? = steps.firstOrNull { it.id == id }

    fun isStepSucceeded(id: String): Boolean = step(id)?.state == WorkflowStepState.SUCCEEDED
}

@Serializable
data class WorkflowCheckpointBundle(
    val version: Int = 1,
    val workflows: List<WorkflowSnapshot> = emptyList()
)
