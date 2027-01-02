// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import io.sunaro.app.core.brain.BrowserSignIn
import io.sunaro.app.core.voice.NoSpeechDetected
import io.sunaro.app.core.voice.SpokenPrefix
import io.sunaro.app.core.voice.VoiceAudioRecorder
import io.sunaro.app.core.voice.VoiceConfig
import io.sunaro.app.core.voice.VoiceLiveController
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StandardMediaFixTest {
    private fun replaySegments(segments: List<String>): ReplyFrame {
        lateinit var last: ReplyFrame
        val reply = LiveReply(expand = false) { last = it }
        val spoken = StringBuilder()
        for (part in segments) {
            val segment = prepareSegment(part) ?: continue
            val prefix = spoken.toString() + segment.lead
            // Mirror CameraSpeech.speak(): it runs cleanForTts and reports growing prefixes.
            val ttsText = VoiceLiveController.cleanForTts(segment.spoken)
            assertEquals(segment.spoken, ttsText)
            for (end in 1..ttsText.length) {
                reply.heard(prefix + ttsText.take(end), finished = false)
            }
            spoken.append(segment.lead).append(segment.spoken).append(segment.trail)
            reply.heard(spoken.toString(), finished = false)
        }
        assertTrue(spoken.isNotEmpty())
        reply.heard(spoken.toString(), finished = true)
        assertTrue(reply.complete)
        return last
    }

    @Test fun englishStreamPreservesWordBoundariesAndCompletesWithoutInterruption() {
        val full = "I see a plain, very dark gray image with no visible objects."
        val prefix = SpokenPrefix()
        val emitted = mutableListOf<String>()
        for (i in 1..full.length) {
            val part = prefix.append(full.take(i), final = false)
            if (part.isNotBlank()) emitted += part
        }
        val tail = prefix.append(full, final = true)
        if (tail.isNotBlank()) emitted += tail

        assertTrue("must not chop 'image' mid-word: $emitted", emitted.none { it.endsWith("imag") })
        val frame = replaySegments(emitted)
        assertTrue(frame.complete)
        assertFalse(frame.interrupted)
        assertEquals(full, frame.caption)
    }

    @Test fun forcedLeadingWhitespaceMidWordAndMarkdownSegmentsStayMonotonic() {
        val midWord = replaySegments(listOf("I see a plain,", " very dark gray imag", "e."))
        assertTrue(midWord.complete)
        assertFalse(midWord.interrupted)
        assertEquals("I see a plain, very dark gray image.", midWord.caption)

        val formatted = replaySegments(listOf("First.\n", " *second* ", "third\nline"))
        assertTrue(formatted.complete)
        assertFalse(formatted.interrupted)
        assertEquals("First.\n second third line", formatted.caption)
    }

    @Test fun unpunctuatedChineseAndLongSingleTokenStillEmitWithoutStalling() {
        val chinese = "今天晚上天气不错我们去楼下散散步吧应该很舒服"
        val zhPrefix = SpokenPrefix()
        val zhParts = mutableListOf<String>()
        for (i in 1..chinese.length) {
            val part = zhPrefix.append(chinese.take(i), final = false)
            if (part.isNotEmpty()) zhParts += part
        }
        zhParts += zhPrefix.append(chinese, final = true)
        assertTrue("unpunctuated Chinese should stream before final", zhParts.size >= 2)
        assertEquals(chinese, zhParts.joinToString(""))

        val token = " supercalifragilistic"
        val tokenPrefix = SpokenPrefix()
        val tokenPart = tokenPrefix.append(token, final = false)
        assertTrue("long single token must still emit before final", tokenPart.isNotEmpty())
        assertEquals(token, tokenPart + tokenPrefix.append(token, final = true))
    }

    @Test fun noSpeechAndStandardListenFaultsClassifyAccurately() {
        val empty: Throwable = NoSpeechDetected("未听清，请再说一次")
        assertTrue(empty is IllegalStateException)

        assertEquals(LiveEvent.Fault.Reason.AUTHORIZATION, standardListenFault(BrowserSignIn.Denied()))
        assertEquals(
            LiveEvent.Fault.Reason.AUTHORIZATION,
            standardListenFault(IllegalStateException("账号请求失败（HTTP 401）"))
        )
        assertEquals(
            LiveEvent.Fault.Reason.AUTHORIZATION,
            standardListenFault(IllegalStateException("ASR HTTP 403: forbidden"))
        )
        assertEquals(
            LiveEvent.Fault.Reason.OVERLOAD,
            standardListenFault(IllegalStateException("账号请求失败（HTTP 429）"))
        )
        assertEquals(LiveEvent.Fault.Reason.NETWORK, standardListenFault(IOException("timeout")))
        assertEquals(
            LiveEvent.Fault.Reason.AUDIO,
            standardListenFault(IllegalStateException("mic failed"))
        )
        assertNull(LiveRecovery().retryAfter(LiveEvent.Fault.Reason.FOCUS, 0))
    }

    @Test fun liveUserCaptionFollowsListeningTranscribingAndActiveReplyPhases() {
        val label = "正在识别你的话语…"
        val base = CallState("c1", CallRole.CHAT, "s1", video = false, camera = false, realtime = false,
            phase = CallPhase.LISTENING)
        assertEquals("", base.liveUserCaption(label))
        assertEquals("你好", base.copy(partial = "你好").liveUserCaption(label))
        assertEquals(label, base.copy(transcribing = true).liveUserCaption(label))
        assertEquals("你好", base.copy(partial = "你好", transcribing = true).liveUserCaption(label))
        assertEquals("帮我总结", base.copy(phase = CallPhase.THINKING, question = "帮我总结").liveUserCaption(label))
        assertEquals("帮我总结", base.copy(phase = CallPhase.SPEAKING, question = "帮我总结").liveUserCaption(label))
        assertEquals("帮我总结", base.copy(phase = CallPhase.WRITING, question = "帮我总结").liveUserCaption(label))
        assertEquals("", base.copy(muted = true, partial = "你好", question = "帮我总结").liveUserCaption(label))
        assertEquals("", base.copy(locked = true, partial = "你好", question = "帮我总结").liveUserCaption(label))
        assertEquals("", base.copy(phase = CallPhase.PAUSED, partial = "你好", transcribing = true).liveUserCaption(label))
        assertFalse(base.copy(transcribing = true).suspendMedia(CallPhase.PAUSED, "focus").transcribing)
        assertFalse(base.copy(transcribing = true).lock().transcribing)
    }

    @Test fun smartDuplexAndPreRollShortConversionMatchExpectations() {
        val smart = VoiceConfig(smartDuplex = true, fullDuplex = false)
        assertTrue(VoiceLiveController.effectiveDuplex(smart, headphones = true, aec = false).fullDuplex)
        assertTrue(VoiceLiveController.effectiveDuplex(smart, headphones = false, aec = true).fullDuplex)
        assertFalse(VoiceLiveController.effectiveDuplex(smart, headphones = false, aec = false).fullDuplex)
        val manualFull = VoiceConfig(smartDuplex = false, fullDuplex = true)
        assertTrue(VoiceLiveController.effectiveDuplex(manualFull, headphones = false, aec = false).fullDuplex)
        val manualHalf = VoiceConfig(smartDuplex = false, fullDuplex = false)
        assertFalse(VoiceLiveController.effectiveDuplex(manualHalf, headphones = true, aec = true).fullDuplex)

        val pcm = byteArrayOf(0x00, 0x01, 0xFF.toByte(), 0x7F, 0x00, 0x80.toByte(), 0x34, 0x12, 0x7F)
        val shorts = VoiceAudioRecorder.littleEndianBytesToShorts(pcm)
        assertEquals(4, shorts.size)
        assertEquals(256.toShort(), shorts[0])
        assertEquals(32767.toShort(), shorts[1])
        assertEquals((-32768).toShort(), shorts[2])
        assertEquals(0x1234.toShort(), shorts[3])
    }

    @Test fun bargeInInterruptionKeepsSpokenPrefixAndDropsLateTokens() {
        val frames = mutableListOf<ReplyFrame>()
        val reply = LiveReply(expand = false, render = frames::add)
        reply.heard("好的，我")
        reply.interrupt()
        reply.heard("好的，我来帮你查一下", finished = true)
        assertEquals("好的，我", frames.last().caption)
        assertTrue(frames.last().interrupted)
        assertTrue(frames.last().complete)
    }
}
