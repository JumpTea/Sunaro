// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import io.sunaro.app.core.brain.ImageAttachment
import io.sunaro.app.core.vision.LiveFrameSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveFramesTest {
    private val camera = CallState("id", CallRole.CHAT, "session", true, true, true, phase = CallPhase.LISTENING)
    private val state = MutableStateFlow<CallState?>(camera)
    private var allowed = true
    private var now = 2_000L
    private var accept = true
    private val sent = mutableListOf<Long>()
    private var misses = 0

    private fun lens(image: String = "AQID", wait: suspend () -> Unit = {}) = object : LiveFrameSource {
        override fun signature() = null
        override suspend fun compress(): ImageAttachment? {
            wait()
            return image.takeIf(String::isNotEmpty)?.let { ImageAttachment(base64Data = it) }
        }
    }

    private fun frames(scope: kotlinx.coroutines.CoroutineScope) =
        LiveFrames(scope, "id", state, { allowed }, { _, at -> sent.add(at); accept }, { misses++ }, { now })

    @Test fun originalTimeAndSourceStayBoundThroughCompressionAndAccessChanges() = runTest {
        val views = frames(this)
        views.screen("id", byteArrayOf(1), now)
        views.camera("old", lens(), now)
        views.camera("id", lens(), now + 1)
        views.camera("id", lens(), now - 1_501)
        runCurrent()
        assertTrue(sent.isEmpty())
        views.camera("id", lens(), now)
        runCurrent()
        assertEquals(listOf(now), sent)
        val sample = requireNotNull(views.sample())
        assertFalse(sample.screen)
        assertTrue(sample.current())
        state.value = camera.copy(sharing = true, camera = false)
        assertFalse(sample.current())
        assertNull(views.sample())
        views.reset()
        state.value = camera
        assertFalse(sample.current())
        views.camera("id", lens(), now)
        runCurrent()
        now += 1501
        assertNull(views.sample())
        views.camera("id", lens(), now)
        runCurrent()
        val current = requireNotNull(views.sample())
        allowed = false
        assertFalse(current.current())
        assertNull(views.sample())
    }

    @Test fun changingSourceDuringEncodeOrWaitingTooLongNeverPublishes() = runTest {
        val views = frames(this)
        val gate = CompletableDeferred<Unit>()
        views.camera("id", lens { gate.await() }, now)
        runCurrent()
        views.reset()
        gate.complete(Unit)
        runCurrent()
        assertTrue(sent.isEmpty())
        views.camera("id", lens { now += 1_501 }, now)
        runCurrent()
        assertTrue(sent.isEmpty())
        state.value = camera.copy(camera = false, sharing = true)
        views.screen("id", byteArrayOf(1), now - 1_501)
        runCurrent()
        assertNull(views.sample())
        assertTrue(sent.isEmpty())
    }

    @Test fun screenBytesAreWipedEvenOnRateLimitOrCancellationBeforeCompression() = runTest {
        val views = frames(this)
        state.value = camera.copy(camera = false, sharing = true)
        val image = byteArrayOf(1, 2, 3)
        val copy = image.copyOf()
        val rejected = image.copyOf()
        views.screen("id", image, now)
        views.screen("id", rejected, now)
        assertArrayEquals(ByteArray(3), rejected)
        views.reset()
        runCurrent()
        assertArrayEquals(ByteArray(3), image)
        views.screen("late", copy, now)
        assertArrayEquals(ByteArray(3), copy)
        assertTrue(sent.isEmpty())
    }

    @Test fun rejectedFirstFrameRetriesPromptlyButAnInvalidFrameRevokesItsPredecessor() = runTest {
        val views = frames(this)
        accept = false
        views.camera("id", lens(), now)
        runCurrent()
        assertNull(views.sample())
        accept = true
        now += 250
        views.camera("id", lens(), now)
        runCurrent()
        val ready = requireNotNull(views.sample())
        assertEquals(listOf(2000L, 2250L), sent)
        repeat(2) {
            now += 1000
            views.camera("id", lens(""), now)
            runCurrent()
            assertNull(views.sample())
            assertFalse(ready.current())
        }
        assertEquals(1, misses)
    }
}
