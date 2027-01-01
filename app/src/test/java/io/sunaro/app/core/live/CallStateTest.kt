// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import org.junit.Assert.*
import org.junit.Test

class CallStateTest {
    @Test fun leavingAppStopsLensLockForgetsScreenAndOnlyAudioCanResume() {
        for (role in CallRole.entries) for (muted in listOf(true, false)) {
            val state = CallState("one", role, "owner", true, true, true,
                phase = CallPhase.LISTENING, startedAt = 22L, muted = muted, caption = "Private")
            assertTrue(state.acceptFrame("one", false))
            assertFalse(state.acceptFrame("stale", false))
            val out = state.background()
            assertTrue(out.connected)
            assertTrue(out.videoPaused)
            val shared = out.copy(sharing = true)
            assertTrue(shared.acceptFrame("one", true))
            val lock = shared.lock()
            assertFalse(lock.acceptFrame("one", true))
            assertFalse(lock.connected)
            assertTrue(lock.caption.isBlank())
            val resumed = lock.unlock()
            assertFalse(resumed.sharing)
            assertFalse(resumed.camera)
            assertEquals(muted, resumed.muted)
            assertEquals(22L, resumed.startedAt)
            assertEquals(CallPhase.CONNECTING, resumed.phase)
        }
    }
}
