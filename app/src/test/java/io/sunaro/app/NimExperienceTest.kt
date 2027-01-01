// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.AgentIntent
import io.sunaro.app.core.letters.NimCallLog
import io.sunaro.app.ui.letters.*
import org.junit.Assert.*
import org.junit.Test

class NimExperienceTest {
    @Test fun videoHistoryShowsTheRightMediumWithoutAnEmptySummaryOrPrivateContent() {
        val log = NimCallLog(video = true)
        log.connect(1000)
        assertEquals(listOf("视频通话 · 00:04"), visibleCallLines(requireNotNull(log.finish(5000))))
        val upgraded = NimCallLog()
        upgraded.connect(1000)
        upgraded.videoStarted()
        val lines = visibleCallLines(requireNotNull(upgraded.finish(31000, "连接中断")))
        assertEquals("视频通话 · 00:30", lines.first())
        assertEquals("连接中断", callHeadline(lines))
        assertEquals(listOf("语音通话 · 01:00"), visibleCallLines("语音通话 · 01:00\n没有完整的对话可供总结"))
    }

    @Test fun noReadinessNeverCreatesDurationOrSummary() {
        val log = NimCallLog()
        log.note("ignored", "ignored")
        assertEquals("语音通话 · 未接通\n连接失败", log.finish(19000, "连接失败"))
        log.connect(20000)
        assertFalse(log.ready)
        assertNull(log.finish(22000))
    }

    @Test fun realClockDoesNotRestartOnUnmuteAndOnlyCompleteTurnsCount() {
        val log = NimCallLog()
        log.connect(1000)
        log.note("不完整", "")
        log.connect(50000)
        assertEquals("01:03", log.duration(64099))
        assertEquals("语音通话 · 01:03\n没有完整的对话可供总结", log.finish(64099))
    }

    @Test fun onlyRecentCompleteTurnsAppearOnce() {
        val log = NimCallLog()
        log.connect(2000)
        repeat(4) { log.note("问题$it", "回答$it") }
        val text = requireNotNull(log.finish(5000))
        assertFalse(text.contains("问题0"))
        assertTrue(text.contains("问题3 · 回答3"))
        assertNull(log.finish(6000))
    }

    @Test fun callHeadlineShowsOneLocalPointAndNoInventedSummaryOnFailure() {
        assertEquals("下周交付。", callHeadline(listOf("语音通话 · 01:05", "通话重点 · 本机摘录",
            "上一轮 · 今天开会。", "什么时候交付 · 下周交付。", "切换到后台，通话已结束")))
        assertEquals("连接失败", callHeadline(listOf("语音通话 · 未接通", "连接失败")))
        assertNull(callHeadline(listOf("语音通话 · 未接通")))
    }

    @Test fun reactionCannotProposeAnyAction() {
        val value = requireNotNull(AgentIntent.parse("CHAT ❤️", "谢谢", false))
        assertEquals("❤️", value.argument)
        assertNull(value.plan(1, 0))
        assertNull(AgentIntent.parse("CHAT 👍 SEND", "谢谢", false))
        assertNull(AgentIntent.parse("CHAT 👍", "谢谢", true))
        assertNull(AgentIntent.parse("REPLY 👍", "谢谢", false))
    }

    @Test fun noPhraseForcesAReactionAndTwoModelDecisionsCanDiffer() {
        val text = "辛苦啦"
        assertEquals("", AgentIntent.parse("CHAT", text, false)?.argument)
        assertEquals("😄", AgentIntent.parse("CHAT 😄", text, false)?.argument)
        assertEquals("❤️", AgentIntent.parse("CHAT ❤️", text, false)?.argument)
        assertNull(AgentIntent.parse("CHAT ❤️ 🎉", text, false))
    }

    @Test fun identicalTextStaysBoundToOriginalMessage() {
        val state = NimMessageActions()
        val one = MessageKey("1", true, "收到")
        val two = one.copy(id = "2")
        state.toggle(one, "❤️")
        state.toggle(two, "👍")
        state.toggle(one, "❤️")
        assertNull(state.marks[one])
        assertEquals("👍", state.marks[two])
        state.notes[two] = "备注"
        state.agent[two] = "🎉"
        state.replies[one] = "引用"
        state.clear()
        assertTrue(state.notes.isEmpty() && state.replies.isEmpty() && state.agent.isEmpty() && state.marks.isEmpty())
    }

    @Test fun discardingVoiceWipesBufferAndRemovesRow() {
        val messages = VoiceMessages()
        val clip = VoiceClip(ByteArray(44 + 32002) { 1 })
        assertEquals(2, clip.seconds)
        messages.clips.add(clip)
        messages.clear()
        assertTrue(clip.wav.all { it == 0.toByte() })
        assertTrue(messages.clips.isEmpty())
    }
}
