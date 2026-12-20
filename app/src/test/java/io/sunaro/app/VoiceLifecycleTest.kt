// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.voice.VoiceFeedback
import io.sunaro.app.core.voice.VoiceLiveState
import io.sunaro.app.core.voice.VoicePermission
import io.sunaro.app.core.voice.VoicePermission.Action.*
import io.sunaro.app.core.voice.VoicePhase
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceLifecycleTest {
    @Test fun permissionDialogResumesOnceAndOnlyWhenStillAllowed() {
        val entry = VoicePermission(openOnEntry = true)
        assertEquals(REQUEST, entry.resume(false))
        entry.pause()
        assertEquals(NONE, entry.result(true))
        assertEquals(OPEN, entry.resume(true))
        assertEquals(NONE, entry.result(true))
        entry.pause()
        assertEquals(NONE, entry.resume(true))
        assertEquals(REQUEST, entry.request(false))
        entry.pause()
        assertEquals(NONE, entry.result(true))
        assertEquals(NONE, entry.resume(false))
    }

    @Test fun stopInvalidatesCameraAndMicrophoneGrantsOnEitherSideOfCallback() {
        for (early in listOf(true, false)) for (mic in listOf(true, false)) {
            val entry = VoicePermission(openOnEntry = mic)
            assertEquals(if (mic) REQUEST else NONE, entry.resume(false))
            if (!mic) assertEquals(REQUEST, entry.request(false))
            entry.pause()
            if (early) assertEquals(NONE, entry.result(true))
            entry.stop()
            assertEquals(NONE, entry.request(true))
            assertEquals(NONE, entry.resume(true))
            if (!early) assertEquals(NONE, entry.result(true))
            assertEquals(OPEN, entry.request(true))
        }
    }

    @Test fun deniedOrRepeatedPermissionIsNotRequestedAgainOnReturn() {
        val entry = VoicePermission(openOnEntry = true)
        assertEquals(REQUEST, entry.resume(false))
        assertEquals(NONE, entry.request(false))
        assertEquals(NONE, entry.result(false))
        entry.pause()
        assertEquals(NONE, entry.resume(false))
        assertEquals(REQUEST, entry.request(false))
        assertEquals(OPEN, entry.result(true))
        assertEquals(NONE, entry.result(true))
    }

    @Test fun oldCaptureAndPlaybackCannotOverwriteNewTranscriptOrLevel() {
        val state = MutableStateFlow(VoiceLiveState(VoicePhase.LISTENING))
        val job = Job()
        val old = VoiceFeedback(state, job, microphone = true)
        old.update { it.copy(userTranscript = "第一句") }
        assertEquals("第一句", state.value.userTranscript)
        state.value = state.value.copy(muted = true)
        old.update { error("muted") }
        job.cancel()
        val playback = Job()
        val audio = VoiceFeedback(state, playback)
        audio.update { it.copy(assistantTranscript = "继续播放") }
        assertEquals("继续播放", state.value.assistantTranscript)
        state.value = state.value.copy(paused = true)
        audio.update { error("paused") }
        playback.complete()
        val next = VoiceLiveState(VoicePhase.LISTENING, userTranscript = "第二句")
        state.value = next
        old.update { it.copy(micEnergy = 1f, userTranscript = "旧听写") }
        audio.update { it.copy(phase = VoicePhase.SPEAKING, assistantTranscript = "旧字幕") }
        assertEquals(next, state.value)
    }
}
