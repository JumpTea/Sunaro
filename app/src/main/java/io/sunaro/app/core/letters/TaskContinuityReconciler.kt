// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.sync.SyncKind
import io.sunaro.app.core.sync.SyncPayload
import io.sunaro.app.core.sync.SyncPrivacyFilter
import io.sunaro.app.core.sync.SyncRecord
import java.security.MessageDigest

internal data class ReconnectReconcileReport(
    val checkedRemoteCount: Int,
    val mergedProgressCount: Int,
    val duplicatesPreventedCount: Int,
    val importedNewCount: Int,
    val skippedCompletedOrDeletedCount: Int,
    val details: List<String> = emptyList()
) {
    val changed: Boolean
        get() = mergedProgressCount > 0 || duplicatesPreventedCount > 0 || importedNewCount > 0

    fun formatSummary(): String {
        if (checkedRemoteCount == 0) {
            return "跨设备核对完成：暂未收到其他已配对设备的任务记录，本机进度未变更。"
        }
        return buildString {
            append(
                "断线重连核对完成：核对 $checkedRemoteCount 项，" +
                    "合并进度 $mergedProgressCount 项，" +
                    "拦截重复创建 $duplicatesPreventedCount 项，" +
                    "新增接续 $importedNewCount 项，" +
                    "跳过已完成/已删除 $skippedCompletedOrDeletedCount 项。"
            )
            details.take(4).forEach { append("\n• $it") }
        }
    }
}

internal data class ReconciliationResult(
    val tasks: List<AgentTaskState>,
    val report: ReconnectReconcileReport
)

internal object TaskContinuityReconciler {
    private val stripPunct = Regex("""[\s，,。\.、:：;；!！?？\-—]+""")

    fun continuityKey(goal: String, kind: TaskKind, due: Long): String {
        val normalized = cleanLetterText(goal).trim().lowercase().replace(stripPunct, "")
        val dueBucket = if (due > 0L) (due / (24L * 3_600_000L)).toString() else "none"
        val raw = "sunaro-task-continuity-v1\n${kind.name}\n$dueBucket\n$normalized"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun toSyncPayload(task: AgentTaskState, deviceId: String): SyncPayload? {
        val title = cleanLetterText(task.goal).trim().take(120)
        if (title.isBlank()) return null
        val summary = cleanLetterText(ProjectContinuity.lastProgressSummary(task)).take(240)
        val status = "${task.phase.name}|handled=${task.handled}|steps=${task.steps}/${task.maxSteps}|" +
            "checked=${task.checked.sorted().joinToString(",")}"
        val payload = SyncPayload(
            title = title,
            summary = summary,
            status = status,
            metadata = mapOf(
                "taskId" to task.id,
                "kind" to task.kind.name,
                "due" to task.due.toString(),
                "continuityKey" to continuityKey(task.goal, task.kind, task.due),
                "version" to task.version.toString(),
                "handled" to task.handled.toString(),
                "phase" to task.phase.name,
                "steps" to task.steps.toString(),
                "checked" to task.checked.sorted().joinToString(","),
                "sourceCount" to task.evidence.size.toString(),
                "originDevice" to deviceId
            )
        )
        return payload.takeIf { SyncPrivacyFilter.inspect(it).isEmpty() }
    }

    fun reconcile(
        localTasks: List<AgentTaskState>,
        remoteRecords: List<SyncRecord>,
        localDeviceId: String,
        now: Long = System.currentTimeMillis()
    ): ReconciliationResult {
        val taskRecords = remoteRecords.filter { it.kind == SyncKind.TASK_BOARD && it.deviceId != localDeviceId }
        val working = localTasks.toMutableList()
        var checkedRemote = 0
        var mergedProgress = 0
        var duplicatesPrevented = 0
        var importedNew = 0
        var skippedCompletedOrDeleted = 0
        val details = mutableListOf<String>()

        for (record in taskRecords) {
            checkedRemote++
            if (record.deleted) {
                val matchIdx = working.indexOfFirst { it.id == record.recordId }
                if (matchIdx >= 0 && !working[matchIdx].handled) {
                    val cur = working[matchIdx]
                    working[matchIdx] = cur.copy(
                        handled = true,
                        phase = TaskPhase.DONE,
                        checklistCheckAt = 0L,
                        due = 0L,
                        scheduled = 0L,
                        version = cur.version + 1
                    )
                    mergedProgress++
                    details += "已同步远端删除：${cur.goal.take(30)}"
                } else {
                    skippedCompletedOrDeleted++
                }
                continue
            }

            val payload = record.payload ?: continue
            if (SyncPrivacyFilter.inspect(payload).isNotEmpty()) continue

            val remoteTitle = cleanLetterText(payload.title).trim().take(120)
            if (remoteTitle.isBlank()) continue
            val remoteKind = payload.metadata["kind"]
                ?.let { runCatching { TaskKind.valueOf(it) }.getOrNull() }
                ?: TaskKind.CHECKLIST
            val remoteDue = payload.metadata["due"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val remoteHandled = payload.metadata["handled"] == "true" || payload.status.contains("handled=true")
            val remotePhase = payload.metadata["phase"]
                ?.let { runCatching { TaskPhase.valueOf(it) }.getOrNull() }
                ?: if (remoteHandled) TaskPhase.DONE else TaskPhase.QUEUED
            val remoteChecked = payload.metadata["checked"].orEmpty()
                .split(',')
                .mapNotNull { it.trim().toIntOrNull() }
                .filter { it >= 0 }
                .toSet()
            val remoteSteps = payload.metadata["steps"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val remoteKey = payload.metadata["continuityKey"]?.takeIf { it.isNotBlank() }
                ?: continuityKey(remoteTitle, remoteKind, remoteDue)

            val exactIdx = working.indexOfFirst {
                it.id == record.recordId || it.id == payload.metadata["taskId"]
            }
            if (exactIdx >= 0) {
                val cur = working[exactIdx]
                val merged = mergeProgress(cur, remoteHandled, remotePhase, remoteChecked, remoteSteps)
                if (merged != cur) {
                    working[exactIdx] = merged
                    mergedProgress++
                    details += "已合并进度：${cur.goal.take(30)}"
                }
                continue
            }

            val dupIdx = working.indexOfFirst { continuityKey(it.goal, it.kind, it.due) == remoteKey }
            if (dupIdx >= 0) {
                val cur = working[dupIdx]
                val merged = mergeProgress(cur, remoteHandled, remotePhase, remoteChecked, remoteSteps)
                working[dupIdx] = merged
                duplicatesPrevented++
                details += "已拦截重复创建并合并进度：${cur.goal.take(30)}"
                continue
            }

            if (remoteHandled || remotePhase == TaskPhase.DONE) {
                skippedCompletedOrDeleted++
                details += "已跳过远端完成项：${remoteTitle.take(30)}"
                continue
            }

            if (working.size >= 24) continue
            val imported = AgentTaskState(
                goal = remoteTitle,
                kind = remoteKind,
                scheduled = if (remoteDue > 0L) remoteDue else now,
                id = record.recordId,
                due = if (remoteDue > 0L) remoteDue else now,
                phase = if (remoteKind == TaskKind.CHECKLIST) TaskPhase.DONE else TaskPhase.QUEUED,
                output = if (remoteKind == TaskKind.CHECKLIST) "- [ ] $remoteTitle" else payload.summary.take(240),
                offline = true,
                checked = remoteChecked
            )
            working.add(0, imported)
            importedNew++
            details += "已接续远端待办：${remoteTitle.take(30)}"
        }

        return ReconciliationResult(
            tasks = working,
            report = ReconnectReconcileReport(
                checkedRemoteCount = checkedRemote,
                mergedProgressCount = mergedProgress,
                duplicatesPreventedCount = duplicatesPrevented,
                importedNewCount = importedNew,
                skippedCompletedOrDeletedCount = skippedCompletedOrDeleted,
                details = details
            )
        )
    }

    private fun mergeProgress(
        cur: AgentTaskState,
        remoteHandled: Boolean,
        remotePhase: TaskPhase,
        remoteChecked: Set<Int>,
        remoteSteps: Int
    ): AgentTaskState {
        val nextChecked = cur.checked + remoteChecked
        val nextHandled = cur.handled || remoteHandled
        val nextPhase = if (nextHandled || remotePhase == TaskPhase.DONE) TaskPhase.DONE else cur.phase
        val nextSteps = maxOf(cur.steps, remoteSteps).coerceAtMost(cur.maxSteps)
        val nextChecklistCheckAt = if (nextHandled) 0L else cur.checklistCheckAt
        return if (nextChecked == cur.checked && nextHandled == cur.handled &&
            nextPhase == cur.phase && nextSteps == cur.steps && nextChecklistCheckAt == cur.checklistCheckAt
        ) {
            cur
        } else {
            cur.copy(
                checked = nextChecked,
                handled = nextHandled,
                phase = nextPhase,
                steps = nextSteps,
                checklistCheckAt = nextChecklistCheckAt,
                version = cur.version + 1
            )
        }
    }
}
