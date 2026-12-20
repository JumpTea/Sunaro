// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.digest.*
import io.sunaro.app.core.letters.*
import org.junit.Assert.*
import org.junit.Test

class EverydayFlowsTest {
    private fun notice(title: String, body: String) =
        InfoItem(title, InfoSourceKind.NOTIFICATION, "sample", "聊天", title, body)

    @Test fun notificationsHighlightChangesAndRepliesWithoutLeakingSensitiveLines() {
        val result = LocalDigestComposer.compose(listOf(
            notice("动态", "欢迎看看我们的新产品"),
            notice("邻居", "请确认参加人数"),
            notice("商店", "验证码 123456。请确认"),
            notice("运动", "羽毛球改到今晚"),
            notice("书友", "记得带上借的书"),
            notice("已读", "取消周末聚餐").copy(handled = true)
        ))
        assertEquals(3, result.bullets.size)
        assertTrue(result.bullets.first().contains("羽毛球改到今晚"))
        assertTrue(result.bullets[1].contains("请确认参加人数"))
        assertTrue(result.bullets.last().contains("记得带上借的书"))
        assertFalse(result.bullets.any { "123456" in it || "聚餐" in it })
    }

    @Test fun manualPrioritiesOutrankKeywordMatches() {
        val common = notice("Friends", "周末一起吃饭").copy(sourcePkg = "known")
        val noisy = notice("Store", "新品发布改期")
        val sorted = LocalDigestComposer.compose(listOf(common, noisy), weights = mapOf("known" to 0.9))
        assertTrue(sorted.bullets.first().contains("周末一起吃饭"))
        assertTrue(sorted.bullets.last { "新品" in it }.contains("改期"))
    }

    @Test fun arrivalReplacesOnlyItsOwnSchedulingPlaceholder() {
        val receipt = Letter("list", 10, taskId = "list", scheduledFor = 20)
        val other = Letter("other", 11, taskId = "other", scheduledFor = 30)
        val report = Letter("ready", 20, taskId = "list")
        val follow = Letter("still missing", 40, taskId = "list", checklistCheck = true)
        assertEquals(listOf(receipt, other), listOf(receipt, other).visibleReceipts())
        assertEquals(listOf(other, report, follow), listOf(receipt, other, report, follow).visibleReceipts())
    }
}
