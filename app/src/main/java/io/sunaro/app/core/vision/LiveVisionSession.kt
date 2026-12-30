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

internal enum class LivePhase { STARTING, WATCHING, SUPERVISING, ANSWERING, SPEAKING, ENDED }
internal enum class LiveSpeaker { USER, ASSISTANT }
internal enum class LiveEntry { PERMISSION, MODEL, START }

internal fun liveEntry(cameraAllowed: Boolean, target: VisionTarget?, whale: Boolean) = when {
    !cameraAllowed -> LiveEntry.PERMISSION
    target == null || whale && !target.isAccount -> LiveEntry.MODEL
    else -> LiveEntry.START
}

internal enum class LiveFault { CAMERA, DESTINATION, RESPONSE, TIMEOUT, MICROPHONE, SPEECH }

internal data class LiveStatus(
    val phase: LivePhase = LivePhase.STARTING,
    val question: String = "",
    val speaker: LiveSpeaker = LiveSpeaker.USER,
    val caption: String = "",
    val requests: Int = 0,
    val images: Int = 0,
    val pinnedAt: Int? = null,
    val muted: Boolean = true,
    val voiceFault: LiveFault? = null,
    val fault: LiveFault? = null,
    val level: Float = 0f
) {
    val transcript get() = if (speaker == LiveSpeaker.USER) question else caption

    fun hearing(text: String) = if (text.isBlank()) this else copy(speaker = LiveSpeaker.USER, question = text)
    fun answering(text: String) = if (text.isBlank()) this else copy(speaker = LiveSpeaker.ASSISTANT, caption = text)
}

internal interface LiveSpeech {
    // A cloud recognizer can be recording or transcribing before it has any text to show.
    val inputActive: Boolean get() = false
    suspend fun listen(level: (Float) -> Unit): String?
    suspend fun listen(level: (Float) -> Unit, partial: (String) -> Unit): String? = listen(level)
    suspend fun speak(text: String, caption: (String) -> Unit, interrupt: () -> Unit)
    fun close()
}

/** One foreground camera session with fixed destinations. A historical pair is consumed once, on the first actual request. */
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
    @Volatile private var coachingGoal: String? = null
    @Volatile private var transcribing = false
    private var requests = 0
    private var images = 0
    @Volatile private var epoch = 0
    @Volatile private var closed = false
    @Volatile private var nextReview = 0L
    @Volatile private var supervisionFailures = 0
    @Volatile private var supervisionBackoffUntil = 0L

    init {
        life.invokeOnCompletion { close() }
    }

    fun onFrame(source: LiveFrameSource, now: Long) {
        if (!life.isActive || closed) return
        // A pending request or playback can last many seconds. Recheck on preview samples, not every frame.
        val question = pending
        val checking = _status.value.phase == LivePhase.SUPERVISING && !_status.value.muted &&
            !transcribing && speech?.inputActive != true && reached(now, supervisionBackoffUntil)
        val due = current == null && (question != null || checking) && gate.isDue(now, question != null)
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
        val signature = source.signature() ?: run {
            if (question != null) close(LiveFault.CAMERA)
            return
        }
        if (!gate.accept(now, signature, question != null)) return
        pending = null
        val goal = question ?: coachingGoal ?: return
        val ticket = ++epoch
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                network.withLock {
                    ensureActive()
                    if (!allowed()) return@launch close(LiveFault.DESTINATION)
                    val image = source.compress() ?: run {
                        if (question != null) close(LiveFault.CAMERA)
                        return@launch
                    }
                    ensureActive()
                    if (!allowed()) return@launch close(LiveFault.DESTINATION)
                    if (question == null && (transcribing || speech?.inputActive == true)) return@launch
                    val reference = comparison.select(question, signature)
                    awaitingReference = false
                    val history = question?.let { conversation?.liveContext(sessionId, it) }.orEmpty()
                    val respond = question?.let { conversation?.beginVisualQuestion(sessionId, it) }
                    requests++
                    images += if (reference == null) 1 else 2
                    // Never publish intermediate status, captions, archive entries or pin targets for a silent check.
                    if (question != null) {
                        comparison.sent(image, signature, true)
                        _status.update { it.hearing(question).copy(requests = requests, images = images,
                            phase = LivePhase.ANSWERING) }
                    }
                    val steps = if (reference == null && question != null) sequence.forQuestion(question) else ""
                    val answer = reply.observe(target, image, question, context, reference, history, steps) { text ->
                        if (question != null && ticket == epoch && _status.value.muted) {
                            _status.update { it.answering(text) }
                        }
                    }
                    ensureActive()
                    if (!allowed()) return@launch close(LiveFault.DESTINATION)
                    if (ticket != epoch || answer == null) return@launch
                    if (question == null) {
                        if (_status.value.muted || transcribing || speech?.inputActive == true) return@launch
                        stopListening()
                        comparison.sent(image, signature, false)
                        _status.update { it.copy(requests = requests, images = images) }
                    }
                    recording?.frame(image, question)?.invoke(answer)
                    respond?.invoke(answer)
                    coachingGoal = goal
                    supervisionFailures = 0
                    supervisionBackoffUntil = 0L
                    context = VisionContext(goal, answer)
                    sequence.add(now, answer)
                    if (speech != null && !_status.value.muted) speak(answer, ticket)
                    if (ticket == epoch) _status.update { it.answering(answer) }
                }
            } catch (_: TimeoutCancellationException) {
                if (ticket == epoch) {
                    if (question != null) close(LiveFault.TIMEOUT) else recordSupervisionFailure(now)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (ticket == epoch) {
                    if (question != null) close(LiveFault.RESPONSE) else recordSupervisionFailure(now)
                }
            } finally {
                if (ticket == epoch && !closed) {
                    current = null
                    _status.update { it.copy(phase = idlePhase(it.muted)) }
                    startListening()
                }
            }
        }
        current = task
        task.start()
    }

    private fun idlePhase(muted: Boolean) =
        if (coachingGoal != null && !muted) LivePhase.SUPERVISING else LivePhase.WATCHING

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
        coachingGoal = null
        supervisionFailures = 0
        supervisionBackoffUntil = 0L
        pending = text
        _status.update { it.hearing(text).copy(phase = LivePhase.ANSWERING, level = 0f) }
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
        _status.update { it.copy(phase = idlePhase(it.muted), level = 0f) }
        startListening()
    }

    fun toggleMute() {
        if (closed || speech == null) return
        val muted = !_status.value.muted
        _status.update { it.copy(muted = muted, level = 0f, voiceFault = null) }
        if (muted) {
            stopListening()
            if (_status.value.phase in setOf(LivePhase.SPEAKING, LivePhase.SUPERVISING)) interrupt()
        } else {
            _status.update { if (it.phase == LivePhase.WATCHING) it.copy(phase = idlePhase(false)) else it }
            startListening()
        }
    }

    private fun stopListening() {
        transcribing = false
        listening?.cancel()
        listening = null
    }

    private fun startListening() {
        if (speech == null || closed || !life.isActive || _status.value.muted ||
            listening != null || pending != null || _status.value.phase !in setOf(LivePhase.WATCHING, LivePhase.SUPERVISING)
        ) return
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                while (isActive && !_status.value.muted) {
                    if (!allowed()) return@launch close(LiveFault.DESTINATION)
                    val heard = audio.withLock {
                        // Each listen attempt owns its meter, including a timeout followed by a retry.
                        coroutineScope {
                            speech.listen({ level ->
                                val safe = if (level.isFinite()) level.coerceIn(0f, 1f) else 0f
                                _status.update { if (isActive) it.copy(level = safe) else it }
                            }, { partial ->
                                if (isActive && partial.isNotBlank() && !closed && !_status.value.muted) {
                                    transcribing = true
                                    if (current != null) cancelTurn()
                                    _status.update { it.hearing(partial.take(400)) }
                                }
                            })
                        }
                    }
                    ensureActive()
                    transcribing = false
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
                            _status.update { it.answering(shown) }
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
        transcribing = false
        if (_status.value.phase == LivePhase.SUPERVISING) cancelTurn()
        _status.update { it.copy(muted = true, voiceFault = reason, level = 0f, phase = LivePhase.WATCHING) }
    }

    private fun recordSupervisionFailure(now: Long) {
        val step = supervisionFailures.coerceAtMost(3)
        supervisionFailures = (supervisionFailures + 1).coerceAtMost(4)
        supervisionBackoffUntil = advance(now, SUPERVISION_BACKOFF_BASE_MS shl step)
    }

    private fun advance(now: Long, delta: Long) =
        if (now > Long.MAX_VALUE - delta) Long.MAX_VALUE else now + delta

    private companion object {
        const val SUPERVISION_BACKOFF_BASE_MS = 4_000L
    }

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
        coachingGoal = null
        sequence.clear()
        focus.clear()
        comparison.clear()
        _status.value = LiveStatus(phase = LivePhase.ENDED, requests = requests,
            images = images, fault = fault)
    }
}
