// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.isTemporaryChat
import io.sunaro.app.core.evolution.MemoryProfile
import io.sunaro.app.core.session.SessionMeta
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@Serializable
private data class ProjectWithdrawals(
    val withdrawn: Set<String> = emptySet(),
    val stopped: Set<String> = emptySet(),
    val clearedAt: Long = 0
)

@Serializable
private data class ProjectIndex(
    val authority: String = "",
    val groups: Map<String, List<FollowRef>> = emptyMap(),
    val subjects: Map<String, String> = emptyMap(),
    val shown: Map<String, Set<String>> = emptyMap(),
    val reminded: Map<String, String> = emptyMap(),
    val entered: String = "",
    @kotlinx.serialization.Transient val revoked: ProjectWithdrawals = ProjectWithdrawals()
) {
    fun cleared(at: Long) = ProjectIndex(revoked = ProjectWithdrawals(clearedAt =
        maxOf(at, revoked.clearedAt, groups.values.flatten().maxOfOrNull { it.at } ?: 0L)))
}

/** Kept in RAM only. The encrypted index contains versioned pointers and opaque suppression keys. */
internal data class FollowedProject(
    val id: String, val facts: List<ProjectFact>, val event: MorningItem? = null, val origin: BriefKind? = null
) {
    val title = facts.first().title
    val firstSeen = facts.first().ref.at
    val contact = facts.firstOrNull { it.contact.isNotBlank() }?.contact.orEmpty()
    val steps = facts.flatMap { it.steps }.toSet() - ProjectStep.PLAN +
        event?.let { ProjectEvidence.stepsFor(it.label) }.orEmpty()
    val sensitive = facts.any { it.sensitive } || event?.let { ProjectEvidence.hidden(it.label) } == true ||
        ProjectStep.VISIT in steps || ProjectStep.FINANCES in steps
    val important = facts.any { it.important } || event?.important == true
    val lastChange = maxOf(facts.last().ref.at, event?.at ?: 0)
    val deadline = when {
        event?.kind == BriefAction.CANCEL -> null
        event?.newDay != null -> LocalDate.ofEpochDay(event.newDay)
        event?.start != null -> Instant.ofEpochMilli(event.start).atZone(ZoneId.systemDefault()).toLocalDate()
        else -> event?.let { ProjectEvidence.deadline(it.label, it.at) } ?: facts.lastOrNull { it.date != null }?.date
    }
    val revision = briefingDigest(id, facts.map { it.ref.key }, event?.key, event?.old, event?.start,
        event?.oldDay, event?.newDay)

    private fun daysLeft(now: Long) = deadline?.toEpochDay()?.minus(LetterPolicy.day(now))
    private fun imminent(now: Long) = daysLeft(now)?.let { it in 0..2 } == true

    // A second reference or a different rendering template is not a new
    // development. Revision still binds every source when accepting a card.
    fun material(now: Long) = briefingDigest(title.lowercase(), contact, steps.sorted(), important, sensitive,
        deadline, imminent(now), event?.kind, event?.start, event?.old, event?.oldDay)

    val action get() = when {
        event?.kind == BriefAction.CANCEL -> OpeningAction.REPLAN
        ProjectStep.VISIT in steps -> OpeningAction.VISIT
        ProjectStep.FINANCES in steps -> OpeningAction.FINANCES
        ProjectStep.INTERVIEW in steps -> OpeningAction.INTERVIEW
        ProjectStep.TRAVEL in steps -> OpeningAction.TRAVEL
        ProjectStep.SUBMITTED in steps || ProjectStep.APPROVED in steps -> OpeningAction.REVIEW
        ProjectStep.OPEN in steps || ProjectStep.REGISTER in steps || title.endsWith("摄影展") -> OpeningAction.REGISTER
        ProjectStep.STUDY in steps -> OpeningAction.STUDY
        ProjectStep.DEMO in steps -> OpeningAction.DEMO
        ProjectStep.PHONE in steps || title.endsWith("网站") || title.contains("website", true) -> OpeningAction.MOBILE
        ProjectStep.REVIEW in steps || ProjectStep.COMPARE in steps -> OpeningAction.REVIEW
        sensitive -> OpeningAction.PERSONAL
        else -> OpeningAction.PLAN
    }

    fun rank(now: Long): Int {
        if (lastChange - now > 2 * LetterPolicy.MINUTE || deadline?.let { it.toEpochDay() < LetterPolicy.day(now) } == true &&
            event == null && facts.last().date != null) return 0
        val age = (now - lastChange) / BRIEF_DAY
        val attention = facts.count { now - it.ref.at in 0..(7 * BRIEF_DAY) }.coerceAtMost(3)
        val fresh = when {
            age <= 2 -> 40
            age <= 7 -> 26
            age <= 14 -> 12
            else -> 0
        }
        val urgency = when (daysLeft(now) ?: Long.MAX_VALUE) {
            0L, 1L -> 60
            2L -> 45
            in 3L..7L -> 25
            else -> 0
        }
        val change = if (age <= 7 && (event != null || facts.last().changed)) 30 else 0
        return fresh + urgency + change + attention * 4 + (if (important) 24 else 0)
    }

    fun reminder(now: Long) = when {
        event != null -> material(now)
        imminent(now) -> material(now)
        else -> null
    }
}

internal class ProjectSnapshot(
    val projects: List<FollowedProject>, private val sources: List<SessionMeta>,
    private val current: () -> Boolean
) {
    fun commit(sessions: SessionRepository, action: () -> Unit) {
        // A session title or a later unrelated turn can change the metadata between extraction and use.
        sessions.withMainSources(sources) { latest ->
            if (!current()) return@withMainSources
            for ((i, meta) in latest.withIndex()) {
                if (meta === sources[i]) continue
                val lines = sessions.loadLines(meta.id).associateBy { it.id }
                for (project in projects) for (fact in project.facts) {
                    if (fact.ref.session != meta.id) continue
                    if (!fact.ref.matches(lines[fact.ref.id] ?: return@withMainSources)) return@withMainSources
                }
            }
            if (current()) action()
        }
    }
}

/** All index mutations are serialized by the LetterBox mutex. Never append from history search or a backup. */
internal class FollowedProjects(
    private val store: JsonStore,
    private val sessions: SessionRepository,
    private val settings: () -> CoreSettings,
    private val mailbox: () -> Mailbox,
    private val memory: () -> MemoryProfile?,
    private val briefs: () -> BriefState?,
    private val validTarget: (String) -> Boolean,
    private val clock: () -> Long
) {
    private var index: ProjectIndex? = null
    private var blocked = false
    val revision = MutableStateFlow(0L)

    private class Cached(val meta: SessionMeta, val facts: Map<String, ProjectFact>)
    private val cache = mutableMapOf<String, Cached>()

    private fun load(): ProjectIndex? {
        if (blocked || store.historyCipher == null) return null
        index?.let { return it }
        val saved = if (store.exists(FILE)) store.read(FILE, ProjectIndex.serializer()) else ProjectIndex()
        val revoked = if (store.exists(WITHDRAWALS))
            store.read(WITHDRAWALS, ProjectWithdrawals.serializer()) else ProjectWithdrawals()
        if (saved == null || revoked == null) {
            blocked = true
            return null
        }
        return saved.copy(revoked = revoked).also { index = it }
    }

    private fun persist(next: ProjectIndex): Boolean {
        if (index == next) return true
        // Commit the denial first. Replacing the index or restoring a conversation must not undo a stop.
        if (blocked || index?.revoked != next.revoked &&
            !store.write(WITHDRAWALS, ProjectWithdrawals.serializer(), next.revoked) ||
            !store.write(FILE, ProjectIndex.serializer(), next)) {
            blocked = true
            cache.clear()
            revision.value++
            return false
        }
        index = next
        revision.value++
        return true
    }

    private fun access(config: CoreSettings, book: PartnerMemory): String {
        val grant = config.letters
        if (!config.access.shares("MAIN") || !grant.watchesHome || !book.enabled ||
            !book.shareHome || !book.shareWithHome ||
            book != PartnerMemory() && !book.active(grant)) return ""
        return briefingDigest(grant.since, grant.cloudSince, grant.destination)
    }

    fun clear(at: Long): Boolean {
        cache.clear()
        if (store.historyCipher == null) return true
        val before = load() ?: return false
        return persist(before.cleared(at))
    }

    private fun fetch(refs: List<FollowRef>, source: SessionMeta): Map<String, ProjectFact> {
        val existing = cache[source.id]
        if (existing?.meta === source && refs.size == existing.facts.size &&
            refs.all { it.key in existing.facts }) return existing.facts
        val wanted = refs.associateBy { it.id }
        val facts = buildMap {
            for (line in sessions.loadLines(source.id)) {
                val ref = wanted[line.id] ?: continue
                if (!ref.matches(line)) continue
                val fact = ProjectEvidence.parse(ref, line.text) ?: continue
                put(ref.key, fact)
            }
        }
        cache[source.id] = Cached(source, facts)
        return facts
    }

    private fun manual(profile: MemoryProfile?, book: PartnerMemory): List<Pair<FollowRef, String>> = buildList {
        profile?.facts?.filter { it.sourceScope == "USER" }?.forEach {
            add(FollowRef(FollowSource.MEMORY, it.id, "", it.updatedAt, briefingDigest(it.summary)) to it.summary)
        }
        if (book.active(settings().letters)) book.saved.filter {
            !it.suggested && it.source == MemorySource.MANUAL.key &&
                it.resolvedScope() in setOf(MemoryTaskScope.GENERAL, MemoryTaskScope.RESEARCH, MemoryTaskScope.AGENDA)
        }.forEach {
            add(FollowRef(FollowSource.NIM_MEMORY, it.id, "", it.savedAt, briefingDigest(it.text)) to it.text)
        }
    }

    private fun related(existing: Map<String, List<ProjectFact>>, fact: ProjectFact): String? {
        val same = existing.filterValues { it.first().title.equals(fact.title, true) }
        if (same.isEmpty()) return null
        val compatible = same.filterValues { group ->
            group.none { it.contact.isNotBlank() && fact.contact.isNotBlank() && it.contact != fact.contact }
        }
        val exact = compatible.filterValues { group ->
            fact.contact.isNotBlank() && group.any { it.contact == fact.contact }
        }
        if (exact.size == 1) return exact.keys.single()
        if (exact.size > 1) return null
        val local = compatible.filterValues { group ->
            fact.ref.session.isNotBlank() && group.any { it.ref.session == fact.ref.session }
        }
        if (local.size == 1) return local.keys.single()
        return compatible.keys.singleOrNull()?.takeIf { same.size == 1 }
    }

    private fun events(groups: List<FollowedProject>, state: BriefState?, now: Long): List<FollowedProject> {
        if (state == null || effectiveRoutineTier(settings().letters) == 0) return groups
        val changes = state.items.filter { item ->
            val grant = state.grants[item.source] ?: return@filter false
            val point = state.progress[item.source] ?: return@filter false
            item.live(now) && !item.done && item.at >= grant.reviewed && item.source !in state.missing &&
                !point.incomplete && point.success >= item.at &&
                (item.important || item.kind == BriefAction.TODO && ProjectStep.OPEN in ProjectEvidence.stepsFor(item.label)) &&
                (item.start == null || item.start >= now) &&
                (item.newDay == null || item.newDay >= LetterPolicy.day(now)) &&
                (item.received <= 0 || item.received in maxOf(settings().letters.since, grant.reviewed)..now)
        }
        val matched = changes.mapNotNull { item ->
            val title = ProjectEvidence.title(item.label)
            val matches = groups.filter { project ->
                item.at >= project.firstSeen && (project.title.equals(title, true) ||
                    item.label.equals(project.title, true) || item.label.startsWith(project.title + " ", true))
            }
            val owner = matches.singleOrNull() ?: matches.singleOrNull {
                it.contact.isNotBlank() && item.label.contains(it.contact, true)
            } ?: return@mapNotNull null
            owner.id to item
        }.groupBy({ it.first }, { it.second })
        return groups.map { project ->
            val event = matched[project.id]?.maxByOrNull { it.received.takeIf { time -> time > 0 } ?: it.at }
            if (event == null) project else project.copy(event = event, origin = state.grants[event.source]?.source?.kind)
        }
    }

    fun snapshot(session: String? = null, line: ChatLine? = null): ProjectSnapshot? {
        var before = load() ?: return null
        val config = settings()
        val grant = config.letters
        val box = mailbox()
        val key = access(config, box.memory)
        val now = clock()
        if (key != before.authority) {
            cache.clear()
            if (before.authority.isNotBlank()) before = before.cleared(now)
            before = before.copy(authority = key)
            if (!persist(before)) return null
        }
        if (key.isBlank() || box.paused || box.pauseRevision < 0 || !validTarget(grant.destination)) {
            cache.clear()
            return null
        }
        val profile = memory()
        val brief = briefs()
        val sources = mutableListOf<SessionMeta>()
        val owned = before.groups.values.flatten().toMutableList()
        val revoked = before.revoked
        fun allowed(ref: FollowRef) = ref.id.isNotBlank() && ref.at > revoked.clearedAt &&
            grant.allows(ref.session, ref.at) && ref.key !in revoked.withdrawn

        val manual = manual(profile, box.memory).filter { allowed(it.first) }
        val incoming = if (session != null && !session.isTemporaryChat && line != null && ProjectEvidence.accepts(line)) {
            val kind = if (line.tags["source"] == "voice") FollowSource.VOICE else FollowSource.CHAT
            FollowRef(kind, line.id, session, line.createdAt, briefingDigest(line.text)).takeIf(::allowed)
        } else null
        if (incoming != null && incoming !in owned) {
            val otherVersion = owned.firstOrNull { it.session == session && it.id == incoming.id }
            if (otherVersion == null || sessions.loadLines(incoming.session).any { it == line }) owned += incoming
        }

        val live = mutableMapOf<String, ProjectFact>()
        val sessionsById = owned.filter { it.session.isNotBlank() && allowed(it) }.groupBy { it.session }
        cache.keys.retainAll(sessionsById.keys)
        for ((id, refs) in sessionsById) {
            val meta = sessions.getMeta(id)
            if (meta == null || meta.scope != SessionScope.MAIN || meta.cardId.isNotBlank() || id.isTemporaryChat) {
                cache.remove(id)
                continue
            }
            sources += meta
            live += fetch(refs, meta)
        }
        for ((ref, text) in manual) ProjectEvidence.parse(ref, text)?.let { live[ref.key] = it }

        val groups = mutableMapOf<String, List<ProjectFact>>()
        val replaced = mutableMapOf<Pair<FollowSource, String>, String>()
        val removed = mutableSetOf<String>()
        val assigned = mutableSetOf<String>()
        for ((id, refs) in before.groups) {
            val entries = refs.mapNotNull { ref ->
                val fact = live[ref.key]
                if (fact == null) removed += ref.key else assigned += ref.key
                fact
            }
            if (entries.isNotEmpty()) groups[id] = entries
            else refs.filter { it.session.isBlank() }.forEach { replaced[it.kind to it.id] = id }
        }
        for (fact in live.values.sortedBy { it.ref.at }) {
            if (fact.ref.key in assigned || briefingDigest(fact.title.lowercase(), fact.contact) in revoked.stopped ||
                briefingDigest(fact.title.lowercase(), "") in revoked.stopped) continue
            val prior = replaced[fact.ref.kind to fact.ref.id]?.takeIf {
                it !in groups && before.subjects[it] == briefingDigest(fact.title.lowercase())
            }
            val known = related(groups, fact) ?: prior
            if (known == null && fact.contact.isBlank() &&
                briefingDigest(fact.title.lowercase(), "?") in revoked.stopped) continue
            val id = known ?: UUID.randomUUID().toString()
            groups[id] = (groups[id].orEmpty() + fact).sortedBy { it.ref.at }
        }
        val next = before.copy(groups = groups.mapValues { (_, facts) -> facts.map { it.ref } },
            subjects = groups.mapValues { briefingDigest(it.value.first().title.lowercase()) },
            revoked = revoked.copy(withdrawn = revoked.withdrawn + removed), shown = before.shown.filterKeys { it in groups },
            reminded = before.reminded.filterKeys { it in groups })
        if (!persist(next)) return null
        val projects = events(groups.map { (id, facts) -> FollowedProject(id, facts) }, brief, now)
        return ProjectSnapshot(projects, sources) {
            !blocked && mailbox().let { !it.paused && it.pauseRevision == box.pauseRevision && it.memory == box.memory } &&
                settings().let { access(it, box.memory) == key && it.letters == grant } && validTarget(grant.destination) &&
                memory()?.facts == profile?.facts && briefs() === brief && index?.groups == next.groups
        }
    }

    fun stop(project: FollowedProject): Boolean {
        val before = load() ?: return false
        val refs = before.groups[project.id] ?: return false
        val key = briefingDigest(project.title.lowercase(), project.contact)
        val revoked = before.revoked.copy(withdrawn = before.revoked.withdrawn + refs.map { it.key },
            stopped = before.revoked.stopped + key + briefingDigest(project.title.lowercase(), "?"))
        return persist(before.copy(groups = before.groups - project.id, subjects = before.subjects - project.id, revoked = revoked,
            shown = before.shown - project.id, reminded = before.reminded - project.id))
    }

    fun choose(session: String, projects: List<FollowedProject>, guard: (MorningItem) -> () -> Boolean): ProjectOpening? {
        val before = load() ?: return null
        val entry = briefingDigest(session)
        if (before.entered == entry) return null
        val now = clock()
        val eligible = projects.filter { p -> p.rank(now) >= 35 && p.material(now) !in before.shown[p.id].orEmpty() }
        val choice = eligible.maxWithOrNull(compareBy<FollowedProject> { it.rank(now) }.thenBy { it.lastChange })
        val after = if (choice == null) before.copy(entered = entry) else before.copy(
            entered = entry, shown = before.shown + (choice.id to (before.shown[choice.id].orEmpty() + choice.material(now))))
        if (!persist(after)) return null
        return choice?.opening(session, now, mailbox().pauseRevision, choice.event?.let(guard) ?: { true })
    }

    fun nextReminder(projects: List<FollowedProject>): FollowedProject? {
        val before = load() ?: return null
        val now = clock()
        return projects.filter { project -> project.reminder(now)?.let { it != before.reminded[project.id] } == true }
            .maxByOrNull { it.rank(now) }
    }

    fun acknowledge(project: FollowedProject): Boolean {
        val before = load() ?: return false
        val mark = project.reminder(clock()) ?: return false
        return persist(before.copy(reminded = before.reminded + (project.id to mark)))
    }

    private companion object {
        const val FILE = "nim-following"
        const val WITHDRAWALS = "nim-withdrawals"
    }
}
