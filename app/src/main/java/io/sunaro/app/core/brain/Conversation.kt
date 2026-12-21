// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.R
import io.sunaro.app.core.agent.AgentTask
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.device.requestsDeviceStatus
import io.sunaro.app.core.digest.MessageBrief
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.letters.LocalInitiative
import io.sunaro.app.core.letters.NimAgenda
import io.sunaro.app.core.letters.NimErrand
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.session.SessionTitleGenerator
import io.sunaro.app.core.session.historyScope
import io.sunaro.app.core.session.withoutWhaleTurns
import io.sunaro.app.core.world.UnifiedControlDispatcher
import io.sunaro.app.core.world.ControlDispatchResult
import io.sunaro.app.core.world.LightConfirmation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

internal val String.isTemporaryChat get() = startsWith("temporary-")

private fun String.takeWellFormed(max: Int): String {
    if (length <= max) return this
    if (max <= 0) return ""
    val end = if (this[max - 1].isHighSurrogate()) max - 1 else max
    return substring(0, end)
}

@Serializable
enum class ChatLineKind {
    TEXT,
    NOTICE,
    HANDOFF
}

@Serializable
data class ChatLine(
    val id: String = UUID.randomUUID().toString(),
    val role: ChatRole,
    val text: String,
    val streaming: Boolean = false,
    val thinking: Boolean = false,
    val kind: ChatLineKind = ChatLineKind.TEXT,
    val tags: Map<String, String> = emptyMap(),
    val task: AgentTask? = null,
    val createdAt: Long = System.currentTimeMillis()
)

class ConversationEngine(
    private val router: BrainRouter,
    private val bus: SignalBus,
    private val memory: MemoryStore,
    private val sessions: SessionRepository,
    private val titleGenerator: SessionTitleGenerator,
    private val scope: CoroutineScope,
    private val controlDispatcher: UnifiedControlDispatcher? = null,
    private val liveContextBuilder: LiveContextBuilder? = null,
    private val guestGreeting: () -> String = { "Refolo" },
    private val currentName: () -> String = { "" },
    private val spiritHistory: SpiritHistory? = null,
    initialPersona: HomePersona = HomePersona.SOLANO,
    private val whaleMemory: WhaleMemory? = null,
    private val isStreamingEnabled: () -> Boolean = { false }
) {
    private val selectedPersona = MutableStateFlow(initialPersona)
    internal val persona = selectedPersona.asStateFlow()
    internal val historyScope get() = selectedPersona.value.historyScope
    internal val whale get() = selectedPersona.value == HomePersona.WHALE
    private var switching = false
    private val initialMeta = sessions.ensureActiveSession(historyScope, DEFAULT_GREETING)

    private val _activeSessionId = MutableStateFlow(initialMeta.id)
    val activeSessionId: StateFlow<String> = _activeSessionId.asStateFlow()

    private val _lines = MutableStateFlow(
        sanitizeLoadedLines(sessions.loadLines(initialMeta.id, recentOnly = true)).ifEmpty {
            listOf(ChatLine(role = ChatRole.ASSISTANT, text = DEFAULT_GREETING)).also {
                sessions.saveLines(initialMeta.id, initialMeta.scope, it)
            }
        }
    )
    val lines: StateFlow<List<ChatLine>> = _lines.asStateFlow()

    private val _mood = MutableStateFlow(Mood.CALM)
    val mood: StateFlow<Mood> = _mood.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _suggestion = MutableStateFlow<io.sunaro.app.core.world.ActionSuggestion?>(null)
    val suggestion = _suggestion.asStateFlow()

    suspend fun resolveSuggestion(request: io.sunaro.app.core.world.ActionSuggestion, accept: Boolean): String? {
        if (!_suggestion.compareAndSet(request, null) || !accept) return null
        return controlDispatcher?.confirm(request)
    }

    private val _lightConfirmation = MutableStateFlow<LightConfirmation?>(null)
    val lightConfirmation = _lightConfirmation.asStateFlow()

    fun dismissLightRequest(request: LightConfirmation) = _lightConfirmation.compareAndSet(request, null)

    private val homeGeneration = AtomicLong()

    @Synchronized
    internal fun invalidateHomeConfirmations() {
        homeGeneration.incrementAndGet()
        _lightConfirmation.value = null
        if (_suggestion.value?.connection != null) _suggestion.value = null
    }

    private val generation = AtomicLong()
    @Volatile private var activeJob: Job? = null
    private val _earlier = MutableStateFlow(hasEarlier())
    internal val earlier = _earlier.asStateFlow()

    private fun hasEarlier(): Boolean =
        (sessions.getMeta(_activeSessionId.value)?.messageCount ?: 0) > _lines.value.count {
            it.kind == ChatLineKind.TEXT && it.text.isNotBlank()
        }

    internal fun loadEarlier() {
        val id = _activeSessionId.value
        val before = _lines.value
        if (id.isTemporaryChat || _busy.value) return
        scope.launch(Dispatchers.IO) {
            val all = sessions.loadLines(id)
            synchronized(this@ConversationEngine) {
                if (id == _activeSessionId.value && !_busy.value && all.size > before.size && _lines.compareAndSet(before, all)) {
                    _earlier.value = false
                }
            }
        }
    }

    @Synchronized
    internal fun toggleTemporary() {
        if (_busy.value) return
        if (_activeSessionId.value.isTemporaryChat) {
            switchSession(sessions.ensureActiveSession(historyScope, DEFAULT_GREETING).id)
            return
        }
        stop()
        _activeSessionId.value = "temporary-" + UUID.randomUUID()
        _lines.value = emptyList()
        _earlier.value = false
        setMood(Mood.CALM)
    }

    private fun List<ChatLine>.window(): List<ChatLine> =
        if (_activeSessionId.value.isTemporaryChat) takeLast(MAX_LINES) else this
    private var noticeJob: Job? = null

    internal var onOrdinaryText: (String, String, Long) -> Unit = { _, _, _ -> }
    internal var currentAvatar: () -> Avatar = { Ring.CORONA }

    /** Select the matching transcript under the same lock as draft ownership and pending replies. */
    @Synchronized
    internal fun selectPersona(next: HomePersona, save: () -> Boolean): Boolean {
        if (switching) return false
        if (next == selectedPersona.value) return true
        switching = true
        try {
            val target = if (next.historyScope != historyScope) {
                sessions.ensureActiveSession(next.historyScope, DEFAULT_GREETING).also {
                    if (sessions.getMeta(it.id)?.scope != next.historyScope) return false
                }
            } else null
            val lines = target?.let { sanitizeLoadedLines(sessions.loadLines(it.id, recentOnly = true)) }
            if (!save()) return false
            if (target != null) {
                stop()
                _activeSessionId.value = target.id
                _lines.value = lines.orEmpty()
                _earlier.value = hasEarlier()
                setMood(Mood.CALM)
            }
            selectedPersona.value = next
            return true
        } finally { switching = false }
    }

    fun start() {
        if (noticeJob?.isActive == true) return
        noticeJob = scope.launch {
            bus.stream(Topics.REFLEX_NOTICE).collect { signal ->
                val text = signal.tags["text"].orEmpty()
                if (text.isBlank()) return@collect
                synchronized(this@ConversationEngine) {
                    if (_activeSessionId.value.isTemporaryChat || whale || switching) return@synchronized
                    _lines.update { current ->
                        (current + ChatLine(
                            role = ChatRole.ASSISTANT,
                            text = text,
                            kind = ChatLineKind.NOTICE,
                            tags = signal.tags
                        )).window()
                    }
                    sessions.saveLines(_activeSessionId.value, SessionScope.MAIN, _lines.value)
                }
            }
        }
    }

    fun setMood(newMood: Mood) {
        _mood.value = newMood
        bus.tryEmit(Signal(topic = Topics.BRAIN_MOOD, tags = mapOf("mood" to newMood.key)))
    }

    @Synchronized
    fun newSession() {
        stop()
        val created = sessions.createSession(historyScope, greeting = DEFAULT_GREETING)
        _activeSessionId.value = created.id
        _lines.value = sessions.loadLines(created.id)
        _earlier.value = false
        setMood(Mood.CALM)
    }

    @Synchronized
    fun switchSession(sessionId: String) {
        if (sessionId == _activeSessionId.value || sessions.getMeta(sessionId)?.scope != historyScope) return
        stop()
        val target = sessions.selectSession(historyScope, sessionId) ?: return
        _activeSessionId.value = target.id
        _lines.value = sanitizeLoadedLines(sessions.loadLines(target.id, recentOnly = true))
        _earlier.value = hasEarlier()
        setMood(Mood.CALM)
    }

    @Synchronized
    fun deleteSession(sessionId: String) {
        if (sessions.getMeta(sessionId)?.scope != historyScope) return
        if (sessionId == _activeSessionId.value) stop()
        val nextActive = sessions.deleteSession(sessionId, fallbackGreeting = DEFAULT_GREETING)
        if (nextActive != null && nextActive.id != _activeSessionId.value && !_activeSessionId.value.isTemporaryChat) {
            _activeSessionId.value = nextActive.id
            _lines.value = sessions.loadLines(nextActive.id, recentOnly = true)
            _earlier.value = hasEarlier()
            setMood(Mood.CALM)
        }
    }

    @Synchronized
    fun renameSession(sessionId: String, title: String) {
        if (sessions.getMeta(sessionId)?.scope != historyScope) return
        sessions.renameSession(sessionId, title, manual = true)
    }

    @Synchronized
    fun togglePinSession(sessionId: String) {
        if (sessions.getMeta(sessionId)?.scope != historyScope) return
        sessions.togglePin(sessionId)
    }

    @Synchronized
    fun markNoticeFeedback(lineId: String, feedbackName: String) {
        if (_lines.value.none { it.id == lineId }) return
        _lines.update { list ->
            list.map { line ->
                if (line.id == lineId) line.copy(tags = line.tags + ("feedback" to feedbackName)) else line
            }
        }
        sessions.saveLines(_activeSessionId.value, historyScope, _lines.value)
    }

    // A historical model failure is not a fresh instruction to operate the phone or submit a form.
    private fun localRetryNotice(text: String): Int? = when {
        MessageBrief.fromHome(text) != null -> R.string.retry_local_brief
        requestsDeviceStatus(text) -> R.string.retry_local_device
        text in setOf("写邮件", "帮我写邮件", "看看邮件", "查看邮件", "整理邮件", "打开邮箱") -> R.string.retry_local_mail
        NimAgenda.requested(text) || NimErrand.from(text, System.currentTimeMillis()) != null ||
            LocalInitiative.checklist(text, false) { "" } != null -> R.string.retry_local_nim
        controlDispatcher?.hasLocalPlan(text) == true -> R.string.retry_local_command
        else -> null
    }

    /** Keep old failed tool requests on screen, not in later text or camera prompts. */
    private fun List<ChatLine>.modelHistory(dedicated: Boolean): List<ChatLine> {
        val lines = if (dedicated) this else withoutWhaleTurns()
        var user: ChatLine? = null
        val hidden = mutableSetOf<String>()
        for (line in lines) {
            if (line.role == ChatRole.USER) user = line
            val prompt = line.tags["retryPrompt"] ?: continue
            if (line.tags["error"] != "true" || localRetryNotice(prompt.trim()) == null) continue
            hidden.add(line.id)
            user?.takeIf { it.text == prompt }?.let { hidden.add(it.id) }
        }
        return if (hidden.isEmpty()) lines else lines.filterNot { it.id in hidden }
    }

    /** Returns a local next-step hint only for the matching live retry button. */
    @Synchronized
    fun retryLastTurn(failedLineId: String, prompt: String, sessionId: String): Int? {
        if (switching || sessionId != _activeSessionId.value || _busy.value || prompt.isBlank()) return null
        val list = _lines.value
        val idx = list.indexOfFirst { it.id == failedLineId }
        val failed = list.getOrNull(idx) ?: return null
        if (failed.role != ChatRole.ASSISTANT || failed.kind != ChatLineKind.TEXT ||
            (failed.tags["persona"] == HomePersona.WHALE.name) != whale ||
            failed.tags["error"] != "true" || failed.tags["retryPrompt"] != prompt) return null
        localRetryNotice(prompt.trim())?.let { return it }
        val previous = list.getOrNull(idx - 1)
        val removeUser = previous?.role == ChatRole.USER && previous.text == prompt
        val remaining = list.filterIndexed { i, _ -> i != idx && !(removeUser && i == idx - 1) }
        // Publish the replacement in one step so a switch cannot save an intermediate deletion.
        launchTurn(prompt, completion = null, retryHistory = remaining, accountRetry = failed.tags["account"] == "true")
        return null
    }

    fun send(rawInput: String) {
        launchTurn(rawInput, completion = null)
    }

    /** Check ownership under the same lock used for switching, deletion and temporary chats. */
    @Synchronized
    internal fun sendDraft(sessionId: String, text: String, intent: AgentIntent? = null): Boolean =
        sessionId == _activeSessionId.value && launchTurn(text, completion = null, intent = intent)

    internal suspend fun interpretHome(sessionId: String, text: String): AgentIntent? {
        val persona = selectedPersona.value
        val existing = _lines.value
        if (sessionId != _activeSessionId.value || _busy.value || sessionId.isTemporaryChat) return null
        val turns = buildPromptTurns(text, currentAvatar(), persona.signature(currentName()), "", persona, existing)
        val answer = router.inferIntent(text, "当前是主页。", deepSeekOnly = persona == HomePersona.WHALE,
            recent = turns.drop(1).dropLast(1).filter { AgentIntent.shareable(it.content) })
        return answer.takeIf { _activeSessionId.value == sessionId && persona == selectedPersona.value &&
            existing === _lines.value && !_busy.value }
    }

    suspend fun sendAndAwaitReply(
        rawInput: String,
        accountVoice: Boolean = false,
        expectedSessionId: String? = null,
        onPartial: ((String) -> Unit)? = null
    ): String? {
        val deferred = CompletableDeferred<String?>()
        val turn = synchronized(this) {
            if (expectedSessionId != null && expectedSessionId != _activeSessionId.value) return null
            if (!launchTurn(rawInput, completion = deferred, accountVoice = accountVoice, onPartial = onPartial)) return null
            activeJob
        }
        return try { deferred.await() } catch (e: CancellationException) {
            synchronized(this) { if (turn != null && activeJob === turn) stop() }
            throw e
        }
    }

    @Synchronized
    private fun launchTurn(
        rawInput: String,
        completion: CompletableDeferred<String?>?,
        accountVoice: Boolean = false,
        onPartial: ((String) -> Unit)? = null,
        retryHistory: List<ChatLine>? = null,
        accountRetry: Boolean = false,
        intent: AgentIntent? = null
    ): Boolean {
        val text = rawInput.trim()
        if (text.isEmpty() || _busy.value || switching || (whale && onPartial != null && !accountVoice)) {
            completion?.complete(null)
            return false
        }

        val sessionId = _activeSessionId.value
        val temporary = sessionId.isTemporaryChat
        val token = generation.incrementAndGet()
        val home = homeGeneration.get()
        fun current() = token == generation.get() && sessionId == _activeSessionId.value
        _suggestion.value = null
        if (!current()) return false
        _lightConfirmation.value = null
        if (!current()) return false
        val history = retryHistory ?: _lines.value
        val streamMode = isStreamingEnabled()
        val viaAccount = accountVoice || accountRetry || (onPartial == null && router.usesAccountForChat())
        val persona = selectedPersona.value
        val dedicated = persona == HomePersona.WHALE
        val ownedScope = persona.historyScope
        if (persona == HomePersona.SOLANO && (intent?.tool == AgentTool.VISIT ||
                intent == null && Refolo.calledBy(text))) {
            val guest = ChatLine(role = ChatRole.ASSISTANT, text = guestGreeting(), tags = Refolo.visitTags)
            val call = ChatLine(role = ChatRole.USER, text = text, tags = Refolo.visitTags)
            val snapshot = (history + call + guest).window()
            _lines.value = snapshot
            scope.launch(Dispatchers.IO) {
                sessions.saveIfCurrent(sessionId, SessionScope.MAIN, snapshot) {
                    _activeSessionId.value == sessionId && _lines.value === snapshot
                }
            }.invokeOnCompletion { failure -> completion?.complete(if (failure == null && current()) guest.text else null) }
            return true
        }
        val channel = if (onPartial != null) mapOf("source" to "voice") else emptyMap()
        val userLine = ChatLine(role = ChatRole.USER, text = text,
            // Keep interrupted questions out of future model requests until routing completes.
            tags = channel + ("localOnly" to "true") +
                (if (dedicated) mapOf("persona" to persona.name) else emptyMap()))
        val avatar = currentAvatar()
        val name = persona.signature(currentName())
        val spirit = (avatar as? WindSpirit)?.takeIf { persona == HomePersona.SOLANO }
        val replyId = UUID.randomUUID().toString()
        val assistantPlaceholder = ChatLine(
            id = replyId,
            role = ChatRole.ASSISTANT,
            text = "",
            streaming = streamMode,
            tags = channel + mapOf("companion" to name) + (if (viaAccount) mapOf("account" to "true") else emptyMap()) +
                (if (persona == HomePersona.SOLANO) emptyMap() else mapOf("persona" to persona.name)) + when (avatar) {
                is WindSpirit -> mapOf("spirit" to avatar.name)
                is Ring -> mapOf("ring" to avatar.name)
            },
            thinking = !streamMode
        )

        val liveCtx = if (temporary || dedicated) "" else liveContextBuilder?.buildContext(text).orEmpty()
        val turns = buildPromptTurns(text, avatar, name, liveCtx, persona, history)
        val submitted = (history + userLine + assistantPlaceholder).window()
        _lines.value = submitted
        if (!current()) {
            completion?.complete(null)
            return true
        }
        if (!temporary) sessions.saveLines(sessionId, ownedScope, submitted.dropLast(1))
        _busy.value = true
        if (!current()) {
            completion?.complete(null)
            return true
        }

        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val acc = StringBuilder()
            var pendingHandoffTask: AgentTask? = null
            var cancelled = false
            var errorOccurred = false
            var completed = false
            var replyMood = Mood.CALM
            var receivedMood = false
            var localLight: ControlDispatchResult? = null
            var offlineReply = false
            try {
                val online = viaAccount || router.hasCloudModel()
                val route = intent ?: if (retryHistory == null && controlDispatcher != null && online)
                    router.inferIntent(text, "当前是主页。", account = viaAccount, deepSeekOnly = dedicated,
                        recent = turns.drop(1).dropLast(1).filter { AgentIntent.shareable(it.content) }) else null
                if (!current()) return@launch
                if (retryHistory == null && !dedicated && route != null) {
                    io.sunaro.app.core.agent.AgentTaskKind.entries.singleOrNull { it.name == route.tool.name }?.let {
                        pendingHandoffTask = AgentTask(kind = it, prompt = text)
                        bus.tryEmit(Signal(topic = Topics.AGENT_SUGGEST, tags = mapOf("kind" to it.name)))
                    }
                }
                if (retryHistory == null && (!online || route?.tool == AgentTool.CONTROL)) {
                    localLight = controlDispatcher?.tryLocal(text) { current() && homeGeneration.get() == home }
                }
                if (localLight != null) {
                    acc.append(localLight.cleanedText)
                    completed = true
                } else router.stream(BrainRequest(turns = turns, purpose = BrainPurpose.CHAT, avatar = avatar,
                    homeText = viaAccount, deepSeekOnly = dedicated), onOfflineReply = { offlineReply = true }).collect { chunk ->
                    if (!current()) return@collect
                    when (chunk) {
                        is BrainChunk.Token -> {
                            acc.append(chunk.text)
                            if (onPartial != null) {
                                val visible = ActionTagMask.maskForDisplay(acc.toString())
                                onPartial(CompanionName.render(visible, name, streaming = true))
                            }
                            if (streamMode) {
                                val masked = ActionTagMask.maskForDisplay(acc.toString())
                                updateLine(token, replyId) {
                                    it.withName(masked, name, partial = true).copy(streaming = true, thinking = false)
                                }
                            }
                        }
                        is BrainChunk.MoodShift -> {
                            replyMood = chunk.mood
                            receivedMood = true
                            synchronized(this@ConversationEngine) { if (current()) setMood(replyMood) }
                        }
                        is BrainChunk.Handoff -> {
                            val task = AgentTask(kind = chunk.kind, prompt = text)
                            pendingHandoffTask = task
                            bus.tryEmit(Signal(topic = Topics.AGENT_SUGGEST, tags = mapOf("kind" to chunk.kind.name)))
                        }
                        is BrainChunk.Error -> {
                            errorOccurred = true
                            if (acc.isEmpty()) {
                                acc.append("连接出现波动：${chunk.message}")
                            }
                            updateLine(token, replyId) {
                                it.withName(acc.toString(), name).copy(
                                    streaming = false,
                                    thinking = false,
                                    tags = it.tags + mapOf("error" to "true", "retryPrompt" to text)
                                )
                            }
                        }
                        BrainChunk.Done -> {
                            completed = true
                            updateLine(token, replyId) {
                                it.withName(ActionTagMask.maskForDisplay(acc.toString()), name)
                                    .copy(streaming = false, thinking = false)
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } catch (t: Throwable) {
                errorOccurred = true
                if (acc.isEmpty()) {
                    acc.append("连接出现波动：${t.message ?: "网络异常"}")
                }
            } finally {
                if (cancelled || !current()) {
                    synchronized(this@ConversationEngine) { if (current()) _busy.value = false }
                    completion?.complete(null)
                } else {
                    val rawFinal = acc.toString().ifBlank { "我在这里。" }
                    val dispatched = localLight ?: if (completed && !errorOccurred && current()) {
                        controlDispatcher?.let {
                            runCatching { it.processModelReply(text, rawFinal) }
                                .onFailure { e -> if (e is CancellationException) throw e }
                                .getOrNull()
                        }
                    } else null
                    val contextReply = MoodTagParser.stripAll(
                        dispatched?.cleanedText?.ifBlank { rawFinal } ?: rawFinal
                    ).second.ifBlank { "我在这里。" }
                    val finalText = if (localLight == null) CompanionName.render(contextReply, name) else contextReply
                    val additions = listOfNotNull(dispatched?.noticeLine, pendingHandoffTask?.let { task ->
                        ChatLine(
                            role = ChatRole.ASSISTANT,
                            text = "可将此任务转交专业搭档 DSH-GO 处理",
                            kind = ChatLineKind.HANDOFF,
                            task = task
                        )
                    })
                    // Publish the reply and related lines together. A collector can switch sessions
                    // synchronously, so never read the next session's lines to persist this turn.
                    val snapshot = synchronized(this@ConversationEngine) {
                        if (!current()) return@synchronized null
                        val sameHome = homeGeneration.get() == home
                        _lightConfirmation.value = dispatched?.confirmation?.takeIf { sameHome }
                        if (!current()) return@synchronized null
                        _suggestion.value = dispatched?.suggestion?.takeIf { sameHome || it.connection == null }
                        if (current() && !receivedMood && !errorOccurred) setMood(Mood.CALM)
                        if (!current()) return@synchronized null
                        val updated = _lines.value.map { line ->
                            // Offline and failed account turns stay visible, but a switch to an
                            // independent API must not silently replay its unsent question.
                            if (line.id == userLine.id) {
                                return@map if (offlineReply || errorOccurred) line else line.copy(tags = line.tags - "localOnly")
                            }
                            if (line.id != replyId) return@map line
                            val reply = if (localLight == null) line.withName(contextReply, name) else line.copy(text = finalText)
                            val tags = when {
                                errorOccurred -> reply.tags + mapOf("error" to "true", "retryPrompt" to text, "localOnly" to "true")
                                offlineReply -> reply.tags + mapOf("offlineReply" to "true", "localOnly" to "true")
                                localLight != null || liveCtx.isNotBlank() -> reply.tags + ("localOnly" to "true")
                                else -> reply.tags
                            }
                            reply.copy(streaming = false, thinking = false, tags = tags)
                        }
                        _lines.value = if (additions.isEmpty()) updated else (updated + additions).window()
                        if (current()) _lines.value else null
                    }
                    if (snapshot != null && !temporary) {
                        sessions.saveIfCurrent(sessionId, ownedScope, snapshot) {
                            current() && _lines.value === snapshot
                        }
                    }
                    if (current() && !temporary && !dedicated && completed && !errorOccurred && acc.isNotBlank() &&
                        localLight == null && liveCtx.isBlank()) {
                        if (onPartial == null && !accountVoice) onOrdinaryText(sessionId, text, userLine.createdAt)
                        runCatching { if (spirit != null) spiritHistory?.record(spirit, replyMood) }
                        runCatching { memory.observe(text, contextReply, replyMood.key, scope = SessionScope.MAIN.name) }
                    }
                    synchronized(this@ConversationEngine) { if (current()) _busy.value = false }
                    completion?.complete(if (!current() || (accountVoice && (!completed || errorOccurred))) null else finalText)
                    launch {
                        if (!temporary && current() && localLight == null && liveCtx.isBlank() && !errorOccurred) runCatching {
                            titleGenerator.generateIfEligible(sessionId, text, contextReply, localOnly = viaAccount || dedicated || offlineReply)
                        }.onFailure { e -> if (e is CancellationException) throw e }
                    }
                }
            }
        }
        // A switch can cancel the job before its coroutine body (including finally) runs.
        activeJob = job
        if (completion != null) job.invokeOnCompletion { completion.complete(null) }
        job.start()
        return true
    }

    @Synchronized
    fun stop() {
        generation.incrementAndGet()
        _suggestion.value = null
        _lightConfirmation.value = null
        activeJob?.cancel()
        activeJob = null
        _busy.value = false
        _lines.update { list ->
            list.mapNotNull { line ->
                when {
                    line.thinking && line.text.isBlank() -> null
                    line.streaming || line.thinking -> line.copy(streaming = false, thinking = false)
                    else -> line
                }
            }
        }
        sessions.saveLines(_activeSessionId.value, historyScope, _lines.value)
    }

    @Synchronized
    internal fun liveContext(id: String, query: String): String {
        if (switching || id != _activeSessionId.value || query.isBlank()) return ""
        val recent = _lines.value.modelHistory(whale).asReversed().asSequence()
            .filter { it.kind == ChatLineKind.TEXT && !it.isRefoloVisit && !it.streaming && !it.thinking &&
                "localOnly" !in it.tags && "error" !in it.tags && it.text.isNotBlank() && !isDefaultGreeting(it.text) }
            .take(4).toList().asReversed()
        return buildString {
            for (line in recent) {
                append(if (line.role == ChatRole.USER) "先前提问 " else "先前回答 ")
                appendLine(line.contextText.takeWellFormed(200))
            }
            if (!id.isTemporaryChat && !whale) memory.livePreferences(query).forEach { appendLine("相关偏好 $it") }
        }
    }

    /** Attachments are ephemeral. Only the question and answer enter the selected conversation.
     * The isolated request cannot dispatch actions, populate memory or replay file bytes on retry. */
    @Synchronized
    internal fun sendAttachment(
        id: String, persona: HomePersona, question: String, release: () -> Unit,
        analyze: suspend () -> String
    ): Boolean {
        if (switching || id != _activeSessionId.value || _busy.value ||
            selectedPersona.value != persona || question.isBlank()) return false
        val token = generation.incrementAndGet()
        fun current() = token == generation.get() && id == _activeSessionId.value && selectedPersona.value == persona
        val tags = mapOf("source" to "attachment", "localOnly" to "true", "persona" to persona.name)
        val user = ChatLine(role = ChatRole.USER, text = question, tags = tags)
        val pending = ChatLine(role = ChatRole.ASSISTANT, text = "", thinking = true, tags = tags)
        _busy.value = true
        if (!current()) return false
        _suggestion.value = null
        _lightConfirmation.value = null
        _lines.value = (_lines.value + user + pending).window()
        if (!current()) return false
        if (!id.isTemporaryChat) sessions.saveLines(id, historyScope, _lines.value.dropLast(1))
        val job = scope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val answer = try {
                    kotlinx.coroutines.withTimeoutOrNull(90000) { analyze() }?.takeIf { it.isNotBlank() }
                } catch (e: CancellationException) {
                    kotlinx.coroutines.currentCoroutineContext().let { ctx ->
                        if (ctx[Job]?.isActive != true) throw e
                    }
                    null
                } catch (_: Exception) { null }
                synchronized(this@ConversationEngine) {
                    if (!current()) return@synchronized
                    val visible = answer?.let { ActionTagMask.maskForDisplay(it) }
                        ?: "附件分析未完成。请检查文件权限、模型和网络后重新选择。"
                    updateLine(token, pending.id) { it.copy(text = visible, thinking = false) }
                    if (current()) persistVisual(id)
                }
            } finally {
                synchronized(this@ConversationEngine) { if (current()) _busy.value = false }
            }
        }
        activeJob = job
        job.invokeOnCompletion { release() }
        job.start()
        return true
    }

    /** Visible user questions join the same conversation. Never parse a visual response as an action. */
    @Synchronized
    internal fun beginVisualQuestion(id: String, question: String): ((String) -> Unit)? {
        if (switching || _activeSessionId.value != id || _busy.value) return null
        _suggestion.value = null
        _lightConfirmation.value = null
        val dedicated = whale
        val source = if (dedicated) mapOf("source" to "vision", "persona" to HomePersona.WHALE.name)
            else mapOf("source" to "vision")
        val name = selectedPersona.value.signature(currentName())
        val user = ChatLine(role = ChatRole.USER, text = question, tags = source)
        _lines.update { (it + user).window() }
        persistVisual(id)
        return { answer ->
            synchronized(this) {
                if (id == _activeSessionId.value && _lines.value.lastOrNull { it.role == ChatRole.USER }?.id == user.id &&
                    _lines.value.none { it.tags["inReplyTo"] == user.id } && answer.isNotBlank()) {
                    val response = ChatLine(role = ChatRole.ASSISTANT, text = answer,
                        tags = source + mapOf("companion" to name, "inReplyTo" to user.id))
                    _lines.update { (it + response).window() }
                    persistVisual(id)
                    if (!id.isTemporaryChat) scope.launch(Dispatchers.IO) {
                        if (sessions.getMeta(id) != null) {
                            if (!dedicated) memory.observe(question, "", Mood.CALM.key, inferHabits = false)
                            titleGenerator.generateIfEligible(id, question, "", localOnly = true)
                        }
                    }
                }
            }
        }
    }

    private fun persistVisual(id: String) {
        if (id.isTemporaryChat) return
        val ownedScope = historyScope
        val snapshot = _lines.value
        scope.launch(Dispatchers.IO) {
            sessions.saveIfCurrent(id, ownedScope, snapshot) {
                _activeSessionId.value == id && _lines.value === snapshot
            }
        }
    }

    private fun buildPromptTurns(
        latestUser: String,
        avatar: Avatar,
        name: String,
        liveCtx: String,
        persona: HomePersona,
        lines: List<ChatLine>
    ): List<ChatTurn> {
        val systemContent = buildString {
            append(persona.prompt(avatar, name))
            val memCtx = when {
                _activeSessionId.value.isTemporaryChat -> ""
                persona == HomePersona.WHALE -> whaleMemory?.context().orEmpty()
                else -> memory.promptContext(query = latestUser)
            }
            if (memCtx.isNotBlank()) {
                append("\n\n").append(memCtx)
            }
            if (liveCtx.isNotBlank()) {
                append("\n\n").append(liveCtx)
            }
        }
        val history = lines.modelHistory(persona == HomePersona.WHALE)
            .filter { !it.isRefoloVisit && "localOnly" !in it.tags && it.kind == ChatLineKind.TEXT && !it.streaming && !it.thinking && it.text.isNotBlank() }
            .filterNot { isDefaultGreeting(it.text) }
            .filter { line ->
                val author = line.tags["companion"]
                when {
                    line.role != ChatRole.ASSISTANT -> true
                    persona == HomePersona.SOLANO -> line.tags["persona"] == null
                    else -> line.tags["persona"] == persona.name && author == name
                }
            }
            .takeLast(8)
            .map { ChatTurn(it.role, it.contextText) }
        return listOf(ChatTurn(ChatRole.SYSTEM, systemContent)) + history + ChatTurn(ChatRole.USER, latestUser)
    }

    private fun sanitizeLoadedLines(list: List<ChatLine>): List<ChatLine> {
        return list.map { line ->
            if (line.role == ChatRole.ASSISTANT && line.kind == ChatLineKind.TEXT) {
                val cleaned = MoodTagParser.stripAll(line.text).second
                if (cleaned != line.text) line.copy(text = cleaned) else line
            } else {
                line
            }
        }
    }

    @Synchronized
    private fun updateLine(token: Long, id: String, transform: (ChatLine) -> ChatLine) {
        if (token != generation.get()) return
        _lines.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    companion object {
        private const val MAX_LINES = 80
        internal fun isDefaultGreeting(text: String): Boolean =
            text.removePrefix("夜色刚好，") == DEFAULT_GREETING

        internal const val DEFAULT_GREETING = "我在这里。想聊什么，或者需要我帮你留意些什么，直接告诉我。"
    }
}
