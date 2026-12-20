// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.voice.PcmCaptionClock
import io.sunaro.app.core.voice.captionAt
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test

class PlaybackCaptionsTest {
    private fun frames(n: Int, voiced: Boolean) =
        ByteArray(n * 2) { if (voiced && it % 2 == 1) -2 else 0 }.toByteString()

    @Test fun captionsExcludeBothLeadingSilenceAndInternalPause() {
        val clock = PcmCaptionClock()
        val text = "早上好呀"
        clock.feed(frames(4800, false))
        clock.feed(frames(9600, true))
        clock.feed(frames(12000, false))
        clock.feed(frames(9600, true))
        clock.finish()
        assertEquals("", clock.caption(text, 4800))
        assertEquals("早", clock.caption(text, 4801))
        assertEquals("早上", clock.caption(text, 14400))
        assertEquals("早上", clock.caption(text, 26400))
        assertEquals("早上好", clock.caption(text, 26401))
        assertEquals(text, clock.caption(text, 36000))
    }

    @Test fun packetBoundariesAndNetworkStallsDoNotAdvanceTheClock() {
        val clock = PcmCaptionClock()
        val text = "测试语音"
        clock.feed(frames(119, false))
        clock.feed(frames(4820, true))
        assertEquals("", clock.caption(text, 119))
        assertEquals("测", clock.caption(text, 120))
        assertEquals("测试", clock.caption(text, 4939))
        assertEquals("测试", clock.caption(text, 96000))
        clock.feed(frames(1200, true))
        clock.finish()
        assertEquals(text, clock.caption(text, 6139))
    }

    @Test fun finishingDuringAPauseDoesNotRevealTheNextPhrase() {
        val clock = PcmCaptionClock()
        val text = "第一句第二句"
        clock.feed(frames(4800, true))
        clock.feed(frames(9600, false))
        assertEquals("第", clock.caption(text, 5200))
        clock.feed(frames(4800, true))
        clock.finish()
        assertEquals("第", clock.caption(text, 12400))
        assertEquals(text, clock.caption(text, 19200))
    }

    @Test fun longSilenceCannotDisplayAModelReply() {
        val clock = PcmCaptionClock()
        clock.feed(frames(480 * 150, false))
        clock.finish()
        assertEquals("", clock.caption("测试", 72000))
    }

    @Test fun knownDurationWaitsForPlaybackAndPreservesSurrogatePairs() {
        assertEquals("", captionAt("你好", 0, 3000))
        assertEquals("你", captionAt("你好", 1500, 3000))
        assertEquals("你好", captionAt("你好", 3000, 3000))
        assertEquals("🌻", captionAt("🌻你好", 1, null))
    }
}
