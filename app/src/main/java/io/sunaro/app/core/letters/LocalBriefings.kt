// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.ZoneId

internal interface BriefDelivery {
    fun schedule(due: Long?, retryDay: Long?, purgeAt: Long?)
    fun publish(count: Int)
    fun dismiss()
}

internal const val FIRST_BRIEF_MINUTE = 8 * 60
internal const val LAST_BRIEF_MINUTE = 21 * 60 + 59
internal fun briefingTime(day: Long, minute: Int, zone: ZoneId): Long = LocalDate.ofEpochDay(day)
    .atTime(minute / 60, minute % 60).atZone(zone).toInstant().toEpochMilli()

internal fun BriefState.affectedRules(kind: BriefKind, rules: List<NimRoutine>) = rules.filter { rule ->
    rule.id !in scopes && rule.steps.any { it.kind == kind.step && it.effectiveAutoRun }
}.associate { it.id to it.title }

/** A foreground confirmation bundle tied to exact grant object identities and review guard. */
internal class VerifiedMorning(val original: BriefOriginal, val grants: Map<String, BriefGrant>, val valid: () -> Boolean)

/** Authority protects consent changes, the final merge and notification claim. No vault, network,
 * calendar or mailbox mutex calls under that lock. A stale read cannot re-create a removed grant. */
internal class LocalBriefings(
    private val store: JsonStore, private val settings: CoreSettingsRepository,
    private val reader: BriefReader, private val queue: BriefDelivery,
    private val mailbox: () -> Mailbox, private val usable: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val dailyTimeout: Long = 20_000L
) {
    private val gate = settings.routineAuthority
    private val scans = Mutex()
    private val mutable = MutableStateFlow(BriefState())
    val state = mutable.asStateFlow()
    private val failure = MutableStateFlow(false)
    val problem = failure.asStateFlow()
    private var loaded = false
    private var generation = 0L
    private var directoryRevision = 0L
    private val current get() = mutable.value
    private fun enabled() = !failure.value && usable() && !mailbox().paused && mailbox().pauseRevision >= 0L &&
        effectiveRoutineTier(settings.current().letters) in 1..2

    private fun load(): Boolean {
        if (loaded) return !failure.value
        loaded = true
        val state = when {
            store.historyCipher == null -> null
            store.exists(FILE) -> store.read(FILE, BriefState.serializer())
            else -> BriefState()
        }
        if (state == null || state.grants.any { (key, grant) -> key != grant.source.key || grant.reviewed <= 0 ||
                grant.source.id.isBlank() || grant.source.version.isBlank() } ||
            state.minute?.let { it !in FIRST_BRIEF_MINUTE..LAST_BRIEF_MINUTE } == true) return block()
        val pruned = state.retain(state.grants.keys, clock())
        if (pruned != state && !store.write(FILE, BriefState.serializer(), pruned)) return block()
        mutable.value = pruned
        return true
    }

    private fun block(): Boolean {
        generation++
        failure.value = true
        mutable.value = BriefState()
        queue.schedule(null, null, null)
        queue.dismiss()
        return false
    }

    private fun save(next: BriefState, revoking: Boolean = false): Boolean {
        if (failure.value) return false
        if (next == current) return true
        if (!store.write(FILE, BriefState.serializer(), next)) {
            // A failed revocation must not expose the old snapshot at the next cold start.
            if (revoking) store.delete(FILE)
            return block()
        }
        mutable.value = next
        if (revoking) queue.dismiss()
        return true
    }

    fun clear() = gate.locked {
        loaded = true
        block()
        val ok = store.delete(FILE)
        failure.value = !ok
        ok
    }

    fun reconcile(boundary: Boolean = false) = gate.locked {
        if (boundary) generation++
        if (!load()) return@locked
        val now = clock()
        val state = current.retain(current.grants.keys, now)
        if (!save(state)) return@locked
        val local = zone()
        val today = LetterPolicy.day(now, local)
        val due = state.minute?.takeIf { enabled() && state.grants.isNotEmpty() }?.let { minute ->
            val time = briefingTime(today, minute, local)
            if (state.published == today || time < now && (now - time >= BRIEF_DAY / 4 || LetterPolicy.daytime(now, local) != now))
                briefingTime(today + 1, minute, local) else time
        }
        val retry = today.takeIf { due != null && state.published == today && state.missing.isNotEmpty() &&
            LetterPolicy.daytime(now, local) == now }
        queue.schedule(due, retry, state.items.minOfOrNull { it.at }?.plus(BRIEF_LIFETIME))
        if (due == null) queue.dismiss()
    }

    private fun remove(keys: Set<String>): Boolean {
        if (keys.isEmpty()) return true
        // Withdraw only the affected sources. Other jobs still own their original grant objects.
        directoryRevision++
        val ok = save(current.retain(current.grants.keys - keys, clock()), revoking = true)
        reconcile()
        return ok
    }

    fun revokeAccount(id: String) = gate.locked {
        directoryRevision++
        if (load()) remove(current.grants.filterValues { it.source.kind == BriefKind.MAIL && it.source.id == id }.keys)
        Unit
    }

    suspend fun revoke(key: String) = withContext(Dispatchers.IO) { gate.locked { load() && remove(setOf(key)) } }

    /** Permission denial means an empty directory. A temporary provider failure preserves its grants. */
    suspend fun refresh(picker: Boolean = false): BriefDirectory = withContext(Dispatchers.IO) {
        val snapshot = gate.locked { if (load()) current.grants else emptyMap() }
        val kinds = if (picker) BriefKind.entries.toSet() else snapshot.values.map { it.source.kind }.toSet()
        val directory = checked { reader.directory(kinds) } ?: BriefDirectory(emptyList(), kinds)
        gate.locked {
            remove(snapshot.filter { (k, grant) -> current.grants[k] === grant && grant.source.kind !in directory.unavailable &&
                directory.choices.none { it.source == grant.source } }.keys)
            reconcile()
        }
        directory
    }

    suspend fun authorize(source: BriefSource, affected: Map<String, String>): Boolean = withContext(Dispatchers.IO) {
        val token = gate.locked { if (load() && enabled()) generation to directoryRevision else null } ?: return@withContext false
        if (checked { reader.directory(setOf(source.kind)) }?.choices?.any { it.source == source } != true) return@withContext false
        gate.locked {
            if (generation != token.first || directoryRevision != token.second || !enabled() || source.key in current.grants ||
                current.affectedRules(source.kind, mailbox().routines) != affected) return@locked false
            directoryRevision++
            save(current.copy(grants = current.grants + (source.key to BriefGrant(source, clock())))).also { reconcile() }
        }
    }

    suspend fun reviewed(expected: Map<String, BriefGrant>) = withContext(Dispatchers.IO) {
        gate.locked { load() && enabled() && current.grants == expected &&
            save(current.copy(grants = expected.mapValues { it.value.copy(reviewed = clock()) })) }
    }

    suspend fun schedule(minute: Int?) = withContext(Dispatchers.IO) {
        gate.locked {
            if (!load() || minute != null && (!enabled() || current.grants.isEmpty() ||
                    minute !in FIRST_BRIEF_MINUTE..LAST_BRIEF_MINUTE)) return@locked false
            generation++
            save(current.copy(minute = minute), revoking = minute == null).also { reconcile() }
        }
    }

    suspend fun select(rule: NimRoutine, keys: Set<String>?, expected: Map<String, BriefGrant>? = null) = withContext(Dispatchers.IO) {
        gate.locked {
            if (!load() || !enabled() || rule !in mailbox().routines || expected != null && expected != current.grants ||
                keys != null && !current.grants.keys.containsAll(keys)) return@locked false
            generation++
            val next = if (keys == null) current.scopes - rule.id else current.scopes + (rule.id to keys.toSet())
            save(current.copy(scopes = next), revoking = keys != null)
        }
    }

    suspend fun done(item: MorningItem) = withContext(Dispatchers.IO) {
        gate.locked { load() && enabled() && item in current.items && item.live(clock()) &&
            save(current.copy(items = current.items.map { if (it == item) it.copy(done = true) else it })) }
    }

    private suspend fun <T> checked(action: suspend () -> T?): T? = try {
        action()
    } catch (cancel: CancellationException) {
        currentCoroutineContext().ensureActive()
        null
    } catch (_: Exception) { null }

    private fun sameGrants(expected: Map<String, BriefGrant>) =
        current.grants.size == expected.size && expected.all { (k, g) -> current.grants[k] === g }

    /** A foreground confirmation expires on pause, withdrawal or replacement, even if the same
     * mailbox is authorized and read again within the same millisecond. */
    fun reviewGuard(item: MorningItem): () -> Boolean = gate.locked {
        val token = generation
        val grant = current.grants[item.source]
        val opened = clock()
        val local = zone()
        val valid: () -> Boolean = { gate.locked {
            val now = clock()
            enabled() && generation == token && grant != null && grant === current.grants[item.source] &&
                now - opened in 0L until 900_000L && local == zone() && item.live(now) && !item.done && item in current.items
        } }
        valid
    }

    suspend fun openReview(item: MorningItem): VerifiedMorning? = withContext(Dispatchers.IO) {
        val original = verify(item) ?: return@withContext null
        gate.locked {
            val grants = current.grants.toMap()
            val guard = reviewGuard(item)
            if (guard()) VerifiedMorning(original, grants, guard) else null
        }
    }

    /** Re-read all authorized calendars before offering an alternative to the system editor.
     * Never silently substitute a time or open a draft after losing a calendar. */
    suspend fun checkSlot(
        item: MorningItem,
        chosen: Long,
        expected: Map<String, BriefGrant>,
        guard: () -> Boolean = reviewGuard(item)
    ): Boolean = withContext(Dispatchers.IO) {
        val calendars = expected.filterValues { it.source.kind == BriefKind.CALENDAR }
        if (calendars.isEmpty()) {
            return@withContext gate.locked {
                guard() && chosen == item.start && chosen > clock() && sameGrants(expected)
            }
        }
        val directory = refresh()
        if (BriefKind.CALENDAR in directory.unavailable || !gate.locked { guard() && sameGrants(expected) }) {
            return@withContext false
        }
        var snapshot = gate.locked { current }
        val now = clock()
        for ((key, grant) in calendars) {
            val allowed = { guard() && gate.locked { current.grants[key] === grant } }
            if (!allowed()) return@withContext false
            val batch = checked { reader.read(grant.source, snapshot.progress[key] ?: BriefProgress(), now, allowed) }
                ?: return@withContext false
            if (batch.more || !allowed() || batch.items.any { it.source != key }) return@withContext false
            snapshot = snapshot.merge(grant.source, batch, now)
        }
        val slots = snapshot.slots(item, clock(), zone()) ?: return@withContext false
        gate.locked {
            guard() && sameGrants(expected) && item in snapshot.items &&
                (chosen == item.start && slots.conflicts.isEmpty() || chosen in slots.alternatives)
        }
    }

    suspend fun verify(item: MorningItem): BriefOriginal? = withContext(Dispatchers.IO) {
        refresh()
        val token = gate.locked { generation }
        val grant = current.grants[item.source] ?: return@withContext null
        val point = current.progress[item.source] ?: return@withContext null
        val caller = currentCoroutineContext()
        fun allowed() = gate.locked { caller.isActive && enabled() && generation == token && item.live(clock()) &&
            !item.done && current.grants[item.source] === grant && item in current.items && current.progress[item.source] == point }
        if (!allowed()) return@withContext null
        checked { reader.verify(grant.source, point, item, clock(), ::allowed) }?.takeIf { allowed() && it.item == item }
    }

    /** Each completed batch advances only its own source. Keep a failed source's last success. */
    suspend fun scan(rule: NimRoutine? = null, retry: Boolean = false, background: Boolean = false): Set<String> =
        withContext(Dispatchers.IO) {
            scans.withLock {
                val token = gate.locked { if (load() && enabled()) generation else null } ?: return@withLock emptySet()
                fun valid() = enabled() && generation == token && (!background || clock().let { LetterPolicy.daytime(it, zone()) == it }) &&
                    (rule == null || !rule.paused && rule in mailbox().routines)
                val start = clock()
                val selected = gate.locked {
                    if (!valid()) return@locked emptyMap()
                    val keys = if (rule == null) current.grants.keys else current.sourceKeys(rule)
                    val selected = current.grants.filterKeys { it in keys && (!retry || it in current.missing) }
                    if (selected.isEmpty() || !save(current.copy(missing = current.missing + selected.keys, checked = start)))
                        emptyMap() else selected
                }
                if (selected.isEmpty()) return@withLock emptySet()
                val directory = refresh()
                val available = directory.choices.map { it.source.key }.toSet()
                val complete = supervisorScope {
                    selected.map { (key, grant) -> async {
                        val job = currentCoroutineContext().job
                        fun allowed() = gate.locked { job.isActive && valid() && current.grants[key] === grant &&
                            (rule == null || key in current.sourceKeys(rule)) }
                        if (key !in available || !allowed()) return@async null
                        val prior = current.progress[key] ?: BriefProgress()
                        val batch = checked { reader.read(grant.source, prior, start, ::allowed) } ?: return@async null
                        gate.locked {
                            if (!allowed() || batch.items.any { it.source != key || !it.live(clock()) } ||
                                (current.progress[key] ?: BriefProgress()) != prior) return@locked null
                            val next = current.merge(grant.source, batch, start)
                            if (save(next) && !batch.more) key else null
                        }
                    } }.awaitAll().filterNotNull().toSet()
                }
                reconcile()
                complete
            }
        }

    fun counts(rule: NimRoutine, complete: Set<String>): Map<RoutineStepKind, Int> = gate.locked {
        if (!enabled() || rule !in mailbox().routines) return@locked emptyMap()
        val keys = current.sourceKeys(rule)
        keys.groupBy { current.grants.getValue(it).source.kind }.mapNotNull { (kind, group) ->
            if (group.any { it !in complete || it in current.missing || (current.progress[it]?.skipped ?: 0) > 0 })
                return@mapNotNull null
            kind.step to current.items.count { it.source in group && !it.done && it.live(clock()) }
        }.toMap()
    }

    suspend fun deliver(due: Long, retry: Boolean): Boolean = withContext(Dispatchers.IO) {
        val today = LetterPolicy.day(clock(), zone())
        fun eligible(): Boolean {
            val minute = current.minute ?: return false
            val now = clock()
            val local = zone()
            return enabled() && LetterPolicy.day(now, local) == today && LetterPolicy.daytime(now, local) == now &&
                (if (retry) due == today && current.published == today && current.missing.isNotEmpty()
                else due == briefingTime(today, minute, local) && now >= due && now - due < BRIEF_DAY / 4 && current.published != today)
        }
        val token = gate.locked {
            if (!load() || !eligible() || current.grants.isEmpty()) return@locked null
            // Even a timeout while waiting for the scan mutex or a directory counts as incomplete.
            if (!retry && !save(current.copy(missing = current.grants.keys))) return@locked null
            generation
        }
        if (token == null) { reconcile(); return@withContext false }
        withTimeoutOrNull(if (retry) 90_000L else dailyTimeout) { scan(retry = retry, background = true) }
        gate.locked {
            val now = clock()
            val valid = generation == token && (eligible() || retry && enabled() && current.minute != null && current.published == today &&
                LetterPolicy.day(now, zone()) == today && LetterPolicy.daytime(now, zone()) == now)
            if (valid && current.grants.isNotEmpty()) {
                val pending = current.pending(now)
                val important = pending.filter { it.important }.map { it.key }.toSet()
                val announce = !retry || (important - current.lastImportant).isNotEmpty()
                if (save(current.copy(published = today, lastImportant = important, checked = now)) && announce &&
                    settings.current().letters.notify) queue.publish(pending.size)
            }
            reconcile()
            valid && current.missing.isNotEmpty()
        }
    }

    private companion object { const val FILE = "briefings" }
}
