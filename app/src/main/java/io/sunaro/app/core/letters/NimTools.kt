// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.IOException
import java.security.MessageDigest

internal enum class NimTool { EMAIL, SLACK, SMS, PHONE, CALENDAR, MEMORY, BROWSER }

@Serializable
internal data class PageMonitor(
    val url: String, val keyword: String, val baseline: String, val checked: Long,
    val blocks: List<String> = emptyList(),
    val change: String = "", val failed: Boolean = false, val generation: String = java.util.UUID.randomUUID().toString(),
    val hours: Int = 1, val expires: Long = Long.MAX_VALUE,
    val summary: MonitorSummary = MonitorSummary(),
    val attempted: Long = 0
) {
    companion object {
        const val LIMIT = 5
        const val HOUR = 60 * LetterPolicy.MINUTE
    }

    fun authorized(now: Long) = (summary.target == null || summary.target in 1..9_999_999_999L) &&
        hours in 1..168 && now < expires && keyword.length <= 80 &&
        ArticleAddress.parse(url)?.url?.toString() == url

    fun due(now: Long) = authorized(now) && LetterPolicy.daytime(now) == now &&
        maxOf(checked, attempted).let { last ->
            last == 0L || elapsed(last, now) >= hours.toLong() * HOUR
        }

    private fun elapsed(from: Long, to: Long): Long {
        if (to <= from) return 0L
        val diff = to - from
        return if (diff < 0) Long.MAX_VALUE else diff
    }


    fun acknowledged() = copy(change = "", summary = summary.copy(before = "", count = 0, waiting = 0))

    fun withCadence(cadence: MonitorCadence) = copy(summary = summary.copy(cadence = cadence, waiting = 0, since = 0))

    fun compare(page: ArticlePreview, now: Long): PageMonitor {
        require(page.address.url.toString() == url)
        // A clipped amount (e.g. ￥99 from ￥990) or an unfinished extraction cannot establish a change.
        if (page.incomplete || page.clipped && summary.target != null)
            return copy(failed = true, checked = now, attempted = 0)
        val text = page.text.lineSequence().filter { it.contains(keyword, true) }.joinToString("\n")
        val hash = MessageDigest.getInstance("SHA-256")
        fun fingerprint(value: String) = java.util.Base64.getEncoder().encodeToString(hash.digest(value.toByteArray()))
        val digest = fingerprint(text)
        val pieces = text.chunked(380)
        val hashes = pieces.map(::fingerprint)
        val index = hashes.indices.firstOrNull { hashes[it] != blocks.getOrNull(it) }
        val sample = if (index == null) pieces.lastOrNull() else pieces[index]
        val changed = digest != baseline && baseline.isNotEmpty()
        val result = summary.observe(text, changed, now)
        val show = if (summary.target == null) changed else result.lastPrice != null &&
            result.lastPrice <= summary.target && (summary.lastPrice == null || summary.lastPrice > summary.target)
        return copy(summary = result, attempted = 0, baseline = digest, blocks = hashes, checked = now, failed = false,
            change = if (!show) change else
                sample.orEmpty().dropWhile(Char::isLowSurrogate).dropLastWhile(Char::isHighSurrogate).ifBlank { "−" })
    }
}

/** Tool grants are independent of chat consent. Only the monitor may run without a foreground review. */
internal class NimTools(
    private val lock: Mutex, private val load: () -> Mailbox, private val save: (Mailbox) -> Boolean,
    private val delivery: MailDelivery, private val notify: () -> Boolean,
    private val clock: () -> Long
) {
    suspend fun grant(tool: NimTool, enable: Boolean, days: Int = 30) = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            if (enable && box.permits(tool, clock())) return@withLock true
            if (enable && (days !in 1..365 || box.paused)) return@withLock false
            val now = clock()
            save(box.copy(
                grants = if (enable) box.grants + tool.name else box.grants - tool.name,
                grantEnds = if (enable) box.grantEnds + (tool.name to now + days.toLong() * 24L * PageMonitor.HOUR)
                    else box.grantEnds - tool.name,
                sourceHints = if (tool == NimTool.MEMORY) emptyMap() else box.sourceHints,
                workflow = box.workflow.record(tool, if (enable) StepEvent.GRANTED else StepEvent.REVOKED, now)
            ))
        }
    }

    suspend fun preference(kind: ChoiceKind, action: DefaultAction, value: Int? = null,
        expected: ToolWorkflow): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            if (box.workflow != expected || box.paused) return@withLock false
            val next = expected.preference(kind, action, value) ?: return@withLock false
            if (next == expected) return@withLock true
            save(box.copy(workflow = next))
        }
    }

    suspend fun edit(expected: ToolWorkflow, index: Int, text: String, requires: Set<Int>) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val box = load()
                val next = expected.edit(index, text, requires) ?: return@withLock false
                !box.paused && box.workflow == expected && save(box.copy(workflow = next))
            }
        }

    suspend fun prioritize(expected: ToolWorkflow, index: Int) = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            val next = expected.move(index, 0) ?: return@withLock false
            !box.paused && box.workflow == expected && save(box.copy(workflow = next))
        }
    }

    suspend fun update(expected: ToolWorkflow, action: WorkflowAction? = null,
        additions: List<AppStep> = emptyList(),
        review: CalendarReview? = null,
        currentMail: (AppStep) -> Boolean = { false }): ToolWorkflow? = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            if (box.workflow != expected || box.paused && action !in listOf(WorkflowAction.CANCEL,
                    WorkflowAction.FORGET, WorkflowAction.UNAVAILABLE)) return@withLock null
            if ((action == WorkflowAction.VERIFY || action == WorkflowAction.NOT_DONE) &&
                expected.steps.firstOrNull()?.start != null && review?.permits(expected, action) != true)
                return@withLock null
            val inputs = when (action) {
                null -> additions
                WorkflowAction.RESERVE, WorkflowAction.VERIFY -> expected.steps.take(1)
                else -> emptyList()
            }
            // Older timed drafts have no verifiable source. Keep them readable and cancellable.
            if (action == WorkflowAction.RESERVE && inputs.any { it.start != null && it.mailVersion == null })
                return@withLock null
            if (inputs.any { it.mailVersion != null && !currentMail(it) }) return@withLock null
            val next = if (action == null) expected.enqueue(additions) else expected.transition(action, clock())
            next?.takeIf { save(box.copy(workflow = it)) }
        }
    }

    suspend fun monitor(expected: PageMonitor?, next: PageMonitor?) = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            val items = box.monitors.toMutableList()
            when {
                expected == null -> {
                    if (next == null || box.paused || !next.authorized(clock()) || items.size >= PageMonitor.LIMIT ||
                        items.any { it.url == next.url || it.generation == next.generation }) return@withLock false
                    items.add(next)
                }
                next == null -> {
                    // A refresh must never prevent revoking this grant.
                    if (!items.removeAll { it.generation == expected.generation }) return@withLock false
                }
                else -> {
                    val index = items.indexOf(expected)
                    if (index < 0 || next != expected.acknowledged() &&
                        next != expected.withCadence(next.summary.cadence)) return@withLock false
                    items[index] = next
                }
            }
            val state = if (next != null && (expected == null || next.summary.cadence != expected.summary.cadence))
                box.workflow.preference(ChoiceKind.ALERT, DefaultAction.OBSERVE, next.summary.cadence.ordinal)
                else null
            save(box.withMonitors(items).copy(workflow = state ?: box.workflow))
        }
    }

    private val checking = Mutex()

    suspend fun check(read: suspend (ArticleAddress) -> ArticlePreview = PublicArticle::read) = checking.withLock {
        val snapshot = lock.withLock { load().monitors.take(PageMonitor.LIMIT) }
        var notified = false
        for (prior in snapshot) {
            currentCoroutineContext().ensureActive()
            // Persist the interval before network access. Process death must not trigger an early repeat.
            val reserved = lock.withLock {
                val box = load()
                val now = clock()
                if (box.paused || prior !in box.monitors || !prior.due(now)) return@withLock null
                val marked = prior.copy(attempted = now)
                marked.takeIf { save(box.withMonitors(box.monitors.map { if (it == prior) marked else it })) }
            } ?: continue
            currentCoroutineContext().ensureActive()
            if (!lock.withLock {
                    val box = load()
                    val now = clock()
                    !box.paused && reserved in box.monitors && reserved.authorized(now) && LetterPolicy.daytime(now) == now
                }) continue
            val address = ArticleAddress.parse(prior.url) ?: continue
            val next = try {
                val page = read(address)
                if (page.address.url != address.url) throw ArticleReadFailure(ArticleFailure.ADDRESS)
                prior.compare(page, clock())
            } catch (_: IOException) {
                prior.copy(failed = true, checked = clock(), attempted = 0)
            }
            currentCoroutineContext().ensureActive()
            lock.withLock commit@{
                val box = load()
                if (box.paused || reserved !in box.monitors || !reserved.authorized(clock())) return@commit
                val changed = !next.failed && next.summary.reported != prior.summary.reported
                val updated = box.withMonitors(box.monitors.map { if (it == reserved) next else it })
                if (save(updated.copy(unread = box.unread || changed)) && changed && !notified && notify()) {
                    val now = clock()
                    if (next.authorized(now) && LetterPolicy.daytime(now) == now) {
                        notified = runCatching { delivery.notifyUser() }.isSuccess
                    }
                }
            }
        }
        lock.withLock {
            if (!load().monitoring(clock())) delivery.monitor(false)
        }
    }

    suspend fun saveRoutine(routine: NimRoutine): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            val normalized = routine.normalized()
            if (box.paused || !normalized.valid() || box.routines.size >= NimRoutines.LIMIT) return@withLock false
            if (box.routines.any { it.title.equals(normalized.title, ignoreCase = true) }) return@withLock false
            save(box.copy(routines = listOf(normalized) + box.routines))
        }
    }

    suspend fun setRoutinePaused(id: String, paused: Boolean): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            if (!paused && box.paused) return@withLock false
            val target = box.routines.firstOrNull { it.id == id } ?: return@withLock false
            if (target.paused == paused) return@withLock true
            val updated = box.routines.map { if (it.id == id) it.copy(paused = paused) else it }
            save(box.copy(routines = updated))
        }
    }

    suspend fun recordRoutineRun(id: String, record: RoutineRunRecord): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            if (box.routines.none { it.id == id }) return@withLock false
            val updated = box.routines.map { r ->
                if (r.id == id) {
                    r.copy(
                        lastRunAt = record.at,
                        history = (listOf(record) + r.history).take(NimRoutines.HISTORY_LIMIT)
                    )
                } else r
            }
            save(box.copy(routines = updated))
        }
    }

    suspend fun removeRoutine(id: String): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            val next = box.routines.filterNot { it.id == id }
            if (next.size == box.routines.size) return@withLock false
            save(box.copy(routines = next))
        }
    }
}
