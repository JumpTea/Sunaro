// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import io.sunaro.app.R
import io.sunaro.app.core.voice.LiveSpeechPlan
import io.sunaro.app.core.voice.VoiceAudioRecorder
import io.sunaro.app.core.voice.VoiceLiveController
import kotlinx.coroutines.*
import java.util.Locale

/** One active voice loop. Its owner waits for capture and playback to finish before switching lenses. */
internal class NimCallAudio(
    private val context: Context,
    private val voice: VoiceLiveController,
    private val plan: LiveSpeechPlan?,
    private val speech: SpeechRoute,
    private val allowed: () -> Boolean,
    private val status: (Int) -> Unit,
    private val partial: (String) -> Unit,
    private val reply: (String) -> Unit,
    private val captions: (Boolean) -> Unit,
    private val level: (Float) -> Unit,
    private val answer: suspend (String) -> String?
) {
    suspend fun run(feedback: String?) {
        var engine: TextToSpeech? = null
        var preparing = true
        try {
            status(R.string.nim_dictation_wait)
            var silent = false
            if (plan?.speakOrigin == null) {
                val ready = CompletableDeferred<Int>()
                engine = TextToSpeech(context) { ready.complete(it) }
                silent = withTimeoutOrNull(4500) { ready.await() } != TextToSpeech.SUCCESS ||
                    !configureOfflineVoice(engine)
            }
            captions(silent)
            preparing = false
            var queued = feedback
            while (currentCoroutineContext().isActive && allowed()) {
                val text = queued ?: nextAnswer() ?: break
                queued = null
                if (text.isBlank()) continue
                if (!allowed()) break
                reply(text)
                if (silent) continue
                val spoken = VoiceLiveController.cleanForTts(text)
                if (spoken.isBlank()) continue
                status(R.string.nt_speaking)
                try {
                    withTimeout(120_000) { speak(spoken, engine) }
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    silent = true
                    captions(true)
                }
                delay(350)
            }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            reply("")
            status(if (preparing) R.string.nim_tts_missing else R.string.nt_call_failure)
        } finally {
            runCatching { engine?.stop() }
            runCatching { engine?.shutdown() }
        }
    }

    private fun configureOfflineVoice(engine: TextToSpeech): Boolean {
        val locale = if (speech.mandarin) Locale.SIMPLIFIED_CHINESE else Locale.getDefault()
        val voices = (listOfNotNull(engine.voice, engine.defaultVoice) + engine.voices.orEmpty())
            .distinctBy { it.name }
            .filter { !it.isNetworkConnectionRequired && it.locale.language == locale.language }
            .sortedByDescending { it.locale == locale }
        if (voices.none { engine.setVoice(it) == TextToSpeech.SUCCESS }) return false
        engine.setAudioAttributes(AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build())
        return true
    }

    private suspend fun nextAnswer(): String? {
        val job = currentCoroutineContext().job
        val heard = CompletableDeferred<Pair<String?, Int?>>()
        fun current() = job.isActive && !heard.isCompleted && allowed()
        val attempt = DictationListener(
            { if (current()) status(it) },
            { if (current()) partial(it) },
            { if (current()) level(it) }
        ) { words, issue -> heard.complete(words to issue) }
        val (words, issue) = try {
            attempt.start(context, speech)
            withTimeoutOrNull(if (speech.cloud != null) 70_000L else 30_000L) { heard.await() }
                ?: (null to R.string.nim_dictation_empty)
        } finally {
            level(0f)
            attempt.closeAndJoin()
        }
        job.ensureActive()
        if (issue == R.string.nim_dictation_empty) {
            delay(350)
            return ""
        }
        if (issue != null || words.isNullOrBlank() || words.length > 600) {
            status(issue ?: R.string.nim_dictation_failed)
            return null
        }
        return if (allowed()) answer(words) else null
    }

    private suspend fun speak(text: String, engine: TextToSpeech?) = coroutineScope {
        val finished = CompletableDeferred<Boolean>()
        if (engine == null) {
            val output = voice.nimSpeaker(requireNotNull(plan), allowed, callAudio = true)
            try {
                val playback = launch {
                    output.speak(text, {}) { finished.complete(false) }
                    finished.complete(true)
                }
                if (!finished.await()) playback.cancelAndJoin()
            } finally {
                output.close()
            }
        } else {
            val monitor = if (plan?.config?.fullDuplex == true) launch {
                delay(220)
                if (allowed()) VoiceAudioRecorder(context).monitorBargeIn({}) { finished.complete(false) }
            } else null
            try {
                engine.readAnswer(text, finished)
            } finally {
                engine.stop()
                monitor?.cancelAndJoin()
            }
        }
        Unit
    }
}
