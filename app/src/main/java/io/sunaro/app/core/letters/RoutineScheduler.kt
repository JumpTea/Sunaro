// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.store.JsonStore
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.TimeUnit

internal interface RoutineWorkQueue {
    fun schedule(routineId: String, workId: UUID, due: Long)
    fun cancel(routineId: String)
    fun cancelAll() {}
}

private class AndroidRoutineWorkQueue(context: Context) : RoutineWorkQueue {
    private val manager get() = WorkManager.getInstance(app)
    private val app = context.applicationContext

    override fun schedule(routineId: String, workId: UUID, due: Long) {
        val tag = "nim-routine-$routineId"
        // The encrypted schedule owns the work ID. A cold start can safely ensure the same
        // occurrence, and its successor can be queued while this worker is still running.
        val request = OneTimeWorkRequestBuilder<LetterWorker>()
            .setId(workId)
            .addTag(ALL)
            .addTag(tag)
            .setInputData(workDataOf("routine" to routineId))
            .setInitialDelay((due - System.currentTimeMillis()).coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .build()
        manager.enqueueUniqueWork("$tag-$workId", ExistingWorkPolicy.KEEP, request)
    }

    override fun cancel(routineId: String) {
        manager.cancelAllWorkByTag("nim-routine-$routineId")
    }

    override fun cancelAll() {
        manager.cancelAllWorkByTag(ALL)
    }

    private companion object {
        const val ALL = "nim-routines"
    }
}

@Serializable
private data class RoutineWake(
    val workId: String,
    val due: Long,
    val schedule: RoutineSchedule,
    val zone: String,
    val createdAt: Long,
    val grantEpoch: Long,
    val customMinute: Int? = null
)

@Serializable
private data class RoutineAgenda(
    val pending: Map<String, RoutineWake> = emptyMap(),
    // Keep this independently of the mailbox history, including through pause and resume.
    val consumedDay: Map<String, Long> = emptyMap()
)

/**
 * One pending occurrence per routine. LetterBox supplies snapshots under its mailbox lock.
 * Never call back into LetterBox from settings or from a WorkManager operation.
 */
internal class RoutineScheduler(
    private val store: JsonStore,
    private val queue: RoutineWorkQueue,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault
) {
    constructor(context: Context, store: JsonStore) : this(store, AndroidRoutineWorkQueue(context))

    @Volatile private var settings: CoreSettingsRepository? = null
    private var latest: Mailbox? = null
    private val posted = mutableMapOf<String, String>()
    private var blocked = false

    internal fun bind(repository: CoreSettingsRepository) {
        settings = repository
    }

    // Lock order is mailbox (when present), authority, scheduler, store. Bound settings
    // are read again inside this lock in case a save raced with an external settings edit.
    private fun <T> locked(action: () -> T): T {
        val authority = settings?.routineAuthority ?: return synchronized(this, action)
        return authority.locked { synchronized(this, action) }
    }

    fun reconcile(previous: Mailbox, updated: Mailbox, access: LetterAccess) = locked {
        val snapshot = Mailbox(paused = updated.paused, routines = updated.routines)
        latest = snapshot
        val removed = previous.routines.map { it.id }.filter(::canonicalId).toSet() - updated.routines.map { it.id }.toSet()
        sync(snapshot, settings?.current()?.letters ?: access, removed = removed)
        Unit
    }

    /** Settings holds the authority lock. Never wait for the mailbox mutex here. */
    internal fun accessChanged(access: LetterAccess) = locked {
        sync(latest, access, replace = true)
        Unit
    }

    /**
     * Called once, before any step. The occurrence is durably spent before dispatch, so a
     * stopped process or a duplicate worker cannot repeat an uncertain local write. The
     * caller still checks current permission, quiet hours and step safety at each commit.
     */
    fun claim(box: Mailbox, access: LetterAccess, routineId: String, workId: UUID): Boolean = locked {
        if (blocked || !canonicalId(routineId)) return@locked false
        val snapshot = Mailbox(paused = box.paused, routines = box.routines)
        latest = snapshot
        sync(snapshot, settings?.current()?.letters ?: access, arriving = routineId to workId)
    }

    fun clear(): Boolean = locked {
        latest = null
        stopAll()
        val cleared = store.delete(STORE)
        blocked = !cleared
        cleared
    }

    private fun sync(
        box: Mailbox?,
        access: LetterAccess,
        removed: Set<String> = emptySet(),
        replace: Boolean = false,
        arriving: Pair<String, UUID>? = null
    ): Boolean {
        val before = when {
            store.historyCipher == null -> null
            !store.exists(STORE) -> RoutineAgenda()
            else -> store.read(STORE, RoutineAgenda.serializer())
        } ?: return reject()
        if (arriving != null && before.pending[arriving.first]?.workId != arriving.second.toString()) return false

        val now = clock()
        val local = zone()
        val today = LetterPolicy.day(now, local)
        val tier = effectiveRoutineTier(access)
        val enabled = box != null && !box.paused && now > 0L && tier in 1..2
        val writesEnabled = tier == 2 && access.routineWriteAccess(now)
        val routines = box?.routines.orEmpty()
        val counts = routines.groupingBy { it.id }.eachCount()
        val spent = before.consumedDay.filterKeys { box == null || it in counts }.toMutableMap()
        val pending = mutableMapOf<String, RoutineWake>()
        var claimed = false
        if (enabled && routines.size <= NimRoutines.LIMIT) for (routine in routines) {
            val id = routine.id
            if (!canonicalId(id) || counts[id] != 1 || routine.paused || !routine.valid() ||
                routine.schedule == RoutineSchedule.MANUAL_ONLY || routine.createdAt !in 0L..now) continue
            val reads = routine.steps.any { it.effectiveAutoRun }
            val grant = routine.trustGrant?.takeIf {
                writesEnabled && RoutineStepKind.CREATE_NOTE_DRAFT in it.trustedStepKinds &&
                    settings?.routineAuthority?.isCurrent(routine, now) == true
            }
            if (!reads && grant == null) continue

            val epoch = grant?.grantEpoch ?: 0L
            val old = before.pending[id]?.takeIf {
                !replace && !blocked && it.schedule == routine.schedule && it.zone == local.id &&
                    it.createdAt == routine.createdAt && it.grantEpoch == epoch &&
                    it.customMinute == routine.customMinute && canonicalId(it.workId)
            }
            val arrivingHere = arriving?.first == id
            val dueToday = old != null && old.due <= now && LetterPolicy.day(old.due, local) == today &&
                today > (spent[id] ?: Long.MIN_VALUE) && LetterPolicy.daytime(now, local) == now &&
                slot(routine.schedule, LocalDate.ofEpochDay(today), local, routine.customMinute) == old.due
            if (arrivingHere && dueToday) {
                spent[id] = today
                claimed = true
            }
            // Dry runs and foreground executions do not occupy a background time slot.
            if (!arrivingHere && old != null && (dueToday || old.due > now)) {
                pending[id] = old
                continue
            }
            val due = nextDue(routine.schedule, now, local, spent[id], routine.customMinute) ?: continue
            if (!reads && due >= (grant?.expiresAt ?: 0L)) continue
            pending[id] = RoutineWake(UUID.randomUUID().toString(), due, routine.schedule, local.id, routine.createdAt, epoch, routine.customMinute)
        }

        val after = RoutineAgenda(pending, spent)
        if (after != before && !store.write(STORE, RoutineAgenda.serializer(), after)) return reject()
        blocked = false
        val obsolete = (before.pending.keys + posted.keys + removed).filter { id ->
            id != arriving?.first && (id !in pending || pending[id] != before.pending[id])
        }
        for (id in obsolete) {
            posted.remove(id)
            if (canonicalId(id)) runCatching { queue.cancel(id) }
        }
        if (!enabled && arriving == null && (replace || before.pending.isNotEmpty())) stopAll()
        for ((id, job) in pending) {
            if (posted[id] == job.workId) continue
            runCatching { queue.schedule(id, UUID.fromString(job.workId), job.due) }
                .onSuccess { posted[id] = job.workId }
        }
        return claimed
    }

    private fun reject(): Boolean {
        blocked = true
        stopAll()
        return false
    }

    private fun stopAll() {
        posted.keys.forEach { runCatching { queue.cancel(it) } }
        posted.clear()
        runCatching { queue.cancelAll() }
    }

    internal companion object {
        private const val STORE = "routine-schedule"

        private fun canonicalId(id: String) = id.length == 36 &&
            runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

        private fun slot(
            schedule: RoutineSchedule,
            day: LocalDate,
            zone: ZoneId,
            customMinute: Int? = null
        ): Long? {
            val useCustom = customMinute != null && customMinute in NimRoutines.FIRST_CUSTOM_MINUTE..NimRoutines.LAST_CUSTOM_MINUTE
            val defaultHour = when (schedule) {
                RoutineSchedule.MANUAL_ONLY -> return null
                RoutineSchedule.WEEKDAY_MORNING -> if (day.dayOfWeek.value <= 5) 8 else return null
                RoutineSchedule.DAILY_MORNING -> 8
                RoutineSchedule.DAILY_EVENING -> 18
            }
            val hour = if (useCustom) customMinute!! / 60 else defaultHour
            val minute = if (useCustom) customMinute!! % 60 else 30
            val instant = day.atTime(hour, minute).atZone(zone).toInstant()
            if (instant >= Instant.ofEpochMilli(Long.MAX_VALUE)) return null
            return instant.toEpochMilli()
        }

        internal fun nextDue(
            schedule: RoutineSchedule,
            now: Long,
            zone: ZoneId,
            consumedDay: Long? = null,
            customMinute: Int? = null
        ): Long? {
            if (now <= 0L || schedule == RoutineSchedule.MANUAL_ONLY) return null
            val today = LetterPolicy.day(now, zone)
            if (consumedDay != null && consumedDay >= LetterPolicy.day(Long.MAX_VALUE, zone)) return null
            var day = LocalDate.ofEpochDay(if (consumedDay != null && consumedDay >= today) consumedDay + 1 else today)
            // Advance local dates, never 24-hour intervals. This also covers DST weekends.
            repeat(8) {
                val at = slot(schedule, day, zone, customMinute)
                if (at != null && at >= now && LetterPolicy.daytime(at, zone) == at) return at
                day = day.plusDays(1)
            }
            return null
        }
    }
}
