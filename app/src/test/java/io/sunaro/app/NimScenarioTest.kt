// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.hub.BusySlot
import io.sunaro.app.core.hub.DraftParser
import io.sunaro.app.core.letters.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneOffset

/** Synthetic boundaries deliberately stop at system handoff. */
class NimScenarioTest {
    private val sites = PageResearch.seeds("https://one.example.org/guide\nhttps://two.example.org/guide")!!
    private val now = 1_800_000_000_000L

    @Test fun compareTwoSitesAndReadBackTheXlsx() = runTest {
        val found = PageResearch.investigate(sites, "续航", 2, { true }) {
            ArticlePreview(it, if (it == sites.first()) "产品甲续航12小时" else "产品乙续航15小时", false)
        }
        val text = found.sources.mapIndexed { index, item ->
            item.excerpt + "\t[S${index + 1}]"
        }.joinToString("\n")
        val task = AgentTaskState("对比", TaskKind.DRAFT, now, phase = TaskPhase.DONE, reviewed = true,
            output = text, evidence = found.sources, versions = listOf(text), versionSourceCounts = listOf(2))
        val preview = requireNotNull(ReportExport.preview(task))
        val approved = requireNotNull(preview.edited(task, text, ReportFormat.EXCEL, setOf(1, 2)))
        val data = java.io.ByteArrayOutputStream()
        val status = approved.saveAndVerify({ listOf(task) }, { data }) { data.toByteArray().inputStream() }
        assertEquals(ReportExport.SaveResult.VERIFIED, status)
        val saved = OfficeText.extract(data.toByteArray().inputStream(), OfficeText.SHEET)
        for (item in found.sources) assertTrue(item.excerpt in saved && item.url in saved)
        assertTrue("[S1]" in saved && "[S2]" in saved)
    }

    @Test fun mailMeetingConflictAndInterruptedCalendarHandoff() {
        val item = InfoItem("test", InfoSourceKind.NOTIFICATION, "com.google.android.gm",
            "Demo", "周会", "明天 10:30 开会", now)
        val draft = DraftParser.parse(item, now, ZoneOffset.UTC)!!
        assertEquals(true, ToolPlan.conflict(draft.start, listOf(BusySlot(draft.start, draft.start + 1000))))
        val queue = ToolWorkflow().enqueue(listOf(ToolPlan.calendar(draft)))!!
        val pending = queue.transition(WorkflowAction.RESERVE, now)!!
        assertNotNull(pending.calendarArguments())
        assertNull(pending.transition(WorkflowAction.RESERVE, now))
        assertTrue(pending.transition(WorkflowAction.CANCEL, now)!!.steps.isEmpty())
    }

    @Test fun targetCrossingSurvivesAmbiguousPriceAndDuplicateReads() {
        val page = sites.first()
        var monitor = PageMonitor(page.url.toString(), "", "", 0, summary = MonitorSummary(target = 9900))
        val reports = mutableListOf<Long>()
        for ((i, value) in listOf("￥120", "￥99", "￥99", "￥80 ￥70", "￥90", "￥110", "￥89").withIndex()) {
            val time = now + i * PageMonitor.HOUR
            monitor = monitor.compare(ArticlePreview(page, value, false), time)
            if (monitor.summary.reported == time) reports += time
        }
        assertEquals(listOf(now + PageMonitor.HOUR, now + 6 * PageMonitor.HOUR), reports)
    }

    @Test fun extractedPageComparedToWebAndSavedToWord() = runTest {
        val page = VisualMaterial.readingText("第2页 试验电池续航达到12⼩时")
        val web = PageResearch.investigate(sites.first(), "续航") {
            ArticlePreview(it, "试验电池续航达到15小时。", false)
        }
        val report = "试验电池续航达到12小时[S1]"
        val materials = listOf(Evidence("PDF", page)) + web.sources
        assertEquals(CitationReview.NUMBER, ResearchAudit.compare(report, materials).single().matches.last().review)
        val text = "$report\n需核实 [S2]"
        val task = AgentTaskState("核对", TaskKind.DRAFT, now, phase = TaskPhase.DONE, reviewed = true,
            output = text, evidence = materials, versions = listOf(text), versionSourceCounts = listOf(2))
        val approved = requireNotNull(ReportExport.preview(task)?.edited(task, text, ReportFormat.WORD, setOf(2)))
        val data = java.io.ByteArrayOutputStream()
        assertTrue(approved.write({ listOf(task) }) { data })
        val read = OfficeText.extract(data.toByteArray().inputStream(), OfficeText.WORD)
        assertTrue(report in read && web.sources.single().url in read)
    }
}
