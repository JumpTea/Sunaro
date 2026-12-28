// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import io.sunaro.app.core.letters.AgentTaskState
import io.sunaro.app.core.letters.NimAgenda
import io.sunaro.app.core.notebook.NoteContinuity
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.world.PhysicalNode

/** Outcome of routing a voice utterance through the five core loops (read-only vs foreground confirm). */
internal sealed interface LiveFiveLoopAction {
    data class ReadOnlySummary(val loop: String, val spokenReply: String) : LiveFiveLoopAction
    data class ForegroundConfirm(val loop: String, val promptCommand: String, val spokenNotice: String) : LiveFiveLoopAction
}

/**
 * Bridges Sunaro Live voice utterances to the five core loops (Mail/Calendar/Notebook/Tasks/Smart Home):
 * - Read-only status queries answer locally even while paused.
 * - Any write or physical device control NEVER auto-executes during voice; it returns a
 *   [LiveFiveLoopAction.ForegroundConfirm] handoff for explicit user confirmation.
 */
internal object LiveFiveLoopBridge {
    private val negation = Regex("""不要|别|不用|不想|取消|算了""")
    private val slotCue = Regex("""找空档|空档|空闲时间|排日程|安排会议""")
    private val todoWriteCue = Regex("""记待办|加到?清单|新增待办|提醒我""")
    private val todoReadCue = Regex("""还有什么待办|还剩什么|未完成(?:待办|事项|清单)|查看待办""")
    private val noteSearchCue = Regex("""(?:查|搜|找)(?:一下)?笔记\s*[:： ]*(.+)""")
    private val homeReadCue = Regex("""家居状态|有哪些设备|智能家居设备|设备状态""")
    private val homeControlCue = Regex("""开灯|关灯|打开.*灯|关闭.*灯|控制.*设备""")

    fun route(
        rawUtterance: String,
        paused: Boolean,
        notes: NoteRepository,
        tasks: List<AgentTaskState>,
        worldNodes: List<PhysicalNode>
    ): LiveFiveLoopAction? {
        val text = rawUtterance.trim().trimEnd('。', '！', '!', '？', '?')
        if (text.isEmpty() || text.length > 240) return null
        if (negation.containsMatchIn(text)) return null

        if (homeControlCue.containsMatchIn(text)) {
            return if (paused) {
                LiveFiveLoopAction.ReadOnlySummary("智能家居", "Nim 已暂停，恢复后再控制智能家居设备。")
            } else {
                LiveFiveLoopAction.ForegroundConfirm("智能家居", text, "设备控制需在前台确认，已为你转入确认页。")
            }
        }
        if (homeReadCue.containsMatchIn(text)) {
            val online = worldNodes.count {
                it.state["state"]?.lowercase() !in setOf("offline", "unavailable", "unknown")
            }
            return LiveFiveLoopAction.ReadOnlySummary(
                "智能家居",
                "当前已发现 ${worldNodes.size} 台设备，其中 $online 台在线。"
            )
        }
        noteSearchCue.find(text)?.let { match ->
            val query = match.groupValues[1].trim()
            if (query.isNotEmpty()) {
                val hits = NoteContinuity.search(notes, query, limit = 3)
                val reply = if (hits.isEmpty()) "没有找到包含「$query」的笔记。"
                else "找到 ${hits.size} 篇相关笔记：" + hits.joinToString("、") { "《${it.title}》" } + "。"
                return LiveFiveLoopAction.ReadOnlySummary("笔记", reply)
            }
        }
        if (todoReadCue.containsMatchIn(text)) {
            val count = NimAgenda.pending(tasks).size
            return LiveFiveLoopAction.ReadOnlySummary(
                "待办",
                if (count == 0) "目前没有未完成的待办。" else "目前有 $count 项未完成待办。"
            )
        }
        if (todoWriteCue.containsMatchIn(text)) {
            return if (paused) {
                LiveFiveLoopAction.ReadOnlySummary("待办", "Nim 已暂停，恢复后再新增待办或提醒。")
            } else {
                LiveFiveLoopAction.ForegroundConfirm("待办", text, "已转入前台确认待办清单。")
            }
        }
        if (slotCue.containsMatchIn(text)) {
            return LiveFiveLoopAction.ForegroundConfirm("日历", text, "已为你转入前台核对日历空档。")
        }
        return null
    }
}
