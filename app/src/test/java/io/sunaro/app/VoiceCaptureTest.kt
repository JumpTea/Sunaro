// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.voice.BargeInDetector
import io.sunaro.app.core.voice.VoiceCapture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class VoiceCaptureTest {
    @Test fun muteCancelsListeningBeforeAnotherTurn() = runBlocking {
        withTimeout(3000) {
            val mic = VoiceCapture()
            val started = CompletableDeferred<Unit>()
            var released = false
            val turn = async {
                mic.listen({ true }) {
                    started.complete(Unit)
                    try { awaitCancellation() } finally { released = true }
                }
            }
            started.await()
            mic.cancel()
            assertNull(turn.await())
            assertTrue(released)
            assertNull(mic.listen({ false }) { error("muted") })
            assertEquals("new", mic.listen({ true }) { "new" })
        }
    }

    @Test fun cancellationDoesNotResumeTheSessionOrDeliverStaleText() = runBlocking {
        withTimeout(3000) {
            val mic = VoiceCapture()
            val started = CompletableDeferred<Unit>()
            val session = async {
                mic.listen({ true }) {
                    started.complete(Unit)
                    awaitCancellation()
                }
                error("session must not resume")
            }
            started.await()
            session.cancelAndJoin()
            assertTrue(session.isCancelled)
            var allowed = true
            assertNull(mic.listen({ allowed }) { allowed = false; "discard" })
        }
    }

    @Test fun interruptionCountsSpeechSamplesAcrossShortFramesAndResetsAfterLongSilence() {
        val detector = BargeInDetector()
        repeat(4) { assertFalse(detector.accept(2000f, 640)) }
        assertFalse(detector.accept(80f, 1281))
        repeat(8) { assertFalse(detector.accept(2000f, 320)) }
        assertFalse(detector.accept(2000f, 319))
        assertTrue(detector.accept(2000f, 1))
    }
}
