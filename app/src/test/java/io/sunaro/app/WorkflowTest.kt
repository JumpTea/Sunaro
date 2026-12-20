// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import io.sunaro.app.core.digest.*
import io.sunaro.app.core.hub.BusySlot
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class WorkflowTest {
    private val plan = ToolPlan.parse("先日历：讨论方案\n再短信 12345 同上")
    private var box = Mailbox()
    private var writable = true
    private var clock = 100L
    private val tools = NimTools(Mutex(), { box }, { if (writable) box = it; writable },
        object : MailDelivery {
            override fun schedule(time: Long) {}
            override fun dismiss() {}
            override fun notifyUser() {}
        }, { false }, { clock })

    private val invitation = InfoItem("notice", InfoSourceKind.NOTIFICATION, "com.google.android.gm",
        "Demo", "周会", "明天 10:30 开会", 1_800_000_000_000L, threadKey = "thread")
    private val access = InboxAccess(notifications = true)

    @Test fun mixedPdfReportsGapsOutsideTheDraftAndKeepsOriginalPageNumbers() {
        val pages = listOf(emptyList(), listOf("报告"), listOf("  "), listOf("末页"))
        val doc = VisualMaterial.readPages(pages.size, "目标", pages::get)
        assertEquals(listOf(1, 3), doc.missingTextPages)
        assertEquals("目标\n[PDF 2]\n报告\n[PDF 4]\n末页\n", doc.confirm("目标", 0, 0, 0))
    }

    @Test fun imageOnlyPdfStillOpensPreviewAndOversizeStopsBeforeLoadingPages() {
        assertThrows(VisualMaterial.NeedsPagePreview::class.java) {
            VisualMaterial.readPages(3, "") { listOf(" ") }
        }
        assertThrows(ProjectDocument.Oversize::class.java) {
            VisualMaterial.readPages(101, "") { error("must not load") }
        }
    }

    @Test fun mailVersionRequiresSameAccessibleUnchangedNotice() {
        val now = invitation.timestamp
        val step = MeetingSource.drafts(listOf(invitation), access, now).single()
        fun current(item: InfoItem) = MeetingSource.current(step, listOf(item), access, now)
        assertTrue(current(invitation))
        assertFalse(current(invitation.copy(id = "other")))
        assertFalse(current(invitation.copy(sourcePkg = "com.microsoft.office.outlook")))
        assertFalse(current(invitation.copy(body = "明天 10:30 开会，请准备")))
        assertFalse(current(invitation.copy(handled = true)))
        assertFalse(MeetingSource.current(step, listOf(invitation), InboxAccess(), now))
        assertFalse(MeetingSource.current(step, listOf(invitation), access, step.start!!))
        assertFalse(MeetingSource.current(step, listOf(invitation,
            invitation.copy(id = "new", body = "取消", timestamp = now + 1)), access, now))
        assertFalse(MeetingSource.current(step.copy(start = step.start + 1), listOf(invitation), access, now))
    }

    @Test fun calendarRecoveryRequiresCurrentMailReservationAndExplicitDecision() = runTest {
        clock = invitation.timestamp
        var allowed = access
        val step = MeetingSource.drafts(listOf(invitation), access, clock).single()
        val additions = listOf(step, plan.last())
        val current = { it: AppStep -> MeetingSource.current(it, listOf(invitation), allowed, clock) }
        assertNull(tools.update(box.workflow, additions = additions))
        val queue = tools.update(box.workflow, additions = additions, currentMail = current)!!
        assertTrue(tools.edit(queue, 0, "新标题", emptySet()))
        val edited = box.workflow
        allowed = InboxAccess()
        assertNull(tools.update(edited, WorkflowAction.RESERVE, currentMail = current))
        allowed = access
        val pending = tools.update(edited, WorkflowAction.RESERVE, currentMail = current)!!
        val saved = Json.encodeToString(Mailbox.serializer(), box)
        assertFalse(saved.contains(invitation.body))
        box = Json.decodeFromString(Mailbox.serializer(), saved)
        assertNull(tools.update(box.workflow, WorkflowAction.RESERVE, currentMail = current))
        val single = CalendarReview(pending.reservation, CalendarMatch.ONE, false)
        for (match in CalendarMatch.entries + null) {
            val review = single.copy(match = match)
            if (match != CalendarMatch.ONE)
                assertNull(tools.update(pending, WorkflowAction.VERIFY, review = review, currentMail = current))
            assertNull(tools.update(pending, WorkflowAction.NOT_DONE, review = review))
        }
        allowed = InboxAccess()
        assertNull(tools.update(pending, WorkflowAction.VERIFY, review = single, currentMail = current))
        assertEquals(pending, box.workflow)
        allowed = access
        val ready = tools.update(pending, WorkflowAction.NOT_DONE, review = single.copy(manual = true))!!
        val retry = tools.update(ready, WorkflowAction.RESERVE, currentMail = current)!!
        assertNull(tools.update(retry, WorkflowAction.VERIFY, review = single, currentMail = current))
        val latest = single.copy(reservation = retry.reservation)
        writable = false
        assertNull(tools.update(retry, WorkflowAction.VERIFY, review = latest, currentMail = current))
        assertEquals(retry, box.workflow)
        writable = true
        val next = tools.update(retry, WorkflowAction.VERIFY, review = latest, currentMail = current)!!
        assertEquals(listOf(plan.last().copy(requires = emptySet())), next.steps)
        assertNull(tools.update(retry, WorkflowAction.VERIFY, review = latest, currentMail = current))
    }

    @Test fun olderTimedDraftCannotLaunchWithoutSource() = runTest {
        val draft = AppStep(NimTool.CALENDAR, "", "旧草稿", 5000)
        val queue = ToolWorkflow().enqueue(listOf(draft))!!
        box = box.copy(workflow = queue)
        assertNull(tools.update(queue, WorkflowAction.RESERVE))
        assertTrue(tools.update(queue, WorkflowAction.REMOVE)!!.steps.isEmpty())
    }

    @Test fun scanNeedsPreviewButExtractedPagesKeepTheirOriginalNumbers() {
        for (blank in listOf("", " \n\t", "　")) {
            assertThrows(VisualMaterial.NeedsPagePreview::class.java) { VisualMaterial.extractedText(blank) }
        }
        val original = "[PDF 2]\n样本 12.5\n[PDF 4]\n末页"
        assertEquals(original, VisualMaterial.extractedText(original))
    }

    @Test fun pdfReadingKeepsUnitsAndNormalizesOnlyRadicals() {
        assertEquals("示例 ① ㎏ ¼", VisualMaterial.readingText("⽰例 ① ㎏ ¼"))
    }

    @Test fun orderedPlanningRejectsPartialOrRepeatedActions() {
        assertEquals(2, plan.size)
        assertEquals("讨论方案", plan.last().text)
        assertTrue(ToolPlan.parse("日历：同上").isEmpty())
        assertTrue(ToolPlan.parse("短信 12345 ok\n无操作").isEmpty())
        assertTrue(ToolPlan.parse("拨号 *123#").isEmpty())
        assertNull(ToolWorkflow().enqueue(plan + plan))
        assertEquals(listOf("整理", "校对"), ToolPlan.checklist("□ 整理\n- [ ] 校对\n- [x] 已完成"))
    }

    @Test fun interruptionNeverResendsAndStaleResultsCannotResolveNewStep() = runTest {
        val queued = tools.update(box.workflow, additions = plan)!!
        assertNull(queued.move(1, 0))
        val waiting = tools.update(queued, WorkflowAction.RESERVE)!!
        assertNull(waiting.move(1, 0))
        box = Json.decodeFromString(Mailbox.serializer(), Json.encodeToString(Mailbox.serializer(), box))
        assertEquals(waiting, box.workflow)
        assertNull(tools.update(waiting, WorkflowAction.RESERVE))
        assertNull(tools.update(queued, WorkflowAction.REMOVE))
        val cleared = tools.update(waiting, WorkflowAction.NOT_DONE)!!
        val retry = tools.update(cleared, WorkflowAction.RESERVE)!!
        assertNotEquals(waiting.reservation, retry.reservation)
        assertNull(tools.update(waiting, WorkflowAction.VERIFY))
        val next = tools.update(retry, WorkflowAction.VERIFY)!!
        assertEquals(listOf(plan.last().copy(requires = emptySet())), next.steps)
        assertFalse(next.pending)
        assertTrue(tools.update(next, WorkflowAction.CANCEL)!!.steps.isEmpty())
        assertFalse(box.workflow.history.toString().contains("12345"))
    }

    @Test fun graphTracksIndependentMovesAndMultiplePrerequisites() {
        val parsed = ToolPlan.parse("日历：甲\n短信 12345 乙\n等1、2完成后，Slack 丙\n拨号 12345")
        val flow = ToolWorkflow().enqueue(parsed)!!
        assertEquals(setOf(1, 2), flow.steps[2].requires)
        assertNull(flow.move(2, 0))
        assertNull(flow.edit(0, "甲", setOf(1)))
        val promoted = flow.move(3, 0)!!
        assertEquals(setOf(2, 3), promoted.steps.last().requires)
        val waiting = promoted.transition(WorkflowAction.RESERVE, 10)!!
        assertNull(waiting.edit(1, "改", emptySet()))
        assertEquals(parsed.dropLast(1), waiting.transition(WorkflowAction.VERIFY, 11)!!.steps)
        assertTrue(ToolPlan.parse("等1完成后，日历：甲").isEmpty())
        assertNull(flow.copy(steps = parsed.reversed()).transition(WorkflowAction.RESERVE, 10))
    }

    @Test fun editsRequireLiveRevisionAndWritableStorage() = runTest {
        val saved = tools.update(box.workflow, additions = plan)!!
        writable = false
        assertFalse(tools.edit(saved, 1, "新结果", emptySet()))
        writable = true
        assertTrue(tools.edit(saved, 1, "新结果", emptySet()))
        assertFalse(tools.edit(saved, 1, "旧结果", emptySet()))
        assertEquals("新结果", box.workflow.move(1, 0)!!.steps.first().text)
    }

    @Test fun calendarLookupOnlyForReservedTimedDraft() {
        val step = AppStep(NimTool.CALENDAR, "", "标题\n详情", 5000)
        val flow = ToolWorkflow().enqueue(listOf(step))!!
        assertNull(flow.calendarArguments())
        val waiting = flow.transition(WorkflowAction.RESERVE, 20)!!
        assertEquals(listOf("标题", "5000", "3605000"), waiting.calendarArguments()!!.toList())
        assertNull(waiting.transition(WorkflowAction.NOT_DONE, 25)!!.calendarArguments())
        assertNull(waiting.copy(steps = plan).calendarArguments())
    }

    @Test fun failedWritesAndExpiredGrantsBlockWork() = runTest {
        val queued = tools.update(box.workflow, additions = plan)!!
        writable = false
        assertNull(tools.update(queued, WorkflowAction.RESERVE))
        assertFalse(box.workflow.pending)
        writable = true
        box = box.copy(paused = true)
        assertNull(tools.update(queued, WorkflowAction.RESERVE))
        box = box.copy(paused = false)
        assertTrue(tools.grant(NimTool.MEMORY, true, 1))
        assertTrue(box.permits(NimTool.MEMORY, clock))
        box = box.copy(sourceHints = mapOf("sample" to clock))
        clock += 24 * PageMonitor.HOUR
        assertFalse(box.permits(NimTool.MEMORY, clock))
        assertTrue(tools.grant(NimTool.MEMORY, true))
        assertTrue(box.sourceHints.isEmpty())
        assertNull(tools.update(queued, WorkflowAction.RESERVE))
    }

    @Test fun templateRequiresRepeatedVerificationAndExplicitDecision() {
        var flow = ToolWorkflow().transition(WorkflowAction.LEARN, 1)!!
        repeat(3) {
            if (it == 2) assertTrue(flow.suggestion.isEmpty())
            flow = flow.enqueue(plan)!!
            repeat(2) {
                flow = flow.transition(WorkflowAction.RESERVE, 1)!!.transition(WorkflowAction.VERIFY, 2)!!
            }
        }
        assertTrue(flow.template.isEmpty())
        assertEquals(plan.map { it.tool }, flow.suggestion)
        val accepted = flow.transition(WorkflowAction.ACCEPT, 3)!!
        assertTrue(accepted.steps.isEmpty())
        assertEquals(flow.suggestion, accepted.template)
        assertTrue(accepted.transition(WorkflowAction.ROLLBACK, 4)!!.template.isEmpty())
        assertTrue(accepted.transition(WorkflowAction.FORGET, 5)!!.history.isEmpty())
    }

    @Test fun calendarUsesWholeHourAndUnknownIsNotFree() {
        assertNull(ToolPlan.conflict(100, null))
        assertEquals(false, ToolPlan.conflict(100, listOf(BusySlot(1, 100))))
        assertEquals(true, ToolPlan.conflict(100, listOf(BusySlot(200, 300))))
        assertNull(ToolWorkflow(steps = listOf(AppStep(NimTool.CALENDAR, "", "讨论", 80)))
            .transition(WorkflowAction.RESERVE, 100))
    }

    @Test fun preferenceNeedsIndependentMatchAndManualAdoption() {
        val kind = ChoiceKind.DEPTH
        assertNull(ToolWorkflow().preference(kind, DefaultAction.OBSERVE, 4))
        var flow = ToolWorkflow(learning = true)
        assertNull(flow.preference(kind, DefaultAction.OBSERVE, 7))
        for (value in listOf(2, 2, 3)) flow = flow.preference(kind, DefaultAction.OBSERVE, value)!!
        assertNull(flow.defaults[kind]?.suggestion)
        repeat(3) { flow = flow.preference(kind, DefaultAction.OBSERVE, 5)!! }
        assertEquals(5, flow.defaults[kind]?.suggestion)
        assertNull(flow.defaults[kind]?.selected)
        assertNull(flow.preference(kind, DefaultAction.ACCEPT, 6))
        flow = flow.preference(kind, DefaultAction.ACCEPT, 5)!!
        assertEquals(5, flow.defaults[kind]?.selected)
        assertNull(flow.preference(kind, DefaultAction.ROLLBACK)!!.defaults[kind]?.selected)
        assertTrue(flow.transition(WorkflowAction.FORGET, 1)!!.defaults.isEmpty())
    }

    @Test fun priceAlertsOnlyOnClearDownwardCrossings() {
        val initial = MonitorSummary(target = 10000, retainPreview = true).observe("标价 ￥120", false, 1)
        assertEquals(0L, initial.reported)
        val hit = initial.observe("标价 99.99 元", true, 2)
        assertEquals(2L, hit.reported)
        assertEquals("标价 ￥120", hit.before)
        assertEquals(2L, hit.observe("标价 ￥89", true, 3).reported)
        val unclear = hit.observe("￥90 或 ￥100", true, 4)
        assertTrue(unclear.uncertain)
        assertEquals(2L, unclear.observe("￥80", true, 5).reported)
        assertEquals(7L, hit.observe("￥150", true, 6).observe("￥100", true, 7).reported)
        listOf("￥1,200", "￥1.234", "定金 ￥90", "9元起", "3-8元", "积分 99").forEach {
            assertNull(it, PagePrice.extract(it))
        }
    }

    @Test fun weeklySummaryCoalescesAndQuietModeDoesNotNotify() {
        val start = MonitorSummary(MonitorCadence.WEEKLY).observe("a", false, 1)
        val pending = start.observe("b", true, 2).observe("c", true, 3)
        assertEquals(0L, pending.reported)
        val end = 1 + 168 * PageMonitor.HOUR
        val digest = pending.observe("c", false, end)
        assertEquals(2, digest.count)
        assertEquals(end, digest.reported)
        assertEquals(0, digest.waiting)
        assertEquals(0L, MonitorSummary(MonitorCadence.SILENT).observe("x", true, 9).reported)
        assertEquals("", digest.sample)
    }
}
