// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vision

import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ConversationEngine
import io.sunaro.app.core.brain.ImageAttachment
import io.sunaro.app.core.session.LiveRecording
import io.sunaro.app.core.brain.VisionTarget
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class LivePhase { STARTING, WATCHING, DESCRIBING, ANSWERING, SPEAKING, ENDED }
internal enum class LiveFault { CAMERA, DESTINATION, RESPONSE, TIMEOUT, MICROPHONE, SPEECH }

internal data class LiveStatus(
    val phase: LivePhase = LivePhase.STARTING,
    val question: String = "",
    val caption: String = "",
    val requests: Int = 0,
    val images: Int = 0,
    val pinnedAt: Int? = null,
    val muted: Boolean = true,
    val voiceFault: LiveFault? = null,
    val fault: LiveFault? = null,
    val level: Float = 0f
)

/** No recorder or playback is created unless voice was included in the review. */
internal interface LiveSpeech {
    suspend fun listen(level: (Float) -> Unit): String?
    suspend fun speak(text: String, caption: (String) -> Unit, interrupt: () -> Unit)
    fun close()
}

/** One foreground approval. A historical pair is consumed once, on the first actual request. */
internal class LiveVisionSession(
    parent: CoroutineScope,
    private val router: BrainRouter,
    private val target: VisionTarget,
    private val speech: LiveSpeech? = null,
    worker: CoroutineDispatcher = Dispatchers.Default,
    private val conversation: ConversationEngine? = null,
    private val recording: LiveRecording? = null,
    compare: Pair<ImageAttachment, String>? = null,
    private val stillAllowed: () -> Boolean = { true }
) {
    private val life = SupervisorJob(parent.coroutineContext[Job])
    private val scope = CoroutineScope(parent.coroutineContext + life)
    val focus = LiveFocus()
    private val sequence = SceneSequence()
    private val gate = LiveFrameGate()
    private val reply = VisionReply(router, worker)
    private val network = Mutex()
    private val audio = Mutex()
    private val _status = MutableStateFlow(LiveStatus(muted = speech == null))
    val status = _status.asStateFlow()
    @Volatile private var current: Job? = null
    @Volatile private var listening: Job? = null
    private val sessionId = conversation?.activeSessionId?.value.orEmpty()
    private val comparison = LiveComparison(compare?.first)
    @Volatile private var awaitingReference = compare != null
    @Volatile private var pending = compare?.second
    @Volatile private var context: VisionContext? = null
    @Volatile private var epoch = 0
    @Volatile private var closed = false
    @Volatile private var nextReview = 0L

    init {
        life.invokeOnCompletion { close() }
    }

    fun onFrame(source: LiveFrameSource, now: Long) {
        if (!life.isActive || closed) return
        // A pending request or playback can last many seconds. Recheck on preview samples, not every frame.
        val question = pending
        val due = current == null && gate.isDue(now, question != null)
        if (due || reached(now, nextReview)) {
            if (!allowed()) return close(LiveFault.DESTINATION)
            nextReview = advance(now, LiveFrameGate.SAMPLE_MS)
        }
        if (_status.value.phase == LivePhase.STARTING) {
            _status.update { it.copy(phase = LivePhase.WATCHING) }
            startListening()
        }
        focus.sample(now) {
            if (stillAllowed()) source.trackingPixels() else null
        }
        if (!due || question != pending || closed) return
        val signature = source.signature() ?: return close(LiveFault.CAMERA)
        if (!gate.accept(now, signature, question != null)) return
        pending = null
        val ticket = ++epoch
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                network.withLock {
                    ensureActive()
                    if (!allowed()) return@launch close(LiveFault.DESTINATION)
                    val image = source.compress() ?: return@launch close(LiveFault.CAMERA)
                    ensureActive()
                    if (!allowed()) return@launch close(LiveFault.DESTINATION)
                    val reference = comparison.select(question, signature)
                    comparison.sent(image, signature, question != null)
                    awaitingReference = false
                    val history = question?.let { conversation?.liveContext(sessionId, it) }.orEmpty()
                    val respond = question?.let { conversation?.beginVisualQuestion(sessionId, it) }
                    val saveCaption = recording?.frame(image, question)
                    _status.update {
                        it.copy(requests = it.requests + 1, question = question.orEmpty(), caption = "",
                            images = it.images + if (reference == null) 1 else 2,
                            phase = if (question == null) LivePhase.DESCRIBING else LivePhase.ANSWERING)
                    }
                    val readAnswer = question != null && speech != null && !_status.value.muted
                    val steps = if (reference == null && question != null) sequence.forQuestion(question) else ""
                    val answer = reply.observe(target, image, question, context, reference, history, steps) { text ->
                        if (!readAnswer && ticket == epoch) _status.update { it.copy(caption = text) }
                    }
                    ensureActive()
                    if (!allowed()) return@launch close(LiveFault.DESTINATION)
                    if (answer == null) context = null
                    if (answer != null) {
                        saveCaption?.invoke(answer)
                        respond?.invoke(answer)
                        context = VisionContext(question.orEmpty(), answer)
                        if (question == null) sequence.add(now, answer)
                        if (readAnswer && !_status.value.muted) speak(answer, ticket)
                        if (ticket == epoch) _status.update { it.copy(caption = answer) }
                    }
                }
            } catch (_: TimeoutCancellationException) {
                if (ticket == epoch) close(LiveFault.TIMEOUT)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (ticket == epoch) close(LiveFault.RESPONSE)
            } finally {
                if (ticket == epoch && !closed) {
                    current = null
                    _status.update { it.copy(phase = LivePhase.WATCHING) }
                    startListening()
                }
            }
        }
        current = task
        task.start()
    }

    private fun allowed() = !closed && stillAllowed() && target.matches(router.visionTarget()) &&
        (conversation?.whale != true || target.isAccount) &&
        (conversation == null || (sessionId == conversation.activeSessionId.value && !conversation.busy.value))

    fun pinLatest(enabled: Boolean, expected: Int = status.value.requests) {
        if (enabled && expected != status.value.requests) return
        if (closed || !life.isActive || !allowed()) return
        val pinned = comparison.pin(enabled)
        _status.update { it.copy(pinnedAt = if (pinned) it.requests else null) }
    }

    fun ask(raw: String): Boolean {
        val text = raw.trim().take(400)
        if (text.isEmpty() || closed || !life.isActive) return false
        if (!allowed()) {
            close(LiveFault.DESTINATION)
            return false
        }
        cancelTurn()
        stopListening()
        pending = text
        _status.update { it.copy(phase = LivePhase.ANSWERING, question = text, caption = "", level = 0f) }
        return true
    }

    private fun cancelTurn() {
        epoch++
        if (awaitingReference) {
            comparison.clear()
            awaitingReference = false
        }
        current?.cancel()
        current = null
        pending = null
    }

    fun interrupt() {
        if (closed) return
        cancelTurn()
        _status.update { it.copy(phase = LivePhase.WATCHING, level = 0f) }
        startListening()
    }

    fun toggleMute() {
        if (closed || speech == null) return
        val muted = !_status.value.muted
        _status.update { it.copy(muted = muted, level = 0f, voiceFault = null) }
        if (muted) {
            stopListening()
            if (_status.value.phase == LivePhase.SPEAKING) interrupt()
        } else startListening()
    }

    private fun stopListening() {
        listening?.cancel()
        listening = null
    }

    private fun startListening() {
        if (speech == null || closed || !life.isActive || _status.value.muted ||
            listening != null || pending != null || _status.value.phase != LivePhase.WATCHING
        ) return
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                while (isActive && !_status.value.muted) {
                    if (!allowed()) return@launch close(LiveFault.DESTINATION)
                    val heard = audio.withLock {
                        // Each listen attempt owns its meter, including a timeout followed by a retry.
                        coroutineScope {
                            speech.listen { level ->
                                val safe = if (level.isFinite()) level.coerceIn(0f, 1f) else 0f
                                _status.update { if (isActive) it.copy(level = safe) else it }
                            }
                        }
                    }
                    ensureActive()
                    if (!heard.isNullOrBlank()) {
                        listening = null
                        ask(heard)
                        return@launch
                    }
                    delay(220)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (isActive) voiceError(LiveFault.MICROPHONE)
            } finally {
                if (listening === coroutineContext[Job]) listening = null
            }
        }
        listening = task
        task.start()
    }

    private suspend fun speak(text: String, ticket: Int) {
        val voice = speech ?: return
        _status.update { it.copy(phase = LivePhase.SPEAKING) }
        try {
            audio.withLock {
                voice.speak(text, { shown ->
                    scope.launch {
                        if (epoch == ticket && _status.value.phase == LivePhase.SPEAKING) {
                            _status.update { it.copy(caption = shown) }
                        }
                    }
                }) {
                    scope.launch {
                        if (epoch == ticket && _status.value.phase == LivePhase.SPEAKING) interrupt()
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (epoch == ticket) voiceError(LiveFault.SPEECH)
        }
    }

    private fun voiceError(reason: LiveFault) {
        _status.update { it.copy(muted = true, voiceFault = reason, level = 0f) }
    }

    private fun advance(now: Long, delta: Long) =
        if (now > Long.MAX_VALUE - delta) Long.MAX_VALUE else now + delta

    private fun reached(now: Long, at: Long) =
        now > at || (now == at && at != Long.MAX_VALUE)

    @Synchronized
    fun close(fault: LiveFault? = null) {
        if (closed) return
        closed = true
        cancelTurn()
        stopListening()
        life.cancel()
        speech?.close()
        context = null
        sequence.clear()
        focus.clear()
        comparison.clear()
        _status.value = LiveStatus(phase = LivePhase.ENDED, requests = _status.value.requests,
            images = _status.value.images, fault = fault)
    }
}
