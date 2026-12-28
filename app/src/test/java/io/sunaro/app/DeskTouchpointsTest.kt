// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.desk.DeskLaunchContract
import io.sunaro.app.core.desk.NimWidgetStatusFormatter
import io.sunaro.app.core.plans.PlanCardTodos
import io.sunaro.app.ui.shell.ShellPhase
import io.sunaro.app.ui.shell.deskDestination
import org.junit.Assert.*
import org.junit.Test

class DeskTouchpointsTest {

    @Test fun deskDestinationRoutesAllTouchpoints() {
        assertEquals(ShellPhase.INFO_CENTER, deskDestination(DeskLaunchContract.TARGET_INFO_CENTER))
        assertEquals(ShellPhase.LETTERS, deskDestination(DeskLaunchContract.TARGET_LETTERS))
        assertEquals(ShellPhase.LETTERS, deskDestination(DeskLaunchContract.TARGET_MORNING))
        assertEquals(ShellPhase.LETTERS, deskDestination(DeskLaunchContract.TARGET_AGENDA))
        assertEquals(ShellPhase.NOTEBOOK, deskDestination(DeskLaunchContract.TARGET_NOTEBOOK))
        assertNull(deskDestination(null))
        assertNull(deskDestination("unknown"))
    }

    @Test fun widgetStatusFormatterUsesCountsOnlyAndHandlesPause() {
        val active = NimWidgetStatusFormatter.format(paused = false, morningPending = 3, agendaPending = 5)
        assertFalse(active.paused)
        assertEquals("晨报 3", active.morningLabel)
        assertEquals("待办 5", active.agendaLabel)

        val paused = NimWidgetStatusFormatter.format(paused = true, morningPending = -1, agendaPending = -2)
        assertTrue(paused.paused)
        assertEquals("Nim 已暂停", paused.morningLabel)
        assertEquals("待办 0", paused.agendaLabel)
    }

    @Test fun sharedTextExtractsEditableChecklistLines() {
        val shared = "- 买牛奶\n* [ ] 取快递\n3. 打印合同"
        assertEquals(listOf("买牛奶", "取快递", "打印合同"), PlanCardTodos.extractLines(shared))
    }
}
