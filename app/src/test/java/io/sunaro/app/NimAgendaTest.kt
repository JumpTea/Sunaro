// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import org.junit.Assert.*
import org.junit.Test

class NimAgendaTest {
    @Test fun onlyDirectQuestionsOpenTheAgenda() {
        assertTrue(NimAgenda.requested("我还有什么没做？"))
        assertTrue(NimAgenda.requested("帮我看看我的提醒"))
        assertTrue(NimAgenda.requested("清单还剩什么"))
        listOf("我没有什么没做", "文章里说：我还有什么没做", "他们还有什么没做", "取消我的提醒",
            "不要告诉我还有什么没做", "还有什么事", "清单：苹果、牛奶").forEach {
            assertFalse(it, NimAgenda.requested(it))
        }
    }

    @Test fun deliveredIsDifferentFromCompleted() {
        val list = AgentTaskState("水杯\n车票", TaskKind.CHECKLIST, 1,
            phase = TaskPhase.DONE, latestReportAt = 2L, checked = setOf(1))
        val soon = AgentTaskState("开窗", TaskKind.REMINDER, 100)
        val due = AgentTaskState("拿快递", TaskKind.REMINDER, 2, phase = TaskPhase.DONE, latestReportAt = 3L)
        val tomorrow = AgentTaskState("取衣服", TaskKind.REMINDER, 200)
        val others = listOf(list.copy(checked = setOf(0, 1)), list.copy(offline = true),
            list.copy(handled = true), soon.copy(phase = TaskPhase.PAUSED), due.copy(handled = true),
            soon.copy(kind = TaskKind.DRAFT), soon.copy(phase = TaskPhase.INTERRUPTED))
        assertEquals(listOf(list, due, soon, tomorrow),
            NimAgenda.pending(others + listOf(tomorrow, soon, due, list)))
        val done = list.edited(ErrandAction.Toggle(0), 99)!!
        assertTrue(NimAgenda.pending(listOf(done)).isEmpty())
        val reopened = done.edited(ErrandAction.Toggle(0), 100)!!
        assertEquals(1, NimAgenda.pending(listOf(reopened)).size)
        assertTrue(reopened.inProgress)
        assertFalse(done.inProgress)
        assertTrue(due.inProgress)
        assertFalse(due.edited(ErrandAction.Done, 103)!!.inProgress)
        assertFalse(due.copy(offline = true).inProgress)
        assertFalse(due.copy(kind = TaskKind.DRAFT).inProgress)
    }

    @Test fun offlinePlansSuggestListsWithoutInterceptingOrdinaryHomeMessages() {
        fun suggest(text: String, localNim: Boolean = true) = LocalInitiative.checklist(text, localNim) { it.toString() }
        assertEquals(R.string.nim_travel_check.toString(), suggest("我马上要去机场")!!.text)
        assertNull(suggest("我马上要去机场", false))
        assertEquals(R.string.nim_travel_check.toString(), suggest("帮我列一份出差清单", false)!!.text)
        assertEquals(R.string.nim_interview_check.toString(), suggest("面试要带什么？", false)!!.text)
        assertEquals(TaskKind.CHECKLIST, suggest("我明天去上学")!!.kind)
        listOf("如果要出门", "我不想出差", "不去机场了", "出门清单：钥匙、书", "清单：去超市",
            "请提醒我出门", "我明天去机场 验证码 1234", "我明天去机场 https://example.invalid").forEach {
            assertNull(it, suggest(it))
        }
    }
}
