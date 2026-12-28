// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import org.junit.Assert.*
import org.junit.Test

class ProjectStageDiffTest {

    @Test fun computesStageProgressSnapshotAndResumeEligibility() {
        val task = AgentTaskState(
            goal = "Q1 产品发布调研",
            kind = TaskKind.DRAFT,
            scheduled = 100L,
            phase = TaskPhase.INTERRUPTED,
            steps = 1,
            maxSteps = 4,
            reservedSteps = 1,
            plan = ProjectPlan(
                produced = listOf("收集竞品参数"),
                remaining = listOf("对比价格", "输出建议")
            )
        )
        val snap = ProjectStageDiff.snapshot(task)
        assertEquals(3, snap.totalStages)
        assertEquals(listOf("收集竞品参数"), snap.completedStages)
        assertEquals(listOf("对比价格", "输出建议"), snap.remainingStages)
        assertEquals("对比价格", snap.nextStage)
        assertTrue(snap.canResume)
        assertTrue(snap.formatSummary().contains("阶段进度 1/3"))
        assertTrue(snap.formatSummary().contains("可断点续跑"))
    }

    @Test fun diffsSourceRevisionsAndDeliverableVersions() {
        val oldSource = Evidence("发布公告", "版本 1.0 支持基础功能\n旧时间：12月10日", url = "https://example.com/release")
        val newSource = Evidence("发布公告", "版本 1.0 支持基础功能\n新时间：12月20日\n新增导出功能", url = "https://example.com/release")
        val task = AgentTaskState(
            goal = "跟踪发布公告",
            kind = TaskKind.DRAFT,
            scheduled = 100L,
            phase = TaskPhase.REVIEW,
            evidence = listOf(oldSource),
            versions = listOf("第一版\n旧结论", "第二版\n新结论\n补充细节"),
            watch = SourceWatch(
                citation = 1,
                days = 7,
                remaining = 5,
                due = 200L,
                expires = 10_000L,
                changed = newSource,
                seen = false,
                previous = mapOf(1 to oldSource)
            )
        )
        val sourceDiff = checkNotNull(ProjectStageDiff.sourceRevisionDiff(task))
        assertEquals("发布公告", sourceDiff.first)
        assertEquals(listOf("新时间：12月20日", "新增导出功能"), sourceDiff.second.addedLines)
        assertEquals(listOf("旧时间：12月10日"), sourceDiff.second.removedLines)

        val deliverableDiff = checkNotNull(ProjectStageDiff.stageDeliverableDiff(task))
        assertTrue(deliverableDiff.hasChanges)
        assertTrue(deliverableDiff.formatCompact().contains("+新增"))

        val digest = ProjectContinuity.formatChangeDigest(Mailbox(tasks = listOf(task)))
        assertTrue(digest.contains("差异："))
    }
}
