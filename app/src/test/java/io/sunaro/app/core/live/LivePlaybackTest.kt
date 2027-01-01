// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import io.sunaro.app.core.voice.PcmCaptionClock
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test

class LivePlaybackTest {
    private fun sound(samples: Int) = ByteArray(samples * 2) { 7 }.toByteString()

    @Test fun aFinalSnapshotCompletesMissingDeltasWithoutRepeatingThePrefix() {
        val playback = LivePlayback("r1")
        assertTrue(playback.append("准备"))
        assertTrue(playback.pcm(sound(960)))
        assertTrue(playback.append("准备好了。", final = true))
        assertTrue(playback.append("好了。"))
        assertTrue(playback.append("准备好了。", final = true))
        assertEquals("准备好了。", playback.words)
        assertTrue(playback.finish())
        assertFalse(playback.append("迟到的字幕"))
    }

    @Test fun fullOnlyCaptionsAndSplitSurrogatesAreSupported() {
        val playback = LivePlayback("r2")
        assertTrue(playback.append("今天🌻", final = true))
        assertTrue(playback.pcm(sound(960)))
        assertTrue(playback.finish())
        assertEquals("今天🌻", playback.words)
        val split = LivePlayback("r3")
        split.append("今天🌻".dropLast(1))
        assertEquals("今天", split.words)
        split.append("🌻".takeLast(1))
        assertEquals("今天🌻", split.words)
        assertFalse(split.finish())
    }

    @Test fun mixedScriptCaptionsAdvanceWithVoicedSamplesAndStopDuringPauses() {
        val clock = PcmCaptionClock(streamingTranscript = true)
        val text = "Hello Sunaro, 早上好！"
        clock.feed(sound(24_000))
        clock.feed(ByteArray(24_000).toByteString())
        assertEquals("", clock.caption(text, 0))
        assertEquals("H", clock.caption(text, 1))
        val first = clock.caption(text, 24_000)
        assertTrue(first.startsWith("Hello Sunaro"))
        assertFalse(first == text)
        assertEquals(first, clock.caption(text, 30_000))
        clock.feed(sound(24_000))
        clock.finish()
        assertEquals(text, clock.caption(text, 60_000))
    }

    @Test fun earlyTranscriptDoesNotRaceAheadOfChineseSpeech() {
        val clock = PcmCaptionClock(streamingTranscript = true)
        clock.feed(sound(48_000))
        val words = "甲乙丙丁戊己庚辛壬癸"
        assertEquals("甲", clock.caption(words, 1))
        assertEquals("甲乙丙丁戊", clock.caption(words, 24_000))
        assertEquals("甲乙丙丁戊", clock.caption(words, 24_000))
        assertEquals(words, clock.caption(words, 48_000))
    }
}
