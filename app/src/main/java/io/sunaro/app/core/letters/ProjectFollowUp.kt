// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.R
import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.isTemporaryChat
import io.sunaro.app.core.evolution.MemoryProfile
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.uiString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZoneId

internal class ProjectFollowUp(
    private val lock: Mutex,
    private val load: () -> Mailbox,
    private val save: (Mailbox) -> Boolean,
    private val settings: CoreSettingsRepository,
    store: JsonStore,
    private val sessions: SessionRepository,
    private val state: StateFlow<Mailbox>,
    profile: StateFlow<MemoryProfile>?,
    private val briefings: LocalBriefings?,
    private val delivery: MailDelivery,
    private val clock: () -> Long,
    target: () -> String?,
    private val readable: () -> Boolean
) {
    private val ledger = FollowedProjects(store, sessions, settings::current, { state.value }, { profile?.value },
        { briefings?.state?.value?.takeIf { briefings.problem.value.not() } },
        { it.isEmpty() || it == target() }, clock)

    val changes = combine(sessions.index, settings.settings, profile ?: flowOf(MemoryProfile()),
        state.map { it.memory to it.pauseRevision }.distinctUntilChanged(),
        briefings?.state ?: flowOf(BriefState())) { _, _, _, _, _ -> Unit }
    val invalidations = merge(changes, ledger.revision.map { })

    private fun snapshot(session: String? = null, line: ChatLine? = null): ProjectSnapshot? {
        load()
        if (!readable()) return null
        return ledger.snapshot(session, line)
    }

    private fun ProjectSnapshot.commit(action: () -> Unit) {
        settings.routineAuthority.locked {
            if (readable()) commit(sessions, action)
        }
    }

    suspend fun following() = withContext(Dispatchers.IO) {
        lock.withLock {
            val view = snapshot() ?: return@withLock emptyList<FollowedProject>()
            var live = emptyList<FollowedProject>()
            view.commit { live = view.projects }
            live
        }
    }

    suspend fun observe(session: String, line: ChatLine) = withContext(Dispatchers.IO) {
        val grant = settings.current().letters
        if (session.isTemporaryChat || !grant.watchesHome || !grant.allows(session, line.createdAt) ||
            !ProjectEvidence.accepts(line) ||
            !ProjectEvidence.safe(line.text) && FollowCommand.parse(line.text) !is FollowCommand.Stop) return@withContext
        lock.withLock {
            if (grant != settings.current().letters) return@withLock
            val stop = FollowCommand.parse(line.text) as? FollowCommand.Stop
            if (ProjectEvidence.resolved(line.text) || stop != null) {
                val meta = sessions.getMeta(session) ?: return@withLock
                if (meta.scope != SessionScope.MAIN || meta.cardId.isNotEmpty() ||
                    sessions.loadLines(session).none { it == line } || sessions.getMeta(session) !== meta) return@withLock
                if (stop != null) {
                    stopLocked(stop.name, session, meta)
                    return@withLock
                }
                val title = ProjectEvidence.title(line.text) ?: return@withLock
                stopLocked(title, session, meta)
            } else if (ProjectEvidence.candidate(line.text)) reviewLocked(snapshot(session, line))
        }
    }

    suspend fun opening(session: String): ProjectOpening? = withContext(Dispatchers.IO) {
        val directory = if (briefings != null && briefings.state.value.items.isNotEmpty()) briefings.refresh() else null
        lock.withLock {
            val view = snapshot() ?: return@withLock null
            var selected: ProjectOpening? = null
            val candidates = view.projects.filter { project ->
                val event = project.event
                event == null || directory?.choices?.any { it.source.key == event.source } == true
            }
            view.commit {
                selected = ledger.choose(session, candidates) { event -> briefings?.reviewGuard(event) ?: { false } }
            }
            selected
        }
    }

    private fun ProjectSnapshot.match(offer: ProjectOpening): FollowedProject? = projects.singleOrNull {
        state.value.pauseRevision == offer.pauseRevision && offer.permission() &&
            it.id == offer.projectId && it.revision == offer.revision && it.material(clock()) == offer.material
    }

    suspend fun current(offer: ProjectOpening) = withContext(Dispatchers.IO) {
        lock.withLock { offer.available() && snapshot()?.match(offer) != null }
    }

    suspend fun generate(offer: ProjectOpening, owner: Any, accept: (ProjectAnswer) -> Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!offer.finish()) return@withContext false
        val project = lock.withLock { snapshot()?.match(offer) } ?: return@withContext false
        // Only an explicit tap may re-open an authorized original. Never send its contents to a model.
        val event = project.event
        if (event != null && briefings?.verify(event) == null) return@withContext false
        val answer = project.guide()
        lock.withLock {
            val latest = snapshot() ?: return@withLock false
            if (latest.match(offer) != project) return@withLock false
            var ok = false
            // Match ConversationEngine's owner -> session lock order for switching and deletion.
            synchronized(owner) { latest.commit { if (offer.permission()) ok = accept(answer) } }
            ok
        }
    }

    suspend fun command(command: FollowCommand, session: String? = null): String = withContext(Dispatchers.IO) {
        lock.withLock {
            when (command) {
                is FollowCommand.Stop -> stopLocked(command.name, session)
                FollowCommand.ListProjects -> {
                    val view = snapshot()
                    var text = ""
                    view?.commit { text = view.projects.joinToString("\n\n") { it.reminderText() } }
                    text.ifBlank { uiString(R.string.follow_none) }
                }
            }
        }
    }

    suspend fun answerInNim(input: String, command: FollowCommand, access: LetterAccess): String? = lock.withLock {
        if (load().paused || !readable() || access != settings.current().letters) return@withLock null
        val view = snapshot()
        val now = clock()
        val responses = when (command) {
            is FollowCommand.Stop -> listOf(Letter(stopLocked(command.name, null), now, chatOnly = true))
            FollowCommand.ListProjects -> view?.projects.orEmpty().map {
                Letter(it.reminderText(), now, chatOnly = true, fromHome = true, followRevision = it.revision)
            }.ifEmpty { listOf(Letter(uiString(R.string.follow_none), now, chatOnly = true)) }
        }
        var sent = false
        fun display() {
            val ask = Letter(input, now, mine = true, chatOnly = true)
            sent = save(load().append(listOf(ask) + responses))
        }
        if (command == FollowCommand.ListProjects && view != null) view.commit(::display) else display()
        if (sent) responses.joinToString("\n") { it.text } else null
    }

    private fun stopLocked(name: String, session: String?, source: io.sunaro.app.core.session.SessionMeta? = null): String {
        val view = snapshot() ?: return uiString(R.string.follow_none)
        val choices = if (name.isBlank()) {
            val here = view.projects.filter { p -> p.facts.any { it.ref.session == session } }
            here.ifEmpty { view.projects }
        } else view.projects.filter { p ->
            name.removeSuffix("这个项目").removeSuffix("的项目").trim().equals(p.title, true) ||
                name.removeSuffix("项目").trim().equals(p.title, true) ||
                p.contact.isNotBlank() && name.contains(p.title, true) && name.contains(p.contact, true)
        }
        val project = choices.singleOrNull() ?: return uiString(
            if (choices.isEmpty()) R.string.follow_none else R.string.follow_which)
        var stopped = false
        view.commit {
            if (source == null || sessions.getMeta(source.id) === source) stopped = ledger.stop(project)
        }
        if (!stopped) return uiString(R.string.follow_failed)
        reviewLocked()
        return uiString(R.string.follow_stopped)
    }

    fun clearLocked(): Boolean {
        delivery.reviewProjects(0)
        wakeAt = 0L
        return ledger.clear(clock())
    }

    suspend fun review() = withContext(Dispatchers.IO) { lock.withLock { reviewLocked() } }

    private var wakeAt = 0L

    /** Keep one local wake-up for the next deadline. No job per project and no polling of dormant chats. */
    fun reviewLocked(view: ProjectSnapshot? = snapshot()) {
        val now = clock()
        val access = settings.current().letters
        val projects = view?.projects.orEmpty()
        val byRevision = projects.associateBy { it.revision }
        val box = load()
        val messages = box.messages.mapNotNull { line ->
            if (line.followRevision.isEmpty()) line else byRevision[line.followRevision]?.let {
                line.copy(text = it.reminderText(), chatOnly = true, fromHome = true)
            }
        }
        if (messages != box.messages) {
            if (!save(box.copy(messages = messages, unread = box.unread && messages.isNotEmpty()))) return
            if (messages.isEmpty()) delivery.dismiss()
        }
        val enabled = view != null && effectiveRoutineTier(access) > 0
        val eligible = if (enabled) projects else emptyList()
        val candidate = ledger.nextReminder(eligible)
        val earliest = LetterPolicy.daytime(now)
        if (candidate != null && earliest == now) {
            view?.commit {
                val latest = load()
                val notice = Letter(candidate.reminderText(), now, proactive = true, fromHome = true,
                    chatOnly = true, followRevision = candidate.revision)
                val delivered = latest.messages.any { it.proactive && it.followRevision == candidate.revision }
                if (delivered || save(latest.append(listOf(notice)).copy(unread = true))) {
                    ledger.acknowledge(candidate)
                    if (!delivered && access.notify) runCatching { delivery.notifyUser() }
                }
            }
        }
        val due = eligible.mapNotNull {
            it.deadline?.minusDays(2)?.atTime(8, 15)?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli()
        }.filter { it > now }.minOrNull()
        val pending = if (ledger.nextReminder(eligible) != null)
            LetterPolicy.daytime(if (earliest == now) now + 90 * LetterPolicy.MINUTE else earliest) else null
        val next = listOfNotNull(due, pending).minOrNull() ?: 0
        if (wakeAt != next) {
            delivery.reviewProjects(next)
            wakeAt = next
        }
    }
}
