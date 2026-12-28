// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.AgentTaskState
import io.sunaro.app.core.letters.TaskKind
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.voice.LiveFiveLoopAction
import io.sunaro.app.core.voice.LiveFiveLoopBridge
import io.sunaro.app.core.world.NodeKind
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.WorldProtocol
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LiveFiveLoopBridgeTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun routesReadOnlyQueriesEvenWhilePausedAndHandsOffWritesToForeground() {
        val notes = NoteRepository(JsonStore(temp.root))
        notes.importReviewed("海岛旅行", "带上相机和防晒")
        val tasks = listOf(AgentTaskState("买转接头", TaskKind.REMINDER, System.currentTimeMillis() + 3_600_000L))
        val nodes = listOf(
            PhysicalNode("l1", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.LIGHT, "客厅灯", mapOf("state" to "on")),
            PhysicalNode("l2", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.LIGHT, "阳台灯", mapOf("state" to "offline"))
        )

        val homeRead = LiveFiveLoopBridge.route("查看智能家居状态", paused = true, notes, tasks, nodes)
        assertTrue(homeRead is LiveFiveLoopAction.ReadOnlySummary)
        assertTrue((homeRead as LiveFiveLoopAction.ReadOnlySummary).spokenReply.contains("2 台设备"))
        assertTrue(homeRead.spokenReply.contains("1 台在线"))

        val noteHit = LiveFiveLoopBridge.route("查笔记：海岛旅行", paused = true, notes, tasks, nodes)
        assertTrue(noteHit is LiveFiveLoopAction.ReadOnlySummary)
        assertTrue((noteHit as LiveFiveLoopAction.ReadOnlySummary).spokenReply.contains("海岛旅行"))

        val todoRead = LiveFiveLoopBridge.route("还有什么待办", paused = true, notes, tasks, nodes)
        assertTrue(todoRead is LiveFiveLoopAction.ReadOnlySummary)
        assertTrue((todoRead as LiveFiveLoopAction.ReadOnlySummary).spokenReply.contains("1 项"))

        // Control and writes never auto-execute.
        val control = LiveFiveLoopBridge.route("开灯", paused = false, notes, tasks, nodes)
        assertTrue(control is LiveFiveLoopAction.ForegroundConfirm)

        val pausedControl = LiveFiveLoopBridge.route("开灯", paused = true, notes, tasks, nodes)
        assertTrue(pausedControl is LiveFiveLoopAction.ReadOnlySummary)
        assertTrue((pausedControl as LiveFiveLoopAction.ReadOnlySummary).spokenReply.contains("已暂停"))

        val slot = LiveFiveLoopBridge.route("给待办找空档", paused = false, notes, tasks, nodes)
        assertTrue(slot is LiveFiveLoopAction.ForegroundConfirm)

        assertNull(LiveFiveLoopBridge.route("不要开灯", paused = false, notes, tasks, nodes))
    }
}
