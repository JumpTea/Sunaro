// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.workflow

import io.sunaro.app.core.connectors.oauth.ConnectorCatalog
import io.sunaro.app.core.connectors.oauth.OAuthSessionManager
import io.sunaro.app.core.connectors.providers.ConnectorProvider
import io.sunaro.app.core.connectors.providers.WorkspaceConnectorClient
import io.sunaro.app.core.connectors.providers.createWorkspaceClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Persistent, pausable and concurrency-isolated DAG workflow engine for cross-application
 * connector plans.
 *
 * Safety invariants:
 * - A step with `requiresApproval = true` never starts without an explicit [approve] carrying
 *   the exact `(workflowId, stepId, payloadHash)` triple of its current waiting step.
 * - A grant is consumed when execution starts. Editing a draft/parameter changes the payload
 *   hash and clears any grant, so old approvals can never authorize new content.
 * - A step returning [WorkflowStepResult.Unknown] makes the workflow terminal [WorkflowState.BLOCKED].
 *   No resume, repeated approval or checkpoint restore can execute it again. A checkpoint taken
 *   while an approval-gated step was RUNNING is restored as UNKNOWN for the same reason.
 */
class ConnectorWorkflowEngine internal constructor(
    executors: Map<String, WorkflowStepExecutor>,
    dispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
    clientFactory: (ConnectorProvider) -> WorkspaceConnectorClient
) {
    constructor(
        executors: Map<String, WorkflowStepExecutor> = emptyMap(),
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        clock: () -> Long = System::currentTimeMillis
    ) : this(executors, dispatcher, clock, { it.createWorkspaceClient(clock) })

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val executors = ConcurrentHashMap<String, WorkflowStepExecutor>()
    private val workspaceClients = ConnectorProvider.entries.associate { provider ->
        provider.id to lazy { clientFactory(provider).also { check(it.provider == provider) } }
    }
    @Volatile private var workspaceSessions: OAuthSessionManager? = null
    private val lock = Any()
    @Volatile
    private var closed = false
    private val runtimes = LinkedHashMap<String, Runtime>()
    private val _snapshots = MutableStateFlow<Map<String, WorkflowSnapshot>>(emptyMap())

    /** Every workflow snapshot keyed by id, useful for a single screen-level observer. */
    val snapshots: StateFlow<Map<String, WorkflowSnapshot>> = _snapshots.asStateFlow()

    init {
        // Only the implemented list operation is automatic. Never infer a write executor from
        // OAuth scopes or a caller-supplied action name, even for an already approved step.
        for (provider in ConnectorProvider.entries) {
            val actionId = when (provider) {
                ConnectorProvider.FEISHU -> "read-messages"
                ConnectorProvider.SLACK -> "read-channels"
                ConnectorProvider.NOTION -> "read-content"
                ConnectorProvider.GOOGLE_GMAIL -> "read-mail"
                ConnectorProvider.GOOGLE_CALENDAR -> "read-calendar"
                ConnectorProvider.GOOGLE_DRIVE -> "read-files"
                ConnectorProvider.WECHAT_OPEN, ConnectorProvider.WECOM -> "login-identity"
            }
            registerExecutor(provider.id, actionId, ::readWorkspace)
        }
        executors.forEach { (key, executor) -> this.executors[key] = executor }
    }

    fun resolveClient(connectorId: String): WorkspaceConnectorClient? = workspaceClients[connectorId]?.value

    /** Bind the host's live session store, never a token or a snapshot of a grant. */
    fun bindWorkspaceOAuth(sessions: OAuthSessionManager) {
        synchronized(lock) {
            check(!closed && (workspaceSessions == null || workspaceSessions === sessions))
            workspaceSessions = sessions
        }
    }

    private suspend fun readWorkspace(step: WorkflowStepContext): WorkflowStepResult {
        val connector = ConnectorCatalog.require(step.connector)
        val action = connector.readOnlyActions.singleOrNull { it.id == step.action }
            ?: return WorkflowStepResult.Failure("操作不属于只读范围。")
        val limit = step.parameters.getOrDefault("limit", "20").toIntOrNull()
        if (step.parameters.keys.any { it != "limit" } || limit == null || limit !in 1..100) {
            return WorkflowStepResult.Failure("只读操作只接受 1–100 的条数。")
        }
        val sessions = workspaceSessions
        if (sessions == null || !sessions.setup(connector.id).canBeginAuthorization) {
            return WorkflowStepResult.Failure(
                if (connector.requiresBroker) "请先配置服务端代理并授权。" else "请先连接应用并授权。"
            )
        }
        return try {
            val token = sessions.accessToken(connector.id)
            val session = sessions.snapshot(connector.id)
            if (!session.connected || !session.scopes.containsAll(action.scopes)) {
                return WorkflowStepResult.Failure("缺少只读权限，请重新授权。")
            }
            val client = checkNotNull(resolveClient(connector.id))
            val items = client.listRecentItems(token, limit).getOrThrow()
            // Checkpoints and events must never include tokens, identifiers or provider text.
            WorkflowStepResult.Success("${connector.displayName} · 已读取 ${items.size} 项")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            WorkflowStepResult.Failure("读取失败，请检查网络和授权状态。")
        }
    }

    fun registerExecutor(connector: String, action: String, executor: WorkflowStepExecutor) {
        executors[executorKey(connector, action)] = executor
    }

    /** Registers an executor using the explicit `"connector:action"` key. */
    fun registerExecutor(key: String, executor: WorkflowStepExecutor) {
        executors[key] = executor
    }

    /** Registers a workflow in PENDING state without starting it. */
    fun registerWorkflow(definition: WorkflowDefinition): WorkflowSnapshot? {
        if (closed || !validDefinition(definition)) return null
        synchronized(lock) {
            if (definition.id in runtimes) return null
            val rt = installDefinitionLocked(definition) ?: return null
            return rt.flow.value
        }
    }

    /** Registers and starts a workflow atomically. */
    fun submit(definition: WorkflowDefinition): WorkflowSnapshot? {
        if (closed || !validDefinition(definition)) return null
        var starts: List<Job> = emptyList()
        val result: WorkflowSnapshot
        synchronized(lock) {
            val rt = installDefinitionLocked(definition) ?: return null
            starts = startLocked(rt)
            result = rt.flow.value
        }
        starts.forEach { it.start() }
        return result
    }

    fun start(workflowId: String): Boolean {
        var starts: List<Job> = emptyList()
        val started = synchronized(lock) {
            if (closed) return false
            val rt = runtimes[workflowId] ?: return false
            if (rt.flow.value.state != WorkflowState.PENDING) return false
            starts = startLocked(rt)
            true
        }
        starts.forEach { it.start() }
        return started
    }

    /** The read-only progress stream for one workflow. Collect it directly from UI capsules. */
    fun observe(workflowId: String): StateFlow<WorkflowSnapshot>? =
        synchronized(lock) { runtimes[workflowId]?.flow?.asStateFlow() }

    fun snapshot(workflowId: String): WorkflowSnapshot? =
        synchronized(lock) { runtimes[workflowId]?.flow?.value }

    /**
     * Explicit user approval. It succeeds only for the exact current waiting step payload.
     * Approval is single-use: once accepted, the step immediately transitions to RUNNING under
     * the engine lock and a second call fails.
     */
    fun approve(workflowId: String, stepId: String, payloadHash: String): Boolean {
        var starts: List<Job> = emptyList()
        val approved = synchronized(lock) {
            val rt = runtimes[workflowId] ?: return false
            val snap = rt.flow.value
            if (snap.state == WorkflowState.PAUSED || snap.state in TERMINAL_STATES) return false
            val step = snap.step(stepId) ?: return false
            if (step.state != WorkflowStepState.WAITING_APPROVAL || !step.requiresApproval) return false
            if (step.payloadHash != payloadHash) return false
            val grant = StepApproval(
                workflowId = workflowId,
                stepId = stepId,
                payloadHash = payloadHash,
                approvedAt = clock()
            )
            val approvedStep = step.copy(state = WorkflowStepState.PENDING, approval = grant, error = "")
            var next = snap.copy(steps = snap.steps.replace(approvedStep))
            next = emitLocked(
                rt,
                next,
                DraftEvent(WorkflowEventType.APPROVAL_GRANTED, stepId, "Approved payload $payloadHash")
            )
            publishLocked(rt, next)
            starts = advanceLocked(rt)
            true
        }
        starts.forEach { it.start() }
        return approved
    }

    /** Replaces a step's parameters and clears any approval bound to the old payload. */
    fun updateStepParameters(workflowId: String, stepId: String, parameters: Map<String, String>): Boolean {
        synchronized(lock) {
            val rt = runtimes[workflowId] ?: return false
            val snap = rt.flow.value
            if (snap.state in TERMINAL_STATES) return false
            val step = snap.step(stepId) ?: return false
            if (step.state != WorkflowStepState.PENDING && step.state != WorkflowStepState.WAITING_APPROVAL) return false
            val nextParameters = parameters.toMap()
            if (nextParameters.keys.any { it.isBlank() }) return false
            if (nextParameters == step.parameters) return false
            val updated = step.copy(
                parameters = nextParameters,
                approval = null,
                approvedHash = "",
                error = ""
            )
            val next = emitLocked(
                rt,
                snap.copy(steps = snap.steps.replace(updated), error = ""),
                DraftEvent(
                    WorkflowEventType.STEP_PARAMETERS_UPDATED,
                    stepId,
                    "Payload changed to ${updated.payloadHash}; any previous approval is invalid"
                )
            )
            publishLocked(rt, next)
            return true
        }
    }

    /** Convenience for editing the draft text while a step waits at an approval gate. */
    fun updateStepDraft(workflowId: String, stepId: String, draft: String): Boolean {
        synchronized(lock) {
            val rt = runtimes[workflowId] ?: return false
            val step = rt.flow.value.step(stepId) ?: return false
            return updateStepParameters(
                workflowId,
                stepId,
                step.parameters + (WORKFLOW_DRAFT_PARAMETER to draft)
            )
        }
    }

    fun pause(workflowId: String): Boolean {
        synchronized(lock) {
            val rt = runtimes[workflowId] ?: return false
            val snap = rt.flow.value
            if (snap.state != WorkflowState.PENDING &&
                snap.state != WorkflowState.RUNNING &&
                snap.state != WorkflowState.WAITING_APPROVAL
            ) return false
            val next = emitLocked(
                rt,
                snap.copy(state = WorkflowState.PAUSED),
                DraftEvent(WorkflowEventType.WORKFLOW_PAUSED, null, "Paused")
            )
            publishLocked(rt, next)
            return true
        }
    }

    fun resume(workflowId: String): Boolean {
        var starts: List<Job> = emptyList()
        val resumed = synchronized(lock) {
            val rt = runtimes[workflowId] ?: return false
            val snap = rt.flow.value
            if (snap.state != WorkflowState.PAUSED) return false
            val next = emitLocked(
                rt,
                snap.copy(state = WorkflowState.RUNNING, error = ""),
                DraftEvent(WorkflowEventType.WORKFLOW_RESUMED, null, "Resumed")
            )
            publishLocked(rt, next)
            starts = advanceLocked(rt)
            true
        }
        starts.forEach { it.start() }
        return resumed
    }

    /**
     * Cancels pending, waiting and read-only running steps. An already-started approval-gated
     * external step is left to finish (or report UNKNOWN) because cancelling local coroutines
     * cannot undo an external side effect.
     */
    fun cancel(workflowId: String): Boolean {
        var jobsToCancel: List<Job> = emptyList()
        val cancelled = synchronized(lock) {
            val rt = runtimes[workflowId] ?: return false
            val snap = rt.flow.value
            if (snap.state in TERMINAL_STATES) return false
            val now = clock()
            val events = ArrayList<DraftEvent>()
            events += DraftEvent(WorkflowEventType.WORKFLOW_CANCELLED, null, "Cancelled")
            val cancelJobs = ArrayList<Job>()
            val updatedSteps = snap.steps.map { step ->
                when (step.state) {
                    WorkflowStepState.PENDING, WorkflowStepState.WAITING_APPROVAL -> {
                        events += DraftEvent(WorkflowEventType.STEP_CANCELLED, step.id, "Workflow cancelled")
                        step.copy(
                            state = WorkflowStepState.CANCELLED,
                            approval = null,
                            approvedHash = "",
                            finishedAt = now
                        )
                    }
                    WorkflowStepState.RUNNING -> {
                        if (step.requiresApproval) {
                            // External effect already dispatched: never pretend it was cancelled.
                            step
                        } else {
                            events += DraftEvent(WorkflowEventType.STEP_CANCELLED, step.id, "Workflow cancelled")
                            rt.tokens.remove(step.id)
                            rt.jobs.remove(step.id)?.let { cancelJobs += it }
                            step.copy(
                                state = WorkflowStepState.CANCELLED,
                                approval = null,
                                approvedHash = "",
                                finishedAt = now
                            )
                        }
                    }
                    else -> step
                }
            }
            jobsToCancel = cancelJobs
            var next = snap.copy(state = WorkflowState.CANCELLED, steps = updatedSteps)
            next = emitLocked(rt, next, *events.toTypedArray())
            publishLocked(rt, next)
            true
        }
        jobsToCancel.forEach { it.cancel() }
        return cancelled
    }

    /** Serializes one workflow checkpoint. */
    fun encodeCheckpoint(workflowId: String): String? {
        val snap = snapshot(workflowId) ?: return null
        return ConnectorWorkflowJson.encodeToString(WorkflowSnapshot.serializer(), snap)
    }

    /** Serializes every workflow in this engine. */
    fun encodeAllCheckpoints(): String = synchronized(lock) {
        val bundle = WorkflowCheckpointBundle(version = 1, workflows = runtimes.values.map { it.flow.value })
        ConnectorWorkflowJson.encodeToString(WorkflowCheckpointBundle.serializer(), bundle)
    }

    /**
     * Restores a checkpoint without overwriting an existing workflow. RUNNING read-only steps
     * are safely requeued. RUNNING approval-gated steps become UNKNOWN/BLOCKED because their
     * external effect may already have happened. Any pending approval must be granted again.
     */
    fun restoreCheckpoint(json: String): WorkflowSnapshot? {
        val decoded = runCatching {
            ConnectorWorkflowJson.decodeFromString(WorkflowSnapshot.serializer(), json)
        }.getOrNull() ?: return null
        return restoreSnapshot(decoded)
    }

    fun restoreAllCheckpoints(json: String): List<WorkflowSnapshot> {
        val bundle = runCatching {
            ConnectorWorkflowJson.decodeFromString(WorkflowCheckpointBundle.serializer(), json)
        }.getOrNull() ?: return emptyList()
        if (bundle.version != 1) return emptyList()
        return bundle.workflows.mapNotNull { restoreSnapshot(it) }
    }

    /** Releases the engine scope and cancels in-flight coroutines. */
    fun close() {
        closed = true
        workspaceSessions = null
        scope.cancel()
    }

    // ---------------------------------------------------------------------------------------------

    private class Runtime(initial: WorkflowSnapshot) {
        val flow = MutableStateFlow(initial)
        val jobs = HashMap<String, Job>()
        val tokens = HashMap<String, Long>()
        var nextToken = 1L
        var nextEvent = 0L
    }

    private data class StepLaunch(
        val workflowId: String,
        val stepId: String,
        val token: Long,
        val payloadHash: String,
        val requiresApproval: Boolean,
        val context: WorkflowStepContext
    )

    private data class DraftEvent(
        val type: WorkflowEventType,
        val stepId: String? = null,
        val message: String = ""
    )

    private fun installDefinitionLocked(definition: WorkflowDefinition): Runtime? {
        if (definition.id in runtimes) return null
        val now = clock()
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
        val initial = WorkflowSnapshot(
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
        val rt = Runtime(initial)
        val created = emitLocked(
            rt,
            initial,
            DraftEvent(WorkflowEventType.WORKFLOW_CREATED, null, definition.title)
        )
        rt.flow.value = created
        runtimes[definition.id] = rt
        _snapshots.value = _snapshots.value + (definition.id to created)
        return rt
    }

    private fun startLocked(rt: Runtime): List<Job> {
        val snap = rt.flow.value
        if (snap.state != WorkflowState.PENDING) return emptyList()
        val started = emitLocked(
            rt,
            snap.copy(state = WorkflowState.RUNNING),
            DraftEvent(WorkflowEventType.WORKFLOW_STARTED, null, snap.title.ifBlank { snap.workflowId })
        )
        publishLocked(rt, started)
        return advanceLocked(rt)
    }

    /**
     * Drives scheduling from the current immutable snapshot. Must be called while holding [lock].
     * Returned lazy jobs must be started by the caller after releasing the lock, so executors can
     * never run while the state mutex is held.
     */
    private fun advanceLocked(rt: Runtime): List<Job> {
        val snap = rt.flow.value
        if (snap.state == WorkflowState.PAUSED || snap.state in TERMINAL_STATES) return emptyList()

        if (snap.steps.isNotEmpty() && snap.steps.all { it.state == WorkflowStepState.SUCCEEDED }) {
            val completed = emitLocked(
                rt,
                snap.copy(state = WorkflowState.COMPLETED, error = ""),
                DraftEvent(WorkflowEventType.WORKFLOW_COMPLETED, null, "All steps completed")
            )
            publishLocked(rt, completed)
            return emptyList()
        }

        val byId = snap.steps.associateBy { it.id }
        val ready = snap.steps.filter { step ->
            step.state == WorkflowStepState.PENDING &&
                step.dependsOn.all { dependency -> byId[dependency]?.state == WorkflowStepState.SUCCEEDED }
        }

        // An ungranted ready gate, or any gate still waiting, prevents new steps from starting.
        val newGates = ready.filter { it.requiresApproval && !it.hasApprovalFor(snap.workflowId) }
        val existingGates = snap.steps.filter { it.state == WorkflowStepState.WAITING_APPROVAL }
        if (newGates.isNotEmpty() || existingGates.isNotEmpty()) {
            val newGateIds = newGates.mapTo(HashSet()) { it.id }
            val events = ArrayList<DraftEvent>()
            val updatedSteps = snap.steps.map { step ->
                if (step.id in newGateIds) {
                    events += DraftEvent(
                        WorkflowEventType.STEP_WAITING_APPROVAL,
                        step.id,
                        "Approval required for payload ${step.payloadHash}"
                    )
                    step.copy(
                        state = WorkflowStepState.WAITING_APPROVAL,
                        approval = null,
                        approvedHash = "",
                        startedAt = null,
                        finishedAt = null,
                        error = ""
                    )
                } else step
            }
            val anyRunning = updatedSteps.any { it.state == WorkflowStepState.RUNNING }
            val nextState = if (anyRunning) WorkflowState.RUNNING else WorkflowState.WAITING_APPROVAL
            if (nextState != snap.state) {
                events += DraftEvent(
                    WorkflowEventType.WORKFLOW_WAITING_APPROVAL,
                    null,
                    if (anyRunning) "Waiting for approval while running steps finish" else "Waiting for approval"
                )
            }
            if (events.isEmpty()) return emptyList()
            var next = snap.copy(steps = updatedSteps, state = nextState, error = "")
            next = emitLocked(rt, next, *events.toTypedArray())
            publishLocked(rt, next)
            return emptyList()
        }

        if (ready.isEmpty()) {
            val anyRunning = snap.steps.any { it.state == WorkflowStepState.RUNNING }
            if (anyRunning && snap.state != WorkflowState.RUNNING) {
                val running = emitLocked(
                    rt,
                    snap.copy(state = WorkflowState.RUNNING, error = ""),
                    DraftEvent(WorkflowEventType.WORKFLOW_RUNNING, null, "Running")
                )
                publishLocked(rt, running)
            }
            return emptyList()
        }

        // Fail closed when an executor is missing; no step is launched in this pass.
        val missing = ready.firstOrNull { executors[executorKey(it.connector, it.action)] == null }
        if (missing != null) {
            val message = "No executor registered for ${executorKey(missing.connector, missing.action)}"
            val now = clock()
            val failedStep = missing.copy(
                state = WorkflowStepState.FAILED,
                error = message,
                finishedAt = now
            )
            val updatedSteps = snap.steps.map { if (it.id == missing.id) failedStep else it }
            var next = snap.copy(steps = updatedSteps, state = WorkflowState.FAILED, error = message)
            next = emitLocked(
                rt,
                next,
                DraftEvent(WorkflowEventType.STEP_FAILED, missing.id, message),
                DraftEvent(WorkflowEventType.WORKFLOW_FAILED, null, message)
            )
            publishLocked(rt, next)
            return emptyList()
        }

        val now = clock()
        val readyIds = ready.mapTo(HashSet()) { it.id }
        val events = ArrayList<DraftEvent>(ready.size + 1)
        val jobs = ArrayList<Job>(ready.size)
        val updatedSteps = snap.steps.map { step ->
            if (step.id !in readyIds) {
                step
            } else {
                val executor = executors.getValue(executorKey(step.connector, step.action))
                val grant = if (step.requiresApproval) requireNotNull(step.approval) else null
                val running = step.copy(
                    state = WorkflowStepState.RUNNING,
                    attempts = if (step.attempts == Int.MAX_VALUE) Int.MAX_VALUE else step.attempts + 1,
                    startedAt = now,
                    finishedAt = null,
                    output = "",
                    error = "",
                    approval = null,
                    approvedHash = grant?.payloadHash.orEmpty()
                )
                val dependencyOutputs = step.dependsOn.associateWith { dependencyId ->
                    byId.getValue(dependencyId).output
                }
                val context = WorkflowStepContext(
                    workflowId = snap.workflowId,
                    stepId = step.id,
                    connector = step.connector,
                    action = step.action,
                    parameters = step.parameters.toMap(),
                    payloadHash = step.payloadHash,
                    dependencyOutputs = dependencyOutputs,
                    attempt = running.attempts,
                    approved = grant != null
                )
                val token = rt.nextToken++
                val launch = StepLaunch(
                    workflowId = snap.workflowId,
                    stepId = step.id,
                    token = token,
                    payloadHash = step.payloadHash,
                    requiresApproval = step.requiresApproval,
                    context = context
                )
                val job = scope.launch(start = CoroutineStart.LAZY) { runStep(launch, executor) }
                rt.jobs[step.id] = job
                rt.tokens[step.id] = token
                jobs += job
                events += DraftEvent(
                    WorkflowEventType.STEP_STARTED,
                    step.id,
                    if (grant != null) "Started with approval ${step.payloadHash}" else "Started"
                )
                running
            }
        }
        if (snap.state != WorkflowState.RUNNING) {
            events += DraftEvent(WorkflowEventType.WORKFLOW_RUNNING, null, "Running")
        }
        var next = snap.copy(steps = updatedSteps, state = WorkflowState.RUNNING, error = "")
        next = emitLocked(rt, next, *events.toTypedArray())
        publishLocked(rt, next)
        return jobs
    }

    private suspend fun runStep(launch: StepLaunch, executor: WorkflowStepExecutor) {
        val proceed = synchronized(lock) {
            val rt = runtimes[launch.workflowId] ?: return@synchronized false
            val snap = rt.flow.value
            val step = snap.step(launch.stepId)
            if (rt.tokens[launch.stepId] != launch.token ||
                step == null ||
                step.state != WorkflowStepState.RUNNING ||
                step.payloadHash != launch.payloadHash
            ) {
                false
            } else if (snap.state == WorkflowState.CANCELLED) {
                // Cancelled after approval but before the external call actually began.
                val now = clock()
                val cancelledStep = step.copy(
                    state = WorkflowStepState.CANCELLED,
                    approval = null,
                    error = "Cancelled before execution",
                    finishedAt = now
                )
                rt.tokens.remove(launch.stepId)
                rt.jobs.remove(launch.stepId)
                var next = snap.copy(steps = snap.steps.replace(cancelledStep))
                next = emitLocked(
                    rt,
                    next,
                    DraftEvent(WorkflowEventType.STEP_CANCELLED, step.id, "Cancelled before execution")
                )
                publishLocked(rt, next)
                false
            } else {
                true
            }
        }
        if (!proceed) return

        val result = try {
            executor.execute(launch.context)
        } catch (cancelled: CancellationException) {
            interruptedStep(launch)
            throw cancelled
        } catch (error: Throwable) {
            WorkflowStepResult.Failure(
                error.message?.takeIf { it.isNotBlank() } ?: error::class.simpleName ?: "Step execution failed"
            )
        }
        completeStep(launch, result)
    }

    private fun completeStep(launch: StepLaunch, result: WorkflowStepResult) {
        var starts: List<Job> = emptyList()
        synchronized(lock) {
            val rt = runtimes[launch.workflowId] ?: return
            if (rt.tokens[launch.stepId] != launch.token) return
            val snap = rt.flow.value
            val step = snap.step(launch.stepId) ?: return
            if (step.state != WorkflowStepState.RUNNING) {
                rt.tokens.remove(launch.stepId)
                rt.jobs.remove(launch.stepId)
                return
            }
            rt.tokens.remove(launch.stepId)
            rt.jobs.remove(launch.stepId)
            val now = clock()
            val events = ArrayList<DraftEvent>(3)
            var nextState = snap.state
            var nextError = snap.error
            var shouldAdvance = false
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
                    shouldAdvance = true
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
            var next = snap.copy(
                steps = snap.steps.replace(updated),
                state = nextState,
                error = nextError
            )
            next = emitLocked(rt, next, *events.toTypedArray())
            publishLocked(rt, next)
            if (shouldAdvance) starts = advanceLocked(rt)
        }
        starts.forEach { it.start() }
    }

    private fun interruptedStep(launch: StepLaunch) {
        synchronized(lock) {
            val rt = runtimes[launch.workflowId] ?: return
            if (rt.tokens[launch.stepId] != launch.token) return
            val snap = rt.flow.value
            val step = snap.step(launch.stepId) ?: return
            rt.tokens.remove(launch.stepId)
            rt.jobs.remove(launch.stepId)
            if (step.state != WorkflowStepState.RUNNING) return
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
            var next = snap.copy(
                steps = snap.steps.replace(updated),
                state = nextState,
                error = nextError
            )
            next = emitLocked(rt, next, *events.toTypedArray())
            publishLocked(rt, next)
        }
    }

    private fun restoreSnapshot(original: WorkflowSnapshot): WorkflowSnapshot? {
        if (closed || !validSnapshot(original)) return null
        var starts: List<Job> = emptyList()
        val result: WorkflowSnapshot?
        synchronized(lock) {
            if (original.workflowId in runtimes) {
                result = null
                return@synchronized
            }
            val now = clock()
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
            val base = original.copy(
                state = restoredState,
                steps = restoredSteps,
                error = restoredError,
                updatedAt = now
            )
            val rt = Runtime(base)
            rt.nextEvent = original.events.maxOfOrNull { it.sequence } ?: 0L
            var next = emitLocked(
                rt,
                base,
                DraftEvent(WorkflowEventType.WORKFLOW_RESTORED, null, "Restored from checkpoint")
            )
            rt.flow.value = next
            runtimes[next.workflowId] = rt
            _snapshots.value = _snapshots.value + (next.workflowId to next)
            if (next.state == WorkflowState.RUNNING) {
                // Recomputes WAITING_APPROVAL when a gate is pending, or launches safe steps.
                starts = advanceLocked(rt)
                next = rt.flow.value
            }
            result = next
        }
        starts.forEach { it.start() }
        return result
    }

    private fun publishLocked(rt: Runtime, snapshot: WorkflowSnapshot) {
        rt.flow.value = snapshot
        _snapshots.value = _snapshots.value + (snapshot.workflowId to snapshot)
    }

    private fun emitLocked(rt: Runtime, snapshot: WorkflowSnapshot, vararg events: DraftEvent): WorkflowSnapshot {
        if (events.isEmpty()) return snapshot
        val now = clock()
        var revision = snapshot.revision
        val appended = ArrayList<WorkflowEvent>(events.size)
        for (event in events) {
            if (revision < Long.MAX_VALUE) revision += 1
            appended += WorkflowEvent(
                sequence = ++rt.nextEvent,
                at = now,
                type = event.type,
                stepId = event.stepId,
                message = event.message
            )
        }
        val merged = snapshot.events + appended
        val bounded = if (merged.size > MAX_EVENTS) merged.takeLast(MAX_EVENTS) else merged
        return snapshot.copy(revision = revision, updatedAt = now, events = bounded)
    }

    private fun List<WorkflowStep>.replace(step: WorkflowStep): List<WorkflowStep> =
        map { existing -> if (existing.id == step.id) step else existing }

    private fun validDefinition(definition: WorkflowDefinition): Boolean {
        if (definition.id.isBlank()) return false
        if (definition.steps.any { step ->
                step.connector.isBlank() || step.action.isBlank() || step.parameters.keys.any { it.isBlank() }
            }
        ) return false
        return validGraph(definition.steps.map { it.id to it.dependsOn })
    }

    private fun validSnapshot(snapshot: WorkflowSnapshot): Boolean {
        if (snapshot.workflowId.isBlank()) return false
        if (snapshot.revision < 0L) return false
        if (snapshot.steps.any { step ->
                step.connector.isBlank() || step.action.isBlank() ||
                    step.parameters.keys.any { it.isBlank() } || step.attempts < 0
            }
        ) return false
        if (snapshot.steps.any { it.state == WorkflowStepState.WAITING_APPROVAL && !it.requiresApproval }) return false
        if (snapshot.events.size > MAX_EVENTS) return false
        if (snapshot.events.any { it.sequence !in 1L..MAX_SAFE_EVENT_SEQUENCE }) return false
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

    private fun executorKey(connector: String, action: String): String = "$connector:$action"

    private companion object {
        const val MAX_EVENTS = 256
        const val MAX_SAFE_EVENT_SEQUENCE = Long.MAX_VALUE / 2

        val TERMINAL_STATES = setOf(
            WorkflowState.COMPLETED,
            WorkflowState.FAILED,
            WorkflowState.BLOCKED,
            WorkflowState.CANCELLED
        )
    }
}
