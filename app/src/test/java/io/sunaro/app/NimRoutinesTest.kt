// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.AgentTaskState
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.MailDelivery
import io.sunaro.app.core.letters.NimRoutine
import io.sunaro.app.core.letters.NimRoutines
import io.sunaro.app.core.letters.NimTools
import io.sunaro.app.core.letters.PageMonitor
import io.sunaro.app.core.letters.RoutineCommand
import io.sunaro.app.core.letters.RoutineRunMode
import io.sunaro.app.core.letters.RoutineRunRecord
import io.sunaro.app.core.letters.RoutineSchedule
import io.sunaro.app.core.letters.RoutineStep
import io.sunaro.app.core.letters.RoutineStepKind
import io.sunaro.app.core.letters.TaskKind
import io.sunaro.app.core.store.CoreJson
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NimRoutinesTest {

    private fun testTools(initial: Mailbox = Mailbox(), now: Long = 1_800_000_000_000L): Pair<NimTools, () -> Mailbox> {
        var box = initial
        val delivery = object : MailDelivery {
            override fun schedule(time: Long) = Unit
            override fun dismiss() = Unit
            override fun notifyUser() = Unit
        }
        val tools = NimTools(
            lock = Mutex(),
            load = { box },
            save = { box = it; true },
            delivery = delivery,
            notify = { false },
            clock = { now }
        )
        return tools to { box }
    }

    @Test
    fun writeStepsNeverAutoRunEvenFromForgedJson() {
        val writeKinds = listOf(
            RoutineStepKind.CREATE_NOTE_DRAFT,
            RoutineStepKind.OPEN_CALENDAR_DRAFT,
            RoutineStepKind.SEND_MAIL_DRAFT,
            RoutineStepKind.CONTROL_HOME_DEVICE
        )
        for (kind in writeKinds) {
            val forced = RoutineStep(kind, allowAutoRun = true)
            assertFalse("${kind.name} must never auto-run", forced.effectiveAutoRun)
            assertFalse(forced.normalized().allowAutoRun)
            assertTrue(forced.policyLabel().contains("需逐次确认"))

            val decoded = CoreJson.decodeFromString(
                RoutineStep.serializer(),
                """{"kind":"${kind.name}","allowAutoRun":true}"""
            )
            assertFalse("${kind.name} decoded JSON must not auto-run", decoded.effectiveAutoRun)
        }

        val readOnly = RoutineStep(RoutineStepKind.READ_CALENDAR)
        assertTrue(readOnly.effectiveAutoRun)
        assertTrue(readOnly.policyLabel().contains("允许自动执行"))
        assertFalse(RoutineStep(RoutineStepKind.READ_CALENDAR, allowAutoRun = false).effectiveAutoRun)
    }

    @Test
    fun parseRoutineCommandsAndRejectUnsafeOrUnrelatedInputs() {
        assertEquals(RoutineCommand.OpenPanel, NimRoutines.parse("管理例行任务"))
        assertEquals(RoutineCommand.OpenPanel, NimRoutines.parse("请查看我的规则！"))
        assertEquals(RoutineCommand.History, NimRoutines.parse("查看例行任务记录"))

        val saved = NimRoutines.parse("保存例行任务：工作日早晨汇总会议和待办，并存笔记") as RoutineCommand.SaveRule
        assertEquals(RoutineSchedule.WEEKDAY_MORNING, saved.schedule)
        assertTrue(saved.steps.any { it.kind == RoutineStepKind.READ_CALENDAR && it.effectiveAutoRun })
        assertTrue(saved.steps.any { it.kind == RoutineStepKind.READ_PENDING_TASKS && it.effectiveAutoRun })
        assertTrue(saved.steps.any { it.kind == RoutineStepKind.CREATE_NOTE_DRAFT && !it.effectiveAutoRun })

        val wrapped = NimRoutines.parse("把每天傍晚复盘待办保存为规则") as RoutineCommand.SaveRule
        assertEquals(RoutineSchedule.DAILY_EVENING, wrapped.schedule)
        assertTrue(wrapped.steps.any { it.kind == RoutineStepKind.READ_PENDING_TASKS })

        val dryRun = NimRoutines.parse("试跑工作日早晨汇总会议和待办") as RoutineCommand.DryRun
        assertEquals("工作日早晨汇总会议和待办", dryRun.query)

        val pause = NimRoutines.parse("暂停例行任务：工作日早晨汇总会议和待办") as RoutineCommand.TogglePause
        assertTrue(pause.pause)
        val resume = NimRoutines.parse("恢复例行任务：工作日早晨汇总会议和待办") as RoutineCommand.TogglePause
        assertFalse(resume.pause)

        // Must never hijack regular capture/mail/negative/question inputs.
        assertNull(NimRoutines.parse("把第一封邮件存成笔记"))
        assertNull(NimRoutines.parse("不要保存例行任务：测试"))
        assertNull(NimRoutines.parse("怎么保存例行任务？"))
        assertNull(NimRoutines.parse("保存例行任务：我的密码是123456"))
        assertNull(NimRoutines.parse("试跑"))
        assertNull(NimRoutines.parse("   "))
    }

    @Test
    fun dryRunSummarizesReadOnlyAutoStepsAndConfirmationStepsWithoutSideEffects() {
        val now = 1_800_000_000_000L
        val task = AgentTaskState("准备周会纪要", TaskKind.CHECKLIST, now, output = "- [ ] 整理议题")
        val monitor = PageMonitor("https://example.org/status", "更新", "base", now, change = "版本更新")
        val box = Mailbox(tasks = listOf(task)).withMonitors(listOf(monitor))
        val routine = NimRoutines.weekdayMorningPreset(now).copy(paused = true)

        val report = NimRoutines.dryRun(routine, box, now)
        assertEquals(3, report.autoPreviewLines.size)
        assertEquals(1, report.confirmStepLabels.size)
        val text = report.formatText()
        assertTrue(text.contains("试跑结果"))
        assertTrue(text.contains("当前已暂停"))
        assertTrue(text.contains("允许自动执行（只读）"))
        assertTrue(text.contains("仍需逐次确认的步骤"))
        assertTrue(text.contains("有变化 1 项"))
        assertTrue(text.contains("未执行任何写入"))
    }

    @Test
    fun toolsPersistRoutinesEnforceLimitsDedupPauseResumeAndHistoryCap() = runBlocking {
        val now = 1_800_000_000_000L
        val (tools, readBox) = testTools(now = now)

        val forged = NimRoutines.weekdayMorningPreset(now).copy(
            steps = listOf(
                RoutineStep(RoutineStepKind.READ_CALENDAR, true),
                RoutineStep(RoutineStepKind.CREATE_NOTE_DRAFT, true)
            )
        )
        assertTrue(tools.saveRoutine(forged))
        val saved = readBox().routines.single()
        assertFalse(saved.steps.last().effectiveAutoRun)
        assertFalse(saved.steps.last().allowAutoRun)

        // Duplicate title rejected.
        assertFalse(tools.saveRoutine(forged.copy(id = "dup-id")))

        // Pause & resume work.
        assertTrue(tools.setRoutinePaused(saved.id, true))
        assertTrue(readBox().routines.single().paused)
        assertTrue(tools.setRoutinePaused(saved.id, false))
        assertFalse(readBox().routines.single().paused)

        // History capped at HISTORY_LIMIT.
        repeat(NimRoutines.HISTORY_LIMIT + 4) { i ->
            assertTrue(
                tools.recordRoutineRun(
                    saved.id,
                    RoutineRunRecord(now + i, RoutineRunMode.DRY_RUN, "run $i", 1, 1)
                )
            )
        }
        assertEquals(NimRoutines.HISTORY_LIMIT, readBox().routines.single().history.size)

        // Capacity limit enforced.
        for (i in 1 until NimRoutines.LIMIT) {
            assertTrue(
                tools.saveRoutine(
                    NimRoutine(
                        title = "规则 $i",
                        steps = listOf(RoutineStep(RoutineStepKind.READ_PENDING_TASKS)),
                        createdAt = now + i
                    )
                )
            )
        }
        assertFalse(
            tools.saveRoutine(
                NimRoutine(
                    title = "超出上限规则",
                    steps = listOf(RoutineStep(RoutineStepKind.READ_PENDING_TASKS)),
                    createdAt = now + 99
                )
            )
        )

        // Round-trip serialization preserves routines and history.
        val encoded = CoreJson.encodeToString(Mailbox.serializer(), readBox())
        val decoded = CoreJson.decodeFromString(Mailbox.serializer(), encoded)
        assertEquals(NimRoutines.LIMIT, decoded.routines.size)
        assertNotNull(decoded.routines.firstOrNull { it.id == saved.id })

        // Remove works.
        assertTrue(tools.removeRoutine(saved.id))
        assertNull(readBox().routines.firstOrNull { it.id == saved.id })
    }
}
