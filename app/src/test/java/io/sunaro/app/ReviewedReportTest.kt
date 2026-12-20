// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import org.junit.Assert.*
import org.junit.Test

class ReviewedReportTest {
    private val source = AgentTaskState("仅本机的目标", TaskKind.DRAFT, 1,
        output = "第一段。\n要点[S1] [S2]。https://example.invalid/x\n最后一句。",
        evidence = listOf(Evidence("材料名称", "原始材料", "https://zh.wikipedia.org/?curid=9")),
        destination = "service-id"
    ).transition(2, TaskPhase.REVIEW, TaskEvent.READY)
        .transition(3, TaskPhase.DONE, TaskEvent.COMPLETED)

    @Test fun matchesOnlyAvailableReviewedTextAndNeverTheReceivingProject() {
        val copy = Evidence("副本", "第一段。")
        val tasks = listOf(source, source.copy(id = "draft", phase = TaskPhase.REVIEW))
        assertEquals(listOf(source.goal), ReviewedReport.matchingProjects(tasks, "new", copy, "旧"))
        assertTrue(ReviewedReport.matchingProjects(tasks, source.id, copy, "旧").isEmpty())
        assertTrue(ReviewedReport.matchingProjects(tasks, "new", copy.copy(excerpt = "改写"), "旧").isEmpty())
    }

    @Test fun onlyExplicitlyCompletedReviewedModelReportsCanBeSelected() {
        assertTrue(source.hasReviewedReport(null))
        assertTrue(source.transition(4, TaskPhase.DONE, TaskEvent.NOTE_CREATED).hasReviewedReport("other"))
        assertFalse(source.hasReviewedReport(source.id))
        for (task in listOf(source.copy(phase = TaskPhase.REVIEW), source.copy(offline = true),
            source.copy(kind = TaskKind.CHECKLIST), source.copy(kind = TaskKind.REMINDER),
            source.copy(output = " "), source.copy(timeline = emptyList()),
            source.copy(timeline = listOf(TaskLog(1, TaskEvent.FAILED), TaskLog(2, TaskEvent.COMPLETED))),
            source.copy(timeline = listOf(TaskLog(1, TaskEvent.READY), TaskLog(2, TaskEvent.EDITED),
                TaskLog(3, TaskEvent.COMPLETED))))) {
            assertNull(ReviewedReport.preview(task, null, "旧项目引用"))
        }
    }

    @Test fun copyingOnlyTheSelectedTextCannotInheritOldReferencesOrProjectMetadata() {
        val report = requireNotNull(ReviewedReport.preview(source, null, "旧项目引用"))
        assertFalse("https" in report.text)
        val item = requireNotNull(report.excerpt(report.text.indexOf("要点"),
            report.text.lastIndexOf('\n'), "已审核成果节选"))
        assertEquals("要点〔旧项目引用 1〕 〔旧项目引用 2〕。", item.excerpt)
        assertEquals("", item.url)
        assertTrue(Research.references(item.excerpt, source.evidence).isEmpty())
        val prompt = Research.prompt(listOf(item))
        for (old in listOf(source.goal, source.id, source.destination, "第一段", "最后一句", "材料名称", "原始材料", "https"))
            assertFalse(old in prompt)
    }

    @Test fun staleMissingAndOversizedSelectionsAreRejected() {
        val task = source.copy(output = "🌿" + "文".repeat(4000))
        val report = requireNotNull(ReviewedReport.preview(task, null, "旧项目引用"))
        assertTrue(report.current(listOf(task), null))
        assertFalse(report.current(listOf(task), task.id))
        assertFalse(report.current(listOf(task.copy(version = task.version + 1)), null))
        assertFalse(report.current(emptyList(), null))
        assertNull(report.excerpt(0, 0, "片段"))
        assertNull(report.excerpt(1, 10, "片段"))
        assertNull(report.excerpt(0, 4001, "片段"))
        assertEquals(4000, report.excerpt(2, 4002, "片段")?.excerpt?.length)
    }
}
