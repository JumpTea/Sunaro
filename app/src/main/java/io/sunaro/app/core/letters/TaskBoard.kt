// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.R
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZoneId

/** Shares the encrypted mailbox transaction and daily reservations with proactive chat. */
internal class TaskBoard(
    private val lock: Mutex,
    private val load: () -> Mailbox,
    private val save: (Mailbox) -> Boolean,
    private val delivery: MailDelivery,
    private val clock: () -> Long,
    private val permissions: () -> LetterAccess,
    private val destination: () -> String?,
    private val executor: TaskExecutor,
    private val label: (Int) -> String,
    latest: suspend (RevisionSource, suspend () -> Boolean) -> Evidence? = PublicResearch::latest,
    private val search: suspend (Lookup, suspend () -> Boolean) -> List<Evidence> = PublicResearch::search
) {
    private var recovered = false
    // Keep only failed reservation identities. Other projects can have live manual searches.
    private val unfinished = mutableMapOf<String, Long>()
    private val serial = Mutex()
    val checks = SourceChecks(lock, load, save, ::saveAfterReservation, delivery, clock,
        ::approved, { permissions().notify }, label, latest)

    private fun schedule(task: AgentTaskState, replace: Boolean = true) {
        delivery.task(task.id, task.scheduledWork, task.cloud, replace)
    }

    private fun approved(task: AgentTaskState): Boolean {
        if (!task.cloud) return true
        val access = permissions()
        return access.enabled && access.cloudSince > 0 && task.approvedAt == access.cloudSince &&
            task.destination.isNotEmpty() && task.destination == access.destination && task.destination == destination()
    }

    private fun Mailbox.replace(task: AgentTaskState) =
        copy(tasks = tasks.map { if (it.id == task.id) task else it })

    private fun Mailbox.withoutReport(id: String): Mailbox {
        if (id.isBlank() || messages.none { it.taskId == id }) return this
        val remaining = messages.filterNot { it.taskId == id }
        return copy(messages = remaining, unread = unread && remaining.any { !it.mine })
    }

    private fun AgentTaskState.revoked(): AgentTaskState {
        val paused = if (runnable || phase == TaskPhase.RUNNING || proposed != null)
            transition(clock(), TaskPhase.PAUSED, TaskEvent.PAUSED) else this
        return paused.stopWatch(clock(), TaskEvent.WATCH_STOPPED)
            .copy(lookup = null, secondLookup = null, proposed = null, candidates = emptyList())
    }

    // A failed save after reserving a step must never repeat the external request.
    // Try only a small local interruption marker and keep the existing step and daily charges.
    private fun saveAfterReservation(task: AgentTaskState, next: Mailbox): Boolean {
        if (save(next)) return true
        val box = load()
        if (task in box.tasks && !save(box.replace(task.interrupted(clock())))) {
            unfinished[task.id] = task.version
            // One local wakeup gives storage a chance to recover without reopening the grant.
            delivery.task(task.id, clock() + 15 * LetterPolicy.MINUTE, false)
        }
        return false
    }

    private fun restoreLocked() {
        if (recovered && unfinished.isEmpty()) return
        val box = load()
        val now = clock()
        val restored = box.tasks.map { task ->
            when {
                recovered && unfinished[task.id] != task.version -> task
                !approved(task) -> task.revoked()
                task.watch?.checking == true || task.phase == TaskPhase.RUNNING -> task.interrupted(now)
                !task.runnable -> task.copy(lookup = null, secondLookup = null)
                else -> task
            }
        }
        // Settings may have changed since the mailbox was loaded. Publish revoked projects and
        // their expired offers together, including when a worker restores before the UI starts.
        val next = box.copy(
            tasks = restored,
            ticket = box.ticket?.takeIf { !box.paused && it.valid(now) },
            meeting = box.meeting?.takeIf { !box.paused && it.valid(now) }
        ).reconcileProjects(permissions(), now)
        if (next != box && !save(next)) return
        unfinished.clear()
        if (!recovered) syncLocked(next)
        recovered = true
    }

    fun syncLocked(box: Mailbox) {
        box.tasks.forEach {
            when {
                (box.paused && !it.alarmReminder) || !approved(it) -> delivery.task(it.id, 0, it.cloud)
                // A mailbox change in another project must not cancel the active worker.
                it.phase == TaskPhase.RUNNING || it.watch?.checking == true -> Unit
                else -> schedule(it, replace = false)
            }
        }
    }

    suspend fun restore() = lock.withLock { restoreLocked() }

    suspend fun reconcileFromSync(
        remoteRecords: List<io.sunaro.app.core.sync.SyncRecord>,
        localDeviceId: String
    ): ReconnectReconcileReport = withContext(Dispatchers.IO) {
        lock.withLock {
            restoreLocked()
            val box = load()
            if (box.paused) {
                return@withLock ReconnectReconcileReport(0, 0, 0, 0, 0, listOf("Nim 已暂停，未变更本机任务。"))
            }
            val result = TaskContinuityReconciler.reconcile(box.tasks, remoteRecords, localDeviceId, clock())
            if (result.tasks != box.tasks) {
                val next = box.copy(tasks = result.tasks)
                if (!save(next)) {
                    return@withLock ReconnectReconcileReport(
                        result.report.checkedRemoteCount,
                        0, 0, 0, 0,
                        listOf("本机保存失败，已保留原任务状态，请稍后重试。")
                    )
                }
                syncLocked(next)
            }
            result.report
        }
    }

    suspend fun create(task: AgentTaskState, offer: ResearchOffer? = null): Boolean =
        createTask(task, offer, false)

    /** No model, no network grant and no copied project material on this path. */
    suspend fun createErrand(errand: NimErrand): Boolean = withContext(Dispatchers.IO) {
        val task = errand.proposal(clock()) ?: return@withContext false
        createTask(task, null, true)
    }

    /** Reserve at most one reviewed handoff. Never replace an unanswered question on return. */
    suspend fun holdMeeting(ticket: PendingMeeting): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            val now = clock()
            !box.paused && ticket.valid(now) && box.meeting?.valid(now) != true &&
                box.tasks.size < 24 && box.tasks.none { ticket.duplicates(it) } && save(box.copy(meeting = ticket))
        }
    }

    suspend fun dropMeeting(ticket: PendingMeeting): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            box.meeting == ticket && save(box.copy(meeting = null))
        }
    }

    suspend fun confirmMeeting(ticket: PendingMeeting): Boolean = withContext(Dispatchers.IO) {
        createTask(ticket.reminder(), null, receipt = true, meeting = ticket)
    }

    /** Update an existing reminder in place for a confirmed reschedule email. Never duplicates. */
    suspend fun rescheduleMeetingReminder(
        expected: AgentTaskState,
        newDue: Long,
        allowed: () -> Boolean = { true }
    ): Boolean =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val box = load()
                val now = clock()
                if (box.paused || expected !in box.tasks || expected.kind != TaskKind.REMINDER ||
                    expected.handled || expected.offline || expected.repeatDays != 0 || newDue <= now
                ) return@withLock false
                val updated = expected.transition(now, TaskPhase.QUEUED, TaskEvent.RESUMED)
                    .copy(scheduled = newDue, due = newDue, latestReportAt = 0L, handled = false, followupDismissed = false)
                val next = box.replace(updated).withReceipt(updated, now)
                if (!allowed() || !save(next)) return@withLock false
                schedule(updated, replace = true)
                true
            }
        }

    /** Cancel an existing reminder in place for a confirmed cancellation email. */
    suspend fun cancelMeetingReminder(
        expected: AgentTaskState,
        allowed: () -> Boolean = { true }
    ): Boolean =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val box = load()
                val now = clock()
                if (box.paused || expected !in box.tasks || expected.kind != TaskKind.REMINDER ||
                    expected.handled || expected.offline || expected.repeatDays != 0
                ) return@withLock false
                val cancelled = expected.transition(now, TaskPhase.DONE, TaskEvent.COMPLETED)
                    .copy(handled = true, due = 0L, scheduled = 0L)
                val next = box.replace(cancelled).append(
                    listOf(Letter("已取消会议提醒：${expected.goal}", now, taskId = expected.id))
                )
                if (!allowed() || !save(next)) return@withLock false
                delivery.task(expected.id, 0L, false)
                true
            }
        }

    suspend fun saveChecklist(errand: NimErrand, follow: Boolean): AgentTaskState? = withContext(Dispatchers.IO) {
        val task = errand.proposal(clock())?.takeIf { it.kind == TaskKind.CHECKLIST } ?: return@withContext null
        if (!createTask(task, null, true, follow)) return@withContext null
        lock.withLock { load().tasks.singleOrNull { it.id == task.id } }
    }

    /** Each reviewed line is one task. Keep punctuation such as commas inside the line. */
    suspend fun saveChecklistLines(items: List<String>, allowed: () -> Boolean = { true }): Boolean =
        saveChecklistWithReceipt(items, appendToNim = true, allowed = allowed) != null

    suspend fun saveChecklistWithReceipt(items: List<String>, appendToNim: Boolean,
        allowed: () -> Boolean): AgentTaskState? = withContext(Dispatchers.IO) {
        val goal = items.joinToString("\n")
        if (goal.length !in 1..600 || DraftProtocol.pendingItems(goal) != items ||
            io.sunaro.app.core.mail.quickBlocked(goal) != null) return@withContext null
        val task = AgentTaskState(goal, TaskKind.CHECKLIST, clock())
        if (!createTask(task, null, receipt = true, appendToNim = appendToNim, allowed = allowed)) return@withContext null
        lock.withLock { load().tasks.singleOrNull { it.id == task.id && it.goal == task.goal } }
    }

    suspend fun saveLocalNote(write: () -> String?): String? = withContext(Dispatchers.IO) {
        lock.withLock { if (load().paused) null else write() }
    }

    internal sealed interface AgendaNoteSave {
        data class Saved(val id: String) : AgendaNoteSave
        data object Stale : AgendaNoteSave
        data object Paused : AgendaNoteSave
        data object Failed : AgendaNoteSave
    }

    /** Commit only when the pending agenda stamps still match the encrypted mailbox state. */
    suspend fun saveAgendaNote(
        stamps: List<AgendaTaskStamp>,
        write: () -> String?
    ): AgendaNoteSave = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            when {
                box.paused -> AgendaNoteSave.Paused
                stamps.isEmpty() || AgendaSnapshot.stampsOf(box.tasks) != stamps -> AgendaNoteSave.Stale
                else -> write()?.let(AgendaNoteSave::Saved) ?: AgendaNoteSave.Failed
            }
        }
    }

    private suspend fun createTask(task: AgentTaskState, offer: ResearchOffer?, receipt: Boolean,
        follow: Boolean = false, meeting: PendingMeeting? = null, appendToNim: Boolean = true,
        allowed: () -> Boolean = { true }): Boolean = lock.withLock {
        restoreLocked()
        if (!recovered) return false
        val box = load()
        if (task.checklistCheckAt != 0L || task.handled || task.checked.isNotEmpty() ||
            task.watch != null || task.reviewed || task.id.isBlank() || task.version != 1L || task.phase != TaskPhase.QUEUED ||
            task.timeline.isNotEmpty() || task.latestReportAt != 0L || box.messages.any { it.taskId == task.id || it.projectRef == task.id }) return false
        if (task.steps != 0 || task.reservedSteps != 0 || task.offline || box.paused || box.tasks.size >= 24 || task.maxSteps !in 1..3 || task.goal.isBlank() || task.goal.length > 4000 || hasForbiddenText(task.goal) || task.scheduled <= 0 ||
            task.repeatDays !in setOf(0, 1, 7) || !approved(task) || box.tasks.any { it.id == task.id }) return false
        if (!task.permitsValid() || task.checks.isNotEmpty() || task.lookupRecord != null ||
            task.proposed != null || task.declined || task.candidates.isNotEmpty()) return false
        if (task.evidence.any { it.origin?.current(box.tasks, task.id) == false }) return false
        if (!Research.valid(task.evidence) || (!task.cloud && task.evidence.isNotEmpty())) return false
        if (task.cloud && task.repeatDays != 0 && task.maxSteps == 1) return false
        val now = clock()
        if (meeting != null && (box.meeting != meeting || !meeting.valid(now) ||
                task != meeting.reminder() || box.tasks.any(meeting::duplicates))) return false
        val created = task.transition(now, TaskPhase.QUEUED, TaskEvent.CREATED)
        val next = if (receipt && task.kind == TaskKind.CHECKLIST && task.due <= now) {
            created.finish(now, task.checklistText()).copy(latestReportAt = now,
                checklistCheckAt = if (follow) now + 10 * LetterPolicy.MINUTE else 0L)
        } else created
        val origin = if (offer == null) null else box.messages.singleOrNull { it.offer == offer && box.offerAvailable(it) }
            ?: return false
        if (origin != null && (!task.cloud || origin.time < permissions().cloudSince)) return false
        val messages = if (origin == null) box.messages else box.messages.map {
            if (it == origin) it.copy(offer = null, projectRef = task.id, offerClosed = true) else it
        }
        // Consume the approval and insert the reminder in the same encrypted write.
        val saved = box.copy(tasks = listOf(next) + box.tasks, messages = messages,
            meeting = if (meeting == null) box.meeting else null)
        if (receipt && (task.cloud || box.tasks.any {
                it.goal == task.goal && it.kind == task.kind && (it.runnable && it.scheduled == task.scheduled ||
                    task.kind == TaskKind.CHECKLIST && !it.handled && now - it.latestReportAt in 0..3000)
            })) return false
        if (!allowed()) return false
        if (!save(if (receipt && appendToNim) saved.withReceipt(next, now) else saved)) return false
        if (next.runnable || next.checklistCheckAt > 0) schedule(next)
        true
    }

    suspend fun dismissFollowup(task: AgentTaskState): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            if (box.paused || task !in box.tasks || task.followupDismissed || !task.awaitsUser ||
                task.version == Long.MAX_VALUE) return@withLock false
            save(box.replace(task.copy(followupDismissed = true, version = task.version + 1)))
        }
    }

    suspend fun act(task: AgentTaskState, action: ErrandAction): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            if (box.paused || task !in box.tasks) return@withLock false
            val time = clock()
            val changed = task.edited(action, time) ?: return@withLock false
            val next = box.replace(changed)
            if (!save(if (changed.runnable) next.withReceipt(changed, time) else next)) return@withLock false
            if (changed.runnable || changed.scheduledWork != task.scheduledWork) schedule(changed)
            true
        }
    }

    /** Read today's checked state at the due time. No speculative follow-up text is stored. */
    private fun checkRemaining(task: AgentTaskState, box: Mailbox) {
        if (box.paused) return
        val now = clock()
        if (task.checklistCheckAt > now) {
            schedule(task)
            return
        }
        val items = task.remainingForCheck(now)
        val stopped = box.replace(task.copy(version = task.version + 1, checklistCheckAt = 0L))
        if (items.isEmpty()) {
            save(stopped)
            return
        }
        val body = items.joinToString("、").take(500).dropLastWhile(Char::isHighSurrogate)
        val text = label(R.string.nim_check_remaining).replace("%1\$s", body)
        val letter = Letter(text, now, taskId = task.id, checklistCheck = true)
        if (save(stopped.append(listOf(letter)).copy(unread = true)) &&
            permissions().notify && LetterPolicy.daytime(now) == now) runCatching { delivery.notifyUser() }
    }

    suspend fun revisePlan(task: AgentTaskState, labels: List<String>): Boolean = lock.withLock {
        val box = load()
        if (box.paused || task !in box.tasks || !task.runnable || !task.cloud || !approved(task) ||
            !ProjectPlan.valid(labels, task.maxSteps - task.reservedSteps)) return false
        val next = task.transition(clock(), task.phase, TaskEvent.REPLANNED)
            .copy(plan = task.plan.copy(remaining = labels, edited = true))
        save(box.replace(next))
    }

    // Clear derived drafts in the same write. Shifting S numbers under an old report would misattribute it.
    suspend fun revokeCopy(task: AgentTaskState, index: Int): Boolean = lock.withLock {
        val box = load()
        if (!task.cloud || task !in box.tasks || task.evidence.getOrNull(index)?.origin == null) return false
        val phase = if (task.phase == TaskPhase.DONE) TaskPhase.DONE else TaskPhase.PAUSED
        val next = task.transition(clock(), phase, if (phase == TaskPhase.DONE) TaskEvent.COMPLETED else TaskEvent.PAUSED)
            .copy(evidence = task.evidence.filterIndexed { i, _ -> i != index },
                output = "", versions = emptyList(), versionSourceCounts = emptyList(), reviewed = false,
                latestReportAt = 0, plan = ProjectPlan(), reason = "", lookup = null, secondLookup = null,
                proposed = null, candidates = emptyList(), watch = null, lookupRecord = null,
                checks = task.checks.map { check -> check.copy(ids = check.ids.filter { it != index + 1 }
                    .map { if (it > index + 1) it - 1 else it }) })
        if (!save(box.withoutReport(task.id).replace(next))) return false
        delivery.task(task.id, 0, task.cloud)
        true
    }

    suspend fun remove(task: AgentTaskState): Boolean = lock.withLock {
        val box = load()
        if (task !in box.tasks) return false
        val cleaned = box.withoutReport(task.id)
        val messages = cleaned.messages.map {
            if (task.id.isNotBlank() && it.projectRef == task.id)
                it.copy(projectRef = "", offer = null, offerClosed = true) else it
        }
        if (!save(cleaned.copy(tasks = box.tasks - task, messages = messages))) return false
        delivery.task(task.id, 0, task.cloud)
        true
    }

    suspend fun update(
        task: AgentTaskState,
        command: TaskEvent,
        instruction: String = "",
        // Only a caller presenting a newly confirmed grant can move a project to another service.
        expected: LetterAccess = permissions().copy(destination = task.destination, cloudSince = task.approvedAt),
        additions: List<Evidence> = emptyList()
    ): Boolean = lock.withLock {
        val box = load()
        if (task !in box.tasks || box.paused || (task.offline && command != TaskEvent.COMPLETED)) return false
        if ((task.proposed != null && command != TaskEvent.SEARCH_DECLINED && command != TaskEvent.COMPLETED) ||
            task.phase == TaskPhase.DONE ||
            (command == TaskEvent.PAUSED && !task.runnable && task.phase != TaskPhase.RUNNING) ||
            (command == TaskEvent.RESUMED && (instruction.isNotBlank() ||
                task.phase !in setOf(TaskPhase.PAUSED, TaskPhase.INTERRUPTED))) ||
            (command == TaskEvent.EDITED && (!task.cloud || instruction.isBlank() || instruction.length > 800 ||
                hasForbiddenText(instruction) || task.runnable || task.phase == TaskPhase.RUNNING))) return false
        if (additions.any { it.origin?.current(box.tasks, task.id) == false }) return false
        if (additions.isNotEmpty() && (command != TaskEvent.EDITED ||
            !Research.valid(task.evidence + additions))) return false
        val time = clock()
        val next = when (command) {
            TaskEvent.PAUSED -> task.transition(time, TaskPhase.PAUSED, command).copy(lookup = null, secondLookup = null)
            TaskEvent.COMPLETED -> task.transition(time, TaskPhase.DONE, command).copy(
                due = 0, lookup = null, secondLookup = null, proposed = null, candidates = emptyList(),
                reviewed = task.phase == TaskPhase.REVIEW && task.cloud && !task.offline && task.output.isNotBlank())
            TaskEvent.SEARCH_DECLINED -> {
                if (task.proposed == null || task.phase != TaskPhase.WAITING) return false
                task.transition(time, TaskPhase.PAUSED, command).copy(proposed = null, declined = true)
            }
            TaskEvent.RESUMED, TaskEvent.EDITED -> {
                val access = permissions()
                if (task.cloud && access != expected) return false
                if (command == TaskEvent.RESUMED && task.cloud && task.reservedSteps >= task.maxSteps) return false
                val revised = task.transition(time, TaskPhase.QUEUED, command).copy(
                    due = if (command == TaskEvent.RESUMED) maxOf(time, task.due) else time,
                    lookup = null, secondLookup = null, proposed = null,
                    latestReportAt = 0L,
                    evidence = task.evidence + additions, candidates = emptyList(),
                    steps = if (command == TaskEvent.EDITED) 0 else task.reservedSteps,
                    reservedSteps = if (command == TaskEvent.EDITED) 0 else task.reservedSteps,
                    plan = if (command == TaskEvent.EDITED) task.plan.copy(remaining = emptyList(), edited = false)
                        else task.plan,
                    instructions = if (command == TaskEvent.EDITED) instruction.trim().take(800) else task.instructions,
                    destination = if (task.cloud) access.destination else "",
                    approvedAt = if (task.cloud) access.cloudSince else 0L
                )
                if (!approved(revised)) return false
                revised
            }
            else -> return false
        }
        if (!save(box.replace(next))) return false
        schedule(next)
        true
    }

    private suspend fun searchReserved(task: AgentTaskState, query: Lookup) = search(query) {
        lock.withLock {
            val box = load()
            !box.paused && task in box.tasks && approved(task)
        }
    }

    suspend fun approveSearch(task: AgentTaskState, query: Lookup): Boolean = withContext(Dispatchers.IO) {
        val reserved = lock.withLock {
            restoreLocked()
            if (!recovered) return@withContext false
            val box = load()
            if (box.paused || task !in box.tasks || !task.cloud || task.phase != TaskPhase.WAITING ||
                task.proposed?.papers != query.papers || task.declined || !query.allowed() || !approved(task) ||
                !Research.room(task.evidence, paired = false)) return@withContext false
            val next = task.transition(clock(), TaskPhase.RUNNING, TaskEvent.SEARCH_ALLOWED)
                .copy(proposed = null, lookupRecord = query)
            if (!save(box.replace(next))) return@withContext false
            next
        }
        var stored = false
        var rows = emptyList<Evidence>()
        var failed = true
        var cancelled = false
        try {
            currentCoroutineContext().ensureActive()
            rows = searchReserved(reserved, query)
            currentCoroutineContext().ensureActive()
            failed = false
        } catch (e: CancellationException) {
            cancelled = true
            throw e
        } catch (_: Exception) {
            // The approval has been consumed. Never replay a failed request.
        } finally {
            withContext(NonCancellable) {
                lock.withLock {
                    val box = load()
                    if (reserved in box.tasks && !box.paused) {
                        val selected = if (failed || !approved(reserved)) emptyList() else reserved.candidatesFor(rows)
                        val event = when {
                            cancelled -> TaskEvent.SEARCH_CANCELLED
                            failed || !approved(reserved) -> TaskEvent.SEARCH_FAILED
                            selected.isEmpty() -> TaskEvent.SEARCH_EMPTY
                            else -> TaskEvent.SEARCH_RESULTS
                        }
                        val next = reserved.transition(clock(), TaskPhase.WAITING, event)
                            .copy(candidates = selected)
                        stored = saveAfterReservation(reserved, box.replace(next))
                    }
                }
            }
        }
        stored
    }

    // A choice does not consume a slot until the user actually adds it.
    private fun AgentTaskState.candidatesFor(rows: List<Evidence>) = rows.take(3)
        .filter { Research.valid(evidence + it) }.distinctBy { it.excerpt }

    suspend fun recordNote(task: AgentTaskState, replace: Boolean, write: () -> Boolean): Boolean =
        lock.withLock {
            val box = load()
            if (box.paused || task !in box.tasks || task.watch?.checking == true || task.output.isBlank() || task.phase == TaskPhase.RUNNING || task.runnable)
                return false
            if (!write()) return false
            val event = if (replace) TaskEvent.NOTE_REPLACED else TaskEvent.NOTE_CREATED
            // The note is already committed. A mailbox failure must not induce a duplicate write.
            save(box.replace(task.transition(clock(), task.phase, event)))
            true
        }

    private fun reserve(id: String): AgentTaskState? {
        val box = load()
        val time = clock()
        val task = box.tasks.singleOrNull { it.id == id }?.takeIf { it.runnable } ?: return null
        // A cancelled worker can outlive a local task and find an offline copy under the same ID.
        if ((box.paused && !task.alarmReminder) || task.offline || task.handled) return null
        if (!approved(task)) {
            save(box.replace(task.revoked()))
            return null
        }
        if (!task.permitsValid() || (task.lookup != null && (task.declined || task.lookupRecord != null ||
                task.checks.isNotEmpty())) || task.proposed != null || task.cloud && (
                task.maxSteps !in 1..3 || task.reservedSteps !in 0 until task.maxSteps)) {
            save(box.replace(task.interrupted(clock())))
            return null
        }
        if (task.due > time) {
            schedule(task)
            return null
        }
        val access = permissions()
        val day = LetterPolicy.day(time)
        val count = if (box.day == day) box.attempts else 0
        if (task.cloud && LetterPolicy.daytime(time) > time) {
            val later = task.copy(due = LetterPolicy.daytime(time))
            if (save(box.replace(later))) schedule(later)
            return null
        }
        if (task.cloud && (box.day > day || !access.withinBudget(count))) {
            val next = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).plusDays(1)
                .withHour(8).withMinute(0).withSecond(0).toInstant().toEpochMilli()
            val deferred = task.transition(time, TaskPhase.BUDGET, TaskEvent.DEFERRED).copy(due = next)
            if (save(box.replace(deferred))) schedule(deferred)
            return null
        }
        val running = task.transition(time, TaskPhase.RUNNING, TaskEvent.STARTED).copy(
            steps = task.reservedSteps, reservedSteps = task.reservedSteps + if (task.cloud) 1 else 0,
            lookup = task.lookup.takeIf { task.reservedSteps + 1 < task.maxSteps },
            secondLookup = task.secondLookup.takeIf { task.reservedSteps + 1 < task.maxSteps })
        val reserved = if (task.cloud) box.copy(day = day, attempts = count + 1) else box
        return running.takeIf { save(reserved.replace(running)) }
    }

    suspend fun run(id: String) = withContext(Dispatchers.IO) {
        serial.withLock {
            val tracking = lock.withLock {
                restoreLocked()
                if (!recovered) return@withContext
                val box = load()
                val task = box.tasks.singleOrNull { it.id == id }
                if (task != null && task.checklistCheckAt > 0L && task.kind == TaskKind.CHECKLIST) {
                    checkRemaining(task, box)
                    return@withContext
                }
                task?.watch != null
            }
            if (tracking) {
                checks.run(id)
                return@withContext
            }
            val task = lock.withLock { reserve(id) } ?: return@withContext
            try {
                ensureActive()
                val result = if (approved(task)) executor.execute(task) else null
                ensureActive()
                if (result != null && result.lookupReason.isNotBlank() && task.lookup != null)
                    lookupOnce(task, result)
                else if (result != null && ResearchAudit.needsLookup(task, result))
                    lookupOnce(task, result.copy(lookupReason = label(R.string.nw_verify_sources)))
                else lock.withLock { finish(task, result) }
            } catch (cancel: CancellationException) {
                withContext(NonCancellable) { lock.withLock { finish(task, null) } }
                throw cancel
            } catch (_: Exception) {
                lock.withLock { finish(task, null) }
            }
        }
    }

    private suspend fun lookupOnce(task: AgentTaskState, result: StepResult) {
        val permit = requireNotNull(task.lookup)
        if (!task.permitsValid()) {
            lock.withLock { finish(task, null) }
            return
        }
        val reserved = lock.withLock {
            val box = load()
            if (task !in box.tasks || box.paused || !approved(task)) {
                finish(task, null)
                return
            }
            val next = task.transition(clock(), TaskPhase.RUNNING, TaskEvent.SEARCH_ALLOWED).copy(lookup = null, secondLookup = null,
                lookupRecord = permit, reason = result.lookupReason)
            if (!saveAfterReservation(task, box.replace(next))) return
            next
        }
        try {
            currentCoroutineContext().ensureActive()
            val results = listOfNotNull(permit, task.secondLookup).map { query ->
                currentCoroutineContext().ensureActive()
                lock.withLock {
                    val current = load()
                    if (reserved !in current.tasks || current.paused || !approved(reserved)) {
                        finish(reserved, null)
                        return
                    }
                }
                val rows = try { searchReserved(reserved, query) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
                query to rows
            }
            currentCoroutineContext().ensureActive()
            lock.withLock {
                val box = load()
                if (reserved !in box.tasks || box.paused || !approved(reserved)) {
                    finish(reserved, null)
                    return
                }
                val checked = reserved.mergeChecks(results)
                if (checked.evidence == reserved.evidence) {
                    val reason = if (checked.checks.any { it.failed }) R.string.research_retry else R.string.research_no_more
                    finish(reserved, StepResult(TaskPhase.WAITING, label(reason)), checked.checks)
                    return
                }
                val time = clock()
                val next = checked.transition(time, TaskPhase.QUEUED, TaskEvent.SEARCH_RESULTS).copy(
                    steps = task.steps + 1, due = nextStep(task, time))
                if (saveAfterReservation(reserved, box.replace(next))) schedule(next)
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) { lock.withLock { finish(reserved, null) } }
            throw e
        } catch (_: Exception) {
            lock.withLock { finish(reserved, StepResult(TaskPhase.WAITING, label(R.string.research_retry))) }
        }
    }

    private fun nextStep(task: AgentTaskState, time: Long) = if (task.repeatDays == 0)
        time + 15 * LetterPolicy.MINUTE else AgentTaskState.nextOccurrence(task.scheduled, time, task.repeatDays)

    private fun finish(task: AgentTaskState, result: StepResult?, checks: List<SourceCheck> = task.checks) {
        val box = load()
        if (task !in box.tasks || (box.paused && !task.alarmReminder)) return
        val time = clock()
        if (!approved(task)) {
            saveAfterReservation(task, box.replace(task.revoked()))
            return
        }
        val state = task.resultState(result)
        val text = result?.text.orEmpty()
        val next = when (state) {
            TaskPhase.DONE -> if (task.kind == TaskKind.CHECKLIST && DraftProtocol.pendingItems(task.goal).isEmpty())
                task.copy(repeatDays = 0).finish(time, text) else task.finish(time, text)
            TaskPhase.REVIEW -> task.transition(time, TaskPhase.REVIEW, TaskEvent.READY).copy(output = text)
            TaskPhase.WAITING -> if (result?.proposed != null)
                task.transition(time, TaskPhase.WAITING, TaskEvent.SEARCH_REQUESTED)
                    .copy(proposed = result.proposed, reason = text)
            else task.transition(time, TaskPhase.WAITING, TaskEvent.QUESTION).copy(output = text)
            TaskPhase.QUEUED -> task.transition(time, TaskPhase.QUEUED, TaskEvent.PROGRESS)
                .copy(output = text, steps = task.steps + 1, due = nextStep(task, time))
            else -> task.transition(time, TaskPhase.INTERRUPTED, TaskEvent.FAILED)
        }
        val report = state != TaskPhase.QUEUED
        val canSearch = !report && task.reservedSteps + 1 < task.maxSteps
        val progressResult = if (result != null && task.cloud && result.state == TaskPhase.WAITING)
            result.copy(text = sanitizeVisibleText(result.text.take(800))) else result
        val updated = box.replace(next.withProgress(task, progressResult).copy(
            lookup = task.lookup.takeIf { canSearch }, secondLookup = task.secondLookup.takeIf { canSearch },
            checks = checks, latestReportAt = if (report) time else 0L
        ))
        val final = if (report) {
            val message = if (state == TaskPhase.INTERRUPTED) label(R.string.task_interrupted)
                else if (state == TaskPhase.WAITING) text else next.output
            val preview = message.take(500).dropLastWhile(Char::isHighSurrogate)
            val refs = if (task.cloud && state == TaskPhase.REVIEW)
                Research.references(preview, task.evidence) else emptyList()
            updated.append(listOf(Letter(preview, time, taskId = task.id, citedSources = refs))).copy(unread = true)
        } else updated
        if (!saveAfterReservation(task, final)) return
        if (report && permissions().notify && LetterPolicy.daytime(time) == time)
            runCatching { delivery.notifyUser() }
        if (next.runnable) schedule(next)
    }
}
