// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.plans.PlanCard
import io.sunaro.app.core.plans.PlanCardTodos
import org.junit.Assert.*
import org.junit.Test

class PlanCardTodosTest {

    @Test fun extractsCleanDeduplicatedLinesWithoutMutatingPlanCard() {
        val originalBody = """
            海岛三天计划
            - 预订往返机票
            * [ ] 整理防晒和相机
            1. 确认酒店入住时间
            • 预订往返机票
            ☐ 提前看天气预报

        """.trimIndent()
        val card = PlanCard("id-1", "海岛三天计划", originalBody, savedAt = 100L)
        val lines = PlanCardTodos.extractLines(card.body, card.title)
        assertEquals(
            listOf("预订往返机票", "整理防晒和相机", "确认酒店入住时间", "提前看天气预报"),
            lines
        )
        assertEquals(originalBody, card.body)
        assertEquals("海岛三天计划", card.title)
    }

    @Test fun emptyBodyReturnsEmptyListAndCapsAtMaxItems() {
        assertTrue(PlanCardTodos.extractLines("   \n\n  ", "标题").isEmpty())
        val many = (1..40).joinToString("\n") { "- 任务 $it" }
        val lines = PlanCardTodos.extractLines(many)
        assertTrue(lines.size in 1..20)
    }
}
