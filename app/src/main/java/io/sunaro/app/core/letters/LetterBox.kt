// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.R
import io.sunaro.app.uiString
import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.withIntelligence
import io.sunaro.app.core.evolution.MemoryProfile
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.notebook.NoteContinuity
import io.sunaro.app.core.notebook.NoteExcerpt
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.plans.PlanCards
import io.sunaro.app.core.plans.PlanDiscussion
import io.sunaro.app.core.plans.PlanOffer
import io.sunaro.app.core.profile.ProfileRequestSnapshot
import io.sunaro.app.core.profile.ProfileSurface
import io.sunaro.app.core.profile.UserProfileStore
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.vault.AttachmentBatch
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class LetterBox(
    private val delivery: MailDelivery,
    private val resource: (Int) -> String,
    private val names: () -> Array<String>,
    private val settings: CoreSettingsRepository,
    private val store: JsonStore,
    private val router: BrainRouter,
    private val sessions: SessionRepository,
    private val scope: CoroutineScope,
    private val profile: StateFlow<MemoryProfile>? = null,
    search: suspend (Lookup, suspend () -> Boolean) -> List<Evidence> = PublicResearch::search,
    latest: suspend (RevisionSource, suspend () -> Boolean) -> Evidence? = PublicResearch::latest,
    private val profileBase: UserProfileStore? = null,
    private val notes: NoteRepository? = null,
    private val scheduler: RoutineScheduler? = null,
    briefReader: BriefReader? = null,
    briefDelivery: BriefDelivery? = null,
    worldNodes: () -> List<io.sunaro.app.core.world.PhysicalNode> = { emptyList() },
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val lock = Mutex()
    private val authority = settings.routineAuthority
    init { scheduler?.let { settings.bindRoutineScheduler(it) } }
    private val mutable = MutableStateFlow(Mailbox(pauseRevision = -1L))
    val state = mutable.asStateFlow()
    fun canAct(revision: Long): Boolean {
        val current = state.value
        return revision >= 0 && revision == current.pauseRevision && !current.paused && !unreadable.value
    }
    val busy = MutableStateFlow(false)
    internal data class LiveReply(val at: Long, val text: String = "", val profileGeneration: Long? = null)
    // A model can repeat the entire profile. These replies never enter the mailbox, work queue or transcript.
    internal data class PersonalReply(val at: Long, val text: String, val generation: Long?, val grant: LetterAccess,
        val excerpt: HomeExcerpt? = null, val noteExcerpt: NoteExcerpt? = null)
    private val personal = MutableStateFlow<List<PersonalReply>>(emptyList())
    val personalReplies = personal.asStateFlow()
    private val _live = MutableStateFlow<LiveReply?>(null)
    internal val live: kotlinx.coroutines.flow.StateFlow<LiveReply?> = _live
    val problem = MutableStateFlow(false)
    private val chatIssue = MutableStateFlow<String?>(null)
    val chatProblem = chatIssue.asStateFlow()
    private val _unreadable = MutableStateFlow(false)
    val unreadable = _unreadable.asStateFlow()
    private var loaded = false
    private var generating: Job? = null
    private val access get() = settings.current().letters
    private val now get() = clock()

    fun target(): LetterTarget? = if (router.usesAccountForChat())
        LetterTarget(LetterTarget.ACCOUNT, "DeepSeek · deepseek-flash")
    else if (router.mode.value == BrainMode.CLOUD) LetterTarget.api(settings.current().brain) else null

    private val dispatch = LetterDispatch(delivery, clock, { access }, { target()?.id }, ::homeExists) { memory ->
        memory.deliveryLinks(::availableFacts)
    }

    private val requests = LetterRequests(
        router, state, names, clock, { access }, ::target, ::exists
    )

    private val initiative = Initiative(lock, ::load, ::save, delivery, clock, { access },
        { it.isEmpty() || homeExists(it) }, resource, requests::complete)

    val briefings = if (briefReader != null && briefDelivery != null) LocalBriefings(store, settings,
        briefReader, briefDelivery, { state.value }, { !unreadable.value }, clock).also { settings.briefings = it } else null

    val followUp = ProjectFollowUp(lock, ::load, ::save, settings, store, sessions, state, profile,
        briefings, delivery, clock, { target()?.id }, { !unreadable.value })
    suspend fun following() = followUp.following()
    suspend fun reviewProjects() = followUp.review()

    val tools = NimTools(lock, ::load, ::save, delivery, { access.notify }, clock,
        access = { access }, authority = authority, scheduler = scheduler, notes = notes, briefings = briefings,
        worldNodes = worldNodes)

    val tasks = TaskBoard(lock, ::load, ::save, delivery, clock, { access }, { target()?.id },
        requests.taskExecutor(resource), resource, latest = latest, search = search)

    suspend fun exchange(prior: OfflineTicket?, ticket: OfflineTicket?): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            box.ticket == prior && (ticket == null || (!box.paused && ticket.valid(now))) && save(box.copy(ticket = ticket))
        }
    }

    suspend fun receive(ticket: OfflineTicket, raw: String): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            val output = ticket.verify(raw, now) ?: return@withLock false
            if (box.paused || box.ticket != ticket || box.tasks.size >= 24 || box.tasks.any { it.id == ticket.id })
                return@withLock false
            val result = AgentTaskState(ticket.left, TaskKind.CHECKLIST, now, id = ticket.id, offline = true,
                output = output).transition(now, TaskPhase.REVIEW, TaskEvent.READY)
            save(box.copy(ticket = null, tasks = listOf(result) + box.tasks))
        }
    }

    fun homePreferences(): Pair<PartnerMemory, List<String>>? {
        val box = state.value
        val grant = access
        if (box.paused || !CrossEntityLookup.permitted(settings.current(), box.memory) || grant.destination != target()?.id) return null
        val facts = box.memory.homePreferences(grant)
        return if (facts.isEmpty()) null else box.memory to facts
    }

    @Volatile private var lookupRevision = 0L
    internal class NimExcerpt(val block: String, val current: () -> Boolean)

    /** A named, read-only lookup in a call has the same revocation boundary as a written reply. */
    internal fun homeForCall(query: String): NimExcerpt? {
        val original = state.value
        val config = settings.current()
        val revision = lookupRevision
        if (unreadable.value || original.paused || config.letters.destination != target()?.id) return null
        val excerpt = CrossEntityLookup.fromHome(query, config, original.memory, sessions, ::availableFacts) ?: return null
        return NimExcerpt(excerpt.block) {
            val latest = state.value
            revision == lookupRevision && !unreadable.value && !latest.paused &&
                latest.pauseRevision == original.pauseRevision && latest.memory == original.memory &&
                config.letters.sameSources(access) && config.letters.destination == target()?.id && excerpt.valid()
        }
    }

    fun forHome(query: String, persona: HomePersona, temporary: Boolean, destination: String = access.destination): NimExcerpt? {
        val box = state.value
        val config = settings.current()
        val grant = config.letters
        if (unreadable.value || grant.destination != destination || grant.destination != target()?.id) return null
        val revision = lookupRevision
        val block = CrossEntityLookup.fromNim(query, config, box, persona, temporary) ?: return null
        return NimExcerpt(block) {
            val latest = state.value
            revision == lookupRevision && !unreadable.value && !latest.paused && latest.pauseRevision == box.pauseRevision &&
                latest.stillContainsLookup(box) && latest.memory == box.memory &&
                grant.sameSources(access) && grant.destination == target()?.id &&
                CrossEntityLookup.permitted(settings.current(), latest.memory)
        }
    }

    // Appending an unrelated letter does not revoke the original projection. Match by object
    // identity so deleting, editing or reloading the source cannot revive an old disclosure.
    private fun Mailbox.stillContainsLookup(original: Mailbox): Boolean {
        if (messages === original.messages) return true
        val window = original.messages.takeLast(40)
        if (window.isEmpty()) return true
        val first = messages.indexOfFirst { it === window.first() }
        return first >= 0 && window.indices.all { messages.getOrNull(first + it) === window[it] }
    }

    private fun HomeExcerpt.valid() = current(sessions) &&
        CrossEntityLookup.permitted(settings.current(), state.value.memory) &&
        (facts.isEmpty() || facts.all { link -> availableFacts().any { it.id == link.id && MemoryLink.of(it) == link } })

    suspend fun setCrossLookup(enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            val book = box.memory
            // A single explicit re-enable also restores legacy per-direction switches.
            if (enabled && book.active(access) && (!book.shareHome || !book.shareWithHome) &&
                !save(box.copy(memory = book.copy(shareHome = true, shareWithHome = true)))) return@withLock false
            if (!settings.update { it.copy(letters = it.letters.copy(crossLookup = enabled, homeHistorySince = null)) }) {
                return@withLock false
            }
            if (!enabled) {
                lookupRevision++
                personal.update { replies -> replies.filter { it.excerpt == null } }
                _live.value = null
                generating?.cancel()
            }
            followUp.reviewLocked()
            true
        }
    }

    fun <T> withGrantLock(block: () -> T) = authority.locked(block)

    suspend fun backgroundAllowed() = lock.withLock { !load().paused && !unreadable.value }

    fun availableFacts() = if (access.crossLookup && settings.current().access.shares("MAIN"))
        profile?.value?.facts.orEmpty().filter(PartnerMemory::eligible) else emptyList()

    suspend fun updateMemory(expected: PartnerMemory, grant: LetterAccess,
        edit: (PartnerMemory) -> PartnerMemory?): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            if (box.paused || grant != access || !grant.enabled || grant.cloudSince <= 0 || grant.destination != target()?.id ||
                box.memory != expected) return@withLock false
            val current = if (expected.active(grant)) expected else PartnerMemory(grant.cloudSince, grant.destination)
            val next = edit(current) ?: return@withLock false
            if (next.shareHome && !current.shareHome && !settings.current().access.shares("MAIN")) return@withLock false
            if (!next.active(grant) || next.saved.size + next.links.size > 16 ||
                next.linked(availableFacts()).size != next.links.size) return@withLock false
            save(box.copy(memory = next)).also { if (it) followUp.reviewLocked() }
        }
    }

    fun rememberPreference(text: String, expected: LetterAccess,
        previous: WorkGuidance = state.value.currentGuidance(), authorize: Boolean = true) = scope.launch(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            val next = previous.edit(text, expected, authorize)
            if (box.paused || access != expected || box.currentGuidance() != previous || next == null ||
                (!next.draft && next.destination != target()?.id)) problem.value = true
            else save(box.copy(guidance = "", workGuidance = next))
        }
    }

    fun dismissOffer(offer: ResearchOffer) = scope.launch(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            if (box.messages.any { it.offer == offer }) save(box.copy(messages = box.messages.map {
                if (it.offer == offer) it.copy(offer = null, offerClosed = true) else it
            }))
        }
    }

    fun feedback(id: String, action: Feedback) = scope.launch(Dispatchers.IO) {
        lock.withLock {
            val current = load()
            val next = Reflection.feedback(current, id, action, now)
            if (next != current && save(next)) initiative.schedule(next)
        }
    }

    fun stopRemaining(id: String) = scope.launch(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            val part = box.pending?.takeIf { it.id == id } ?: return@withLock
            val stopped = if (part.thread.isBlank()) box.cleared()
                else Reflection.feedback(box, part.thread, Feedback.SOLVED, now)
            if (save(stopped.copy(pending = null))) initiative.schedule(stopped)
        }
    }

    fun pause(value: Boolean) = scope.launch(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            if (box.paused == value) return@withLock
            // A reserved clue has no due time. Resuming must not revive its in-flight result.
            val active = if (value && box.due == 0L && box.received > 0L) box.cleared() else box
            val next = active.withMonitors(active.monitors.map {
                it.copy(generation = java.util.UUID.randomUUID().toString())
            }).copy(paused = value, pending = null, meeting = null,
                workflow = box.workflow.copy(revision = box.workflow.revision + 1), tasks = box.tasks.map {
                when {
                    it.alarmReminder -> it
                    it.watch?.checking == true || it.phase == TaskPhase.RUNNING -> it.interrupted(now)
                    value && it.checklistCheckAt > 0 -> it.copy(checklistCheckAt = 0L, version = it.version + 1)
                    else -> it
                }
            }, thoughts = box.thoughts.map {
                if (it.stage == ThoughtStage.CONSIDERING) it.copy(stage = ThoughtStage.INTERRUPTED, userAsked = false) else it
            })
            if (save(next)) {
                cancelReply()
                if (value) {
                    tools.clearRoutineConfirmations()
                    delivery.dismissMail()
                }
                initiative.schedule(next)
                tasks.syncLocked(next)
                followUp.reviewLocked()
            }
        }
    }

    private fun cancelReply() {
        chatIssue.value = null
        personal.value = emptyList()
        _live.value = null
        generating?.cancel()
    }

    private fun Mailbox.checkedRoutines(coldStart: Boolean = false): Mailbox =
        checkedRoutines(authority, { access }, tools, clock, coldStart)

    private fun load(): Mailbox {
        if (!loaded) {
            val stored = store.read("letters", Mailbox.serializer())
            _unreadable.value = stored == null && (store.exists("letters") ||
                store.fileFor("letters").resolveSibling("letters.json.bak").exists())
            if (_unreadable.value) problem.value = true
            val box = stored ?: Mailbox()
            // Selected files and grants are single-turn capabilities. Never replay a job after process death.
            val checked = box.checkedRoutines(coldStart = true).let { restored ->
                if (restored.messages.none { it.comparison.isNotEmpty() }) restored else
                    restored.copy(messages = restored.messages.map {
                        if (it.comparison.isBlank()) it else it.copy(
                            text = uiString(R.string.follow_compare_stopped), comparison = "")
                    }, unread = true)
            }
            // Publish only after checking the separate encrypted authority, even if repair cannot be saved.
            if (checked != box && !store.write("letters", Mailbox.serializer(), checked)) problem.value = true
            mutable.value = checked
            loaded = true
            reconcileSchedule(box, checked)
            briefings?.reconcile()
        }
        return mutable.value
    }

    private fun reconcileSchedule(previous: Mailbox, current: Mailbox) {
        if (scheduler != null) authority.locked { scheduler.reconcile(previous, current, access) }
    }

    private fun save(box: Mailbox): Boolean {
        if (_unreadable.value) {
            problem.value = true
            return false
        }
        val previous = mutable.value
        val reconciled = dispatch.reconcile(previous, box)
        val revision = previous.pauseRevision + if (previous.paused != reconciled.paused) 1 else 0
        val updated = if (reconciled.pauseRevision == revision) reconciled else reconciled.copy(pauseRevision = revision)
        val persisted = if (updated.messages.none { line ->
                line.followRevision.isNotBlank() || line.attachments.any { it.temporary }
            }) updated
            else updated.copy(messages = updated.messages.map { line ->
                if (line.followRevision.isNotBlank()) line.copy(text = uiString(R.string.follow_private))
                else line.copy(attachments = line.attachments.filterNot { it.temporary })
            })
        val saved = store.write("letters", Mailbox.serializer(), persisted)
        problem.value = !saved
        if (saved) {
            authority.locked {
                mutable.value = updated
                if (previous.paused != updated.paused) briefings?.reconcile(boundary = true)
            }
            reconcileSchedule(previous, updated)
            val retained = updated.messages.flatMap { it.attachments }.toSet()
            store.thumbnails.remove(previous.messages.flatMap { it.attachments }.filterNot { it in retained })
            dispatch.saved(previous, updated)
            if (previous.monitors.map { it.generation } != updated.monitors.map { it.generation } || previous.paused != updated.paused)
                delivery.monitor(updated.monitoring(now))
        }
        return saved
    }

    fun start() {
        profileBase?.let { store ->
            scope.launch(Dispatchers.IO) {
                store.state.collect {
                    personal.update { replies -> replies.filter { it.generation == null || it.generation == store.current.generation } }
                }
            }
        }
        notes?.let { repo ->
            scope.launch(Dispatchers.IO) {
                repo.index.collect {
                    personal.update { replies -> replies.filter { it.noteExcerpt?.current(repo) != false } }
                }
            }
        }
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                val box = load()
                val active = when {
                    !access.enabled -> box.forgetThoughts()
                    now > LocalInitiative.expiresAt(box.excerpt, box.received) -> box.cleared()
                    else -> box
                }
                val clean = active.copy(ticket = active.ticket?.takeIf { it.valid(now) },
                    meeting = active.meeting?.takeIf { !active.paused && it.valid(now) }).reconcileProjects(access, now)
                val valid = dispatch.reconcile(box, clean)
                if (valid != box && save(valid) && valid.tasks != box.tasks) tasks.syncLocked(valid)
                if (load().monitor != null) delivery.monitor(load().monitoring(now))
                load().pending?.let { delivery.part(it.due) }
            }
            if (!state.value.paused) briefings?.refresh()
            launch { followUp.changes.collect { followUp.review() } }
            dispatch.start(scope, state, ::deliverNext)
            tasks.restore()
            combine(sessions.index, settings.settings.map { it.letters to it.access.shares("MAIN") }.distinctUntilChanged(),
                profile ?: flowOf(MemoryProfile())) { _, _, _ -> Unit }
                .collect {
                    lock.withLock {
                        var box = load()
                        val reconciled = dispatch.reconcile(box, box.reconcileProjects(access, now).checkedRoutines())
                        personal.update { replies -> replies.filter {
                            it.grant.sameSources(access) &&
                                it.excerpt?.valid() != false &&
                                (notes == null || it.noteExcerpt?.current(notes) != false)
                        } }
                        reconcileSchedule(box, reconciled)
                        val book = reconciled.memory
                        val clean = if (!book.active(access)) PartnerMemory()
                            else book.copy(links = book.linked(availableFacts()).map { it.first })
                        if (clean != book || reconciled != box) {
                            val next = reconciled.copy(memory = clean)
                            if (save(next)) {
                                if (next.tasks != box.tasks) tasks.syncLocked(next)
                                box = next
                            }
                        }
                        if (!exists(box)) {
                            save(box.cleared())
                            delivery.schedule(0)
                        }
                        initiative.refreshLocked()
                    }
                }
        }
    }

    private fun homeExists(id: String) = access.watchesHome && settings.current().access.shares("MAIN") && !id.isTemporaryChat &&
        sessions.getMeta(id)?.let { it.scope == SessionScope.MAIN && it.cardId.isEmpty() } == true

    private fun exists(box: Mailbox) = box.source.isEmpty() || homeExists(box.source)

    fun chooseIntelligence(level: Int) {
        val selected = target()
        updateSettings { current ->
            val next = current.withIntelligence(level)
            if (level != 2 || selected == null || selected != target()) next
            else {
                val active = next.letters
                val allowed = if (active.destination == selected.id && active.independentChat) active
                    else active.allowModel(selected.id, now)
                next.copy(letters = allowed.copy(reflectSince = allowed.reflectSince.takeIf { it > 0 } ?: now))
            }
        }
    }

    fun change(transform: (LetterAccess) -> LetterAccess) =
        updateSettings { it.copy(letters = transform(it.letters)) }

    private fun updateSettings(transform: (io.sunaro.app.core.CoreSettings) -> io.sunaro.app.core.CoreSettings) {
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                val old = access
                if (!settings.update(transform)) {
                    problem.value = true
                    return@withLock
                }
                val checked = load().checkedRoutines()
                if (checked != load()) save(checked)
                reconcileSchedule(load(), load())
                if (!access.notify) delivery.dismiss()
                if (!access.notify || !access.checksMail) delivery.dismissMail()
                if (!access.sameSources(old) || (old.reflects && !access.reflects)) {
                    cancelReply()
                    delivery.schedule(0)
                    val box = load().forgetThoughts()
                    val revoked = !access.enabled || access.destination != old.destination || old.cloudSince != access.cloudSince
                    val next = if (!revoked) box else box.reconcileProjects(old.offline(), now)
                    if (save(next)) tasks.syncLocked(next)
                } else if (access.limit != old.limit || access.uncapped != old.uncapped) {
                    initiative.schedule(load())
                }
                followUp.reviewLocked()
            }
        }
    }

    fun read(expected: Letter? = state.value.messages.lastOrNull()) {
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                val box = load()
                if (box.messages.lastOrNull() != expected) return@withLock
                if (!box.unread || save(box.copy(unread = false))) delivery.dismiss()
            }
        }
    }

    /** Explicit screenshot attachment. Do not submit to a model or the initiative queue. */
    internal suspend fun attachLiveScreenshot(
        item: io.sunaro.app.core.vault.SentAttachment, valid: () -> Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            if (!valid() || unreadable.value || box.paused) return@withLock false
            save(box.append(listOf(Letter(item.title, now, mine = true, chatOnly = true, attachments = listOf(item)))))
        }
    }

    fun recordCall(summary: String) = scope.launch(Dispatchers.IO) {
        if (summary.isBlank()) return@launch
        lock.withLock {
            val box = load()
            val last = box.calls.lastOrNull()?.time ?: 0L
            val next = if (last == Long.MAX_VALUE) Long.MAX_VALUE else last + 1
            val at = maxOf(now, next)
            val record = NimCallRecord(at, summary.take(600).dropLastWhile(Char::isHighSurrogate))
            save(box.copy(calls = (box.calls + record).takeLast(20)))
        }
    }

    fun clear() = scope.launch(Dispatchers.IO) {
        lock.withLock {
            cancelReply()
            delivery.dismiss()
            delivery.schedule(0)
            val old = load()
            tools.clearRoutineConfirmations()
            authority.locked {
                // Clear both independent stores even if the mailbox is missing, corrupt or was rolled back.
                val grantsCleared = authority.clear()
                val scheduleCleared = scheduler?.clear() != false
                val briefsCleared = briefings?.clear() != false
                val projectsCleared = followUp.clearLocked()
                if (_unreadable.value && store.delete("letters")) _unreadable.value = false
                val saved = save(Mailbox(day = old.day, attempts = old.attempts, paused = old.paused,
                    lastAttempt = old.lastAttempt))
                if (saved) store.thumbnails.clear("nim")
                if (saved) old.tasks.forEach { delivery.task(it.id, 0, it.cloud) }
                problem.value = !saved || !grantsCleared || !scheduleCleared || !briefsCleared || !projectsCleared
            }
        }
    }

    fun observe(id: String, text: String, created: Long) {
        if (!homeExists(id)) return
        scope.launch(Dispatchers.IO) {
            val line = sessions.loadLines(id).singleOrNull {
                it.text == text && it.createdAt == created && ProjectEvidence.accepts(it)
            } ?: return@launch
            observeProject(id, line)
        }
    }

    suspend fun observeProject(id: String, line: ChatLine) = withContext(Dispatchers.IO) {
        if (!homeExists(id) || !ProjectEvidence.accepts(line) || !ProjectEvidence.safe(line.text)) return@withContext
        val created = line.createdAt
        val text = line.text
        if (ProjectEvidence.candidate(text)) {
            followUp.observe(id, line)
            return@withContext
        }
        if (line.tags["source"] == "voice" || ProjectEvidence.hidden(text)) return@withContext
        lock.withLock {
            val box = load()
            if (box.paused || !access.allows(id, created) || created < box.received || !homeExists(id) ||
                box.source == id && box.received == created || box.thoughts.any { it.source == id && it.created == created } ||
                sessions.loadLines(id).none { it.id == line.id && it.text == text &&
                    it.createdAt == created && ProjectEvidence.accepts(it) }) return@withLock
            val active = if (box.pending?.sources?.contains(id) == true) box.copy(pending = null) else box
            val next = if (access.reflects) Reflection.add(active, text, id, created, access)
                else LetterPolicy.queue(active, text, id, created, access)
            if (next != box && save(next)) initiative.schedule(next)
        }
    }

    suspend fun setHintSources(expected: Map<String, Long>, selected: Set<String>) = withContext(Dispatchers.IO) {
        lock.withLock {
            val next = SourceHints.update(load(), expected, selected, now) ?: return@withLock false
            save(next)
        }
    }

    fun send(text: String) {
        if (text.isBlank() || !busy.compareAndSet(false, true)) return
        val grant = access
        val snapshot = textProfile()
        val paused = state.value.paused
        scope.launch(Dispatchers.IO) { respond(text, grant, snapshot = snapshot, paused = paused) }
    }

    /** Serialize consent with pause, chat deletion and delivery of another reply. */
    suspend fun resolvePlan(deck: PlanCards, offer: PlanOffer, accept: Boolean): Boolean = lock.withLock {
        deck.resolve(offer, accept) {
            val current = state.value
            !busy.value && canAct(current.pauseRevision) && PlanDiscussion.nimOffer(current) == offer
        }
    }

    fun sendPlan(card: io.sunaro.app.core.plans.PlanCard): Boolean {
        val grant = access
        val recipient = ProjectRecipient.from(grant, target()) ?: return false
        val snapshot = textProfile()
        if (!busy.compareAndSet(false, true)) return false
        val paused = state.value.paused
        scope.launch(Dispatchers.IO) {
            respond(card.quote(), grant, recipient = recipient, snapshot = snapshot, quote = true, paused = paused)
        }
        return true
    }

    private fun textProfile() = profileBase?.snapshotFor(ProfileSurface.NIM)?.takeIf { it.block.isNotBlank() }

    suspend fun writeLetter(instruction: String, previous: io.sunaro.app.core.mail.MailDraft?,
        recipient: ProjectRecipient): String? = requests.writeLetter(instruction, previous, recipient)

    suspend fun interpret(text: String, recipient: ProjectRecipient, context: String): AgentIntent? =
        if (FollowCommand.parse(text) != null || CrossEntityLookup.requestsHome(text)) AgentIntent(AgentTool.CHAT)
        else requests.interpret(text, recipient, context)

    fun continueChat(text: String, recipient: ProjectRecipient, capabilities: String = "",
        profileGeneration: Long? = profileBase?.current?.generation, attachments: AttachmentBatch? = null,
        textOnly: Boolean = false): Boolean {
        val grant = access
        val snapshot = if (attachments == null) textProfile() else null
        if (attachments != null && (state.value.paused || unreadable.value || !attachments.valid(router, target()))) return false
        if (text.isBlank() || text.length > 600 || ProjectRecipient.from(grant, target()) != recipient ||
            profileBase?.current?.generation != profileGeneration ||
            (snapshot != null && snapshot.generation != profileGeneration) || !busy.compareAndSet(false, true)) return false
        val paused = state.value.paused
        scope.launch(Dispatchers.IO) {
            respond(text, grant, recipient = recipient, capabilities = capabilities, snapshot = snapshot, paused = paused,
                attachments = attachments, quote = textOnly)
        }
        return true
    }

    // Voice responses may be sent to a separate speech service and summarized. Never attach a profile.
    suspend fun voiceAnswer(text: String, grant: LetterAccess,
        caption: (suspend (String) -> Unit)? = null): String? {
        if (text.isBlank() || !busy.compareAndSet(false, true)) return null
        return respond(text, grant, caption, voice = true)
    }

    private val compareMaterials = Regex("""核对|比对|对照|比较|对比|找出差异|\b(?:compare|cross[- ]?check|verify|reconcile)\b""",
        RegexOption.IGNORE_CASE)

    private fun closeComparison(token: String, answer: String? = null): Boolean {
        val box = load()
        val pending = box.messages.singleOrNull { it.comparison == token } ?: return false
        val result = pending.copy(text = answer ?: uiString(R.string.follow_compare_stopped), comparison = "")
        val saved = save(box.copy(messages = box.messages.map { if (it === pending) result else it }, unread = true))
        if (saved && answer != null && access.notify) runCatching { delivery.notifyUser() }
        return saved
    }

    private suspend fun respond(text: String, initial: LetterAccess,
        caption: (suspend (String) -> Unit)? = null, recipient: ProjectRecipient? = null,
        capabilities: String = "", snapshot: ProfileRequestSnapshot? = null, quote: Boolean = false,
        paused: Boolean = false, voice: Boolean = false, attachments: AttachmentBatch? = null): String? {
        val input = text.trim().take(if (quote) 12500 else 600).dropLastWhile(Char::isHighSurrogate)
        val comparison = if (attachments != null && !quote && compareMaterials.containsMatchIn(input))
            java.util.UUID.randomUUID().toString() else null
        return try {
            withContext(Dispatchers.IO) {
                var answer: String? = null
                if (!voice) chatIssue.value = null
                if (recipient != null && ProjectRecipient.from(initial, target()) != recipient) return@withContext null
                if (initial != access || state.value.paused != paused || input.isEmpty()) return@withContext null
                val plainQuestion = !quote && attachments == null && !paused
                val command = if (plainQuestion) FollowCommand.parse(input) else null
                if (command != null) return@withContext followUp.answerInNim(input, command, initial)
                val named = plainQuestion && CrossEntityLookup.requestsHome(input)
                val excerpt = if (!named || voice || unreadable.value || initial.destination != target()?.id) null else {
                    val book = lock.withLock { load().memory }
                    CrossEntityLookup.fromHome(input, settings.current(), book, sessions, ::availableFacts)
                }
                if (named && excerpt == null) {
                    val answerText = uiString(R.string.follow_unavailable)
                    return@withContext lock.withLock {
                        if (load().paused || initial != access) return@withLock null
                        val pair = listOf(Letter(input, now, mine = true, chatOnly = true), Letter(answerText, now, chatOnly = true))
                        answerText.takeIf { save(load().append(pair)) }
                    }
                }
                if (!initial.enabled || initial.cloudSince <= 0 || initial.destination.isEmpty() ||
                    initial.destination != target()?.id) {
                    if (!voice) chatIssue.value = resource(R.string.ui_chat_state_changed)
                    problem.value = true
                    return@withContext null
                }
                val turn = currentCoroutineContext().job
                val noteExcerpt = if (!voice && !named && plainQuestion && notes != null &&
                    NoteContinuity.isCloudRetrievalEnabled(
                        effectiveRoutineTier(initial),
                        initial.destination.isNotBlank(),
                        initial.noteSearchEnabled
                    )
                ) NoteContinuity.findContext(notes, input) else null
                val personalTurn = !paused && (snapshot != null || excerpt != null || noteExcerpt != null)
                val chatOnly = paused || quote || personalTurn || attachments != null
                fun current() = turn.isActive && initial == access && initial.destination == target()?.id &&
                    (attachments == null || !paused && attachments.valid(router, target())) &&
                    state.value.paused == paused && excerpt?.valid() != false &&
                    (notes == null || noteExcerpt?.current(notes) != false) &&
                    (paused || snapshot == null || profileBase?.current?.generation == snapshot.generation)
                val time = now
                val pending = lock.withLock {
                    val prior = load()
                    if (!current()) return@withContext null
                    val previews = attachments?.previews(store.thumbnails, "nim").orEmpty()
                    val incoming = prior.withIncomingLetter(initial, input, time, chatOnly, previews)
                    val next = if (comparison == null || attachments == null) incoming else incoming.append(listOf(
                        Letter(uiString(R.string.follow_compare_pending, attachments.count), time, chatOnly = true,
                            comparison = comparison)))
                    if (!current() || !save(next)) {
                        store.thumbnails.remove(previews)
                        return@withContext null
                    }
                    if (!paused && !initial.reflects) delivery.schedule(0)
                    generating = turn
                    next
                }
                // Never hold a monitor across suspension. Actual HTTP enqueue, live display and final display
                // are separate synchronous commits, each bound to the same store generation and destination.
                fun authorized(commit: () -> Unit) {
                    fun checked() {
                        if (current() && state.value.memory == pending.memory &&
                            state.value.workGuidance == pending.workGuidance) commit()
                    }
                    authority.locked {
                        fun checkProfile() {
                            if (snapshot == null || paused) checked() else profileBase?.ifCurrent(snapshot.generation, ::checked)
                        }
                        if (excerpt == null) checkProfile() else excerpt.ifCurrent(sessions, ::checkProfile)
                    }
                }
                val start = LiveReply(time, profileGeneration = snapshot?.generation)
                if (recipient != null) authorized { _live.value = start }
                val update: (suspend (String) -> Unit)? = if (recipient == null) caption else { value ->
                    authorized { if (_live.value?.at == time) _live.value = start.copy(text = value) }
                }
                var failure: String? = null
                val chatError: ((String) -> Unit)? = if (voice) null else { message ->
                    // A third-party API error may include private text echoed by that server.
                    if (initial.destination == LetterTarget.ACCOUNT) failure = message
                }
                val result = if (!personalTurn && !chatOnly)
                    requests.generate(initial, pending, false, update, capabilities, chatError = chatError)
                else {
                    val block = if (paused) "" else listOfNotNull(snapshot?.block, excerpt?.block, noteExcerpt?.block).joinToString("\n")
                    val revoke = launch(start = CoroutineStart.UNDISPATCHED) {
                        combine(
                            profileBase?.state ?: flowOf(null),
                            settings.settings,
                            router.mode,
                            combine(sessions.index, profile ?: flowOf(MemoryProfile()), state) { _, _, _ -> Unit },
                            notes?.index ?: flowOf(null)
                        ) { _, _, _, _, _ -> current() }.first { !it }
                        _live.value = null
                        turn.cancel()
                    }
                    try {
                        val destination = attachments?.destination ?: initial.destination
                        withContext(ProfileDispatch(destination) { submit -> authorized(submit) }) {
                            if (!current()) null
                            else if (attachments == null) requests.generate(initial, pending, false, update, capabilities, block, chatError)
                            else requests.analyze(attachments, input, initial, update, ::current, comparison != null)
                        }
                    } finally {
                        revoke.cancel()
                    }
                }
                lock.withLock {
                    if (!voice && (initial.destination != target()?.id || initial != access)) {
                        chatIssue.value = failure ?: resource(R.string.ui_chat_state_changed)
                        return@withLock
                    }
                    if (!current() || load().messages.lastOrNull { it.mine } != pending.messages.lastOrNull { it.mine } ||
                        load().workGuidance != pending.workGuidance || load().memory != pending.memory) return@withLock
                    if (comparison != null && attachments != null) {
                        val content = result?.lines?.joinToString("\n")?.takeIf { it.isNotBlank() } ?: return@withLock
                        val complete = uiString(R.string.follow_compare_sources, attachments.count) + "\n\n" + content
                        authorized { if (closeComparison(comparison, complete)) answer = complete }
                        return@withLock
                    }
                    if (result == null || result.lines.isEmpty()) {
                        if (!voice) chatIssue.value = failure ?: resource(R.string.ui_chat_incomplete)
                        problem.value = true
                        return@withLock
                    }
                    if (personalTurn) {
                        authorized {
                            val label = if (excerpt == null) "" else uiString(R.string.follow_from_home) + "\n"
                            val reply = PersonalReply(time, label + result.lines.joinToString("\n"),
                                snapshot?.generation, initial, excerpt, noteExcerpt)
                            _live.value = null
                            personal.update { old ->
                                (old.filter { it.generation == reply.generation && it.at != reply.at &&
                                    it.grant.sameSources(initial) } + reply).takeLast(40)
                            }
                        }
                        return@withLock
                    }
                    if (chatOnly) {
                        val plain = cleanLetterText(result.lines.joinToString("\n"))
                        if (save(load().append(listOf(Letter(plain, now, chatOnly = true))))) answer = plain
                        return@withLock
                    }
                    val updated = load().receiveFirst(result, now, initial,
                        textReplyTo = time.takeUnless { voice || result.offer != null })
                    val next = when {
                        result.offer != null -> updated
                        initial.reflects -> Reflection.add(updated, input, "", time, initial)
                        initial.enabled && updated.received <= time -> LetterPolicy.queue(updated, input, "", time, initial)
                        else -> updated
                    }
                    if (save(next)) {
                        answer = result.lines.joinToString("\n")
                        if (next != updated) initiative.schedule(next)
                    }
                }
                answer
            }
        } catch (e: CancellationException) {
            if (!voice && (initial.destination != target()?.id || !initial.sameSources(access)))
                chatIssue.value = resource(R.string.ui_chat_state_changed)
            throw e
        } finally {
            // Returning from IO can itself deliver cancellation. Always release the UI and the next turn.
            try {
                withContext(NonCancellable + Dispatchers.IO) {
                    lock.withLock {
                        generating = null
                        if (comparison != null) closeComparison(comparison)
                    }
                }
            } finally {
                _live.value = null
                busy.value = false
            }
        }
    }

    /** Shared by the process timer and WorkManager. This path never sends a model request. */
    suspend fun deliverNext(): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            val part = box.pending ?: return@withLock true
            val clean = dispatch.reconcile(box, box)
            if (clean.pending == null) return@withLock save(clean)
            val time = now
            if (time < part.due) {
                delivery.part(part.due)
                return@withLock true
            }
            save(part.advance(clean, time))
        }
    }

    suspend fun deliver() = withContext(Dispatchers.IO) {
        val initial = access
        // Verify the actual route before reserving an attempt for an unavailable provider.
        if (initial.destination.isNotEmpty() && initial.destination != target()?.id) return@withContext
        if (initial.reflects) return@withContext initiative.evaluate()
        val time = now
        val box = lock.withLock {
            val pending = load()
            if (pending.paused || initial != access || pending.due == 0L || !initial.enabled || !exists(pending)) return@withContext
            val wake = LetterPolicy.nextDelivery(pending, time, initial)
            if (wake != time) {
                if (wake > 0) delivery.schedule(wake) else save(pending.cleared())
                return@withContext
            }
            val reserved = pending.reserveDelivery(time, initial)
            if (!save(reserved)) return@withContext
            reserved
        }
        val output = if (initial.destination.isEmpty()) LocalInitiative.suggestion(box.excerpt, resource)
            else requests.generate(initial, box, true)
        lock.withLock {
            if (load().paused || load().received != box.received) return@withLock
            val expiry = LocalInitiative.expiresAt(box.excerpt, box.received)
            if (now > expiry || initial != access || !exists(box) || (initial.destination.isNotEmpty() &&
                (load().workGuidance != box.workGuidance || load().memory != box.memory))) {
                save(load().cleared())
                return@withLock
            }
            val lines = box.newReplyLines(output)
            if (lines.isEmpty() || LetterPolicy.daytime(now) != now) {
                save(load().cleared())
                if (output == null) problem.value = true
                return@withLock
            }
            val final = load().withProactiveReply(box, initial, output, lines, expiry, clock)
            if (save(final)) {
                if (initial.notify) runCatching { delivery.notifyUser() }
                if (final.due > 0) delivery.schedule(final.due)
            }
        }
    }
}
