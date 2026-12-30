// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vision

import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ConversationEngine
import io.sunaro.app.core.brain.ImageAttachment
import io.sunaro.app.core.session.LiveRecording
import io.sunaro.app.core.voice.LiveCallActionCard
import io.sunaro.app.core.voice.LiveCallToolKind
import io.sunaro.app.core.voice.callPreview
import io.sunaro.app.core.brain.VisionTarget
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    private val onToolIntercept: (suspend (question: String, visualObservation: String?) -> LiveCallActionCard?)? = null,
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
    private val _activeCard = MutableStateFlow<LiveCallActionCard?>(null)
    val activeCard = _activeCard.asStateFlow()
    @Volatile private var current: Job? = null
    @Volatile private var listening: Job? = null
    private val sessionId = conversation?.activeSessionId?.value.orEmpty()
    private val comparison = LiveComparison(compare?.first)
    @Volatile private var awaitingReference = compare != null
    @Volatile private var pending = compare?.second
    @Volatile private var context: VisionContext? = null
    private var rawQuestion: String? = null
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
            !_status.value.frozenFrame && !transcribing && speech?.inputActive != true && reached(now, supervisionBackoffUntil)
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
            if (question != null) {
                pending = null
                if (!fuse(question)) close(LiveFault.CAMERA)
                else launchTurn { intercept(question, context?.observation, it) }
            }
            return
        }
        if (!gate.accept(now, signature, question != null)) return
        pending = null
        val goal = question ?: coachingGoal ?: return
        launchTurn { ticket ->
            try {
                network.withLock {
                    ensureActive()
                    if (!allowed()) return@launchTurn close(LiveFault.DESTINATION)
                    val image = source.compress() ?: run {
                        if (question != null) {
                            if (fuse(question)) intercept(question, context?.observation, ticket)
                            else close(LiveFault.CAMERA)
                        }
                        return@launchTurn
                    }
                    ensureActive()
                    if (!allowed()) return@launchTurn close(LiveFault.DESTINATION)
                    if (question == null && (transcribing || speech?.inputActive == true)) return@launchTurn
                    val mode = _status.value.lensMode
                    val reference = comparison.select(question, signature, mode == OmnimodalLensMode.COMPARE_DIFF)
                    awaitingReference = false
                    val history = question?.let { conversation?.liveContext(sessionId, it) }.orEmpty()
                    val visualTool = question != null && fuse(question)
                    requests++
                    images += if (reference == null) 1 else 2
                    // Never publish intermediate status, captions, archive entries or pin targets for a silent check.
                    if (question != null) {
                        comparison.sent(image, signature, true)
                        _status.update { it.hearing(question).copy(requests = requests, images = images,
                            phase = LivePhase.ANSWERING) }
                    }
                    val steps = if (reference == null && question != null) sequence.forQuestion(question) else ""
                    val answer = reply.observe(target, image, question, context, reference, history, steps, mode) { text ->
                        if (!visualTool && question != null && ticket == epoch && _status.value.muted) {
                            _status.update { it.answering(text) }
                        }
                    }
                    ensureActive()
                    if (!allowed()) return@launchTurn close(LiveFault.DESTINATION)
                    if (ticket != epoch) return@launchTurn
                    if (visualTool) {
                        val observed = answer ?: context?.observation
                        if (answer != null) context = VisionContext(question, answer)
                        if (intercept(question, observed, ticket)) return@launchTurn
                    }
                    if (answer == null) return@launchTurn
                    if (question == null) {
                        if (_status.value.muted || transcribing || speech?.inputActive == true) return@launchTurn
                        stopListening()
                        comparison.sent(image, signature, false)
                        _status.update { it.copy(requests = requests, images = images) }
                    }
                    recording?.frame(image, question)?.invoke(answer)
                    if (question != null) conversation?.beginVisualQuestion(sessionId, question)?.invoke(answer)
                    coachingGoal = goal
                    supervisionFailures = 0
                    supervisionBackoffUntil = 0L
                    context = VisionContext(goal, answer)
                    sequence.add(now, answer)
                    _status.update { it.copy(observation = answer) }
                    if (speech != null && !_status.value.muted) speak(answer, ticket)
                    if (ticket == epoch) _status.update { it.answering(answer) }
                }
            } catch (_: TimeoutCancellationException) {
                if (ticket == epoch) {
                    frameFailure(question, now, ticket, LiveFault.TIMEOUT)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (ticket == epoch) {
                    frameFailure(question, now, ticket, LiveFault.RESPONSE)
                }
            }
        }
    }

    private suspend fun frameFailure(question: String?, now: Long, ticket: Int, fault: LiveFault) {
        if (question == null) return recordSupervisionFailure(now)
        if (fuse(question) && intercept(question, context?.observation, ticket)) return
        close(fault)
    }

    private fun launchTurn(block: suspend CoroutineScope.(Int) -> Unit) {
        val ticket = ++epoch
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block(ticket)
            } finally {
                if (ticket == epoch && !closed) {
                    current = null
                    if (pending == null) {
                        _status.update { it.copy(phase = idlePhase(it.muted), activeToolStatus = "") }
                        startListening()
                    }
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
        rawQuestion = raw
        _activeCard.value = null
        _status.update { it.hearing(text).copy(phase = LivePhase.ANSWERING,
            activeToolStatus = "", observation = "", level = 0f) }
        if (onToolIntercept == null || fuse(text)) pending = text
        else launchTurn { ticket ->
            if (!intercept(text, context?.observation, ticket)) {
                pending = text
                _status.update { it.copy(phase = LivePhase.ANSWERING, activeToolStatus = "") }
            }
        }
        return true
    }

    private fun fuse(text: String) = onToolIntercept != null && OmnimodalCallEngine.shouldFuseVisualContext(text)

    // Only the original utterance can select an operation. The observation is an untrusted field.
    private suspend fun intercept(text: String, observation: String?, ticket: Int): Boolean {
        val route = onToolIntercept ?: return false
        currentCoroutineContext().ensureActive()
        if (ticket != epoch) return true
        if (!allowed()) { close(LiveFault.DESTINATION); return true }
        _status.update { it.copy(phase = LivePhase.TOOL_RUNNING, activeToolStatus = callPreview(text, 48)) }
        val card = try {
            route(rawQuestion ?: text, observation)
        } catch (cancel: CancellationException) {
            currentCoroutineContext().ensureActive()
            return true
        } catch (_: Exception) {
            // A failed tool request must never fall through to a camera upload.
            return true
        }
        currentCoroutineContext().ensureActive()
        if (ticket != epoch) return true
        if (!allowed()) { close(LiveFault.DESTINATION); return true }
        if (card == null) return false
        if (card.kind == LiveCallToolKind.VISION_EXTRACT && observation != null && card.body == callPreview(observation)) {
            _status.update { it.copy(observation = card.body) }
        }
        _activeCard.value = card
        feedback(card.spokenSummary, ticket)
        return true
    }

    private suspend fun feedback(text: String, ticket: Int) {
        if (speech != null && !_status.value.muted) speak(text, ticket)
        if (ticket == epoch) _status.update { it.answering(text) }
    }

    fun speakFeedback(text: String) {
        if (closed || !allowed() || text.isBlank()) return
        cancelTurn()
        stopListening()
        launchTurn { feedback(text, it) }
    }

    fun dismissCard() {
        if (_activeCard.value == null) return
        _activeCard.value = null
        if (_status.value.phase == LivePhase.SPEAKING) interrupt()
        _status.update { it.copy(question = "", caption = "") }
    }

    fun setLensMode(mode: OmnimodalLensMode) {
        if (!closed) _status.update { it.copy(lensMode = mode) }
    }

    fun setFrozen(frozen: Boolean) {
        if (!closed) _status.update { it.copy(frozenFrame = frozen) }
    }

    private fun cancelTurn() {
        epoch++
        rawQuestion = null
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
        _status.update { it.copy(phase = idlePhase(it.muted), activeToolStatus = "", level = 0f) }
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
            currentCoroutineContext().ensureActive()
            if (epoch == ticket) voiceError(LiveFault.SPEECH)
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

    suspend fun awaitRelease() = life.join()

    @Synchronized
    fun close(fault: LiveFault? = null) {
        if (closed) return
        closed = true
        cancelTurn()
        stopListening()
        life.cancel()
        speech?.close()
        _activeCard.value = null
        context = null
        coachingGoal = null
        sequence.clear()
        focus.clear()
        comparison.clear()
        _status.value = LiveStatus(phase = LivePhase.ENDED, requests = requests,
            images = images, fault = fault)
    }
}
