// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.*
import io.sunaro.app.core.vision.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveVisionSessionTest {
    private class Fixture(val env: TestScope) : BrainProvider, LiveFrameSource {
        val requests = mutableListOf<BrainRequest>()
        var selected: VisionTarget? = VisionTarget.from(BrainConfig("https://vision.invalid", "fixture"))
        override val mode = BrainMode.CLOUD
        var allow = true
        var delayMs = 0L
        var fails = false
        var done = true
        var decode = true
        var blocked = false
        var response = "桌上有一张蓝色卡片。"
        var colour = 0x332299
        var decoded = 0
        var sampled = 0
        var frame = 0
        var cancelled = 0
        var active = 0
        var peak = 0
        override fun isReady() = selected != null
        override fun visionTarget() = selected
        override fun stream(request: BrainRequest) = flow {
            try {
                requests += request
                active++
                peak = maxOf(peak, active)
                delay(delayMs)
                emit(BrainChunk.Token(response))
                if (fails) emit(BrainChunk.Error("test"))
                if (done) emit(BrainChunk.Done)
            } catch (e: CancellationException) {
                cancelled++
                throw e
            } finally { active-- }
        }

        override fun signature(): VisualSignature {
            sampled++
            return VisualSignature.sample { _, _ -> colour }
        }
        override suspend fun compress(): ImageAttachment? {
            decoded++
            if (blocked) delay(1_000)
            return if (decode) ImageAttachment(base64Data = "frame-$frame") else null
        }

        fun start(speech: LiveSpeech? = null) = LiveVisionSession(
            env.backgroundScope, BrainRouter(this, MimicBrain()), checkNotNull(selected),
            speech, StandardTestDispatcher(env.testScheduler)
        ) { allow }

        fun LiveVisionSession.frame(at: Long) {
            frame++
            onFrame(this@Fixture, at)
            env.runCurrent()
        }
    }

    @Test fun stepsAndPinnedFrameRemainSeparateAcrossNewObservations() = runTest {
        with(Fixture(this)) {
            val live = start()
            live.frame(0)
            live.frame(300)
            live.pinLatest(true, 0)
            assertNull(live.status.value.pinnedAt)
            live.pinLatest(true)
            assertEquals(1, live.status.value.pinnedAt)
            colour = 0xee7733
            response = "换成橙色"
            live.frame(1800)
            live.frame(2120)
            live.ask("刚才发生了什么")
            live.frame(2300)
            val turn = requests.last().turns.last()
            assertEquals(1, turn.images.size)
            assertTrue(turn.content.indexOf("蓝色") in 0 until turn.content.indexOf("橙色"))
            repeat(2) {
                live.ask("对比锁定画面")
                live.frame(2400L + it * 100)
                assertEquals("frame-2", requests.last().turns.last().images.first().base64Data)
                assertTrue(requests.last().compareFrames)
            }
            live.pinLatest(false)
            live.ask("对比锁定画面")
            live.frame(3000)
            assertFalse(requests.last().compareFrames)
            live.close()
            assertNull(live.status.value.pinnedAt)
        }
    }

    private class Audio : LiveSpeech {
        val utterances = Channel<String>(Channel.UNLIMITED)
        val spoken = mutableListOf<String>()
        val meters = mutableListOf<(Float) -> Unit>()
        var subtitle: ((String) -> Unit)? = null
        var listeners = 0
        var released = 0
        var cut: (() -> Unit)? = null
        var fail = false
        var reading = 0
        override suspend fun listen(level: (Float) -> Unit): String {
            listeners++
            meters += level
            try { return utterances.receive() } finally { listeners-- }
        }
        override suspend fun speak(text: String, caption: (String) -> Unit, interrupt: () -> Unit) {
            spoken += text
            if (fail) error("offline")
            cut = interrupt
            subtitle = caption
            caption(text.take(3))
            reading++
            try { delay(2000) } finally { reading-- }
        }
        override fun close() { released++ }
    }

    @Test fun withdrawnApprovalStopsPendingObservationAndSpeechBeforeAnotherFrameIsSent() = runTest {
        for (reading in listOf(false, true)) with(Fixture(this)) {
            val mic = Audio()
            val live = start(mic)
            if (reading) live.ask("读一行") else delayMs = 8_000
            live.frame(0)
            live.frame(300)
            assertEquals(if (reading) LivePhase.SPEAKING else LivePhase.DESCRIBING, live.status.value.phase)
            allow = false
            live.frame(610)
            assertEquals(LiveFault.DESTINATION, live.status.value.fault)
            assertEquals(0, active + mic.reading + mic.listeners)
            assertEquals(1, mic.released)
            allow = true
            mic.subtitle?.invoke("旧字幕")
            mic.cut?.invoke()
            live.frame(1500)
            assertEquals(LivePhase.ENDED, live.status.value.phase)
            assertEquals("", live.status.value.caption)
            assertEquals(1, requests.size)
        }
    }

    @Test fun expiredListeningCallbacksAndPlaybackCannotDisturbNewCapture() = runTest {
        with(Fixture(this)) {
            val mic = Audio()
            val live = start(mic)
            live.frame(0)
            val first = mic.meters.single()
            mic.utterances.trySend("")
            advanceTimeBy(230)
            assertEquals(2, mic.meters.size)
            mic.meters.last()(0.6f)
            first(0.8f)
            assertEquals(0.6f, live.status.value.level)
            mic.utterances.trySend("读一行")
            runCurrent()
            live.frame(300)
            advanceTimeBy(2100)
            mic.meters.last()(0.7f)
            mic.cut!!.invoke()
            mic.subtitle!!.invoke("过期字幕")
            runCurrent()
            assertEquals(0.7f, live.status.value.level)
            assertEquals(response, live.status.value.caption)
            live.close()
            mic.meters.last()(0.9f)
            assertEquals(0f, live.status.value.level)
        }
    }

    @Test fun parentCancellationReleasesCaptureAndClearsPreviewEvenWithoutNextFrame() = runTest {
        with(Fixture(this)) {
            val mic = Audio()
            val host = CoroutineScope(env.backgroundScope.coroutineContext + Job())
            val live = LiveVisionSession(host, BrainRouter(this, MimicBrain()), checkNotNull(selected),
                mic, StandardTestDispatcher(env.testScheduler))
            live.frame(0)
            live.frame(300)
            assertTrue(live.status.value.caption.isNotEmpty())
            host.cancel()
            runCurrent()
            assertEquals(LivePhase.ENDED, live.status.value.phase)
            assertEquals(0, mic.listeners)
            assertEquals("", live.status.value.caption)
            live.close()
            assertEquals(1, mic.released)
        }
    }

    @Test fun noCaptureBeforeStartNoHistoryAfterCloseAndOnlyCurrentFrameTransmitted() = runTest {
        with(Fixture(this)) {
            val live = start()
            assertEquals(0, sampled)
            live.frame(0)
            live.frame(330)
            repeat(1200) { live.frame(it * 30L + 360) }
            assertEquals(1, requests.size)
            assertEquals(1, decoded)
            assertTrue(sampled <= 123)
            assertTrue(live.ask("  那是什么？ "))
            live.frame(36_600)
            val followup = requests.last()
            assertEquals(BrainPurpose.LIVE_VISION, followup.purpose)
            assertEquals(2, followup.turns.size)
            assertTrue(followup.turns.last().content.contains("那是什么？"))
            assertTrue(followup.turns.last().content.contains(response))
            assertEquals("frame-$frame", followup.turns.last().images.single().base64Data)
            assertEquals(1, followup.turns.flatMap { it.images }.size)
            assertEquals(2, live.status.value.requests)
            live.close()
            assertEquals("", live.status.value.caption)
            assertEquals("", live.status.value.question)
            assertFalse(live.ask("test"))
            live.frame(40_000)
            assertEquals(2, requests.size)
        }
    }

    @Test fun sustainedChangesCoalesceAndQuestionsSupersedeOutdatedScene() = runTest {
        with(Fixture(this)) {
            delayMs = 8_000
            val live = start()
            live.frame(0)
            live.frame(300)
            repeat(80) { colour += 16; live.frame(800L + it * 100) }
            assertEquals(1, decoded)
            live.ask("之前的题")
            live.ask("请读最上面一行")
            delayMs = 0
            live.frame(8900)
            assertEquals(2, requests.size)
            assertEquals(1, cancelled)
            assertEquals(1, peak)
            assertEquals("请读最上面一行", live.status.value.question)
            assertFalse(requests.last().turns.last().content.contains("之前的题"))
            assertEquals(response, live.status.value.caption)
            assertEquals(LivePhase.WATCHING, live.status.value.phase)
            live.close()
        }
    }

    @Test fun changedSceneDoesNotInheritStaleCaptionOrPrompt() = runTest {
        with(Fixture(this)) {
            val live = start()
            live.frame(0)
            live.frame(300)
            val first = live.status.value.caption
            colour = 0xa95566
            response = "NO_CHANGE"
            live.frame(1900)
            live.frame(2200)
            assertTrue(first.isNotBlank())
            assertFalse(requests.last().turns.last().content.contains(first))
            assertEquals("", live.status.value.caption)
            colour = 0xccffff
            response = "有一只橘猫。"
            live.frame(4000)
            live.frame(4300)
            assertEquals(3, requests.size)
            assertEquals(response, live.status.value.caption)
            live.close()
        }
    }

    @Test fun automaticObservationIsIndependentButFollowUpUsesLatestScene() = runTest {
        with(Fixture(this)) {
            val live = start()
            response = "左蓝右黄"
            live.frame(0)
            live.frame(300)
            colour = 0xcc3344
            response = "左蓝右红"
            delayMs = 120
            live.frame(1900)
            live.frame(2200)
            assertEquals("", live.status.value.caption)
            assertEquals(requests.first().turns.last().content, requests.last().turns.last().content)
            assertEquals(1, requests.last().turns.last().images.size)
            advanceTimeBy(121)
            assertEquals("左蓝右红", live.status.value.caption)
            live.ask("那右边呢")
            live.frame(2500)
            val prompt = requests.last().turns.last().content
            assertTrue(prompt.contains("左蓝右红"))
            assertFalse(prompt.contains("左蓝右黄"))
            live.close()
        }
    }

    @Test fun changesBeforeOrWhileEncodingFailClosed() = runTest {
        with(Fixture(this)) {
            val live = start()
            blocked = true
            live.frame(0)
            live.frame(330)
            allow = false
            advanceTimeBy(1100)
            assertEquals(LiveFault.DESTINATION, live.status.value.fault)
            allow = true
            val second = start()
            selected = null
            second.frame(0)
            assertEquals(LiveFault.DESTINATION, second.status.value.fault)
            assertTrue(requests.isEmpty())
        }
    }

    @Test fun timeoutDisconnectOrPartialAnswerStopWithoutRetry() = runTest {
        for (fault in listOf(LiveFault.RESPONSE, LiveFault.TIMEOUT, LiveFault.CAMERA)) with(Fixture(this)) {
            delayMs = if (fault == LiveFault.TIMEOUT) 30_000 else 0
            decode = fault != LiveFault.CAMERA
            done = false
            val live = start()
            live.frame(0)
            live.frame(360)
            advanceTimeBy(25_000)
            live.frame(28_000)
            assertEquals(fault, live.status.value.fault)
            assertTrue(requests.size <= 1)
            assertEquals(0, active)
        }
    }

    @Test fun speechQuestionsOnlyAreReadAndCanBeInterruptedWhileWatching() = runTest {
        with(Fixture(this)) {
            val mic = Audio()
            val live = start(mic)
            live.frame(0)
            live.frame(300)
            assertTrue(mic.spoken.isEmpty())
            assertEquals(1, mic.listeners)
            mic.utterances.trySend("这是什么颜色")
            runCurrent()
            live.frame(361)
            assertEquals(0, mic.listeners)
            assertEquals(1, mic.reading)
            assertEquals(response.take(3), live.status.value.caption)
            assertEquals(LivePhase.SPEAKING, live.status.value.phase)
            mic.cut!!.invoke()
            runCurrent()
            assertEquals(0, mic.reading)
            assertEquals(1, mic.listeners)
            live.toggleMute()
            runCurrent()
            assertEquals(0, mic.listeners)
            live.ask("继续")
            live.frame(430)
            assertEquals(1, mic.spoken.size)
            assertEquals(response, live.status.value.caption)
            live.close()
            live.close()
            assertEquals(1, mic.released)
        }
    }

    @Test fun ttsFailureMutesWithoutChangingProviderOrLosingAnswer() = runTest {
        with(Fixture(this)) {
            val live = start(Audio().apply { fail = true })
            live.frame(0)
            live.ask("读这一行")
            live.frame(50)
            assertEquals(LiveFault.SPEECH, live.status.value.voiceFault)
            assertTrue(live.status.value.muted)
            assertEquals(response, live.status.value.caption)
            live.close()
        }
    }
    @Test fun comparisonUsesEarlierThenCurrentEvenAfterAutomaticObservation() = runTest {
        with(Fixture(this)) {
            val live = start()
            live.frame(0)
            live.frame(300)
            colour = 0xee7733
            live.frame(1800)
            live.frame(2120)
            live.ask("跟刚才比有什么变化")
            live.frame(2300)
            val pair = requests.last()
            assertTrue(pair.compareFrames && pair.validVisionTurn())
            assertEquals(listOf("frame-2", "frame-5"), pair.turns.last().images.map { it.base64Data })
            assertEquals(4, live.status.value.images)
            live.ask("不用比较，就读现在的文字")
            live.frame(2400)
            assertEquals(1, requests.last().turns.last().images.size)
            live.close()
            val fresh = start()
            fresh.ask("跟刚才比有什么变化")
            fresh.frame(3000)
            assertFalse(requests.last().compareFrames)
            assertTrue("没有可供比对" in requests.last().turns.last().content)
            fresh.close()
        }
    }

    @Test fun archiveSelectionUsedOnceAndNeverOnSupersededQuestion() = runTest {
        with(Fixture(this)) {
            fun approved() = LiveVisionSession(
                env.backgroundScope, BrainRouter(this, MimicBrain()), checkNotNull(selected),
                worker = StandardTestDispatcher(env.testScheduler),
                compare = ImageAttachment(base64Data = "history") to "请对比"
            )
            val live = approved()
            live.frame(0)
            assertEquals(listOf("history", "frame-1"), requests.single().turns.last().images.map { it.base64Data })
            live.ask("这是什么")
            live.frame(100)
            assertEquals(1, requests.last().turns.last().images.size)
            live.close()
            val changed = approved()
            changed.ask("只看现在")
            changed.frame(200)
            assertEquals("frame-3", requests.last().turns.last().images.single().base64Data)
            changed.close()
        }
    }
}
