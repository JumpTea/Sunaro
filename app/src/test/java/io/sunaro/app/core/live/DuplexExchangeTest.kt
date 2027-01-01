// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import org.junit.Assert.*
import org.junit.Test

class DuplexExchangeTest {
    private val writes = mutableListOf<Pair<LiveSocket, String>>()
    private val turns = mutableListOf<SpokenTurn>()
    private val accepted = mutableListOf<LiveEvent>()
    private val wire = OmniProtocol("system", "Tina")
    private val link = DuplexExchange(wire, { stream, value ->
        writes.add(stream to value); true
    }, { turns.add(it) }, { accepted.add(it) })
    private fun count(type: String) = writes.count { type in it.second }

    private fun ready() {
        link.receive(LiveEvent.Ready)
        link.input(byteArrayOf(1,2))
    }

    private fun speak(id: String, text: String, acknowledge: Boolean = true) {
        val before = turns.size
        link.receive(LiveEvent.Onset(id))
        link.receive(LiveEvent.Preview(id, "我"))
        link.receive(LiveEvent.Preview(id, text))
        assertTrue(link.partial.endsWith(text))
        link.receive(LiveEvent.Boundary(id))
        link.receive(LiveEvent.Transcribed(id, text))
        if (acknowledge && turns.size > before) link.receive(LiveEvent.InputAccepted("omni-$id"))
    }

    @Test fun aDelayedEchoOfAudibleWordsCannotStartAnActionAfterPlaybackEnds() {
        ready()
        link.playing = "你可以说，回复第一封，说明天见。"
        link.receive(LiveEvent.Onset("echo"))
        link.receive(LiveEvent.Boundary("echo"))
        link.playing = ""
        link.receive(LiveEvent.Transcribed("echo", "回复第一封说明天见"))
        assertTrue(turns.isEmpty())
        assertEquals(0, count("input_audio_buffer.commit"))
        link.input(byteArrayOf(3, 4))
        speak("user", "明天见是什么意思？")
        assertEquals("明天见是什么意思？", turns.single().text)
    }

    @Test fun anOnsetJustAfterPlaybackCanBeRoomEchoButStopRemainsAvailable() {
        ready()
        link.playing = "停，下一步是提交申请。"
        link.playing = ""
        speak("tail", "下一步，是提交申请。")
        assertTrue(turns.isEmpty())
        link.input(byteArrayOf(3, 4))
        speak("stop", "停")
        assertEquals("停", turns.single().text)
    }

    @Test fun twoIndependentBoundariesAndAnOrderedCommitAckAreRequiredBeforeAnAnswer() {
        ready()
        link.receive(LiveEvent.Onset("one"))
        link.receive(LiveEvent.Transcribed("one", "讲个故事"))
        assertTrue(turns.isEmpty())
        link.receive(LiveEvent.Boundary("one"))
        link.answer("one")
        assertEquals(0, count("response.create"))
        speak("second", "换个故事", acknowledge = false)
        link.answer("second")
        repeat(2) { link.receive(LiveEvent.InputAccepted("first-input")) }
        assertEquals(0, count("response.create"))
        link.receive(LiveEvent.InputAccepted("second-input"))
        assertEquals(1, count("response.create"))
        assertEquals(2, turns.size)
    }

    @Test fun aMissingCommitAckNeverReplaysTheActionAndCannotHangTheNextQuestion() {
        ready()
        speak("one", "问题一", acknowledge = false)
        link.answer("one")
        link.checkTimeout(10L)
        link.checkTimeout(8_010L)
        link.receive(LiveEvent.InputAccepted("late"))
        assertEquals(0, count("response.create"))
        assertEquals(1, turns.size)
        assertEquals(LiveEvent.Fault(LiveEvent.Fault.Reason.NETWORK), accepted.last())
    }

    @Test fun stalePhrasesExpireWithoutBargingInAndMissingAsrFinalDoesNotExecuteALaterTurn() {
        ready()
        speak("old", "请帮我回复第一封，说……")
        assertTrue(turns.isEmpty())
        link.checkTimeout(100)
        link.checkTimeout(8_100)
        assertEquals("", link.partial)
        assertEquals(1, count("input_audio_buffer.clear"))
        link.input(byteArrayOf(1, 2))
        speak("new", "三点天气怎么样？")
        assertEquals("三点天气怎么样？", turns.single().text)
        link.receive(LiveEvent.Onset("lost"))
        link.receive(LiveEvent.Boundary("lost"))
        link.checkTimeout(9_000)
        speak("later", "回复第一封说收到。")
        link.checkTimeout(21_000)
        assertEquals(1, turns.size)
        assertEquals(LiveEvent.Fault(LiveEvent.Fault.Reason.NETWORK), accepted.last())
    }

    @Test fun duplicateCreatedAfterDoneCannotStealTheNextAnswer() {
        ready()
        speak("1", "问题一")
        link.answer("1")
        link.receive(LiveEvent.Created("old"))
        link.receive(LiveEvent.Done("old", true))
        speak("2", "问题二")
        link.answer("2")
        link.receive(LiveEvent.Created("old"))
        link.receive(LiveEvent.Caption("old", "stale"))
        link.receive(LiveEvent.Created("new"))
        link.receive(LiveEvent.Caption("new", "current"))
        assertEquals("current", accepted.filterIsInstance<LiveEvent.Caption>().single().text)
    }

    @Test fun tenMinutesOfOverlapDoNotGateAudioOrUseMotionAsAFrameTrigger() {
        assertFalse(link.input(byteArrayOf(1,2)))
        ready()
        speak("u1", "讲个故事")
        link.answer("u1")
        link.receive(LiveEvent.Created("r1"))
        repeat(15_000) { i ->
            assertTrue(link.input(byteArrayOf(1,2)))
            link.picture("AQID", i * 40L, i * 40L)
        }
        assertEquals(30_002, count("input_audio_buffer.append"))
        assertEquals(600, count("input_image_buffer.append"))
        assertTrue(writes.none { it.first == LiveSocket.ASR && "image" in it.second })
        assertFalse(link.picture("AQID", 500_000, 600_000))
        assertEquals(0, count("response.cancel"))
        assertEquals(1, count("response.create"))
    }

    @Test fun interruptOnlyAfterAWholeSentenceAndFenceLateResponses() {
        ready()
        speak("u1", "讲个故事")
        link.answer("u1")
        link.receive(LiveEvent.Created("r1"))
        link.receive(LiveEvent.Caption("r1", "第一句。"))
        speak("u2", "那我还需要……")
        assertEquals(0, count("response.cancel"))
        assertEquals(1, turns.size)
        speak("u3", "买票吗？")
        assertEquals(1, count("response.cancel"))
        assertEquals("那我还需要买票吗？", turns.last().text)
        link.answer("u1")
        link.answer("u3")
        link.answer("u3")
        link.receive(LiveEvent.Done("r1",false))
        link.receive(LiveEvent.Created("r3"))
        link.receive(LiveEvent.Caption("r1", "late"))
        link.receive(LiveEvent.Caption("r3", "新回答"))
        assertEquals(2, count("response.create"))
        assertEquals(listOf("第一句。", "新回答"), accepted.filterIsInstance<LiveEvent.Caption>().map { it.text })
    }

    @Test fun muteAndLockDropPendingInputAndNeverResumePreviouslyQueuedWork() {
        ready()
        link.receive(LiveEvent.Onset("old"))
        link.receive(LiveEvent.Preview("old","帮我回"))
        link.mute(true)
        assertFalse(link.input(byteArrayOf(1,2)))
        assertEquals("", link.partial)
        assertTrue(link.picture("AQID",1000L,1000L))
        link.mute(false)
        link.receive(LiveEvent.Boundary("old"))
        link.receive(LiveEvent.Transcribed("old","帮我回复"))
        assertTrue(turns.isEmpty())
        speak("real", "查询")
        link.close()
        val before = writes.size
        link.answer("real")
        link.receive(LiveEvent.Ready)
        link.mute(false)
        assertFalse(link.picture("AQID",3000L,3000L))
        assertFalse(link.input(byteArrayOf(1,2)))
        assertEquals(before, writes.size)
    }

    @Test fun cancellationBeforeCreatedNeverAssociatesOldAudioWithNewQuestion() {
        ready()
        speak("u1","讲故事")
        link.answer("u1")
        speak("u2","换首诗")
        link.answer("u2")
        assertEquals(0, count("response.cancel"))
        link.receive(LiveEvent.Created("old"))
        assertEquals(1, count("response.cancel"))
        link.receive(LiveEvent.Caption("old","late"))
        link.receive(LiveEvent.Done("old", false))
        link.receive(LiveEvent.Created("new"))
        link.receive(LiveEvent.Caption("new","OK"))
        assertEquals(listOf("OK"), accepted.filterIsInstance<LiveEvent.Caption>().map { it.text })
    }

    @Test fun idleRolloverRetainsTheStartOfSpeechOnOmniWithoutRepeatingAsrInput() {
        link.receive(LiveEvent.Ready)
        repeat(300) { index ->
            val frame = ByteArray(1280) { if (index >= 296) 7 else 0 }
            assertTrue(link.input(frame))
            frame.fill(0)
        }
        val cut = writes.indexOfLast { "input_audio_buffer.clear" in it.second }
        assertTrue(cut > 0)
        val replay = writes.drop(cut + 1)
        assertTrue(replay.isNotEmpty())
        assertTrue(replay.all { it.first == LiveSocket.OMNI })
        assertEquals(300, writes.count { it.first == LiveSocket.ASR })
        val bytes = java.util.Base64.getDecoder().decode(replay.last().second.substringAfter("\"audio\":\"").substringBefore('"'))
        assertTrue(bytes.size in 5120..32000)
        assertTrue(bytes.takeLast(5120).all { it == 7.toByte() })
        link.receive(LiveEvent.Onset("a"))
        repeat(300) { link.input(ByteArray(1280)) }
        assertEquals(1, count("input_audio_buffer.clear"))
    }

    @Test fun idleVideoRotatesBeforeTheNextFrameAndKeepsItsAudioPrefix() {
        link.receive(LiveEvent.Ready)
        repeat(300) { i ->
            assertTrue(link.input(ByteArray(1280)))
            if (i % 25 == 0) assertTrue(link.picture("AQID", i * 40L, i * 40L))
        }
        assertEquals(0, count("input_audio_buffer.clear"))
        assertTrue(link.picture("AQID", 12_000, 12_000))
        val tail = writes.takeLast(3)
        assertTrue(tail.all { it.first == LiveSocket.OMNI })
        assertTrue("input_audio_buffer.clear" in tail[0].second)
        assertTrue("input_audio_buffer.append" in tail[1].second)
        assertTrue("input_image_buffer.append" in tail[2].second)
        assertEquals(300, writes.count { it.first == LiveSocket.ASR })
        speak("first", "你看到了什么？")
        assertEquals(1, count("input_audio_buffer.clear"))
        assertEquals(1, count("input_audio_buffer.commit"))
    }

    @Test fun disappearingCameraCannotBlockBufferRotationOrLoseAnActiveUtterance() {
        link.receive(LiveEvent.Ready)
        repeat(350) { i ->
            assertTrue(link.input(ByteArray(1280)))
            if (i == 0) assertTrue(link.picture("AQID", 0, 0))
        }
        assertEquals(1, count("input_audio_buffer.clear"))
        assertTrue(link.picture("AQID", 14_000, 14_000))
        repeat(300) { assertTrue(link.input(ByteArray(1280))) }
        link.receive(LiveEvent.Onset("fresh"))
        assertTrue(link.picture("AQID", 26_000, 26_000))
        assertEquals(1, count("input_audio_buffer.clear"))
        assertEquals(650, writes.count { it.first == LiveSocket.ASR })
    }

    @Test fun duplicateAsrFinalDoesNotClearTheNextUtterance() {
        ready()
        speak("a", "看一看")
        link.input(byteArrayOf(5, 4))
        link.receive(LiveEvent.Transcribed("a", "看一看"))
        assertEquals(0, count("input_audio_buffer.clear"))
        assertEquals(1, count("input_audio_buffer.commit"))
    }

    @Test fun mutedVideoHasBoundedFrameHistoryAndNoMicrophoneUplink() {
        link.receive(LiveEvent.Ready)
        link.mute(true)
        repeat(45) {
            assertFalse(link.input(byteArrayOf(1, 2)))
            assertTrue(link.picture("AQID", it * 1000L, it * 1000L))
        }
        assertEquals(45, count("input_image_buffer.append"))
        assertTrue(count("input_audio_buffer.clear") >= 3)
        assertTrue(writes.none { it.first == LiveSocket.ASR })
    }

    @Test fun anUnacknowledgedCancelTimesOutWithoutReplayingCommandsOrMisattributingText() {
        ready()
        speak("first", "问题一")
        link.answer("first")
        link.receive(LiveEvent.Created("old"))
        speak("second", "问题二")
        link.answer("second")
        link.checkTimeout(0L)
        link.receive(LiveEvent.Caption("old", "残留"))
        link.checkTimeout(8_000L)
        link.receive(LiveEvent.Done("old", false))
        assertEquals(1, count("response.create"))
        assertTrue(accepted.last() is LiveEvent.Fault)
        assertFalse(link.input(byteArrayOf(1, 2)))
    }

    @Test fun speechPlaybackResetsTimeoutAndAFrozenConnectionCannotHangTheCall() {
        ready()
        speak("a", "多讲一点")
        link.answer("a")
        link.checkTimeout(0L)
        link.receive(LiveEvent.Created("r"))
        repeat(3) {
            link.checkTimeout(15_000L * (it + 1))
            link.receive(LiveEvent.Caption("r", "回复"))
        }
        assertTrue(accepted.none { it is LiveEvent.Fault })
        link.checkTimeout(50_000L)
        link.checkTimeout(85_000L)
        assertTrue(accepted.last() is LiveEvent.Fault)
    }
}
