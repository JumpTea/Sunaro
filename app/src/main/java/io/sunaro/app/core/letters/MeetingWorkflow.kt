// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.connectors.workflow.ConnectorWorkflowEngine
import io.sunaro.app.core.connectors.workflow.WorkflowDefinition
import io.sunaro.app.core.connectors.workflow.WorkflowSnapshot
import io.sunaro.app.core.connectors.workflow.WorkflowStepContext
import io.sunaro.app.core.connectors.workflow.WorkflowStepDefinition
import io.sunaro.app.core.connectors.workflow.WorkflowStepResult
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** Only the reviewed calendar fields survive leaving the app. No message, address or mail grant. */
@Serializable
internal data class PendingMeeting(
    val title: String, val start: Long, val lead: Int, val at: Long,
    val id: String = UUID.randomUUID().toString()
) {
    val due get() = start - lead * LetterPolicy.MINUTE
    val workflowId get() = "meeting-" + id
    private val step get() = AppStep(NimTool.CALENDAR, "", title, start)
    val expires get() = minOf(due, at + 15 * LetterPolicy.MINUTE)

    fun valid(now: Long) = start > 0 && at in 1..Long.MAX_VALUE - 15 * LetterPolicy.MINUTE && now in at until expires &&
        lead in 1..1440 && step.valid() && title == calendarTitle(title) && !hasForbiddenText(title) &&
        runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

    fun calendar() = ToolWorkflow(steps = listOf(step), reservation = id)
    fun time(instant: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(instant).atZone(zone).format(DateTimeFormatter.ofPattern("M月d日 HH:mm"))

    fun reminder() = AgentTaskState(title, TaskKind.REMINDER, due, id = id)
    fun duplicates(task: AgentTaskState) = task.id == id ||
        task.kind == TaskKind.REMINDER && task.goal == title && task.due == due && !task.handled
}

/**
 * Rebuild only the read-only check from a pending handoff after process death. Even an exact
 * calendar match is not proof of who saved it. Scheduling always waits for a fresh user tap.
 * Workflow snapshots only contain an opaque ticket id and a match category.
 */
internal class MeetingWorkflow(
    private val board: TaskBoard,
    private val state: StateFlow<Mailbox>,
    private val engine: ConnectorWorkflowEngine,
    scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val lookup: suspend (ToolWorkflow) -> CalendarMatch
) {
    private val invalid = WorkflowStepResult.Failure("会议已过期或已取消，未创建提醒。")
    private fun current(step: WorkflowStepContext): PendingMeeting? {
        val box = state.value
        return box.meeting?.takeIf { !box.paused && it.valid(clock()) && step.workflowId == it.workflowId &&
            step.parameters == mapOf("ticket" to it.id) }
    }

    init {
        engine.registerExecutor("calendar", "check-meeting") { step ->
            val ticket = current(step) ?: return@registerExecutor invalid
            val match = lookup(ticket.calendar())
            if (ticket != current(step)) invalid else WorkflowStepResult.Success(match.name)
        }
        engine.registerExecutor("nim", "remind-meeting") { step ->
            val ticket = current(step)
            when {
                !step.approved || ticket == null || step.dependencyOutputs["check"] !in CalendarMatch.entries.map { it.name } ->
                    invalid
                board.confirmMeeting(ticket) -> WorkflowStepResult.Success()
                else -> WorkflowStepResult.Failure("提醒未创建。请检查已有提醒、任务数量或本机存储。")
            }
        }
        scope.launch {
            state.map { it.meeting }.distinctUntilChanged().collectLatest { ticket ->
                if (ticket == null) return@collectLatest
                try {
                    while (ticket.valid(clock())) {
                        delay((ticket.expires - clock()).coerceIn(1, LetterPolicy.MINUTE))
                    }
                    board.dropMeeting(ticket)
                } finally {
                    if (state.value.meeting != ticket) {
                        val snapshot = engine.snapshot(ticket.workflowId)
                        if (snapshot != null && "remind" !in snapshot.activeStepIds) engine.cancel(ticket.workflowId)
                    }
                }
            }
        }
    }

    fun review(ticket: PendingMeeting) {
        if (state.value.meeting != ticket || state.value.paused || !ticket.valid(clock())) return
        if (engine.snapshot(ticket.workflowId) != null) return
        val args = mapOf("ticket" to ticket.id)
        engine.submit(WorkflowDefinition.sequential(ticket.workflowId, "会议提醒", listOf(
            WorkflowStepDefinition("check", "calendar", "check-meeting", "核对日程", parameters = args),
            WorkflowStepDefinition("remind", "nim", "remind-meeting", "添加提醒", requiresApproval = true, parameters = args)
        )))
    }

    fun confirm(ticket: PendingMeeting, shown: WorkflowSnapshot): Boolean {
        val request = shown.pendingApproval ?: return false
        return state.value.meeting == ticket && !state.value.paused && ticket.valid(clock()) &&
            request.workflowId == ticket.workflowId && request.stepId == "remind" &&
            request.parameters == mapOf("ticket" to ticket.id) &&
            engine.approve(request.workflowId, request.stepId, request.payloadHash)
    }
}
