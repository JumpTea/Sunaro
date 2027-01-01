// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import org.junit.Assert.*
import org.junit.Test

class LiveReplyTest {
    @Test fun partialAudioFailureStillLetsTheWrittenStreamFinish() {
        val snapshots = mutableListOf<ReplyFrame>()
        val reply = LiveReply(true, snapshots::add)
        reply.heard("已听到的半句")
        reply.speechFailed("暂时无法完成")
        assertTrue(snapshots.last().speechDone)
        assertFalse(reply.complete)
        reply.heard("迟到的内容", true)
        reply.detail("详答可以独立完成", true)
        assertTrue(reply.complete)
        assertEquals("已听到的半句", snapshots.last().caption)
        assertEquals("详答可以独立完成", snapshots.last().expanded)
        val empty = LiveReply(false, snapshots::add)
        empty.speechFailed("暂时无法完成")
        assertTrue(empty.complete)
        assertEquals("暂时无法完成", snapshots.last().caption)
    }

    @Test fun underOneAnswerTwoStreamsAdvanceInEitherOrderAndDoNotOverwriteEachOther() {
        val snapshots = mutableListOf<ReplyFrame>()
        val reply = LiveReply(true, snapshots::add)
        reply.detail("## 详情")
        assertTrue(reply.writing)
        reply.heard("口")
        reply.detail("## 详情\n一二", finished = true)
        assertFalse(reply.writing)
        assertFalse(reply.complete)
        reply.heard("口播", finished = true)
        assertEquals(4, snapshots.size)
        assertEquals("", snapshots.first().caption)
        assertEquals("口播", snapshots.last().caption)
        assertEquals("## 详情\n一二", snapshots.last().expanded)
        assertTrue(snapshots.last().complete)
        assertTrue(snapshots.dropLast(1).none { it.complete })
    }

    @Test fun bargeInFreezesOnlyVisibleTextAndIgnoresLateBackendPackets() {
        val snapshots = mutableListOf<ReplyFrame>()
        val reply = LiveReply(true, snapshots::add)
        reply.heard("目前")
        reply.detail("第一点")
        reply.interrupt()
        reply.interrupt()
        reply.heard("目前有三点", true)
        reply.detail("第一点，第二点", true)
        assertEquals(3, snapshots.size)
        assertEquals("目前", snapshots.last().caption)
        assertEquals("第一点", snapshots.last().expanded)
        assertTrue(snapshots.last().interrupted)
        assertTrue(snapshots.last().complete)
    }

    @Test fun onlyUnfinishedBareHeadingMarkersAreHidden() {
        assertEquals("", "## ".visibleLiveDetail(true))
        assertEquals("##", "##".visibleLiveDetail(false))
        for (text in listOf("## 标题", "## 一", "C#", "正文\n##", "🔧", "#hashtag", "7")) {
            assertEquals(text, text.visibleLiveDetail(true))
        }
    }

    @Test fun onlyAWholeRepeatedToolHeadingIsOmitted() {
        assertEquals("正文", detailAfterSummary("第一条", "第一条\r\n\n正文"))
        assertEquals("", detailAfterSummary("已记下", "已记下"))
        assertEquals("林然发来邀请", detailAfterSummary("林然", "林然发来邀请"))
        assertEquals("甲\n一\n乙\n二", detailAfterSummary("甲 · 乙", "甲\n一\n乙\n二"))
    }

    @Test fun ordinaryReplyDoesNotWaitForDetailAndCannotRegress() {
        val snapshots = mutableListOf<ReplyFrame>()
        val reply = LiveReply(false, snapshots::add)
        reply.heard("你好")
        reply.heard("你")
        reply.heard("你好！", true)
        reply.detail("must not replace", true)
        assertEquals(listOf("你好", "你好！"), snapshots.map { it.caption })
        assertTrue(snapshots.last().expanded.isEmpty())
        assertTrue(snapshots.last().complete)
        assertFalse(snapshots.last().interrupted)
    }
}
