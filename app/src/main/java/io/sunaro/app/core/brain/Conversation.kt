// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.R
import io.sunaro.app.uiString
import io.sunaro.app.core.letters.CrossEntityLookup
import io.sunaro.app.core.letters.FollowCommand
import io.sunaro.app.core.letters.ProjectOpening
import io.sunaro.app.core.vault.AttachmentBatch
import io.sunaro.app.core.vault.SentAttachment
import io.sunaro.app.core.agent.AgentTask
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.profile.UserProfileStore
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.session.SessionTitleGenerator
import io.sunaro.app.core.session.historyScope
import io.sunaro.app.core.world.UnifiedControlDispatcher
import io.sunaro.app.core.world.ControlDispatchResult
import io.sunaro.app.core.world.LightConfirmation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

internal val String.isTemporaryChat get() = startsWith("temporary-")

class ConversationEngine internal constructor(
    private val router: BrainRouter,
    private val bus: SignalBus,
    private val memory: MemoryStore,
    private val sessions: SessionRepository,
    private val titleGenerator: SessionTitleGenerator,
    private val scope: CoroutineScope,
    private val controlDispatcher: UnifiedControlDispatcher? = null,
    private val liveContextBuilder: LiveContextBuilder? = null,
    private val cards: CharacterCards? = null,
    initialCardId: String = "",
    initialPersona: HomePersona = HomePersona.DEFAULT,
    private val whaleMemory: WhaleMemory? = null,
    private val identity: (account: Boolean, vision: Boolean) -> ModelIdentity = { _, _ -> ModelIdentity() },
    private val profileMemory: () -> String = { "" },
    private val isStreamingEnabled: () -> Boolean = { false },
    private val profileStore: UserProfileStore? = null,
    private val profileDestination: (account: Boolean) -> String = { "" },
    private val profileSettings: StateFlow<*>? = null,
    private val accountEpoch: StateFlow<Any>? = null,
    private val nim: io.sunaro.app.core.letters.LetterBox? = null,
    private val behavior: StateFlow<io.sunaro.app.core.letters.BehaviorPreferences>? = null
) {
    private val activeCard = MutableStateFlow(
        initialCardId.takeIf { initialPersona == HomePersona.CARD && cards?.find(it) != null }.orEmpty()
    )
    internal val cardId = activeCard.asStateFlow()
    private val card get() = cards?.find(activeCard.value)
    private val selectedPersona = MutableStateFlow(
        if (initialPersona == HomePersona.CARD && card == null) HomePersona.DEFAULT else initialPersona
    )
    internal val isolated get() = selectedPersona.value.isolated
    private val greeting get() = if (selectedPersona.value == HomePersona.CARD) null else DEFAULT_GREETING

    @Synchronized
    internal fun owns(id: String): Boolean = selectedPersona.value != HomePersona.NATIVE && sessions.getMeta(id)?.let {
        it.scope == historyScope && it.cardId == activeCard.value
    } == true

    @Synchronized
    internal fun removeCard(target: CharacterCard): Boolean {
        if (switching || activeCard.value == target.id) return false
        return cards?.remove(target) { sessions.eraseCard(target.id) } == true
    }
    internal val persona = selectedPersona.asStateFlow()
    internal val historyScope get() = selectedPersona.value.historyScope
    internal val whale get() = selectedPersona.value == HomePersona.WHALE
    private var switching = false
    private val previousSession = sessions.activeSessionId(historyScope, activeCard.value)
    private val initialMeta = sessions.ensureActiveSession(historyScope, greeting, activeCard.value)

    private val _activeSessionId = MutableStateFlow(initialMeta.id)
    private var openingSession = initialMeta.id.takeUnless { it == previousSession }
    private var offered: ProjectOpening? = null
    private fun activate(id: String) {
        openingSession = null
        val previous = _activeSessionId.value
        if (previous != id && previous.isTemporaryChat) sessions.thumbnails.clear(previous)
        _activeSessionId.value = id
    }
    val activeSessionId: StateFlow<String> = _activeSessionId.asStateFlow()

    private val prompts = ConversationPrompts(
        activeSessionId, selectedPersona, activeCard, { card }, identity, memory, whaleMemory,
        profileMemory, profileStore, controlDispatcher, profileDestination, accountEpoch, router, nim, behavior
    )

    private val _lines = MutableStateFlow(
        sanitizeLoadedLines(sessions.loadLines(initialMeta.id, recentOnly = true)).ifEmpty {
            listOfNotNull(greeting?.let { ChatLine(role = ChatRole.ASSISTANT, text = it) }).also {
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
            it.kind == ChatLineKind.TEXT && it.text.isNotBlank() && "profileGen" !in it.tags
        }

    internal fun loadEarlier() {
        val id = _activeSessionId.value
        val before = _lines.value
        if (id.isTemporaryChat || _busy.value) return
        scope.launch(Dispatchers.IO) {
            val all = sanitizeLoadedLines(sessions.loadLines(id))
            synchronized(this@ConversationEngine) {
                if (id == _activeSessionId.value && !_busy.value && all.size > before.count { "profileGen" !in it.tags } &&
                    _lines.compareAndSet(before, all)) {
                    visibleProfileChecks.clear()
                    _earlier.value = false
                }
            }
        }
    }

    @Synchronized
    internal fun toggleTemporary() {
        if (_busy.value || selectedPersona.value == HomePersona.NATIVE) return
        if (_activeSessionId.value.isTemporaryChat) {
            switchSession(sessions.ensureActiveSession(historyScope, greeting, activeCard.value).id)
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

    /** Select the matching transcript under the same lock as draft ownership and pending replies. */
    @Synchronized
    internal fun selectPersona(next: HomePersona, nextCardId: String = "", save: () -> Boolean): Boolean {
        if (switching) return false
        if (next == HomePersona.CARD && cards?.find(nextCardId) == null) return false
        if (next != HomePersona.CARD && nextCardId.isNotEmpty()) return false
        if (next == selectedPersona.value && nextCardId == activeCard.value) return true
        switching = true
        try {
            val target = if (next.historyScope != historyScope || nextCardId != activeCard.value ||
                (next == HomePersona.NATIVE && _activeSessionId.value.isTemporaryChat)) {
                sessions.ensureActiveSession(next.historyScope,
                    DEFAULT_GREETING.takeUnless { next == HomePersona.CARD }, nextCardId).also {
                    if (sessions.getMeta(it.id)?.scope != next.historyScope || it.cardId != nextCardId) return false
                }
            } else null
            val lines = target?.let { sanitizeLoadedLines(sessions.loadLines(it.id, recentOnly = true)) }
            if (!save()) return false
            if (target != null || next == HomePersona.NATIVE) stop()
            if (target != null) {
                activate(target.id)
                _lines.value = lines.orEmpty()
                _earlier.value = hasEarlier()
                setMood(Mood.CALM)
            }
            activeCard.value = nextCardId
            selectedPersona.value = next
            return true
        } finally { switching = false }
    }

    private val profileSources = listOfNotNull(profileStore?.state, cards?.entries, profileSettings, accountEpoch, nim?.state, behavior)
    // A profile-only turn must not replace the revocation guard of an earlier Nim excerpt.
    private val visibleProfileChecks = mutableMapOf<String, () -> Boolean>()

    @Synchronized
    private fun discardStaleProfileReplies() {
        if (visibleProfileChecks.isEmpty()) return
        val visible = _lines.value.mapTo(mutableSetOf()) { it.id }
        visibleProfileChecks.keys.retainAll(visible)
        val stale = visibleProfileChecks.filterValues { valid -> !valid() }.keys
        if (stale.isEmpty()) return
        visibleProfileChecks.keys.removeAll(stale)
        _lines.update { list -> list.filterNot { it.id in stale } }
    }

    fun start() {
        if (noticeJob?.isActive == true) return
        noticeJob = scope.launch {
            // Completed replies are display-only. A change of consent or receiver also clears idle UI.
            profileSources.forEach { source -> launch { source.collect { discardStaleProfileReplies() } } }
            bus.stream(Topics.REFLEX_NOTICE).collect { signal ->
                val text = signal.tags["text"].orEmpty()
                if (text.isBlank()) return@collect
                synchronized(this@ConversationEngine) {
                    if (_activeSessionId.value.isTemporaryChat || isolated || switching ||
                        selectedPersona.value == HomePersona.NATIVE) return@synchronized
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
        if (selectedPersona.value == HomePersona.NATIVE) return
        stop()
        val created = sessions.createSession(historyScope, greeting = greeting, cardId = activeCard.value)
        activate(created.id)
        openingSession = created.id
        _lines.value = sessions.loadLines(created.id)
        _earlier.value = false
        setMood(Mood.CALM)
    }

    @Synchronized
    fun switchSession(sessionId: String) {
        if (sessionId == _activeSessionId.value || !owns(sessionId)) return
        stop()
        val target = sessions.selectSession(historyScope, sessionId, activeCard.value) ?: return
        activate(target.id)
        _lines.value = sanitizeLoadedLines(sessions.loadLines(target.id, recentOnly = true))
        _earlier.value = hasEarlier()
        setMood(Mood.CALM)
    }

    @Synchronized
    fun deleteSession(sessionId: String) {
        if (!owns(sessionId)) return
        if (sessionId == _activeSessionId.value) stop()
        val nextActive = sessions.deleteSession(sessionId, fallbackGreeting = greeting)
        if (nextActive != null && nextActive.id != _activeSessionId.value && !_activeSessionId.value.isTemporaryChat) {
            activate(nextActive.id)
            _lines.value = sessions.loadLines(nextActive.id, recentOnly = true)
            _earlier.value = hasEarlier()
            setMood(Mood.CALM)
        }
    }

    @Synchronized
    fun renameSession(sessionId: String, title: String) {
        if (!owns(sessionId)) return
        sessions.renameSession(sessionId, title, manual = true)
    }

    @Synchronized
    fun togglePinSession(sessionId: String) {
        if (!owns(sessionId)) return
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

    /** Returns a local next-step hint only for the matching live retry button. */
    @Synchronized
    fun retryLastTurn(failedLineId: String, prompt: String, sessionId: String): Int? {
        if (switching || sessionId != _activeSessionId.value || _busy.value || prompt.isBlank()) return null
        val list = _lines.value
        val idx = list.indexOfFirst { it.id == failedLineId }
        val failed = list.getOrNull(idx) ?: return null
        if (failed.role != ChatRole.ASSISTANT || failed.kind != ChatLineKind.TEXT ||
            (failed.tags["persona"] == HomePersona.WHALE.name) != whale ||
            failed.tags["cardId"].orEmpty() != activeCard.value ||
            failed.tags["error"] != "true" || failed.tags["retryPrompt"] != prompt) return null
        prompts.localRetryNotice(prompt.trim())?.let { return it }
        val previous = list.getOrNull(idx - 1)
        val removeUser = previous?.role == ChatRole.USER && previous.text == prompt
        val remaining = list.filterIndexed { i, _ -> i != idx && !(removeUser && i == idx - 1) }
        // Publish the replacement in one step so a switch cannot save an intermediate deletion.
        launchTurn(prompt, completion = null, retryHistory = remaining, accountRetry = failed.tags["account"] == "true",
            voiceRetry = failed.tags["source"] == "voice", quote = "planQuote" in failed.tags)
        return null
    }

    fun send(rawInput: String) {
        launchTurn(rawInput, completion = null)
    }

    /** Check ownership under the same lock used for switching, deletion and temporary chats. */
    @Synchronized
    internal fun sendDraft(sessionId: String, text: String, intent: AgentIntent? = null): Boolean =
        sessionId == _activeSessionId.value && launchTurn(text, completion = null, intent = intent)

    @Synchronized
    internal fun sendPlan(sessionId: String, card: io.sunaro.app.core.plans.PlanCard): Boolean =
        sessionId == _activeSessionId.value && !sessionId.isTemporaryChat && selectedPersona.value == HomePersona.DEFAULT &&
            launchTurn(card.quote(), completion = null, quote = true)

    @Synchronized
    internal fun currentPlan(offer: io.sunaro.app.core.plans.PlanOffer): Boolean {
        discardStaleProfileReplies()
        return !_busy.value && !switching && selectedPersona.value == HomePersona.DEFAULT &&
            offer.session == _activeSessionId.value && sessions.getMeta(offer.session)?.scope == SessionScope.MAIN &&
            io.sunaro.app.core.plans.PlanDiscussion.offer(offer.session, _lines.value) == offer
    }

    internal val projectInvalidations get() = nim?.followUp?.invalidations ?: kotlinx.coroutines.flow.emptyFlow()

    private fun ordinary(id: String) = !switching && !id.isTemporaryChat && selectedPersona.value == HomePersona.DEFAULT &&
        _activeSessionId.value == id && owns(id)

    private fun emptyChat(id: String) = ordinary(id) && !_busy.value && !_earlier.value &&
        _lines.value.all { it.role == ChatRole.ASSISTANT && isDefaultGreeting(it.text) } &&
        sessions.getMeta(id)?.messageCount?.let { it <= _lines.value.size } == true

    @Synchronized
    internal fun skipProjectOpening(sessionId: String) {
        if (openingSession == sessionId) openingSession = null
    }

    internal suspend fun projectOpening(sessionId: String): ProjectOpening? {
        val token = synchronized(this) {
            if (openingSession != sessionId) return null
            openingSession = null
            if (!emptyChat(sessionId)) return null
            generation.get()
        }
        val fresh = nim?.followUp?.opening(sessionId) ?: return null
        return synchronized(this) {
            if (token == generation.get() && emptyChat(sessionId)) fresh.also { offered = it }
            else null
        }
    }

    internal suspend fun projectOpeningCurrent(offer: ProjectOpening) =
        synchronized(this) { offered === offer && emptyChat(offer.session) } && nim?.followUp?.current(offer) == true

    @Synchronized
    internal fun dismissProjectOpening(offer: ProjectOpening) {
        offer.finish()
        if (offered === offer) offered = null
    }

    internal suspend fun acceptProjectOpening(offer: ProjectOpening, draftEmpty: () -> Boolean): Boolean {
        if (!synchronized(this) { offered === offer && emptyChat(offer.session) && draftEmpty() }) {
            dismissProjectOpening(offer)
            return false
        }
        return nim?.followUp?.generate(offer, this) { answer ->
            if (offered !== offer || !emptyChat(offer.session) || !draftEmpty()) return@generate false
            offered = null
            // A separately saved Live transcript can precede Compose observing that turn.
            val saved = sessions.loadLines(offer.session)
            if (saved.any { it.role != ChatRole.ASSISTANT || !isDefaultGreeting(it.text) }) return@generate false
            val tags = mapOf("localOnly" to "true", "projectResult" to "true") +
                if (offer.sensitive) mapOf("profileGen" to "private") else emptyMap()
            val lines = listOf(
                ChatLine(role = ChatRole.USER, text = answer.question, tags = tags),
                ChatLine(role = ChatRole.ASSISTANT, text = answer.text, tags = tags + prompts.authorTags(false))
            )
            if (!offer.sensitive && !sessions.saveLines(offer.session, SessionScope.MAIN, lines)) return@generate false
            if (_activeSessionId.value != offer.session) return@generate false
            _lines.value = lines
            true
        } == true
    }

    /** The caller has already persisted this final user transcript. Never attach audio or provisional text. */
    internal fun recordFinalVoiceProject(sessionId: String, line: ChatLine) {
        val service = nim ?: return
        if (line.tags["source"] != "voice" || !synchronized(this) { ordinary(sessionId) }) return
        scope.launch(Dispatchers.IO) {
            if (synchronized(this@ConversationEngine) { ordinary(sessionId) }) service.followUp.observe(sessionId, line)
        }
    }

    internal suspend fun interpretHome(sessionId: String, text: String): AgentIntent? {
        val persona = selectedPersona.value
        val existing = _lines.value
        if (sessionId != _activeSessionId.value || _busy.value || sessionId.isTemporaryChat) return null
        if (persona == HomePersona.CARD || persona == HomePersona.NATIVE) return null
        if (FollowCommand.parse(text) != null || CrossEntityLookup.requestsNim(text)) return AgentIntent(AgentTool.CHAT)
        val turns = prompts.buildPromptTurns(text, prompts.signature(), "", persona, existing)
        val answer = router.inferIntent(text, "当前是主页。", account = router.usesAccountForHome(), deepSeekOnly = persona == HomePersona.WHALE,
            recent = turns.drop(1).dropLast(1).filter { AgentIntent.shareable(it.content) })
        return answer.takeIf { _activeSessionId.value == sessionId && persona == selectedPersona.value &&
            existing === _lines.value && !_busy.value }
    }

    suspend fun sendAndAwaitReply(
        rawInput: String,
        accountVoice: Boolean = false,
        expectedSessionId: String? = null,
        spokenReady: ((String) -> Unit)? = null,
        onPartial: ((String) -> Unit)? = null
    ): String? {
        val deferred = CompletableDeferred<String?>()
        var turn: Job? = null
        // A typed turn or attachment can win the race with ASR. Wait only for session-bound
        // speech and claim the free slot under the same lock as sendDraft / sendAttachment.
        while (true) {
            currentCoroutineContext().ensureActive()
            val accepted = synchronized(this) {
                if (expectedSessionId != null && expectedSessionId != _activeSessionId.value) return null
                if (_busy.value && expectedSessionId != null && onPartial != null) return@synchronized false
                if (!launchTurn(rawInput, completion = deferred, accountVoice = accountVoice,
                        spokenReady = spokenReady, onPartial = onPartial)) return null
                turn = activeJob
                true
            }
            if (accepted) break
            busy.first { !it }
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
        spokenReady: ((String) -> Unit)? = null,
        retryHistory: List<ChatLine>? = null,
        accountRetry: Boolean = false,
        voiceRetry: Boolean = false,
        intent: AgentIntent? = null,
        quote: Boolean = false
    ): Boolean {
        val text = rawInput.trim()
        if (text.isEmpty() || _busy.value || switching || selectedPersona.value == HomePersona.NATIVE ||
            (whale && onPartial != null && !accountVoice)) {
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
        discardStaleProfileReplies()
        val history = retryHistory?.filterNot { "profileGen" in it.tags } ?: _lines.value
        val inHomeVoice = spokenReady != null && onPartial != null && completion != null
        val streamMode = inHomeVoice || isStreamingEnabled()
        val viaAccount = accountVoice || accountRetry || (onPartial == null && router.usesAccountForHome())
        val persona = selectedPersona.value
        val dedicated = persona.isolated
        val imported = persona == HomePersona.CARD
        val ownedScope = persona.historyScope
        val voice = onPartial != null || accountVoice || voiceRetry
        val command = if (quote || temporary || dedicated || retryHistory != null) null else FollowCommand.parse(text)
        val recall = !quote && !temporary && !dedicated && CrossEntityLookup.requestsNim(text)
        val readOnly = command != null || recall
        openingSession = null
        offered?.let(::dismissProjectOpening)
        val (userLine, assistantPlaceholder) = prompts.beginTurn(
            text, voice, quote, dedicated, persona, streamMode, viaAccount
        )
        val replyId = assistantPlaceholder.id

        val liveCtx = if (temporary || dedicated || quote || readOnly) "" else liveContextBuilder?.buildContext(text).orEmpty()
        val selectedCard = card
        val profile = prompts.turnProfile(persona, selectedCard, temporary || command != null, voice, viaAccount,
            if (quote) "" else text, ::current)
        val profileInjected = profile.snapshot.block.isNotBlank()
        val profileStillValid = profile.stillValid
        val turns = prompts.buildPromptTurns(text, prompts.signature(), liveCtx, persona, history, profile.promptBlock, selectedCard)
        // Tag before the first token. A concurrent feedback, stop or switch can save the UI snapshot.
        val placeholder = if (!profileInjected && command != FollowCommand.ListProjects) assistantPlaceholder else assistantPlaceholder.copy(
            tags = assistantPlaceholder.tags + ("profileGen" to profile.snapshot.generation.toString()))
        if (profileInjected) visibleProfileChecks[replyId] = profileStillValid
        val submitted = (history + userLine + placeholder).window()
        _lines.value = submitted
        if (!current()) {
            completion?.complete(null)
            return true
        }
        _busy.value = true
        if (!current()) {
            completion?.complete(null)
            return true
        }

        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val response = ConversationReply(text, bus)
            var cancelled = false
            var localLight: ControlDispatchResult? = null
            val turnJob = requireNotNull(coroutineContext[Job])
            // A stalled provider may never emit another token, even after a Done event.
            val watchers = if (!profileInjected) emptyList() else profileSources.map { source ->
                launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    source.first { !profileStillValid() }
                    turnJob.cancel()
                }
            }
            try {
                // Publish the turn before touching disk. Stop or a session switch may have
                // already saved a newer snapshot by the time the writer obtains its lock.
                if (!temporary) {
                    sessions.saveIfCurrent(sessionId, ownedScope, submitted.dropLast(1)) {
                        current() && _lines.value === submitted
                    }
                }
                if (!current() || !profileStillValid()) return@launch
                val online = viaAccount || router.hasCloudModel()
                val route = if (imported || quote || inHomeVoice || readOnly) null else intent ?: if (retryHistory == null && controlDispatcher != null && online)
                    router.inferIntent(text, "当前是主页。", account = viaAccount, deepSeekOnly = persona == HomePersona.WHALE,
                        recent = if (profileInjected) emptyList() else turns.drop(1).dropLast(1).filter { AgentIntent.shareable(it.content) }) else null
                if (!current() || !profileStillValid()) return@launch
                if (retryHistory == null && !dedicated && route != null) {
                    io.sunaro.app.core.agent.AgentTaskKind.entries.singleOrNull { it.name == route.tool.name }?.let {
                        response.handoff(AgentTask(kind = it, prompt = text))
                    }
                }
                // Live commands have already passed the in-call router. A chat fallback has no action authority.
                if (!readOnly && !inHomeVoice && !imported && !quote && retryHistory == null && (!online || route?.tool == AgentTool.CONTROL)) {
                    localLight = controlDispatcher?.tryLocal(text) { current() && profileStillValid() && homeGeneration.get() == home }
                }
                if (!current() || !profileStillValid()) return@launch
                if (command != null || recall && !profile.hasNimExcerpt) {
                    val reply = command?.let { nim?.followUp?.command(it, sessionId) } ?: uiString(R.string.follow_unavailable)
                    response.acc.append(reply)
                    response.completed = true
                    if (current()) spokenReady?.invoke(reply)
                } else if (localLight != null) {
                    response.acc.append(localLight.cleanedText)
                    response.completed = true
                } else withContext(profile.dispatch) {
                    if (!current() || !profileStillValid()) return@withContext
                    val request = BrainRequest(turns = turns, purpose = BrainPurpose.CHAT,
                        homeText = viaAccount, deepSeekOnly = persona == HomePersona.WHALE)
                    suspend fun answer(input: BrainRequest): Boolean {
                        router.stream(input, onOfflineReply = { response.offlineReply = true }).collect { chunk ->
                            if (!current() || !profileStillValid()) return@collect
                            response.accept(chunk, onPartial, streamMode, imported || profileInjected || quote,
                                update = { transform -> updateLine(token, replyId, transform) },
                                onMood = { mood -> synchronized(this@ConversationEngine) { if (current()) setMood(mood) } })
                        }
                        if (inHomeVoice && current() && profileStillValid() && response.completed && !response.errorOccurred) {
                            val spoken = ActionTagMask.maskForDisplay(response.acc.toString())
                            if (spoken.isNotBlank()) {
                                spokenReady?.invoke(spoken)
                                return !response.offlineReply
                            }
                        }
                        return false
                    }
                    if (!inHomeVoice) answer(request)
                    else router.homeVoiceReply(request, online, publish = { body ->
                        if (current() && profileStillValid()) updateLine(token, replyId) {
                            it.copy(tags = it.tags + ("voiceExpanded" to body))
                        }
                    }, oral = ::answer)
                }
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } catch (_: Exception) {
                response.fail()
            } finally {
                watchers.forEach { it.cancel() }
                if (cancelled || !current() || !profileStillValid()) {
                    val staleProfile = current() && profileInjected && (cancelled || !profileStillValid())
                    if (staleProfile) {
                        synchronized(this@ConversationEngine) {
                            if (current()) {
                                discardStaleProfileReplies()
                                _lines.update { list -> list.filterNot { it.id == replyId } }
                                _busy.value = false
                            }
                        }
                    } else {
                        synchronized(this@ConversationEngine) { if (current()) _busy.value = false }
                    }
                    completion?.complete(null)
                } else {
                    val rawFinal = response.acc.toString().ifBlank { "我在这里。" }
                    val excluded = inHomeVoice || imported || quote || profileInjected || readOnly
                    val dispatched = localLight ?: response.dispatch(rawFinal, controlDispatcher, excluded, ::current)
                    val plain = response.replyText(rawFinal, dispatched, excluded)
                    val contextReply = if (profile.hasNimExcerpt && !response.errorOccurred)
                        uiString(R.string.follow_from_nim) + "\n" + plain else plain
                    val additions = response.additions(dispatched)
                    // Publish the reply and related lines together. A collector can switch sessions
                    // synchronously, so never read the next session's lines to persist this turn.
                    val snapshot = synchronized(this@ConversationEngine) {
                        if (!current() || !profileStillValid()) {
                            _lines.update { list -> list.filterNot { it.id == replyId } }
                            return@synchronized null
                        }
                        val sameHome = homeGeneration.get() == home
                        _lightConfirmation.value = dispatched?.confirmation?.takeIf { sameHome }
                        if (!current() || !profileStillValid()) return@synchronized null
                        _suggestion.value = dispatched?.suggestion?.takeIf { sameHome || it.connection == null }
                        if (current() && !response.receivedMood && !response.errorOccurred) setMood(Mood.CALM)
                        if (!current() || !profileStillValid()) return@synchronized null
                        val updated = response.project(
                            _lines.value, userLine.id, replyId, contextReply, readOnly || localLight != null || liveCtx.isNotBlank(),
                            !readOnly && !temporary && !voice && !dedicated && !quote, sessionId, localQuestion = readOnly
                        )
                        _lines.value = if (additions.isEmpty()) updated else (updated + additions).window()
                        if (current() && profileStillValid()) _lines.value else null
                    }
                    if (snapshot != null && !temporary) {
                        sessions.saveIfCurrent(sessionId, ownedScope, snapshot) {
                            current() && profileStillValid() && _lines.value === snapshot
                        }
                    }
                    if (current() && profileStillValid() && !temporary && !dedicated && response.completed && !response.errorOccurred && response.acc.isNotBlank() &&
                        !readOnly && !quote && localLight == null && liveCtx.isBlank()) {
                        if (persona == HomePersona.DEFAULT && nim != null && snapshot != null) {
                            snapshot.singleOrNull { it.id == userLine.id }?.let { saved ->
                                runCatching { nim.observeProject(sessionId, saved) }
                            }
                        }
                        if (!voice && persona == HomePersona.DEFAULT) onOrdinaryText(sessionId, text, userLine.createdAt)
                        if (!profileInjected) {
                            runCatching { memory.observe(text, contextReply, response.replyMood.key, scope = SessionScope.MAIN.name) }
                        }
                    }
                    synchronized(this@ConversationEngine) { if (current()) _busy.value = false }
                    completion?.complete(if (!current() || !profileStillValid() || (accountVoice && (!response.completed || response.errorOccurred))) null else contextReply)
                    launch {
                        if (!readOnly && !temporary && !quote && current() && profileStillValid() && localLight == null && liveCtx.isBlank() && !response.errorOccurred) runCatching {
                            titleGenerator.generateIfEligible(sessionId, text, if (profileInjected) "" else contextReply,
                                localOnly = voice || viaAccount || dedicated || response.offlineReply || profileInjected)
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
        offered?.let(::dismissProjectOpening)
        openingSession = null
        generation.incrementAndGet()
        _suggestion.value = null
        _lightConfirmation.value = null
        activeJob?.cancel()
        activeJob = null
        visibleProfileChecks.clear()
        _busy.value = false
        _lines.update { list ->
            list.mapNotNull { line ->
                when {
                    "profileGen" in line.tags -> null
                    (line.thinking || line.streaming) && line.text.isBlank() && line.tags["voiceExpanded"].isNullOrBlank() -> null
                    line.streaming || line.thinking -> line.copy(streaming = false, thinking = false)
                    else -> line
                }
            }
        }
        sessions.saveLines(_activeSessionId.value, historyScope, _lines.value)
    }

    @Synchronized
    internal fun liveContext(id: String, query: String): String {
        if (switching || selectedPersona.value == HomePersona.NATIVE || id != _activeSessionId.value || query.isBlank()) return ""
        return prompts.liveContext(id, query, _lines.value, isolated)
    }

    /** Only the question and answer enter the selected conversation. The separate local vault
     * receives reviewed copies on non-temporary sends only.
     * The isolated request cannot dispatch actions, populate memory or replay file bytes on retry. */
    @Synchronized
    internal fun sendAttachment(
        id: String, persona: HomePersona, question: String, release: () -> Unit,
        attachments: AttachmentBatch? = null,
        analyze: suspend () -> String
    ): Boolean {
        if (switching || id != _activeSessionId.value || _busy.value ||
            selectedPersona.value != persona || persona == HomePersona.NATIVE || question.isBlank()) return false
        val token = generation.incrementAndGet()
        fun current() = token == generation.get() && id == _activeSessionId.value && selectedPersona.value == persona
        val tags = prompts.cardTag() + mapOf("source" to "attachment", "localOnly" to "true", "persona" to persona.name)
        val user = ChatLine(role = ChatRole.USER, text = question, tags = tags)
        val hasImages = attachments?.hasImages == true
        val account = if (hasImages) router.visionTarget()?.isAccount == true else router.usesAccountForHome()
        val pending = ChatLine(role = ChatRole.ASSISTANT, text = "", thinking = true,
            tags = tags + prompts.authorTags(account = account, vision = hasImages))
        _busy.value = true
        if (!current()) return false
        _suggestion.value = null
        _lightConfirmation.value = null
        _lines.value = (_lines.value + user + pending).window()
        if (!current()) return false
        val owner = historyScope
        val job = scope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val items = attachments?.previews(sessions.thumbnails, id).orEmpty()
                val snapshot = synchronized(this@ConversationEngine) {
                    if (!current()) {
                        sessions.thumbnails.remove(items)
                        return@launch
                    }
                    if (items.isNotEmpty()) updateLine(token, user.id) {
                        it.copy(tags = it.tags + SentAttachment.tags(items))
                    }
                    _lines.value
                }
                if (!id.isTemporaryChat) sessions.saveIfCurrent(id, owner, snapshot.filterNot { it.id == pending.id }) {
                    current() && _lines.value === snapshot
                }
                if (!current()) return@launch
                val answer = analyzeAttachment(analyze)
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

    /** One visible voice question with independently timed playback and Markdown streams. */
    @Synchronized
    internal fun beginLiveReply(
        sessionId: String, question: String, video: Boolean, local: Boolean, expanded: Boolean,
        onSaved: (String, ChatLine) -> Unit
    ): io.sunaro.app.core.live.LiveReply? {
        if (switching || selectedPersona.value == HomePersona.NATIVE || _busy.value ||
            _activeSessionId.value != sessionId || question.isBlank()) return null
        val token = generation.incrementAndGet()
        val ownedScope = historyScope
        val source = buildMap {
            put("source", "voice")
            put("realtime", "true")
            // A final transcript is user input. It contains no image or screen data.
            if (video) put("videoCall", "true")
            if (local) {
                put("localOnly", "true")
                // Use the same display-only boundary as a private project preview. Even
                // a subsequent save of the entire window must omit both sides of a tool turn.
                put("profileGen", "live-private")
            }
            if (isolated) {
                putAll(prompts.cardTag())
                put("persona", selectedPersona.value.name)
            }
        }
        val user = ChatLine(role = ChatRole.USER, text = question, tags = source)
        val response = ChatLine(role = ChatRole.ASSISTANT, text = "", streaming = true,
            tags = source + ("inReplyTo" to user.id))
        _suggestion.value = null
        _lightConfirmation.value = null
        _busy.value = true
        val initial = (_lines.value + user).window()
        _lines.value = (initial + response).window()
        fun current() = generation.get() == token && _activeSessionId.value == sessionId
        if (!local && !sessionId.isTemporaryChat) scope.launch(Dispatchers.IO) {
            sessions.saveIfCurrent(sessionId, ownedScope, initial) {
                current() && _lines.value.lastOrNull()?.let { it.id == response.id && it.streaming } == true
            }
        }
        return io.sunaro.app.core.live.LiveReply(expanded) { frame ->
            synchronized(this@ConversationEngine) {
                if (!current()) return@synchronized
                val extra = buildMap {
                    if (frame.expanded.isNotEmpty()) put("voiceExpanded", frame.expanded)
                    if (frame.interrupted) put("liveInterrupted", "true")
                }
                updateLine(token, response.id) {
                    it.copy(text = frame.caption, streaming = !frame.complete, tags = response.tags + extra)
                }
                if (frame.complete) {
                    _busy.value = false
                    val final = _lines.value
                    if (!local && !sessionId.isTemporaryChat) scope.launch(Dispatchers.IO) {
                        sessions.saveIfCurrent(sessionId, ownedScope, final) {
                            sameVisibleHistory(sessionId, final)
                        }
                        if (ownedScope == SessionScope.MAIN && _activeSessionId.value == sessionId) {
                            onSaved(sessionId, user)
                            titleGenerator.generateIfEligible(sessionId, question, "", localOnly = true)
                        }
                    }
                }
            }
        }
    }

    @Synchronized
    internal fun clearLivePrivate(sessionId: String) {
        if (_activeSessionId.value == sessionId) {
            _lines.update { lines -> lines.filterNot { it.tags["profileGen"] == "live-private" } }
        }
    }

    /** A user-requested display attachment. Never invoke an analyzer or a send route here. */
    @Synchronized
    internal fun attachLiveScreenshot(sessionId: String, item: SentAttachment): Boolean {
        if (switching || _activeSessionId.value != sessionId || selectedPersona.value == HomePersona.NATIVE) return false
        val line = ChatLine(role = ChatRole.USER, text = item.title,
            tags = SentAttachment.tags(listOf(item)) + ("localOnly" to "true"))
        _lines.update { (it + line).window() }
        persistVisual(sessionId)
        return true
    }

    /** Visible user questions join the same conversation. Never parse a visual response as an action. */
    @Synchronized
    internal fun beginVisualQuestion(id: String, question: String): ((String) -> Unit)? {
        if (switching || selectedPersona.value == HomePersona.NATIVE || _activeSessionId.value != id || _busy.value) return null
        _suggestion.value = null
        _lightConfirmation.value = null
        val dedicated = isolated
        val source = if (dedicated) prompts.cardTag() + mapOf("source" to "vision", "persona" to selectedPersona.value.name)
            else mapOf("source" to "vision")
        val author = prompts.authorTags(router.visionTarget()?.isAccount == true, vision = true)
        val user = ChatLine(role = ChatRole.USER, text = question, tags = source)
        _lines.update { (it + user).window() }
        persistVisual(id)
        return { answer ->
            synchronized(this) {
                if (id == _activeSessionId.value && _lines.value.lastOrNull { it.role == ChatRole.USER }?.id == user.id &&
                    _lines.value.none { it.tags["inReplyTo"] == user.id } && answer.isNotBlank()) {
                    val response = ChatLine(role = ChatRole.ASSISTANT, text = answer,
                        tags = source + author + ("inReplyTo" to user.id))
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

    // A screenshot may already follow the streaming reply. Checking only the last
    // message ID would either discard the completed reply or allow a stale snapshot
    // with that same attachment to replace it. Ignore display-only private turns.
    private fun sameVisibleHistory(id: String, snapshot: List<ChatLine>): Boolean {
        if (_activeSessionId.value != id) return false
        val current = _lines.value
        return current === snapshot ||
            current.filterNot { "profileGen" in it.tags } == snapshot.filterNot { "profileGen" in it.tags }
    }

    private fun persistVisual(id: String) {
        if (id.isTemporaryChat) return
        val ownedScope = historyScope
        val snapshot = _lines.value
        scope.launch(Dispatchers.IO) {
            sessions.saveIfCurrent(id, ownedScope, snapshot) {
                sameVisibleHistory(id, snapshot)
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
