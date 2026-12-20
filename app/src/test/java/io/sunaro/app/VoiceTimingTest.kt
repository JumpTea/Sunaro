// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.voice.VoiceAudioRecorder
import io.sunaro.app.core.voice.VoiceConfig
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceTimingTest {
    @Test fun pauseChoicePreservesLegacySetting() {
        assertEquals(680, VoiceConfig().endPauseMs)
        val old = Json.decodeFromString<VoiceConfig>("""{"vadSilenceMs":950}""")
        val quick = old.copy(quickReply = true)
        assertEquals(950, old.endPauseMs)
        assertEquals(500, quick.endPauseMs)
        assertEquals(950, quick.copy(quickReply = false).endPauseMs)
    }

    @Test fun trimOnlyExcessTrailingQuiet() {
        assertEquals(32000, VoiceAudioRecorder.payloadBytes(32000, 0))
        assertEquals(32000, VoiceAudioRecorder.payloadBytes(32000, 6400))
        assertEquals(16640, VoiceAudioRecorder.payloadBytes(32000, 21760))
        assertEquals(16000, VoiceAudioRecorder.payloadBytes(17000, 12000))
    }
}
