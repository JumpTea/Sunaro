// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.AgentTaskState
import io.sunaro.app.core.letters.ContinuityCommand
import io.sunaro.app.core.letters.Evidence
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.PageMonitor
import io.sunaro.app.core.letters.ProjectContinuity
import io.sunaro.app.core.letters.ProjectPlan
import io.sunaro.app.core.letters.SourceWatch
import io.sunaro.app.core.letters.TaskContinuityReconciler
import io.sunaro.app.core.letters.TaskKind
import io.sunaro.app.core.letters.TaskPhase
import io.sunaro.app.core.sync.DeviceSyncEngine
import io.sunaro.app.core.sync.SyncCipher
import io.sunaro.app.core.sync.SyncEnvelope
import io.sunaro.app.core.sync.SyncKind
import io.sunaro.app.core.sync.SyncPayload
import io.sunaro.app.core.sync.SyncPullRequest
import io.sunaro.app.core.sync.SyncPullResponse
import io.sunaro.app.core.sync.SyncPushRequest
import io.sunaro.app.core.sync.SyncPushResponse
import io.sunaro.app.core.sync.SyncTransport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectContinuitySyncTest {

    private class InMemoryTransport : SyncTransport {
        private val envelopes = mutableListOf<SyncEnvelope>()

        override suspend fun push(request: SyncPushRequest): SyncPushResponse = synchronized(envelopes) {
            val accepted = mutableListOf<String>()
            for (env in request.envelopes) {
                if (envelopes.none { it.envelopeId == env.envelopeId }) {
                    envelopes += env
                }
                accepted += env.envelopeId
            }
            SyncPushResponse(acceptedEnvelopeIds = accepted)
        }

        override suspend fun pull(request: SyncPullRequest): SyncPullResponse = synchronized(envelopes) {
            val start = request.cursor?.toIntOrNull() ?: 0
            val slice = envelopes.drop(start).take(request.limit)
            val next = start + slice.size
            SyncPullResponse(
                envelopes = slice,
                nextCursor = next.toString(),
                hasMore = next < envelopes.size
            )
        }
    }

    @Test
    fun projectDigestSurfacesOnlyMeaningfulChangesAndPreservesSourceAndProgress() {
        val now = 1_800_000_000_000L
        val changedSource = Evidence("光伏寿命新研究", "https://example.org/pv-v2", "新版本数据")
        val changedProject = AgentTaskState(
            goal = "光伏材料对比",
            kind = TaskKind.DRAFT,
            scheduled = now,
            id = "proj-changed",
            phase = TaskPhase.DONE,
            steps = 2,
            maxSteps = 3,
            destination = "svc",
            approvedAt = now,
            plan = ProjectPlan(produced = listOf("初稿完成"), remaining = listOf("核对结论")),
            evidence = listOf(Evidence("光伏基线报告", "https://example.org/pv-v1", "基线")),
            reviewed = true,
            watch = SourceWatch(
                citation = 1,
                days = 7,
                remaining = 2,
                due = now + 86_400_000L,
                expires = now + 7 * 86_400_000L,
                changed = changedSource,
                seen = false
            )
        )
        val quietProject = AgentTaskState(
            goal = "静默归档调研",
            kind = TaskKind.DRAFT,
            scheduled = now,
            id = "proj-quiet",
            phase = TaskPhase.REVIEW,
            steps = 1,
            maxSteps = 2,
            destination = "svc",
            approvedAt = now,
            reviewed = true
        )
        val changedMonitor = PageMonitor("https://example.org/price", "价格跟踪", "b", now, change = "降价 10%")
        val quietMonitor = PageMonitor("https://example.org/docs", "文档跟踪", "b", now, change = "")

        val box = Mailbox(tasks = listOf(changedProject, quietProject))
            .withMonitors(listOf(changedMonitor, quietMonitor))

        val digest = ProjectContinuity.evaluate(box)
        assertTrue(digest.hasMeaningfulChange)
        assertEquals(2, digest.meaningfulChanges.size)
        assertEquals(1, digest.unchangedProjectCount)
        assertEquals(1, digest.unchangedMonitorCount)

        val text = ProjectContinuity.formatChangeDigest(box)
        assertTrue(text.contains("光伏材料对比"))
        assertTrue(text.contains("引用来源有新版本更新"))
        assertTrue(text.contains("光伏寿命新研究"))
        assertTrue(text.contains("初稿完成"))
        assertTrue(text.contains("价格跟踪"))
        assertTrue(text.contains("其余 1 个项目、1 个跟踪暂无实质变化"))
        assertFalse(text.contains("静默归档调研"))
        assertFalse(text.contains("文档跟踪"))

        // When nothing changed, report stays quiet.
        val quietBox = Mailbox(tasks = listOf(quietProject)).withMonitors(listOf(quietMonitor))
        assertFalse(ProjectContinuity.evaluate(quietBox).hasMeaningfulChange)
        assertTrue(ProjectContinuity.formatChangeDigest(quietBox).contains("暂无实质变化"))
    }

    @Test
    fun pairedDevicesReconcileEncryptedTasksWithoutDuplicatesAndAreIdempotent() = runBlocking {
        val now = 1_800_000_000_000L
        val key = SyncCipher.generateKey()
        val transport = InMemoryTransport()
        val phone = DeviceSyncEngine("phone-1", key, transport)
        val tablet = DeviceSyncEngine("tablet-2", key, transport)

        val localChecklist = AgentTaskState(
            goal = "准备周会纪要",
            kind = TaskKind.CHECKLIST,
            scheduled = now,
            id = "local-1",
            due = now,
            phase = TaskPhase.DONE,
            output = "- [ ] 议题一\n- [ ] 议题二",
            checked = setOf(0)
        )
        val localDeletedTarget = AgentTaskState(
            goal = "已删除的临时提醒",
            kind = TaskKind.CHECKLIST,
            scheduled = now,
            id = "delete-me",
            due = now,
            phase = TaskPhase.DONE,
            output = "- [ ] 临时事项"
        )

        // Tablet created same task offline with a different ID and checked item 1.
        val remoteDup = AgentTaskState(
            goal = "准备周会纪要。",
            kind = TaskKind.CHECKLIST,
            scheduled = now,
            id = "remote-dup-1",
            due = now,
            phase = TaskPhase.DONE,
            output = "- [ ] 议题一\n- [ ] 议题二",
            checked = setOf(1)
        )
        val remoteDone = AgentTaskState(
            goal = "旧会议提醒",
            kind = TaskKind.REMINDER,
            scheduled = now,
            id = "remote-done-1",
            due = now,
            phase = TaskPhase.DONE,
            handled = true
        )
        val remoteNew = AgentTaskState(
            goal = "跟进供应商报价",
            kind = TaskKind.CHECKLIST,
            scheduled = now,
            id = "remote-new-1",
            due = now,
            phase = TaskPhase.QUEUED,
            output = "- [ ] 跟进供应商报价"
        )

        val pDup = requireNotNull(TaskContinuityReconciler.toSyncPayload(remoteDup, "tablet-2"))
        val pDone = requireNotNull(TaskContinuityReconciler.toSyncPayload(remoteDone, "tablet-2"))
        val pNew = requireNotNull(TaskContinuityReconciler.toSyncPayload(remoteNew, "tablet-2"))

        tablet.upsert(SyncKind.TASK_BOARD, remoteDup.id, pDup, now + 1)
        tablet.upsert(SyncKind.TASK_BOARD, remoteDone.id, pDone, now + 2)
        tablet.upsert(SyncKind.TASK_BOARD, remoteNew.id, pNew, now + 3)
        tablet.upsert(SyncKind.TASK_BOARD, "delete-me", SyncPayload(title = "已删除的临时提醒"), now + 4)
        tablet.delete("delete-me", SyncKind.TASK_BOARD, now + 5)

        tablet.sync()
        phone.sync()

        val first = TaskContinuityReconciler.reconcile(
            localTasks = listOf(localChecklist, localDeletedTarget),
            remoteRecords = phone.records(),
            localDeviceId = "phone-1",
            now = now + 10
        )
        assertEquals(1, first.report.duplicatesPreventedCount)
        assertEquals(1, first.report.importedNewCount)
        assertEquals(1, first.report.mergedProgressCount) // delete-me marked handled
        assertEquals(1, first.report.skippedCompletedOrDeletedCount) // remoteDone skipped

        // No duplicate task created for "准备周会纪要" and checked sets merged!
        val mergedChecklists = first.tasks.filter { it.goal.startsWith("准备周会纪要") }
        assertEquals(1, mergedChecklists.size)
        assertEquals(setOf(0, 1), mergedChecklists.single().checked)

        // New remote task imported cleanly as offline stub.
        assertNotNull(first.tasks.firstOrNull { it.id == "remote-new-1" && it.offline })
        // Deleted target marked handled.
        assertTrue(first.tasks.single { it.id == "delete-me" }.handled)
        // Completed remote task never resurrected locally.
        assertNull(first.tasks.firstOrNull { it.id == "remote-done-1" })

        // Second reconciliation pass is idempotent (no new tasks added).
        val second = TaskContinuityReconciler.reconcile(
            localTasks = first.tasks,
            remoteRecords = phone.records(),
            localDeviceId = "phone-1",
            now = now + 20
        )
        assertEquals(first.tasks.size, second.tasks.size)
        assertEquals(0, second.report.importedNewCount)
        assertEquals(0, second.report.mergedProgressCount)
    }

    @Test
    fun syncPayloadRejectsSecretsAndParserHandlesContinuityCommands() {
        val secretTask = AgentTaskState(
            goal = "密码是 mySecret12345",
            kind = TaskKind.CHECKLIST,
            scheduled = 1_800_000_000_000L
        )
        assertNull(TaskContinuityReconciler.toSyncPayload(secretTask, "phone-1"))

        assertEquals(ContinuityCommand.ProjectUpdates, ProjectContinuity.parse("项目有什么变化？"))
        assertEquals(ContinuityCommand.ProjectUpdates, ProjectContinuity.parse("请查看长期项目进展。"))
        assertEquals(ContinuityCommand.ReconcileSync, ProjectContinuity.parse("核对跨设备进度"))
        assertEquals(ContinuityCommand.ReconcileSync, ProjectContinuity.parse("帮我跨设备接续！"))

        assertNull(ProjectContinuity.parse("不要看项目进展"))
        assertNull(ProjectContinuity.parse("帮我查今天邮件"))
        assertNull(ProjectContinuity.parse("   "))
    }
}
