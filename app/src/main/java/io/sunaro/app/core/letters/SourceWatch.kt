// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.R
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId

@Serializable
internal data class SourceWatch(
    val citation: Int,
    val days: Int,
    val remaining: Int,
    val due: Long,
    val expires: Long,
    val checking: Boolean = false,
    val changed: Evidence? = null,
    val seen: Boolean = false,
    val lastChecked: Long = 0,
    // One read update per public source. The pending update stays separate until reviewed.
    val previous: Map<Int, Evidence> = emptyMap()
) {
    val waiting get() = !checking && changed == null && remaining in 1..3 && due > 0
    val active get() = waiting || checking
    val needsReview get() = changed != null && !seen

    fun readUpdates(sources: Map<Int, RevisionSource>): Map<Int, Evidence> {
        val saved = if (seen && changed != null) previous + (citation to changed) else previous
        return saved.filter { (ref, item) -> sources[ref]?.accepts(item) == true }
    }

    fun baseline(source: RevisionSource): RevisionSource {
        val saved = if (seen && changed != null) previous.values + changed else previous.values
        return saved.mapNotNull(RevisionSource::from)
            .filter { source.sameSource(it) && it.version > source.version }.maxByOrNull { it.version } ?: source
    }

    companion object {
        fun next(now: Long, days: Int): Long {
            return try {
                val at = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).plusDays(days.toLong())
                LetterPolicy.daytime(at.toInstant().toEpochMilli())
            } catch (_: ArithmeticException) {
                Long.MAX_VALUE
            } catch (_: DateTimeException) {
                Long.MAX_VALUE
            }
        }
    }
}

internal fun AgentTaskState.stopWatch(time: Long, event: TaskEvent): AgentTaskState {
    val current = watch?.takeIf { it.active } ?: return this
    val retained = current.takeIf { it.previous.isNotEmpty() }
        ?.copy(checking = false, remaining = 0, due = 0, lastChecked = 0)
    return transition(time, phase, event).copy(watch = retained)
}

internal val AgentTaskState.scheduledWork: Long
    get() = when {
        offline || handled -> 0L
        runnable -> due
        phase == TaskPhase.DONE && kind == TaskKind.CHECKLIST && checklistCheckAt > 0 -> checklistCheckAt
        phase == TaskPhase.DONE && watch?.waiting == true -> watch.due
        else -> 0L
    }

/** A limited public version check never calls a model or changes the original report. */
internal class SourceChecks(
    private val lock: Mutex,
    private val load: () -> Mailbox,
    private val save: (Mailbox) -> Boolean,
    private val saveAfterReservation: (AgentTaskState, Mailbox) -> Boolean,
    private val delivery: MailDelivery,
    private val clock: () -> Long,
    private val approved: (AgentTaskState) -> Boolean,
    private val notify: () -> Boolean,
    private val label: (Int) -> String,
    private val reader: suspend (RevisionSource, suspend () -> Boolean) -> Evidence?
) {
    private fun Mailbox.with(task: AgentTaskState) =
        copy(tasks = tasks.map { if (it.id == task.id) task else it })

    suspend fun start(task: AgentTaskState, citation: Int, days: Int, times: Int) = lock.withLock {
        val box = load()
        val sources = task.watchableSources()
        if (box.paused || task !in box.tasks || !approved(task) || task.watch?.active == true ||
            task.watch?.needsReview == true || days !in setOf(1, 7) || times !in 1..3 ||
            citation !in sources) return@withLock false
        val now = clock()
        val due = SourceWatch.next(now, days)
        val watch = SourceWatch(citation, days, times, due, SourceWatch.next(due, days * (times - 1) + 1),
            previous = task.watch?.readUpdates(sources).orEmpty())
        val next = task.transition(now, task.phase, TaskEvent.WATCH_STARTED).copy(watch = watch, reviewed = true)
        if (!save(box.with(next))) return@withLock false
        delivery.task(task.id, due, true)
        true
    }

    suspend fun stop(task: AgentTaskState) = lock.withLock {
        val box = load()
        if (task !in box.tasks || task.watch?.active != true ||
            !save(box.with(task.stopWatch(clock(), TaskEvent.WATCH_STOPPED)))) return@withLock false
        delivery.task(task.id, 0, true)
        true
    }

    suspend fun markSeen(task: AgentTaskState) = lock.withLock {
        val box = load()
        val watch = task.watch ?: return@withLock false
        if (task !in box.tasks || !watch.needsReview) return@withLock false
        val source = task.watchableSources()[watch.citation] ?: return@withLock false
        val reviewed = watch.copy(seen = true, previous = watch.previous.filterValues {
            RevisionSource.from(it)?.let(source::sameSource) != true
        })
        save(box.with(task.transition(clock(), task.phase, TaskEvent.WATCH_SEEN).copy(watch = reviewed)))
    }

    private fun reserve(id: String): AgentTaskState? {
        val box = load()
        if (box.paused) return null
        val task = box.tasks.singleOrNull { it.id == id } ?: return null
        val watch = task.watch?.takeIf { it.waiting } ?: return null
        val now = clock()
        val event = when {
            !approved(task) -> TaskEvent.WATCH_STOPPED
            now >= watch.expires -> TaskEvent.WATCH_EXPIRED
            watch.days !in setOf(1, 7) || watch.citation !in task.watchableSources() -> TaskEvent.WATCH_FAILED
            else -> null
        }
        if (event != null) {
            save(box.with(task.stopWatch(now, event)))
            return null
        }
        val due = maxOf(watch.due, LetterPolicy.daytime(now))
        if (due > now) {
            if (due == watch.due || save(box.with(task.copy(watch = watch.copy(due = due)))))
                delivery.task(id, due, true)
            return null
        }
        val next = task.transition(now, task.phase, TaskEvent.WATCH_CHECKING).copy(
            watch = watch.copy(checking = true, remaining = watch.remaining - 1, due = 0))
        return next.takeIf { save(box.with(it)) }
    }

    suspend fun run(id: String) {
        val task = lock.withLock { reserve(id) } ?: return
        val watch = requireNotNull(task.watch)
        val current = task.watchableSources()[watch.citation]
        if (current == null) {
            withContext(NonCancellable) {
                lock.withLock {
                    val box = load()
                    if (task in box.tasks && !box.paused) {
                        saveAfterReservation(task, box.with(task.stopWatch(clock(), TaskEvent.WATCH_FAILED)))
                    }
                }
            }
            return
        }
        val source = watch.baseline(current)
        var result: Evidence? = null
        try {
            currentCoroutineContext().ensureActive()
            val latest = reader(source) {
                lock.withLock {
                    val box = load()
                    val time = clock()
                    !box.paused && task in box.tasks && approved(task) &&
                        time < watch.expires && LetterPolicy.daytime(time) == time
                }
            }
            currentCoroutineContext().ensureActive()
            result = latest?.takeIf(source::accepts)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // A failed or ambiguous check consumes the grant. Do not replay it.
        } finally {
            withContext(NonCancellable) {
                lock.withLock { finish(task, source, result) }
            }
        }
    }

    private fun finish(task: AgentTaskState, source: RevisionSource, result: Evidence?) {
        val box = load()
        if (task !in box.tasks || box.paused) return
        val watch = requireNotNull(task.watch)
        val now = clock()
        val event = when {
            !approved(task) -> TaskEvent.WATCH_STOPPED
            now >= watch.expires -> TaskEvent.WATCH_EXPIRED
            result == null -> TaskEvent.WATCH_FAILED
            RevisionSource.from(result)?.version == source.version -> TaskEvent.WATCH_SAME
            else -> TaskEvent.WATCH_CHANGED
        }
        if (event != TaskEvent.WATCH_CHANGED && event != TaskEvent.WATCH_SAME) {
            saveAfterReservation(task, box.with(task.stopWatch(now, event)))
            return
        }
        val changed = event == TaskEvent.WATCH_CHANGED
        val nextDue = if (event == TaskEvent.WATCH_SAME && watch.remaining > 0)
            SourceWatch.next(now, watch.days).takeIf { it < watch.expires } ?: 0 else 0L
        val next = task.transition(now, task.phase, event).copy(
            watch = watch.copy(
                checking = false, changed = result.takeIf { changed }, lastChecked = now,
                due = nextDue, remaining = if (nextDue > 0) watch.remaining else 0
            ))
        val updated = box.with(next)
        val saved = if (changed) updated.append(listOf(Letter(
            label(R.string.watch_letter), now, taskId = task.id))).copy(unread = true) else updated
        if (!saveAfterReservation(task, saved)) return
        if (nextDue > 0) delivery.task(task.id, nextDue, true)
        if (changed && notify() && LetterPolicy.daytime(now) == now) runCatching { delivery.notifyUser() }
    }
}
