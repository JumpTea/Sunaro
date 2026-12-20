// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.VoiceDraft
import io.sunaro.app.core.letters.VoiceDraft.Action
import io.sunaro.app.ui.home.InboxSwipe
import org.junit.Assert.*
import org.junit.Test

class VoiceDraftTest {
    @Test fun spontaneousEndAndSquareOnlyFillEditor() {
        for (action in listOf(null, Action.EDIT)) {
            val draft = VoiceDraft()
            val id = draft.begin()
            if (action != null) assertTrue(draft.request(action))
            assertEquals(VoiceDraft.Result("你好", false), draft.finish(id, " 你好 "))
        }
    }

    @Test fun pausedSegmentsSurviveResumeAndOldCallbacksAreIgnored() {
        val draft = VoiceDraft()
        val first = draft.begin()
        assertTrue(draft.request(Action.PAUSE))
        assertNull(draft.finish(first, "上午"))
        val second = draft.begin()
        assertNull(draft.finish(first, "迟到"))
        assertTrue(draft.request(Action.SEND))
        assertFalse(draft.request(Action.EDIT))
        assertEquals(VoiceDraft.Result("上午\n十点", true), draft.finish(second, "十点"))
        assertNull(draft.finish(second, "重复"))
        assertNull(draft.review(true))
    }

    @Test fun noAutomaticMailConfirmationOrInvalidMessages() {
        for (text in listOf("确认发送", "确认发送这封邮件", " ", null, "x".repeat(601), "\uD800", "a\u0000b")) {
            val draft = VoiceDraft()
            val id = draft.begin()
            assertTrue(draft.request(Action.SEND))
            assertFalse(draft.finish(id, text)?.send == true)
        }
    }

    @Test fun interruptedRecordingNeverSends() {
        val draft = VoiceDraft()
        val id = draft.begin()
        draft.request(Action.SEND)
        draft.cancel()
        assertNull(draft.finish(id, "撤权后迟到的文字"))
        assertNull(draft.review(true))
    }

    @Test fun failedSecondSegmentCannotSendFirstSegmentAlone() {
        val draft = VoiceDraft()
        draft.begin()
        draft.request(Action.PAUSE)
        draft.finish(draft.token, "第一段")
        draft.begin()
        draft.request(Action.SEND)
        assertEquals(VoiceDraft.Result("第一段", false), draft.finish(draft.token, null))
    }

    @Test fun pausedCanSendOnceOrReturnToEditor() {
        for (send in listOf(true, false)) {
            val draft = VoiceDraft()
            draft.begin()
            draft.request(Action.PAUSE)
            draft.finish(draft.token, "abc")
            assertEquals(VoiceDraft.Result("abc", send), draft.review(send))
            assertNull(draft.review(!send))
        }
    }

    @Test fun mirroredSwipeOnlyCommitsAfterThreshold() {
        assertFalse(InboxSwipe.opens(-.5f, -855f))
        assertFalse(InboxSwipe.opens(.05f, 0f))
        assertTrue(InboxSwipe.opens(.26f, 0f))
        assertTrue(InboxSwipe.opens(.10f, 900f))
        assertFalse(InboxSwipe.opens(.28f, -600f))
    }
}
