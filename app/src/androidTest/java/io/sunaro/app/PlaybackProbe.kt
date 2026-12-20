// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.*
import io.sunaro.app.core.evolution.*
import io.sunaro.app.core.session.*
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.bus.SignalBus
import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import io.sunaro.app.core.voice.PcmCaptionClock
import io.sunaro.app.core.voice.SpokenPrefix
import io.sunaro.app.core.voice.playPcm
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okio.ByteString

/** Exercise the production track with silent 24 kHz samples. No microphone or network. */
class PlaybackProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    private suspend fun measureIdleDreams(result: Bundle) {
        val temp = java.nio.file.Files.createTempDirectory(targetContext.cacheDir.toPath(), "idle").toFile()
        try {
            val store = JsonStore(temp)
            val memory = MemoryStore(store)
            val sessions = SessionRepository(store)
            val bus = SignalBus()
            val id = sessions.ensureActiveSession(SessionScope.MAIN, "样例").id
            sessions.saveLines(id, SessionScope.MAIN, listOf(ChatLine(role = ChatRole.USER, text = "我喜欢短句")))
            val dreamer = MemoryDreamer(memory, sessions, HabitLogStore(store, bus),
                BrainRouter(MimicBrain(), MimicBrain()), bus)
            dreamer.dream().getOrThrow()
            val version = memory.profile.value.version
            val start = android.os.Debug.threadCpuTimeNanos()
            repeat(24) { check(dreamer.dream("periodic").getOrThrow().mode == "SKIPPED") }
            val elapsed = android.os.Debug.threadCpuTimeNanos() - start
            check(version == memory.profile.value.version)
            result.putLong("idle24CpuUs", elapsed / 1000)
        } finally {
            temp.deleteRecursively()
        }
    }

    private suspend fun checkWavProgress(result: Bundle) {
        val wav = java.nio.ByteBuffer.allocate(32044).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(32036).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(32000)
        val player = io.sunaro.app.core.voice.SunaroNativeSpeech(targetContext)
        var previous = 0L
        var intermediate = false
        try {
            player.playSynthesizedBytes(wav.array(), "wav") { head, duration ->
                check(duration == 16000L && head >= previous)
                if (head in 1L until duration) intermediate = true
                previous = head
            }.getOrThrow()
            check(intermediate && previous >= 16000L)
            result.putString("wavProgress", "ok")
        } finally {
            player.releaseAll()
        }
    }

    override fun onStart() {
        val result = Bundle()
        val outcome = runCatching {
            check(targetContext.packageName == "io.sunaro.app.preview")
            runBlocking {
                withTimeout(20000) {
                    measureIdleDreams(result)
                    checkWavProgress(result)
                    val starts = mutableListOf<Long>()
                    val stops = mutableListOf<Long>()
                    val prefix = SpokenPrefix().apply { append("今天阳光很好。", true) }
                    val block = ByteString.of(*ByteArray(1920))
                    repeat(6) { index ->
                        val frames = Channel<ByteString>(32)
                        repeat(25) { frames.trySend(block) }
                        val first = CompletableDeferred<Long>()
                        var shown = ""
                        val begin = SystemClock.elapsedRealtime()
                        val job = launch {
                            playPcm(frames, prefix) {
                                check(it.startsWith(shown) && prefix.text.startsWith(it))
                                shown = it
                                first.complete(SystemClock.elapsedRealtime() - begin)
                            }
                        }
                        starts += first.await()
                        if (index == 0) {
                            frames.close()
                            job.join()
                            check(shown == prefix.text)
                        } else {
                            val cancel = SystemClock.elapsedRealtime()
                            job.cancelAndJoin()
                            stops += SystemClock.elapsedRealtime() - cancel
                        }
                        frames.cancel()
                    }
                    // Drive the real silent output with a separate synthetic timing envelope.
                    val clock = PcmCaptionClock()
                    val timing = ByteString.of(*ByteArray(1920) { if (it % 2 == 1) 2 else 0 })
                    val silent = Channel<ByteString>(32)
                    repeat(25) { i ->
                        clock.feed(if (i < 5 || i in 10..14) block else timing)
                        silent.trySend(block)
                    }
                    clock.finish()
                    silent.close()
                    val begin = SystemClock.elapsedRealtime()
                    var first = -1L
                    var shown = ""
                    playPcm(silent, prefix, clock) { text ->
                        if (first < 0) first = SystemClock.elapsedRealtime() - begin
                        check(text.startsWith(shown))
                        shown = text
                    }
                    check(first >= 190 && shown == prefix.text)
                    result.putString("delayedCaptionMs", first.toString())
                    result.putString("firstCaptionMs", starts.joinToString())
                    result.putString("cancelReleaseMs", stops.joinToString())
                }
            }
        }
        outcome.exceptionOrNull()?.let { result.putString("failure", it.javaClass.simpleName) }
        finish(if (outcome.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }
}
