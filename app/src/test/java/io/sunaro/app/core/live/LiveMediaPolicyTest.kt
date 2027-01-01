// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import org.junit.Assert.*
import org.junit.Test

class LiveMediaPolicyTest {
    @Test fun currentViewQuestionsMustNotBeAnsweredWithOldFramesOrBlockGeneralConversation() {
        for (words in listOf("你看到了什么", "读一下屏幕", "看看当前页面", "研究一下当前页", "这画面里有什么",
            "What do you see?", "read the screen", "Describe this page")) assertTrue(words, requiresCurrentView(words))
        for (words in listOf("如何设计网页", "这个计划怎么样", "请解释全双工", "我的屏幕坏了",
            "explain this concept", "what is a screen reader")) assertFalse(words, requiresCurrentView(words))
    }

    @Test fun independentOfInitiativeAndVideoAlwaysDuplex() {
        for (headset in listOf(false, true)) for (aec in listOf(false, true)) {
            val policy = LiveMediaPolicy(LiveMode.SMART, false)
            assertEquals(headset || aec, policy.duplex(headset, aec))
            assertTrue(policy.accept("请切到全双工。"))
            assertTrue(policy.duplex(headset,aec))
            assertTrue(policy.accept("切换到半双工模式"))
            assertFalse(policy.duplex(headset,aec))
            assertTrue(policy.accept("切到智能双工"))
            assertEquals(headset || aec, policy.duplex(headset,aec))
            policy.video = true
            assertFalse(policy.accept("切到半双工"))
            assertTrue(policy.duplex(headset,aec))
        }
    }

    @Test fun smartUsesTheCurrentMicAndRouteWhileVideoAndManualFullAlwaysKeepListening() {
        val policy = LiveMediaPolicy(LiveMode.SMART, false).apply { ready = true; playing = true }
        assertFalse(policy.capture)
        policy.echoCancellation = true
        assertTrue(policy.capture)
        policy.echoCancellation = false
        assertFalse(policy.capture)
        policy.headset = true
        assertTrue(policy.capture)
        policy.headset = false
        policy.video = true
        assertTrue(policy.capture)
        policy.video = false
        assertFalse(policy.capture)
        assertTrue(policy.accept("切换到全双工"))
        assertTrue(policy.capture)
        policy.muted = true
        assertFalse(policy.capture)
    }

    @Test fun noActionsFromQuotedOrNegatedCommands() {
        assertNull(liveControl("他说切到全双工"))
        assertNull(liveControl("先不要挂断"))
        assertNull(liveControl("如果我说共享屏幕，会怎么样？"))
        assertNull(liveControl("帮我回复他，停"))
        assertEquals(LiveControl.HANG_UP, liveControl("挂断"))
        assertEquals(LiveControl.STOP, liveControl("停。"))
        assertEquals(LiveControl.SNAPSHOT, liveControl("把截图放回原会话"))
        assertEquals(LiveControl.RESUME_DETAIL, liveControl("继续写"))
        assertEquals(LiveControl.SHARE, liveControl("共享屏幕"))
        assertEquals(LiveControl.END_SHARE, liveControl("停止共享屏幕"))
    }

    @Test fun lockAndFocusGatingAlwaysWinOverSmartFullAndHalfDuplex() {
        val p = LiveMediaPolicy(LiveMode.FULL, false)
        assertFalse(p.capture)
        p.ready = true
        assertTrue(p.capture)
        p.playing = true
        assertTrue(p.capture)
        p.muted = true
        assertFalse(p.capture)
        p.muted = false
        p.accept("切到半双工")
        assertFalse(p.capture)
        p.playing = false
        assertTrue(p.capture)
        p.ready = false
        assertFalse(p.capture)
    }
}
