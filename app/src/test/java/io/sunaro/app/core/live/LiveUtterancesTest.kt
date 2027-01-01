// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import org.junit.Assert.*
import org.junit.Test

class LiveUtterancesTest {
    @Test fun echoedInstructionsAndFillersCannotBeSplicedOntoAnotherSpeakersWords() {
        fun overlapping(first: String, second: String): SpokenTurn? {
            val input = LiveUtterances()
            val audible = "例如，你可以说，回复第一封，说我三点到。"
            input.started("one")
            input.committed("one")
            input.started("two")
            input.committed("two")
            assertNull(input.completed("two", second, audible))
            return input.completed("one", first, audible)
        }
        assertEquals("今天天气怎么样？", overlapping("回复第一封，说", "今天天气怎么样？")?.text)
        assertEquals("挂断。", overlapping("嗯。", "挂断。")?.text)
        assertNull(overlapping("回复第一封，说", "我三点到。"))
        // Never discard a user's change of mind and act on the earlier clause.
        val correction = overlapping("回复第一封，说我周四到。", "别发了。")
        assertTrue(correction == null || "别发了" in correction.text)
    }

    @Test fun aLateQuestionMayRepeatWordsFromTheBeginningOfALongReply() {
        val input = LiveUtterances()
        input.started("user")
        input.committed("user")
        val playing = "手机端要怎么检查？" + "我可以再具体讲一讲。".repeat(43)
        assertEquals("手机端要怎么检查？", input.completed("user", "手机端要怎么检查？", playing)?.text)
    }

    @Test fun anOverlappingStopIsNotLostBecauseTheAnswerMentionedTheWord() {
        val input = LiveUtterances()
        input.started("stop")
        input.committed("stop")
        assertEquals("Stop.", input.completed("stop", "Stop.", "This is a non-stop train.")?.text)
    }

    @Test fun echoMatchingUsesOnsetTimeAndDoesNotBanLaterUserRepetition() {
        var now = 0L
        val input = LiveUtterances { now }
        val words = "回复他，明天见。"
        input.playbackEnded(words)
        now = 300L
        input.started("late")
        input.committed("late")
        now = 3_000L
        input.checkTimeout(now)
        assertNull(input.completed("late", words))
        input.started("repeat")
        input.committed("repeat")
        assertEquals(SpokenTurn("repeat", words), input.completed("repeat", words))
        input.playbackEnded(words)
        input.reset()
        input.started("new")
        input.committed("new")
        assertEquals(SpokenTurn("new", words), input.completed("new", words))
    }

    @Test fun anExplicitStopOrHangUpDoesNotBecomeTheBodyOfAHeldCommand() {
        for (control in listOf("挂断", "停止共享", "静音", "取消发送", "停", "stop talking")) {
            val input = LiveUtterances()
            input.started("a")
            input.committed("a")
            assertNull(input.completed("a", "回复第一封说"))
            input.started("b")
            input.committed("b")
            assertEquals(SpokenTurn("b", control), input.completed("b", control))
        }
    }

    @Test fun reverseOrderFinalsStillRespectTheOrderInWhichSpeechStarted() {
        val input = LiveUtterances()
        input.started("a")
        input.started("b")
        input.committed("b")
        assertNull(input.completed("b", "不对，别发了。"))
        assertNull(input.completed("a", "回复他，明天见。"))
        assertNull(input.completed("b", "stale"))
        assertEquals(SpokenTurn("b", "回复他，明天见。不对，别发了。"), input.committed("a"))
        assertNull(input.committed("a"))
    }

    @Test fun onlyACommittedFinalMayInterruptAndItsIdIsSingleUse() {
        val input = LiveUtterances()
        input.started("first")
        input.delta("first", "那我")
        input.delta("first", "还需要")
        assertEquals("那我还需要", input.partial)
        assertNull(input.completed("unknown", "发邮件给他"))
        input.committed("first")
        assertNull(input.completed("first", "那我还需要……"))
        input.started("next")
        input.committed("next")
        assertEquals(SpokenTurn("next", "那我还需要买票吗？"),
            input.completed("next", "买票吗？"))
        assertNull(input.completed("next", "买票吗？"))
        input.delta("first", "旧的转写")
        assertEquals("", input.partial)
    }

    @Test fun heldBackchannelsDoNotContaminateTheNextCommand() {
        val input = LiveUtterances()
        fun say(id: String, text: String): SpokenTurn? {
            input.started(id)
            input.committed(id)
            return input.completed(id, text, playing = "根据日程，你还需要买票。")
        }
        assertNull(say("a", "嗯"))
        assertNull(say("b", "根据日程，你还需要买票。"))
        assertNull(say("c", "那我还要"))
        assertEquals(SpokenTurn("d", "停"), say("d", "停"))
        assertEquals(SpokenTurn("e", "Can I book now?"), say("e", "Can I book now?"))
    }

    @Test fun resetOnLockDropsUnfinishedAndLateEvents() {
        val input = LiveUtterances()
        input.started("a")
        input.committed("a")
        input.reset()
        input.delta("a", "迟到")
        assertNull(input.completed("a", "回复第一封说收到"))
        assertTrue(input.partial.isEmpty())
    }

    @Test fun aCorrectionAlreadyInProgressBlocksTheEarlierCommand() {
        val input = LiveUtterances()
        input.started("a")
        input.committed("a")
        input.started("b")
        assertNull(input.completed("a", "回复第一封说三点到。"))
        input.committed("b")
        val corrected = input.completed("b", "不对，先别发了。")
        assertTrue(corrected!!.text.contains("不对"))
        assertTrue(corrected.text.contains("回复第一封"))
    }
}
