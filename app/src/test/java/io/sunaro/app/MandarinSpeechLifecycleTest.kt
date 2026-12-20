// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.voice.AudioRecordGuard
import io.sunaro.app.core.voice.MandarinSpeech
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MandarinSpeechLifecycleTest {
    @Test fun cancellationStopsBlockingReadAndReleasesExactlyOnce() = runBlocking {
        val stopCount = AtomicInteger(0)
        val releaseCount = AtomicInteger(0)
        val readEntered = CompletableDeferred<Unit>()
        val readGate = CountDownLatch(1)
        val guard = AudioRecordGuard(
            stopAction = {
                stopCount.incrementAndGet()
                readGate.countDown()
            },
            releaseAction = { releaseCount.incrementAndGet() }
        )
        val recording = launch(Dispatchers.IO) {
            var hook: DisposableHandle? = null
            try {
                hook = guard.stopOnCancellation(currentCoroutineContext()[Job])
                readEntered.complete(Unit)
                // Simulates a blocking AudioRecord.read() that ignores coroutine cancellation.
                readGate.await(5, TimeUnit.SECONDS)
                currentCoroutineContext().ensureActive()
            } finally {
                hook?.dispose()
                guard.releaseOnce()
            }
        }

        withTimeout(5_000) {
            readEntered.await()
            recording.cancelAndJoin()
        }

        assertTrue(recording.isCancelled)
        assertEquals(1, stopCount.get())
        assertEquals(1, releaseCount.get())

        guard.releaseOnce()
        guard.stopOnce()
        guard.releaseOnce()
        assertEquals(1, stopCount.get())
        assertEquals(1, releaseCount.get())
    }

    @Test fun withTimeoutUnblocksBlockingCaptureAndReleasesExactlyOnce() = runBlocking {
        val stopCount = AtomicInteger(0)
        val releaseCount = AtomicInteger(0)
        val readGate = CountDownLatch(1)
        val guard = AudioRecordGuard(
            stopAction = {
                stopCount.incrementAndGet()
                readGate.countDown()
            },
            releaseAction = { releaseCount.incrementAndGet() }
        )
        val startedAt = System.nanoTime()
        val failure = runCatching {
            withTimeout(150) {
                var hook: DisposableHandle? = null
                try {
                    hook = guard.stopOnCancellation(currentCoroutineContext()[Job])
                    readGate.await(5, TimeUnit.SECONDS)
                    currentCoroutineContext().ensureActive()
                } finally {
                    hook?.dispose()
                    guard.releaseOnce()
                }
            }
        }.exceptionOrNull()
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000

        assertTrue(failure is TimeoutCancellationException)
        assertTrue("timeout took ${elapsedMs}ms", elapsedMs < 3_000)
        assertEquals(1, stopCount.get())
        assertEquals(1, releaseCount.get())
    }

    @Test fun concurrentStopAndReleaseCallbacksRunAtMostOnce() {
        val stopCount = AtomicInteger(0)
        val releaseCount = AtomicInteger(0)
        val guard = AudioRecordGuard(
            stopAction = {
                stopCount.incrementAndGet()
                Thread.sleep(10)
            },
            releaseAction = {
                releaseCount.incrementAndGet()
                Thread.sleep(10)
            }
        )
        val pool = Executors.newFixedThreadPool(8)
        try {
            val tasks = (0 until 64).map { index ->
                Callable {
                    if (index % 2 == 0) guard.releaseOnce() else guard.stopOnce()
                    if (index % 4 == 0) guard.releaseOnce()
                }
            }
            pool.invokeAll(tasks)
        } finally {
            pool.shutdownNow()
        }

        assertEquals(1, stopCount.get())
        assertEquals(1, releaseCount.get())
        guard.stopOnce()
        guard.releaseOnce()
        assertEquals(1, stopCount.get())
        assertEquals(1, releaseCount.get())
    }

    @Test fun releaseOnceStopsAnUnstoppedRecorderBeforeReleasing() {
        val events = mutableListOf<String>()
        val guard = AudioRecordGuard(
            stopAction = { events += "stop" },
            releaseAction = { events += "release" }
        )

        assertTrue(guard.releaseOnce())
        assertEquals(listOf("stop", "release"), events)

        guard.releaseOnce()
        guard.stopOnce()
        assertEquals(listOf("stop", "release"), events)
    }

    @Test fun releaseNowCanBeCalledRepeatedlyAndConcurrently() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            pool.invokeAll((0 until 32).map { Callable { MandarinSpeech.releaseNow() } })
        } finally {
            pool.shutdownNow()
        }
        MandarinSpeech.releaseNow()
    }
}
