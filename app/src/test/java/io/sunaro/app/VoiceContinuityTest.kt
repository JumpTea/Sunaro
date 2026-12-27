// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.TranscriptQuality
import io.sunaro.app.core.letters.VoiceContinuity
import io.sunaro.app.core.letters.VoiceDraft
import org.junit.Assert.*
import org.junit.Test

class VoiceContinuityTest {
    @Test fun unclearOrAbortedTranscriptsFailClosedAndNeverAutoSend() {
        val unclearSamples = listOf(
            "", "   ", "嗯", "呃", "那个", "……", "把第", "发给", "改到",
            "乱码\uFFFD内容", "把第一封邮件存成笔记，不对", "把第一封邮件存成笔记，不对，嗯"
        )
        for (sample in unclearSamples) {
            val out = VoiceContinuity.assess(sample)
            assertEquals(sample, TranscriptQuality.UNCLEAR, out.quality)
            if (sample.isNotBlank()) {
                val draft = VoiceDraft()
                val token = draft.begin()
                draft.request(VoiceDraft.Action.SEND)
                val result = draft.finish(token, sample)
                assertFalse(sample, result?.send ?: false)
            }
        }
    }

    @Test fun selfCorrectionsUpdateTargetItemTimeOrRestartCleanly() {
        val mail = VoiceContinuity.assess("把第一封邮件存成笔记，不对，第二封")
        assertEquals(TranscriptQuality.CLEAR, mail.quality)
        assertTrue(mail.corrected)
        assertEquals("把第二封邮件存成笔记", mail.text)

        val item = VoiceContinuity.assess("把第二封里的待办列出来，再给第一项找明天下午半小时，不对，第二项")
        assertEquals(TranscriptQuality.CLEAR, item.quality)
        assertTrue(item.corrected)
        assertTrue(item.text.contains("第二项"))
        assertFalse(item.text.contains("第一项"))

        val time = VoiceContinuity.assess("给待办找今天下午一小时的空档，不对，明天下午半小时")
        assertEquals(TranscriptQuality.CLEAR, time.quality)
        assertTrue(time.corrected)
        assertEquals("给待办找明天下午半小时的空档", time.text)

        val restart = VoiceContinuity.assess("查看最近邮件，不对，重说，把没完成的事存成笔记")
        assertEquals(TranscriptQuality.CLEAR, restart.quality)
        assertTrue(restart.corrected)
        assertEquals("把没完成的事存成笔记", restart.text)

        // Voice confirmation guard remains active even after a restart self-correction.
        val draft = VoiceDraft()
        val token = draft.begin()
        draft.request(VoiceDraft.Action.SEND)
        val result = requireNotNull(draft.finish(token, "不对，重说，确认发送"))
        assertEquals("确认发送", result.text)
        assertFalse(result.send)
    }
}
