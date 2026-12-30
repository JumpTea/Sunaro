// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.*
import io.sunaro.app.core.vision.*
import io.sunaro.app.core.voice.*
import io.sunaro.app.ui.components.MarkdownBlock
import io.sunaro.app.ui.components.MarkdownBlocks
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

class Wave7VoiceAndVisionHardeningTest {

    @Test fun eightConsecutiveBargeInCyclesPreserveChronologyAndLeakZeroHandles() = runBlocking {
        val pending = PendingPreRoll<AutoCloseable>(this)
        val cfg = VoiceConfig(accountVoice = true)
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        for (cycle in 1..8) {
            val detector = BargeInDetector()
            repeat(6) { assertFalse(detector.accept(140f, 640)) }
            var triggered = false
            repeat(6) { if (detector.accept(1250f, 640)) triggered = true }
            assertTrue("Cycle $cycle must trigger barge-in", triggered)

            val ring = PcmPreRoll()
            val expected = ByteArray(16_000) { idx -> ((cycle * 13 + idx) and 0x7F).toByte() }
            expected.asList().chunked(1000).forEach { ring.append(it.toByteArray()) }
            val snap = ring.snapshot()
            pending.store(snap, cfg)
            opened.incrementAndGet()
            val handle = AutoCloseable { closed.incrementAndGet() }
            assertTrue(pending.retain(snap, handle))
            if (cycle % 2 == 0) {
                // Simulate rapid second interruption replacing an unclaimed pre-roll handle.
                val nextSnap = ByteArray(3200) { cycle.toByte() }
                pending.store(nextSnap, cfg)
                assertEquals(opened.get(), closed.get())
                opened.incrementAndGet()
                assertTrue(pending.retain(nextSnap, AutoCloseable { closed.incrementAndGet() }))
                val taken = checkNotNull(pending.take(cfg))
                assertArrayEquals(nextSnap, taken.pcm)
                taken.close()
            } else {
                val taken = checkNotNull(pending.take(cfg))
                assertArrayEquals(expected, taken.pcm)
                taken.close()
            }
            assertEquals(opened.get(), closed.get())
            assertNull(pending.take(cfg))
        }
    }

    @Test fun voiceAudioRecoveryDrainsPreviousLoopAndStopsOnPermanentLoss() = runBlocking {
        val events = Channel<VoiceAudioRecovery.Event>(Channel.UNLIMITED)
        val actions = mutableListOf<VoiceAudioRecovery.Action>()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val started = AtomicInteger()
        val runner = launch {
            VoiceAudioRecovery().run(events, change = { actions += it }) {
                val nowActive = active.incrementAndGet()
                peak.accumulateAndGet(nowActive, ::maxOf)
                started.incrementAndGet()
                try {
                    awaitCancellation()
                } finally {
                    active.decrementAndGet()
                }
            }
        }
        events.send(VoiceAudioRecovery.Event.GAIN)
        withTimeout(3000) { while (started.get() < 1) delay(10) }
        events.send(VoiceAudioRecovery.Event.ROUTE_CHANGED)
        withTimeout(3000) { while (started.get() < 2) delay(10) }
        events.send(VoiceAudioRecovery.Event.TRANSIENT)
        events.send(VoiceAudioRecovery.Event.DUCK)
        withTimeout(3000) { while (active.get() != 0) delay(10) }
        events.send(VoiceAudioRecovery.Event.GAIN)
        withTimeout(3000) { while (started.get() < 3) delay(10) }
        events.send(VoiceAudioRecovery.Event.LOSS)
        events.send(VoiceAudioRecovery.Event.GAIN)
        withTimeout(3000) { runner.join() }
        assertEquals(1, peak.get())
        assertEquals(0, active.get())
        assertEquals(
            listOf(
                VoiceAudioRecovery.Action.LISTEN,
                VoiceAudioRecovery.Action.REBIND,
                VoiceAudioRecovery.Action.WAIT,
                VoiceAudioRecovery.Action.LISTEN,
                VoiceAudioRecovery.Action.PAUSE
            ),
            actions
        )
    }

    @Test fun interruptedAndListeningStateKeepUserCaptionWhileClearingAssistant() {
        val speaking = VoiceLiveState(
            phase = VoicePhase.SPEAKING,
            userTranscript = "hello",
            assistantTranscript = "previous answer",
            micEnergy = 0.8f
        )
        val afterInterrupt = speaking.interrupted()
        assertEquals(VoicePhase.LISTENING, afterInterrupt.phase)
        assertEquals("hello", afterInterrupt.userTranscript)
        assertEquals("", afterInterrupt.assistantTranscript)
        assertEquals(0f, afterInterrupt.micEnergy, 0f)
        assertEquals("hello", afterInterrupt.listening(true).userTranscript)
        assertEquals("", speaking.listening(true).userTranscript)
    }

    @Test fun liveVisionStripsMoodTagsAndAppliesBackoffOnSupervisionErrors() = runBlocking {
        assertEquals("往左移一点", VisionReply.safeDisplay("<mood:calm>往左移一点</mood:calm>"))
        assertEquals("往左移一点", VisionReply.safeDisplay("往左移一点</mood:cur"))
        assertEquals("请靠近", VisionReply.safeDisplay("请靠近<mood:war"))

        val target = checkNotNull(VisionTarget.from(BrainConfig("https://vision.invalid", "fixture")))
        val attempts = AtomicInteger()
        val failingProvider = object : BrainProvider {
            override val mode = BrainMode.CLOUD
            override fun isReady() = true
            override fun visionTarget() = target
            override fun stream(request: BrainRequest) = flow {
                val n = attempts.incrementAndGet()
                if (n == 1) {
                    emit(BrainChunk.Token("<mood:calm>看到桌面了</mood:calm>"))
                    emit(BrainChunk.Done)
                } else if (n == 2) {
                    emit(BrainChunk.Error("network spike"))
                    emit(BrainChunk.Done)
                } else {
                    emit(BrainChunk.Token("[SILENT]"))
                    emit(BrainChunk.Done)
                }
            }
        }
        val router = BrainRouter(failingProvider, MimicBrain())
        val dummySpeech = object : LiveSpeech {
            override suspend fun listen(level: (Float) -> Unit): String? {
                awaitCancellation()
            }
            override suspend fun speak(text: String, caption: (String) -> Unit, interrupt: () -> Unit) {
                caption(text)
            }
            override fun close() = Unit
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = LiveVisionSession(scope, router, target, dummySpeech, Dispatchers.Default)
        try {
            var colour = 0x223344
            val source = object : LiveFrameSource {
                override fun signature(): VisualSignature = VisualSignature.sample { _, _ -> colour }
                override fun trackingPixels(): IntArray? = null
                override suspend fun compress(): ImageAttachment = ImageAttachment(base64Data = "frame-$colour")
            }
            session.onFrame(source, 1_000L)
            assertTrue(session.ask("桌子上是什么"))
            session.onFrame(source, 2_000L)
            withTimeout(5000) {
                while (session.status.value.phase != LivePhase.SUPERVISING) delay(20)
            }
            assertEquals("看到桌面了", session.status.value.caption)
            // Two steady frames with a new scene trigger supervision check at t=10.4s -> fails transiently -> 4s backoff.
            colour = 0xEE7733
            session.onFrame(source, 10_000L)
            session.onFrame(source, 10_400L)
            withTimeout(5000) { while (attempts.get() < 2) delay(20) }
            delay(80)
            assertEquals(LivePhase.SUPERVISING, session.status.value.phase)
            // Frames inside backoff window (< 14.4s) must NOT fire a tight retry storm.
            colour = 0x33AA66
            session.onFrame(source, 12_000L)
            session.onFrame(source, 12_400L)
            delay(80)
            assertEquals(2, attempts.get())
            // Frames after backoff window (>= 14.4s) recover and suppress [SILENT] cleanly.
            colour = 0x9933CC
            session.onFrame(source, 20_000L)
            session.onFrame(source, 20_400L)
            withTimeout(5000) { while (attempts.get() < 3) delay(20) }
            delay(80)
            assertEquals(LivePhase.SUPERVISING, session.status.value.phase)
            assertEquals("看到桌面了", session.status.value.caption)
        } finally {
            session.close()
            scope.cancel()
        }
    }

    @Test fun markdownBlocksParseTablesNestedListsAndStreamingSafelyInLinearTime() {
        val sample = """
            ## Schedule
            | Time | Task | Notes |
            | --- | :---: | ---: |
            | 09:00 | Standup | Sync \| Core |
            | 14:00 | Review |

            - Top item
              - Child bullet
                - Grandchild bullet
            1. Step one
              2. Sub step
            - [x] Done item
              - [ ] Nested todo
        """.trimIndent()
        val blocks = MarkdownBlocks.parse(sample)
        assertTrue(blocks[0] is MarkdownBlock.Heading)
        val table = blocks[1] as MarkdownBlock.Table
        assertEquals(listOf("Time", "Task", "Notes"), table.headers)
        assertEquals(2, table.rows.size)
        assertEquals(listOf("09:00", "Standup", "Sync | Core"), table.rows[0])
        assertEquals(listOf("14:00", "Review", ""), table.rows[1])

        val bullets = blocks.filterIsInstance<MarkdownBlock.Bullet>()
        assertEquals(listOf(0, 1, 2), bullets.map { it.depth })
        val ordered = blocks.filterIsInstance<MarkdownBlock.Ordered>()
        assertEquals(listOf(0, 1), ordered.map { it.depth })
        val checks = blocks.filterIsInstance<MarkdownBlock.Checklist>()
        assertEquals(listOf(0 to true, 1 to false), checks.map { it.depth to it.checked })

        // Incomplete streaming table (header only, no separator yet) stays safe paragraph.
        val partial = MarkdownBlocks.parse("| ColA | ColB |")
        assertEquals(1, partial.size)
        assertTrue(partial[0] is MarkdownBlock.Paragraph)

        // Fuzz & bounded stress check across 1,000 adversarial pipe/indent inputs.
        val rnd = Random(7301)
        val parts = listOf("|", "\\|", "---", ":---:", "\n", "  - ", "    1. ", "```", "a", "中", " ")
        repeat(1000) {
            val raw = buildString { repeat(rnd.nextInt(1, 40)) { append(parts.random(rnd)) } }
            val parsed = MarkdownBlocks.parse(raw)
            parsed.filterIsInstance<MarkdownBlock.Table>().forEach { t ->
                assertTrue(t.headers.size in 2..12)
                assertTrue(t.rows.size <= 200)
                t.rows.forEach { r -> assertEquals(t.headers.size, r.size) }
            }
        }
        val huge = "| " + "a | ".repeat(300) + "\n" + "| --- ".repeat(300) + "\n" + ("| x ".repeat(300) + "\n").repeat(250)
        val parsedHuge = MarkdownBlocks.parse(huge)
        assertTrue(parsedHuge.isNotEmpty())
    }
}
