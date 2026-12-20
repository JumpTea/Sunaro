// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.workflow.ConnectorWorkflowEngine
import io.sunaro.app.core.connectors.workflow.WorkflowDefinition
import io.sunaro.app.core.connectors.workflow.WorkflowEventType
import io.sunaro.app.core.connectors.workflow.WorkflowEventType.APPROVAL_GRANTED
import io.sunaro.app.core.connectors.workflow.WorkflowEventType.STEP_STARTED
import io.sunaro.app.core.connectors.workflow.WorkflowEventType.STEP_SUCCEEDED
import io.sunaro.app.core.connectors.workflow.WorkflowEventType.STEP_WAITING_APPROVAL
import io.sunaro.app.core.connectors.workflow.WorkflowEventType.WORKFLOW_STARTED
import io.sunaro.app.core.connectors.workflow.WorkflowEventType.WORKFLOW_WAITING_APPROVAL
import io.sunaro.app.core.connectors.workflow.WorkflowSnapshot
import io.sunaro.app.core.connectors.workflow.WorkflowState
import io.sunaro.app.core.connectors.workflow.WorkflowStepContext
import io.sunaro.app.core.connectors.workflow.WorkflowStepDefinition
import io.sunaro.app.core.connectors.workflow.WorkflowStepExecutor
import io.sunaro.app.core.connectors.workflow.WorkflowStepResult
import io.sunaro.app.core.connectors.workflow.WorkflowStepState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectorWorkflowEngineTest {

    private fun engine(scope: TestScope): ConnectorWorkflowEngine =
        ConnectorWorkflowEngine(
            dispatcher = StandardTestDispatcher(scope.testScheduler),
            clock = { 1_800_000_000_000L + scope.testScheduler.currentTime }
        )

    private fun step(
        id: String,
        connector: String,
        action: String,
        title: String = id,
        dependsOn: Set<String> = emptySet(),
        approval: Boolean = false,
        params: Map<String, String> = emptyMap()
    ): WorkflowStepDefinition = WorkflowStepDefinition(
        id = id,
        connector = connector,
        action = action,
        title = title,
        dependsOn = dependsOn,
        requiresApproval = approval,
        parameters = params
    )

    @Test
    fun concurrentReadOnlyStepsStreamFineGrainedProgressBeforeApprovalGate() = runTest {
        val engine = engine(this)
        try {
            val mailStarted = CompletableDeferred<Unit>()
            val calendarStarted = CompletableDeferred<Unit>()
            val mailRelease = CompletableDeferred<Unit>()
            val calendarRelease = CompletableDeferred<Unit>()
            val briefStarted = CompletableDeferred<Unit>()
            val briefRelease = CompletableDeferred<Unit>()
            val calls = mutableListOf<String>()
            var draftCalls = 0

            engine.registerExecutor("mail", "read") { context ->
                calls += "mail:${context.stepId}"
                mailStarted.complete(Unit)
                mailRelease.await()
                WorkflowStepResult.Success("3 unread")
            }
            engine.registerExecutor("calendar", "read") { context ->
                calls += "calendar:${context.stepId}"
                calendarStarted.complete(Unit)
                calendarRelease.await()
                WorkflowStepResult.Success("14:00-15:00 busy")
            }
            engine.registerExecutor("brief", "compose") { context ->
                calls += "brief:${context.stepId}"
                assertEquals("3 unread", context.dependencyOutputs["mail"])
                assertEquals("14:00-15:00 busy", context.dependencyOutputs["calendar"])
                briefStarted.complete(Unit)
                briefRelease.await()
                WorkflowStepResult.Success("今日简报：3 封未读，14:00 后有空档")
            }
            engine.registerExecutor("mail", "send") { _ ->
                draftCalls += 1
                WorkflowStepResult.Success("sent")
            }

            val definition = WorkflowDefinition(
                id = "daily-brief",
                title = "今日简报与日程草稿",
                steps = listOf(
                    step("mail", "mail", "read", title = "读取邮件"),
                    step("calendar", "calendar", "read", title = "读取日历"),
                    step("brief", "brief", "compose", title = "汇总简报", dependsOn = setOf("mail", "calendar")),
                    step(
                        "draft", "mail", "send", title = "发送日程邮件", dependsOn = setOf("brief"),
                        approval = true,
                        params = mapOf("to" to "team@example.invalid", "draft" to "今天 16:00 有 30 分钟空档")
                    )
                )
            )

            val created = engine.registerWorkflow(definition)!!
            assertEquals(WorkflowState.PENDING, created.state)
            assertEquals(WorkflowStepState.PENDING, created.step("draft")!!.state)

            val observed = mutableListOf<WorkflowSnapshot>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                engine.observe(definition.id)!!.collect { observed += it }
            }
            assertTrue(engine.start(definition.id))
            testScheduler.advanceUntilIdle()

            assertTrue(mailStarted.isCompleted)
            assertTrue(calendarStarted.isCompleted)
            assertFalse(briefStarted.isCompleted)
            var snap = engine.snapshot(definition.id)!!
            assertEquals(WorkflowState.RUNNING, snap.state)
            assertEquals(setOf("mail", "calendar"), snap.activeStepIds)
            assertEquals(WorkflowStepState.PENDING, snap.step("brief")!!.state)
            assertEquals(WorkflowStepState.PENDING, snap.step("draft")!!.state)
            assertTrue(observed.any { it.activeStepIds == setOf("mail", "calendar") })
            assertTrue(observed.map { it.revision }.distinct().size >= 3)

            // Finishing one read stream frees only that branch; the sibling keeps running.
            mailRelease.complete(Unit)
            testScheduler.advanceUntilIdle()
            snap = engine.snapshot(definition.id)!!
            assertEquals(WorkflowStepState.SUCCEEDED, snap.step("mail")!!.state)
            assertEquals("3 unread", snap.step("mail")!!.output)
            assertEquals(WorkflowStepState.RUNNING, snap.step("calendar")!!.state)
            assertEquals(WorkflowStepState.PENDING, snap.step("brief")!!.state)
            assertFalse(briefStarted.isCompleted)
            assertTrue(observed.any {
                it.step("mail")?.state == WorkflowStepState.SUCCEEDED &&
                    it.step("calendar")?.state == WorkflowStepState.RUNNING &&
                    it.step("brief")?.state == WorkflowStepState.PENDING
            })

            calendarRelease.complete(Unit)
            testScheduler.advanceUntilIdle()
            assertTrue(briefStarted.isCompleted)
            snap = engine.snapshot(definition.id)!!
            assertEquals(WorkflowState.RUNNING, snap.state)
            assertEquals(WorkflowStepState.SUCCEEDED, snap.step("calendar")!!.state)
            assertEquals(WorkflowStepState.RUNNING, snap.step("brief")!!.state)
            assertEquals(WorkflowStepState.PENDING, snap.step("draft")!!.state)

            briefRelease.complete(Unit)
            testScheduler.advanceUntilIdle()
            snap = engine.snapshot(definition.id)!!
            assertEquals(WorkflowState.WAITING_APPROVAL, snap.state)
            assertEquals(WorkflowStepState.SUCCEEDED, snap.step("brief")!!.state)
            assertEquals("今日简报：3 封未读，14:00 后有空档", snap.step("brief")!!.output)
            assertEquals(WorkflowStepState.WAITING_APPROVAL, snap.step("draft")!!.state)
            assertEquals(setOf("draft"), snap.waitingApprovalStepIds)
            assertEquals(0, draftCalls)
            assertEquals(0, snap.step("draft")!!.attempts)
            assertNull(snap.step("draft")!!.startedAt)

            val request = snap.pendingApproval
            assertNotNull(request)
            assertEquals(definition.id, request!!.workflowId)
            assertEquals("draft", request.stepId)
            assertEquals(snap.step("draft")!!.payloadHash, request.payloadHash)
            assertTrue(observed.any { it.state == WorkflowState.WAITING_APPROVAL && it.activeStepIds.isEmpty() })

            val eventTypes = snap.events.map { it.type }
            assertTrue(eventTypes.containsAll(listOf(
                WORKFLOW_STARTED, STEP_STARTED, STEP_SUCCEEDED, STEP_WAITING_APPROVAL,
                WORKFLOW_WAITING_APPROVAL
            )))
            assertEquals(3, calls.size)
            assertEquals(setOf("mail:mail", "calendar:calendar", "brief:brief"), calls.toSet())
            collector.cancel()
        } finally {
            engine.close()
        }
    }

    @Test
    fun approvalRequiresExactWorkflowStepAndPayloadHashAndRunsOnce() = runTest {
        val engine = engine(this)
        try {
            var sent = 0
            val contexts = mutableListOf<WorkflowStepContext>()
            engine.registerExecutor("mail", "send") { context ->
                sent += 1
                contexts += context
                WorkflowStepResult.Success("sent:${context.parameters["draft"]}")
            }
            val definition = WorkflowDefinition(
                id = "wf-send",
                title = "发送草稿",
                steps = listOf(
                    step(
                        "send", "mail", "send", approval = true,
                        params = mapOf("to" to "a@example.invalid", "draft" to "旧草稿")
                    )
                )
            )
            val waiting = engine.submit(definition)!!
            assertEquals(WorkflowState.WAITING_APPROVAL, waiting.state)
            assertEquals(WorkflowStepState.WAITING_APPROVAL, waiting.step("send")!!.state)
            val hash = waiting.step("send")!!.payloadHash
            assertEquals(hash, waiting.pendingApproval!!.payloadHash)
            assertEquals(0, waiting.step("send")!!.attempts)
            assertEquals(0, sent)

            // Wrong workflow, step, or hash never releases the gate.
            assertFalse(engine.approve("other-wf", "send", hash))
            assertFalse(engine.approve("wf-send", "other-step", hash))
            val flippedLast = hash.dropLast(1) + if (hash.last() == '0') '1' else '0'
            assertFalse(engine.approve("wf-send", "send", flippedLast))
            assertFalse(engine.approve("wf-send", "send", ""))
            assertEquals(WorkflowState.WAITING_APPROVAL, engine.snapshot("wf-send")!!.state)
            assertEquals(0, sent)

            // A paused workflow cannot be approved until explicitly resumed.
            assertTrue(engine.pause("wf-send"))
            assertFalse(engine.approve("wf-send", "send", hash))
            assertEquals(WorkflowState.PAUSED, engine.snapshot("wf-send")!!.state)
            assertEquals(0, sent)
            assertTrue(engine.resume("wf-send"))
            testScheduler.advanceUntilIdle()
            assertEquals(WorkflowState.WAITING_APPROVAL, engine.snapshot("wf-send")!!.state)

            assertTrue(engine.approve("wf-send", "send", hash))
            testScheduler.advanceUntilIdle()
            val done = engine.snapshot("wf-send")!!
            assertEquals(WorkflowState.COMPLETED, done.state)
            assertEquals(WorkflowStepState.SUCCEEDED, done.step("send")!!.state)
            assertEquals("sent:旧草稿", done.step("send")!!.output)
            assertEquals(1, sent)
            assertEquals(1, done.step("send")!!.attempts)
            assertEquals(hash, done.step("send")!!.approvedHash)
            assertTrue(done.events.any { it.type == APPROVAL_GRANTED && it.stepId == "send" })
            val context = contexts.single()
            assertTrue(context.approved)
            assertEquals("wf-send", context.workflowId)
            assertEquals("a@example.invalid", context.parameters["to"])
            assertEquals(hash, context.payloadHash)

            // Approval is single-use and cannot be replayed after completion.
            assertFalse(engine.approve("wf-send", "send", hash))
            testScheduler.advanceUntilIdle()
            assertEquals(1, sent)
            assertFalse(engine.approve("wf-send", "send", hash))
        } finally {
            engine.close()
        }
    }

    @Test
    fun changingDraftOrParametersInvalidatesOldApproval() = runTest {
        val engine = engine(this)
        try {
            var sent = 0
            val contexts = mutableListOf<WorkflowStepContext>()
            engine.registerExecutor("mail", "send") { context ->
                sent += 1
                contexts += context
                WorkflowStepResult.Success("sent")
            }
            val definition = WorkflowDefinition(
                id = "wf-edit",
                steps = listOf(
                    step(
                        "send", "mail", "send", approval = true,
                        params = mapOf("to" to "a@example.invalid", "draft" to "旧草稿")
                    )
                )
            )
            val waiting = engine.submit(definition)!!
            val firstHash = waiting.step("send")!!.payloadHash
            assertEquals(firstHash, waiting.pendingApproval!!.payloadHash)

            // Editing the draft invalidates the previous payload hash immediately.
            assertTrue(engine.updateStepDraft("wf-edit", "send", "新草稿"))
            val afterDraft = engine.snapshot("wf-edit")!!
            val secondHash = afterDraft.step("send")!!.payloadHash
            assertNotEquals(firstHash, secondHash)
            assertEquals(WorkflowState.WAITING_APPROVAL, afterDraft.state)
            assertEquals(WorkflowStepState.WAITING_APPROVAL, afterDraft.step("send")!!.state)
            assertNull(afterDraft.step("send")!!.approval)
            assertEquals("新草稿", afterDraft.step("send")!!.parameters["draft"])
            assertEquals(secondHash, afterDraft.pendingApproval!!.payloadHash)
            assertTrue(afterDraft.events.any {
                it.type == WorkflowEventType.STEP_PARAMETERS_UPDATED && it.stepId == "send"
            })

            assertFalse(engine.approve("wf-edit", "send", firstHash))
            assertEquals(WorkflowState.WAITING_APPROVAL, engine.snapshot("wf-edit")!!.state)
            assertEquals(0, sent)

            // Editing another parameter invalidates the second hash as well.
            assertTrue(engine.updateStepParameters(
                "wf-edit", "send",
                mapOf("to" to "b@example.invalid", "draft" to "新草稿")
            ))
            val afterRecipient = engine.snapshot("wf-edit")!!
            val thirdHash = afterRecipient.step("send")!!.payloadHash
            assertNotEquals(secondHash, thirdHash)
            assertNotEquals(firstHash, thirdHash)
            assertNull(afterRecipient.step("send")!!.approval)
            assertFalse(engine.approve("wf-edit", "send", secondHash))
            assertFalse(engine.approve("wf-edit", "send", firstHash))
            assertEquals(0, sent)

            // A map with the same entries in another order is not a change and does not churn the hash.
            assertFalse(engine.updateStepParameters(
                "wf-edit", "send",
                linkedMapOf("draft" to "新草稿", "to" to "b@example.invalid")
            ))
            assertEquals(thirdHash, engine.snapshot("wf-edit")!!.step("send")!!.payloadHash)

            assertTrue(engine.approve("wf-edit", "send", thirdHash))
            // Approval is bound to the frozen payload: the step is already RUNNING, so edits fail.
            val running = engine.snapshot("wf-edit")!!
            assertEquals(WorkflowState.RUNNING, running.state)
            assertEquals(WorkflowStepState.RUNNING, running.step("send")!!.state)
            assertFalse(engine.updateStepDraft("wf-edit", "send", "批准后的偷改"))
            assertFalse(engine.updateStepParameters(
                "wf-edit", "send", mapOf("to" to "evil@example.invalid", "draft" to "新草稿")
            ))
            testScheduler.advanceUntilIdle()

            val done = engine.snapshot("wf-edit")!!
            assertEquals(WorkflowState.COMPLETED, done.state)
            assertEquals(1, sent)
            val context = contexts.single()
            assertEquals("b@example.invalid", context.parameters["to"])
            assertEquals("新草稿", context.parameters["draft"])
            assertEquals(thirdHash, context.payloadHash)
            assertFalse(engine.updateStepDraft("wf-edit", "send", "完成后修改"))
        } finally {
            engine.close()
        }
    }

    @Test
    fun unknownOutcomeBlocksForeverAndSurvivesCheckpointRestore() = runTest {
        val engine = engine(this)
        try {
            var calls = 0
            engine.registerExecutor("mail", "send") {
                calls += 1
                WorkflowStepResult.Unknown("smtp timeout after DATA")
            }
            val definition = WorkflowDefinition(
                id = "wf-unknown",
                steps = listOf(
                    step("send", "mail", "send", approval = true, params = mapOf("draft" to "发送"))
                )
            )
            val waiting = engine.submit(definition)!!
            val hash = waiting.pendingApproval!!.payloadHash
            assertTrue(engine.approve("wf-unknown", "send", hash))
            testScheduler.advanceUntilIdle()

            val blocked = engine.snapshot("wf-unknown")!!
            assertEquals(WorkflowState.BLOCKED, blocked.state)
            assertEquals(WorkflowStepState.UNKNOWN, blocked.step("send")!!.state)
            assertTrue(blocked.error.contains("smtp timeout"))
            assertEquals(1, calls)
            assertEquals(1, blocked.step("send")!!.attempts)

            // No control path may trigger another attempt.
            assertFalse(engine.approve("wf-unknown", "send", hash))
            assertFalse(engine.start("wf-unknown"))
            assertFalse(engine.pause("wf-unknown"))
            assertFalse(engine.resume("wf-unknown"))
            assertFalse(engine.cancel("wf-unknown"))
            assertFalse(engine.updateStepDraft("wf-unknown", "send", "重试草稿"))
            assertFalse(engine.updateStepParameters("wf-unknown", "send", mapOf("draft" to "重试")))
            testScheduler.advanceUntilIdle()
            assertEquals(1, calls)
            assertEquals(WorkflowState.BLOCKED, engine.snapshot("wf-unknown")!!.state)

            val json = engine.encodeCheckpoint("wf-unknown")!!
            val restoredEngine = engine(this)
            try {
                var restoredCalls = 0
                restoredEngine.registerExecutor("mail", "send") {
                    restoredCalls += 1
                    WorkflowStepResult.Success("must not run")
                }
                val restored = restoredEngine.restoreCheckpoint(json)!!
                assertEquals(WorkflowState.BLOCKED, restored.state)
                assertEquals(WorkflowStepState.UNKNOWN, restored.step("send")!!.state)
                testScheduler.advanceUntilIdle()
                assertFalse(restoredEngine.approve("wf-unknown", "send", hash))
                assertFalse(restoredEngine.resume("wf-unknown"))
                assertFalse(restoredEngine.start("wf-unknown"))
                testScheduler.advanceUntilIdle()
                assertEquals(0, restoredCalls)
                assertEquals(WorkflowState.BLOCKED, restoredEngine.snapshot("wf-unknown")!!.state)
            } finally {
                restoredEngine.close()
            }
        } finally {
            engine.close()
        }
    }

    @Test
    fun checkpointTakenDuringApprovedExternalStepRestoresAsUnknownAndNeverRetries() = runTest {
        val engine = engine(this)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        try {
            engine.registerExecutor("mail", "send") {
                calls += 1
                started.complete(Unit)
                release.await()
                WorkflowStepResult.Success("sent")
            }
            val definition = WorkflowDefinition(
                id = "wf-inflight",
                steps = listOf(
                    step("send", "mail", "send", approval = true, params = mapOf("draft" to "确认发送"))
                )
            )
            val waiting = engine.submit(definition)!!
            val hash = waiting.pendingApproval!!.payloadHash
            assertTrue(engine.approve("wf-inflight", "send", hash))
            testScheduler.advanceUntilIdle()
            assertTrue(started.isCompleted)

            val inFlight = engine.snapshot("wf-inflight")!!
            assertEquals(WorkflowState.RUNNING, inFlight.state)
            assertEquals(WorkflowStepState.RUNNING, inFlight.step("send")!!.state)
            assertEquals(hash, inFlight.step("send")!!.approvedHash)
            val json = engine.encodeCheckpoint("wf-inflight")!!

            val restoredEngine = engine(this)
            try {
                var replayed = 0
                restoredEngine.registerExecutor("mail", "send") {
                    replayed += 1
                    WorkflowStepResult.Success("duplicate send")
                }
                val restored = restoredEngine.restoreCheckpoint(json)!!
                assertEquals(WorkflowState.BLOCKED, restored.state)
                assertEquals(WorkflowStepState.UNKNOWN, restored.step("send")!!.state)
                assertNull(restored.pendingApproval)
                assertEquals(1, restored.step("send")!!.attempts)
                testScheduler.advanceUntilIdle()
                assertEquals(0, replayed)
                assertFalse(restoredEngine.approve("wf-inflight", "send", hash))
                assertFalse(restoredEngine.resume("wf-inflight"))
                testScheduler.advanceUntilIdle()
                assertEquals(0, replayed)
                assertEquals(WorkflowState.BLOCKED, restoredEngine.snapshot("wf-inflight")!!.state)
            } finally {
                restoredEngine.close()
            }

            // The original attempt finishes once; restoring a checkpoint never duplicates it.
            release.complete(Unit)
            testScheduler.advanceUntilIdle()
            assertEquals(1, calls)
            assertEquals(WorkflowState.COMPLETED, engine.snapshot("wf-inflight")!!.state)
            assertEquals(WorkflowStepState.SUCCEEDED, engine.snapshot("wf-inflight")!!.step("send")!!.state)
        } finally {
            release.complete(Unit)
            engine.close()
        }
    }

    @Test
    fun unknownReadOnlyResultAlsoBlocksAndNeverRetries() = runTest {
        val engine = engine(this)
        try {
            var readCalls = 0
            var afterCalls = 0
            engine.registerExecutor("mail", "read") {
                readCalls += 1
                WorkflowStepResult.Unknown("mailbox connection lost")
            }
            engine.registerExecutor("brief", "compose") {
                afterCalls += 1
                WorkflowStepResult.Success("should not run")
            }
            val definition = WorkflowDefinition(
                id = "wf-read-unknown",
                steps = listOf(
                    step("read", "mail", "read"),
                    step("after", "brief", "compose", dependsOn = setOf("read"))
                )
            )
            engine.submit(definition)
            testScheduler.advanceUntilIdle()
            val blocked = engine.snapshot("wf-read-unknown")!!
            assertEquals(WorkflowState.BLOCKED, blocked.state)
            assertEquals(WorkflowStepState.UNKNOWN, blocked.step("read")!!.state)
            assertEquals(WorkflowStepState.PENDING, blocked.step("after")!!.state)
            assertEquals(1, readCalls)
            assertEquals(0, afterCalls)

            val json = engine.encodeCheckpoint("wf-read-unknown")!!
            assertFalse(engine.resume("wf-read-unknown"))
            assertFalse(engine.start("wf-read-unknown"))

            val restoredEngine = engine(this)
            try {
                var restoredCalls = 0
                restoredEngine.registerExecutor("mail", "read") {
                    restoredCalls += 1
                    WorkflowStepResult.Success("retry")
                }
                val restored = restoredEngine.restoreCheckpoint(json)!!
                assertEquals(WorkflowState.BLOCKED, restored.state)
                assertEquals(WorkflowStepState.UNKNOWN, restored.step("read")!!.state)
                testScheduler.advanceUntilIdle()
                assertEquals(0, restoredCalls)
                assertEquals(WorkflowState.BLOCKED, restoredEngine.snapshot("wf-read-unknown")!!.state)
                assertEquals(WorkflowStepState.PENDING, restoredEngine.snapshot("wf-read-unknown")!!.step("after")!!.state)
            } finally {
                restoredEngine.close()
            }
            assertEquals(1, readCalls)
            assertEquals(0, afterCalls)
        } finally {
            engine.close()
        }
    }

    @Test
    fun cancelStopsPendingAndRunningReadOnlyStepsWithoutAffectingOtherWorkflow() = runTest {
        val engine = engine(this)
        try {
            val slowStarted = CompletableDeferred<Unit>()
            val never = CompletableDeferred<Unit>()
            var slowCalls = 0
            var downstreamCalls = 0
            engine.registerExecutor("slow", "read") {
                slowCalls += 1
                slowStarted.complete(Unit)
                never.await()
                WorkflowStepResult.Success("late")
            }
            engine.registerExecutor("after", "write") {
                downstreamCalls += 1
                WorkflowStepResult.Success("must not run")
            }
            engine.registerExecutor("fast", "read") { WorkflowStepResult.Success("ok") }

            val defA = WorkflowDefinition.sequential(
                id = "wf-cancel",
                steps = listOf(
                    step("slow", "slow", "read"),
                    step("after", "after", "write")
                )
            )
            val defB = WorkflowDefinition(
                id = "wf-independent",
                steps = listOf(step("fast", "fast", "read"))
            )
            engine.submit(defA)
            engine.submit(defB)
            testScheduler.advanceUntilIdle()

            assertTrue(slowStarted.isCompleted)
            assertEquals(WorkflowState.RUNNING, engine.snapshot("wf-cancel")!!.state)
            assertEquals(WorkflowState.COMPLETED, engine.snapshot("wf-independent")!!.state)
            assertEquals(WorkflowStepState.SUCCEEDED, engine.snapshot("wf-independent")!!.step("fast")!!.state)

            assertTrue(engine.cancel("wf-cancel"))
            testScheduler.advanceUntilIdle()
            val cancelled = engine.snapshot("wf-cancel")!!
            assertEquals(WorkflowState.CANCELLED, cancelled.state)
            assertEquals(WorkflowStepState.CANCELLED, cancelled.step("slow")!!.state)
            assertEquals(WorkflowStepState.CANCELLED, cancelled.step("after")!!.state)
            assertEquals(setOf("slow", "after"), cancelled.steps.filter { it.state == WorkflowStepState.CANCELLED }.map { it.id }.toSet())
            assertEquals(1, slowCalls)
            assertEquals(0, downstreamCalls)

            // Isolation: the independent workflow stays completed and untouched.
            assertEquals(WorkflowState.COMPLETED, engine.snapshot("wf-independent")!!.state)
            assertEquals(WorkflowStepState.SUCCEEDED, engine.snapshot("wf-independent")!!.step("fast")!!.state)

            // CANCELLED is terminal for every control path.
            assertFalse(engine.cancel("wf-cancel"))
            assertFalse(engine.pause("wf-cancel"))
            assertFalse(engine.resume("wf-cancel"))
            assertFalse(engine.start("wf-cancel"))
            assertFalse(engine.approve("wf-cancel", "after", cancelled.step("after")!!.payloadHash))
            assertFalse(engine.updateStepParameters("wf-cancel", "after", mapOf("k" to "v")))
            testScheduler.advanceUntilIdle()
            assertEquals(0, downstreamCalls)
        } finally {
            engine.close()
        }
    }

    @Test
    fun checkpointRestoresPausedWorkflowWithoutRerunningStepsAndKeepsApprovalFresh() = runTest {
        val original = engine(this)
        val restoredEngine = engine(this)
        val thirdEngine = engine(this)
        val midEngine = engine(this)
        try {
            val readGate = CompletableDeferred<Unit>()
            var readCalls = 0
            var sendCalls = 0
            fun register(target: ConnectorWorkflowEngine) {
                target.registerExecutor("mail", "read") {
                    readCalls += 1
                    if (readCalls == 1) readGate.await()
                    WorkflowStepResult.Success("inbox")
                }
                target.registerExecutor("mail", "send") { context ->
                    sendCalls += 1
                    WorkflowStepResult.Success("sent:${context.parameters["draft"]}")
                }
            }
            register(original)

            val definition = WorkflowDefinition(
                id = "wf-restore",
                title = "恢复测试",
                steps = listOf(
                    step("read", "mail", "read"),
                    step(
                        "send", "mail", "send", dependsOn = setOf("read"), approval = true,
                        params = mapOf("draft" to "确认发送")
                    )
                )
            )
            original.submit(definition)
            testScheduler.advanceUntilIdle()
            assertEquals(WorkflowState.RUNNING, original.snapshot("wf-restore")!!.state)
            assertEquals(WorkflowStepState.RUNNING, original.snapshot("wf-restore")!!.step("read")!!.state)
            assertTrue(original.pause("wf-restore"))

            // A checkpoint taken while a read-only step is RUNNING and workflow is PAUSED
            // safely requeues that read step without executing it until resume.
            val midJson = original.encodeCheckpoint("wf-restore")!!
            val midRestored = midEngine.restoreCheckpoint(midJson)!!
            assertEquals(WorkflowState.PAUSED, midRestored.state)
            assertEquals(WorkflowStepState.PENDING, midRestored.step("read")!!.state)
            testScheduler.advanceUntilIdle()
            assertEquals(1, readCalls)

            // The in-flight read finishes while paused, freeing the dependent approval gate.
            readGate.complete(Unit)
            testScheduler.advanceUntilIdle()
            val paused = original.snapshot("wf-restore")!!
            assertEquals(WorkflowState.PAUSED, paused.state)
            assertEquals(WorkflowStepState.SUCCEEDED, paused.step("read")!!.state)
            assertEquals("inbox", paused.step("read")!!.output)
            assertEquals(WorkflowStepState.PENDING, paused.step("send")!!.state)
            assertEquals(1, readCalls)
            assertEquals(0, sendCalls)

            // Restore into a fresh engine: completed read step is not run again.
            val checkpoint = original.encodeCheckpoint("wf-restore")!!
            register(restoredEngine)
            val restored = restoredEngine.restoreCheckpoint(checkpoint)!!
            assertEquals(WorkflowState.PAUSED, restored.state)
            assertEquals(WorkflowStepState.SUCCEEDED, restored.step("read")!!.state)
            assertEquals("inbox", restored.step("read")!!.output)
            assertEquals(WorkflowStepState.PENDING, restored.step("send")!!.state)
            testScheduler.advanceUntilIdle()
            assertEquals(1, readCalls)
            assertEquals(0, sendCalls)

            assertTrue(restoredEngine.resume("wf-restore"))
            testScheduler.advanceUntilIdle()
            val waiting = restoredEngine.snapshot("wf-restore")!!
            assertEquals(WorkflowState.WAITING_APPROVAL, waiting.state)
            assertEquals(WorkflowStepState.WAITING_APPROVAL, waiting.step("send")!!.state)
            val waitingHash = waiting.step("send")!!.payloadHash
            assertEquals(waitingHash, waiting.pendingApproval!!.payloadHash)
            assertEquals(0, sendCalls)

            // Restore at the approval gate: no stored grant exists, old/mismatched hashes fail,
            // and only the exact current triple lets the external step run once.
            val gateJson = restoredEngine.encodeCheckpoint("wf-restore")!!
            assertTrue(gateJson.contains(waitingHash))
            register(thirdEngine)
            val third = thirdEngine.restoreCheckpoint(gateJson)!!
            assertEquals(WorkflowState.WAITING_APPROVAL, third.state)
            assertEquals(WorkflowStepState.WAITING_APPROVAL, third.step("send")!!.state)
            assertEquals(waitingHash, third.pendingApproval!!.payloadHash)
            assertFalse(thirdEngine.approve("wf-restore", "send", "stale-hash"))
            assertFalse(thirdEngine.approve("wf-restore", "send", waitingHash.dropLast(1) + "0"))
            assertEquals(0, sendCalls)
            assertTrue(thirdEngine.approve("wf-restore", "send", waitingHash))
            testScheduler.advanceUntilIdle()
            val done = thirdEngine.snapshot("wf-restore")!!
            assertEquals(WorkflowState.COMPLETED, done.state)
            assertEquals(WorkflowStepState.SUCCEEDED, done.step("send")!!.state)
            assertEquals("sent:确认发送", done.step("send")!!.output)
            assertEquals(1, sendCalls)
            assertEquals(1, readCalls)
            // Restore is idempotent-safe: it never overwrites an existing workflow id.
            assertNull(thirdEngine.restoreCheckpoint(gateJson))
            assertFalse(thirdEngine.approve("wf-restore", "send", waitingHash))
        } finally {
            midEngine.close()
            thirdEngine.close()
            restoredEngine.close()
            original.close()
        }
    }

    @Test
    fun concurrentWorkflowsKeepSnapshotsAndApprovalsIsolated() = runTest {
        val engine = engine(this)
        try {
            val sent = mutableListOf<String>()
            engine.registerExecutor("mail", "send") { context ->
                sent += "${context.workflowId}/${context.stepId}"
                WorkflowStepResult.Success("ok")
            }
            fun definition(id: String) = WorkflowDefinition(
                id = id,
                steps = listOf(
                    step("send", "mail", "send", approval = true, params = mapOf("draft" to "same draft"))
                )
            )
            val a = engine.submit(definition("wf-a"))!!
            val b = engine.submit(definition("wf-b"))!!
            assertEquals(WorkflowState.WAITING_APPROVAL, a.state)
            assertEquals(WorkflowState.WAITING_APPROVAL, b.state)
            // Same step id and payload produce the same payload hash; workflowId scopes the grant.
            val hash = a.pendingApproval!!.payloadHash
            assertEquals(hash, b.pendingApproval!!.payloadHash)
            assertEquals("wf-a", a.pendingApproval!!.workflowId)
            assertEquals("wf-b", b.pendingApproval!!.workflowId)

            assertTrue(engine.approve("wf-a", "send", hash))
            testScheduler.advanceUntilIdle()
            assertEquals(WorkflowState.COMPLETED, engine.snapshot("wf-a")!!.state)
            assertEquals(WorkflowState.WAITING_APPROVAL, engine.snapshot("wf-b")!!.state)
            assertEquals(WorkflowStepState.WAITING_APPROVAL, engine.snapshot("wf-b")!!.step("send")!!.state)
            assertEquals(0, engine.snapshot("wf-b")!!.step("send")!!.attempts)
            assertEquals(listOf("wf-a/send"), sent)

            assertFalse(engine.approve("wf-missing", "send", hash))
            assertFalse(engine.approve("wf-b", "send", "other-hash"))
            assertEquals(WorkflowState.WAITING_APPROVAL, engine.snapshot("wf-b")!!.state)
            assertFalse(engine.cancel("wf-a"))
            assertTrue(engine.pause("wf-b"))
            assertEquals(WorkflowState.PAUSED, engine.snapshot("wf-b")!!.state)
            assertTrue(engine.resume("wf-b"))
            testScheduler.advanceUntilIdle()
            assertEquals(WorkflowState.WAITING_APPROVAL, engine.snapshot("wf-b")!!.state)

            assertEquals(setOf("wf-a", "wf-b"), engine.snapshots.value.keys)
            assertEquals(WorkflowState.COMPLETED, engine.snapshots.value.getValue("wf-a").state)
            assertEquals(WorkflowState.WAITING_APPROVAL, engine.snapshots.value.getValue("wf-b").state)

            assertTrue(engine.approve("wf-b", "send", hash))
            testScheduler.advanceUntilIdle()
            assertEquals(WorkflowState.COMPLETED, engine.snapshot("wf-b")!!.state)
            assertEquals(listOf("wf-a/send", "wf-b/send"), sent)
        } finally {
            engine.close()
        }
    }

    @Test
    fun invalidDefinitionsAndDuplicateIdsAreRejected() = runTest {
        val engine = engine(this)
        try {
            val cyclic = WorkflowDefinition(
                id = "cyclic",
                steps = listOf(
                    step("a", "mail", "read", dependsOn = setOf("b")),
                    step("b", "mail", "read", dependsOn = setOf("a"))
                )
            )
            val missingDependency = WorkflowDefinition(
                id = "missing",
                steps = listOf(step("a", "mail", "read", dependsOn = setOf("nope")))
            )
            val duplicateStep = WorkflowDefinition(
                id = "duplicate",
                steps = listOf(step("a", "mail", "read"), step("a", "calendar", "read"))
            )
            val selfDependency = WorkflowDefinition(
                id = "self",
                steps = listOf(step("a", "mail", "read", dependsOn = setOf("a")))
            )
            assertNull(engine.registerWorkflow(cyclic))
            assertNull(engine.registerWorkflow(missingDependency))
            assertNull(engine.registerWorkflow(duplicateStep))
            assertNull(engine.registerWorkflow(selfDependency))
            assertTrue(engine.snapshots.value.isEmpty())

            val valid = WorkflowDefinition(
                id = "wf-once",
                steps = listOf(step("send", "mail", "send", approval = true))
            )
            assertNotNull(engine.registerWorkflow(valid))
            assertNull(engine.registerWorkflow(valid))
            assertNull(engine.submit(valid))
            assertEquals(1, engine.snapshots.value.size)
        } finally {
            engine.close()
        }
    }
}
