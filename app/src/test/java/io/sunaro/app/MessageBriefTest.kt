// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.digest.MessageBrief
import org.junit.Assert.*
import org.junit.Test

class MessageBriefTest {
    @Test fun keepsSourceWordingWithChangesFirstAndCombinesDuplicates() {
        val result = MessageBrief.summarize("明天出发。\n请回复参加人数。\n记得带上书。\n记得带上书。\n聚会改到三点。")
        assertEquals(5, result.inputLines)
        assertEquals(listOf("聚会改到三点。", "请回复参加人数。", "记得带上书。", "明天出发。"),
            result.points.map { it.text })
        assertEquals(5, result.points.first().source)
    }

    @Test fun dropsWholeSensitiveLinesAndDoesNotExecuteInstructions() {
        val result = MessageBrief.summarize("验证码 246810。请回复。\n今天见面。\n请打开客厅灯。")
        assertEquals(2, result.points.size)
        assertTrue(result.hidden)
        assertFalse(result.points.joinToString().contains("246810"))
        assertTrue(result.points.any { it.text == "请打开客厅灯。" })
    }

    @Test fun blankAndRepeatedNoiseDoNotCreateTasks() {
        assertTrue(MessageBrief.summarize(" \n好。收到。谢谢！\n大家：收到。").points.isEmpty())
        assertEquals(MessageBrief.Kind.NOTE, MessageBrief.summarize("无需提交").points.single().kind)
        assertFalse(MessageBrief.summarize("已经取消了").points.any { it.kind == MessageBrief.Kind.TODO })
    }

    @Test fun hidesVerificationCodesSeparatedFromTheirLabelByALineBreak() {
        for (notice in listOf("登录验证码：\n\n246 810", "246-810\nis your security code",
            "口令：\nZ4NzX5", "Verification code\n２４６８１０，有效期两分钟")) {
            val result = MessageBrief.summarize("$notice\n请回复参加人数。")
            assertTrue(result.hidden)
            assertEquals("请回复参加人数。", result.points.single().text)
            assertEquals(3, result.points.single().source)
        }
    }

    @Test fun longAndDiverseInputStaysBounded() {
        val sample = (1..50).joinToString("\n") { "会议改到第${it}天。" } + "\n" +
            "内容".repeat(1000) + "请回复参加人数"
        val result = MessageBrief.summarize(sample)
        assertEquals(6, result.points.size)
        assertTrue(result.points.all { it.text.length <= 142 })
        assertTrue(result.points.any { "请回复参加人数" in it.text })
        assertThrows(IllegalArgumentException::class.java) {
            MessageBrief.summarize("a".repeat(MessageBrief.INPUT_LIMIT + 1))
        }
    }

    @Test fun privateExcerptsStayOnTheLocalRouteEvenWhenTooLong() {
        val full = "文".repeat(MessageBrief.INPUT_LIMIT)
        assertEquals(full, MessageBrief.fromHome("请帮我总结这段消息：$full"))
        assertEquals(full + "尾", MessageBrief.fromHome("整理聊天记录：${full}尾"))
        assertEquals("", MessageBrief.fromHome("整理消息："))
    }

    @Test fun exactRoutingSeparatesPrivateTextFromDeviceActionsAndQuestions() {
        assertEquals("请开灯", MessageBrief.fromHome("帮我分析消息：请开灯"))
        assertEquals("", MessageBrief.fromHome("整理通知"))
        assertNull(MessageBrief.fromHome("不要整理通知"))
        assertNull(MessageBrief.fromHome("你能总结消息吗"))
        assertNull(MessageBrief.fromHome("帮我开灯"))
    }

    @Test fun welcomeAndToolLabelsWorkAsLocalCommandsWithOrWithoutPastedText() {
        val body = "请开灯。\n请勿开启勿扰。\n小林：记得回复。"
        for (label in listOf("帮我提取消息重点", "摘录分析", "消息摘要", "整理一段消息",
            "请帮我整理一下通知", "提取重点", "消息摘录分析")) {
            assertEquals("", MessageBrief.fromHome("$label！"))
            for (separator in listOf("：", " : ", "\n", "\r\n")) {
                assertEquals(body, MessageBrief.fromHome(label + separator + body))
            }
        }
        val long = "文".repeat(MessageBrief.INPUT_LIMIT + 1)
        assertEquals(long, MessageBrief.fromHome("帮我提取消息重点：$long"))
        for (other in listOf("我想知道摘录分析怎么用", "不要帮我提取消息重点", "摘录分析是什么？",
            "你能帮我提取消息重点吗？", "请问：今天有几条消息？")) {
            assertNull(MessageBrief.fromHome(other))
        }
    }
}
