// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.notebook.NoteRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.IOException
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date
import java.util.UUID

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
        val keywords = MonitorDelta.parseKeywords(keyword)
        val text = page.text.lineSequence().filter { line ->
            keywords.isEmpty() || keywords.any { kw -> line.contains(kw, true) }
        }.joinToString("\n")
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

/** Non-persisted handle for one final confirmation. Only the independent authority issues real epochs. */
internal data class RoutineConfirmation(val firstConfirmedAt: Long, val grantEpoch: Long, val expiresAt: Long)

/** Tool grants and routine trust are independent of chat consent. */
internal class NimTools(
    private val lock: Mutex, private val load: () -> Mailbox, private val save: (Mailbox) -> Boolean,
    private val delivery: MailDelivery, private val notify: () -> Boolean,
    private val clock: () -> Long,
    private val access: () -> LetterAccess = { LetterAccess(initiativeLevel = 1) },
    private val authority: RoutineAuthority? = null,
    private val scheduler: RoutineScheduler? = null,
    private val notes: NoteRepository? = null,
    private val briefings: LocalBriefings? = null,
    private val worldNodes: () -> List<io.sunaro.app.core.world.PhysicalNode> = { emptyList() }
) {
    /** Reads the live routine tier; fails closed to Tier 0 if reading settings throws. */
    fun currentRoutineTier(): Int = runCatching { effectiveRoutineTier(access()) }.getOrDefault(0)

    /** Returns true when cloud model destination or cloudSince authorization has been revoked. */
    fun isCloudRevoked(): Boolean = runCatching {
        val current = access()
        !current.connected()
    }.getOrDefault(true)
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
                    if (box.paused) return@withLock false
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

    private data class PendingTrust(
        val handle: RoutineConfirmation,
        val routine: NimRoutine,
        val selected: Set<RoutineStepKind>,
        val access: LetterAccess,
        val generation: Long,
        val reviewCount: Int
    )

    // Accessed only under the mailbox mutex, also cleared by LetterBox on pause and clear.
    private var pendingTrust: PendingTrust? = null
    fun clearRoutineConfirmations() { pendingTrust = null }

    private fun liveAccess(): LetterAccess? = runCatching { access() }.getOrNull()
    private fun LetterAccess.connected() = routineWriteAccess(clock())
    private fun Mailbox.routine(id: String): NimRoutine? = routines.singleOrNull { it.id == id }
        ?.takeIf { NimRoutines.validId(it.id) && it.valid() }?.normalized()

    private fun Mailbox.replace(routine: NimRoutine): Boolean =
        save(copy(routines = routines.map { if (it.id == routine.id) routine else it }))

    /** Mailbox, authority (also held by settings writes), then notebook. No suspensions inside. */
    private suspend fun <T> guarded(action: (Mailbox, RoutineAuthority) -> T): T? = withContext(Dispatchers.IO) {
        val gate = authority ?: return@withContext null
        lock.withLock {
            val box = load()
            gate.locked { action(box, gate) }
        }
    }

    fun isRoutineTrustCurrent(routine: NimRoutine): Boolean =
        routine.trustGrant != null && authority?.isCurrent(routine, clock()) == true

    suspend fun saveRoutine(routine: NimRoutine): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            if (box.paused || box.routines.size >= NimRoutines.LIMIT) return@withLock false
            val clean = routine.copy(
                id = UUID.randomUUID().toString(), trustGrant = null, history = emptyList(), lastRunAt = 0L
            ).normalized()
            if (!clean.valid() || box.routines.any { it.id == clean.id || it.title.equals(clean.title, true) }) {
                return@withLock false
            }
            save(box.copy(routines = listOf(clean) + box.routines))
        }
    }

    /**
     * Edits an existing routine's title, schedule, custom trigger time (08:00–21:59), and steps.
     * Any edit unconditionally revokes any existing 7-day trust grant in [RoutineAuthority].
     */
    suspend fun updateRoutine(
        routineId: String,
        title: String,
        schedule: RoutineSchedule,
        steps: List<RoutineStep>,
        customMinute: Int? = null
    ): Boolean = guarded { box, gate ->
        if (box.paused) return@guarded false
        val target = box.routine(routineId) ?: return@guarded false
        val updated = target.copy(
            title = title.trim(),
            schedule = schedule,
            steps = steps,
            customMinute = if (schedule == RoutineSchedule.MANUAL_ONLY) null else customMinute,
            trustGrant = null
        ).normalized()
        if (!updated.valid()) return@guarded false
        if (box.routines.any { it.id != routineId && it.title.equals(updated.title, true) }) {
            return@guarded false
        }
        clearRoutineConfirmations()
        if (!gate.invalidate(routineId)) return@guarded false
        box.replace(updated)
    } == true

    /** Capture the exact plan at the first affirmative click. Never called by the command parser. */
    suspend fun beginRoutineTrust(
        routineId: String,
        selectedStepKinds: Set<RoutineStepKind>,
        disclaimerAccepted: Boolean
    ): RoutineConfirmation? = guarded { box, gate ->
        clearRoutineConfirmations()
        val target = box.routine(routineId) ?: return@guarded null
        val current = liveAccess() ?: return@guarded null
        val now = clock()
        val selected = selectedStepKinds.toSet()
        if (!disclaimerAccepted || box.paused || target.paused || !current.connected() ||
            effectiveRoutineTier(current) != 2 || now !in 1L..(Long.MAX_VALUE - RoutineTrustGrant.MAX_TTL_MS) ||
            selected.isEmpty() || selected.any { !it.canTrust || target.steps.none { step -> step.kind == it } }
        ) return@guarded null
        val old = target.trustGrant
        val keepExpiry = old != null && old.trustedStepKinds.containsAll(selected) &&
            target.trustStatus(now, 2, false) == RoutineTrustStatus.ACTIVE && gate.isCurrent(target, now)
        val nextReview = if (keepExpiry) old!!.reviewCount else RoutineTrustGrant.safeNextReviewCount(old?.reviewCount ?: 0)
        val handle = RoutineConfirmation(
            now, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE,
            if (keepExpiry) old!!.expiresAt else now + RoutineTrustGrant.DEFAULT_TTL_MS
        )
        pendingTrust = PendingTrust(handle, target, selected, current, gate.generation, nextReview)
        handle
    }

    suspend fun grantRoutineTrust(
        routineId: String,
        selectedStepKinds: Set<RoutineStepKind>,
        firstConfirmedAt: Long,
        disclaimerAccepted: Boolean,
        grantEpoch: Long = 0L
    ): Boolean = guarded { box, gate ->
        val pending = pendingTrust ?: return@guarded false
        clearRoutineConfirmations()
        val target = box.routine(routineId) ?: return@guarded false
        if (box.paused || target.paused || !disclaimerAccepted || target != pending.routine ||
            selectedStepKinds != pending.selected || firstConfirmedAt != pending.handle.firstConfirmedAt ||
            grantEpoch != pending.handle.grantEpoch || gate.generation != pending.generation ||
            liveAccess() != pending.access
        ) return@guarded false
        val grant = NimRoutines.createTrustGrant(
            target, pending.selected, clock(), firstConfirmedAt, disclaimerAccepted,
            grantEpoch, pending.reviewCount, expiresAtOverride = pending.handle.expiresAt
        ) ?: return@guarded false
        val issued = gate.issue(target, grant, pending.generation) ?: return@guarded false
        val saved = box.replace(target.copy(trustGrant = issued))
        if (!saved) gate.invalidate(routineId)
        saved
    } == true

    /** Revocation remains available even when paused or offline. Invalidate before saving the badge. */
    suspend fun revokeRoutineTrust(routineId: String): Boolean = guarded { box, gate ->
        clearRoutineConfirmations()
        val target = box.routine(routineId) ?: return@guarded false
        val grant = target.trustGrant ?: return@guarded false
        if (!gate.invalidate(routineId)) return@guarded false
        grant.revokedAt != null || box.replace(target.copy(trustGrant = grant.copy(revokedAt = maxOf(clock(), 1L))))
    } == true

    @Suppress("UNUSED_PARAMETER")
    suspend fun revokeAllRoutineTrusts(reason: String = ""): Int = guarded { box, gate ->
        clearRoutineConfirmations()
        if (!gate.invalidateAll()) return@guarded 0
        val revokedAt = maxOf(clock(), 1L)
        var count = 0
        val updated = box.routines.map { routine ->
            val grant = routine.trustGrant
            if (grant != null && grant.revokedAt == null) {
                count++
                routine.copy(trustGrant = grant.copy(revokedAt = revokedAt))
            } else routine
        }
        if (count > 0 && save(box.copy(routines = updated))) count else 0
    } ?: 0

    suspend fun enforceTrustPolicy(): Int {
        val current = liveAccess()
        return if (current == null || !current.connected() || effectiveRoutineTier(current) != 2) {
            revokeAllRoutineTrusts()
        } else 0
    }

    private fun permitted(
        routine: NimRoutine, step: RoutineStep, expected: LetterAccess, background: Boolean, gate: RoutineAuthority
    ): Boolean {
        val current = liveAccess() ?: return false
        val box = load()
        val now = clock()
        if (current != expected || box.routine(routine.id) != routine || !step.kind.isBackgroundSafe ||
            background && (routine.schedule == RoutineSchedule.MANUAL_ONLY || LetterPolicy.daytime(now) != now)
        ) return false
        return routine.effectiveAutoRunFor(step, now, effectiveRoutineTier(current), box.paused, !current.connected()) &&
            (step.effectiveAutoRun || gate.isCurrent(routine, now))
    }

    suspend fun canAutoExecuteStepInBackground(routineId: String, stepKind: RoutineStepKind): Boolean =
        guarded { box, gate ->
            val target = box.routine(routineId) ?: return@guarded false
            val step = target.steps.singleOrNull { it.kind == stepKind } ?: return@guarded false
            permitted(target, step, liveAccess() ?: return@guarded false, true, gate)
        } == true

    /** Claim once. Release the mailbox and authority locks during I/O, then check the exact plan
     * again. Only counts may enter a receipt or note, never an event or a mail excerpt. */
    suspend fun executeRoutine(routineId: String, workId: UUID? = null): Boolean {
        val caller = currentCoroutineContext()
        val snapshot = guarded { box, _ ->
            val access = liveAccess() ?: return@guarded null
            if (workId != null && scheduler?.claim(box, access, routineId, workId) != true) return@guarded null
            val rule = box.routine(routineId) ?: return@guarded null
            if (!rule.valid() || rule.paused || box.paused || effectiveRoutineTier(access) == 0) return@guarded null
            Triple(rule, box.pauseRevision, access)
        } ?: return false
        val complete = if (snapshot.first.autoSteps.any { step -> BriefKind.entries.any { it.step == step.kind } })
            briefings?.scan(snapshot.first, background = workId != null).orEmpty() else emptySet()
        return guarded { box, gate ->
            val current = liveAccess() ?: return@guarded false
            val routine = box.routine(routineId) ?: return@guarded false
            if (box.pauseRevision != snapshot.second || routine != snapshot.first || current != snapshot.third) return@guarded false
            val counts = briefings?.counts(routine, complete).orEmpty()
            val now = clock()
            if (now <= 0L || routine.lastRunAt > now) return@guarded false
            val latest = maxOf(routine.lastRunAt, routine.history.maxOfOrNull { it.at } ?: 0L)
            if (latest > now || latest == Long.MAX_VALUE) return@guarded false
            val at = maxOf(now, latest + 1L)
            val lines = mutableListOf<String>()
            var receipt: RoutineActionReceipt? = null
            for (step in routine.steps) {
                fun allowed() = caller.isActive && permitted(routine, step, current, workId != null, gate)
                if (!allowed()) continue
                when (step.kind) {
                    RoutineStepKind.READ_PENDING_TASKS -> lines += "未完成待办与提醒 ${NimAgenda.pending(box.tasks).size} 项"
                    RoutineStepKind.READ_MONITORS -> {
                        val monitored = box.monitors.filter { it.authorized(clock()) }
                        lines += "跟踪页面 ${monitored.size} 项，有变化 ${monitored.count { it.change.isNotEmpty() }} 项"
                    }
                    RoutineStepKind.CREATE_NOTE_DRAFT -> {
                        val repo = notes ?: return@guarded false
                        if (at >= (routine.trustGrant?.expiresAt ?: 0L)) return@guarded false
                        val body = buildString {
                            appendLine(DateFormat.getDateTimeInstance().format(Date(at)))
                            lines.forEach { appendLine("- $it") }
                            append("\n- [ ] 补充内容")
                        }
                        val doc = repo.importRoutineDraft("例行任务草稿", body, ::allowed) ?: return@guarded false
                        val created = RoutineActionReceipt.safeCreate(
                            step.kind, true, "已创建本地笔记草稿", RoutineRollbackKind.LOCAL_NOTE_DELETE,
                            targetId = doc.id, expectedContentHash = repo.contentHash(doc.title, doc.content),
                            runId = UUID.randomUUID().toString(), expectedUpdatedAt = doc.updatedAt
                        )
                        if (!gate.register(routine, at, created)) {
                            repo.deleteIfUnmodified(doc.id, created.expectedContentHash, doc.updatedAt)
                            return@guarded false
                        }
                        receipt = created
                    }
                    RoutineStepKind.READ_CALENDAR -> counts[step.kind]?.let { lines += "已核对日历事项 $it 项" }
                    RoutineStepKind.READ_MAIL_SUMMARY -> counts[step.kind]?.let { lines += "来信待确认 $it 项" }
                    RoutineStepKind.READ_SMART_HOME -> {
                        val nodes = worldNodes()
                        val online = nodes.count {
                            it.state["state"]?.lowercase() !in setOf("offline", "unavailable", "unknown")
                        }
                        lines += "智能家居设备 ${nodes.size} 台（在线 $online 台）"
                    }
                    RoutineStepKind.OPEN_CALENDAR_DRAFT, RoutineStepKind.SEND_MAIL_DRAFT,
                    RoutineStepKind.CONTROL_HOME_DEVICE -> Unit
                }
            }
            val created = receipt
            if (created == null && lines.isEmpty()) return@guarded false
            val writes = if (created == null) 0 else 1
            val skipped = routine.steps.size - lines.size - writes
            val record = RoutineRunRecord(
                at, RoutineRunMode.EXECUTE,
                (lines + "已创建草稿 $writes 份 · 未执行 $skipped 步").joinToString(" · "),
                lines.size, skipped, tierAtRun = effectiveRoutineTier(current), trustedAutoSteps = writes,
                receipts = listOfNotNull(created)
            )
            val saved = box.replace(routine.copy(lastRunAt = at, history = routine.withRecord(record)))
            if (!saved && created != null) {
                gate.consume(routineId, at, created)
                notes?.deleteIfUnmodified(created.targetId, created.expectedContentHash, created.expectedUpdatedAt)
            }
            saved
        } == true
    }

    suspend fun setRoutinePaused(id: String, paused: Boolean): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            if (box.paused) return@withLock false
            val target = box.routine(id) ?: return@withLock false
            clearRoutineConfirmations()
            target.paused == paused || box.replace(target.copy(paused = paused))
        }
    }

    private fun NimRoutine.withRecord(record: RoutineRunRecord) =
        (listOf(record) + history).take(NimRoutines.HISTORY_LIMIT)

    /** Public logging is limited to previews. Only executeRoutine may create an undoable receipt. */
    suspend fun recordRoutineRun(id: String, record: RoutineRunRecord, revision: Long? = null): Boolean =
        withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            if (box.paused || (revision != null && box.pauseRevision != revision)) return@withLock false
            val routine = box.routine(id) ?: return@withLock false
            if (record.mode != RoutineRunMode.DRY_RUN || record.receipts.isNotEmpty() ||
                record.at <= 0L || routine.history.any { it.at == record.at }
            ) return@withLock false
            val clean = record.copy(summary = RoutineActionReceipt.sanitizeReceiptSummary(record.summary).ifEmpty { "试跑" })
            box.replace(routine.copy(history = routine.withRecord(clean)))
        }
    }

    suspend fun readRoutineSnapshot(routineId: String): Pair<Boolean, NimRoutine?> = withContext(Dispatchers.IO) {
        lock.withLock { load().let { it.paused to it.routine(routineId) } }
    }

    private fun NimRoutine.receipt(runAt: Long, receiptId: String): RoutineActionReceipt? {
        if (runAt <= 0L || !NimRoutines.validId(receiptId)) return null
        val run = history.singleOrNull { it.at == runAt } ?: return null
        if (run.mode != RoutineRunMode.EXECUTE || run.trustedAutoSteps != 1) return null
        val item = run.receipts.singleOrNull { it.id == receiptId } ?: return null
        return item.takeIf {
            it.autoExecuted && it.stepKind == RoutineStepKind.CREATE_NOTE_DRAFT &&
                it.rollbackKind == RoutineRollbackKind.LOCAL_NOTE_DELETE && it.expectedUpdatedAt > 0L &&
                NimRoutines.validId(it.runId) && NimRoutines.validId(it.targetId) &&
                it.expectedContentHash.length == 64 && it.undoneAt == null &&
                history.sumOf { record -> record.receipts.count { other -> other.id == it.id || other.runId == it.runId } } == 1
        }
    }

    private fun Mailbox.replaceReceipt(routine: NimRoutine, at: Long, receipt: RoutineActionReceipt) =
        replace(routine.copy(history = routine.history.map { record ->
            if (record.at != at) record else record.copy(receipts = record.receipts.map {
                if (it.id == receipt.id) receipt else it
            })
        }))

    private fun claimUndo(
        box: Mailbox, gate: RoutineAuthority, routineId: String, runAt: Long, receiptId: String
    ): RoutineActionReceipt? {
        if (box.paused) return null
        val routine = box.routine(routineId) ?: return null
        val item = routine.receipt(runAt, receiptId) ?: return null
        if (item.rollbackState != RoutineRollbackState.PENDING || !gate.consume(routineId, runAt, item)) return null
        val claimed = item.copy(rollbackState = RoutineRollbackState.UNDOING)
        return claimed.takeIf { box.replaceReceipt(routine, runAt, claimed) }
    }

    suspend fun beginReceiptUndo(routineId: String, runAt: Long, receiptId: String): RoutineActionReceipt? =
        guarded { box, gate -> claimUndo(box, gate, routineId, runAt, receiptId) }

    private fun finishUndo(
        routineId: String, runAt: Long, receiptId: String, state: RoutineRollbackState, undoneAt: Long? = null
    ): Boolean {
        if (state != RoutineRollbackState.UNDONE && state != RoutineRollbackState.FAILED &&
            state != RoutineRollbackState.SKIPPED_MODIFIED
        ) return false
        val box = load()
        val routine = box.routine(routineId) ?: return false
        val item = routine.receipt(runAt, receiptId) ?: return false
        if (item.rollbackState != RoutineRollbackState.UNDOING) return false
        val timestamp = if (state == RoutineRollbackState.UNDONE) undoneAt ?: maxOf(clock(), 1L) else null
        return box.replaceReceipt(routine, runAt, item.copy(rollbackState = state, undoneAt = timestamp))
    }

    suspend fun markReceiptUndoResult(
        routineId: String, runAt: Long, receiptId: String, state: RoutineRollbackState, undoneAt: Long? = null
    ): Boolean = guarded { _, _ -> finishUndo(routineId, runAt, receiptId, state, undoneAt) } == true

    /** Consume the sealed single-use right, persist UNDOING, then delete only the claimed revision. */
    suspend fun undoRoutineReceipt(routineId: String, runAt: Long, receiptId: String): Boolean =
        guarded { box, gate ->
            val repo = notes ?: return@guarded false
            val item = claimUndo(box, gate, routineId, runAt, receiptId) ?: return@guarded false
            val result = try {
                if (repo.deleteIfUnmodified(item.targetId, item.expectedContentHash, item.expectedUpdatedAt)) {
                    RoutineRollbackState.UNDONE
                } else RoutineRollbackState.SKIPPED_MODIFIED
            } catch (_: Exception) {
                RoutineRollbackState.FAILED
            }
            finishUndo(routineId, runAt, receiptId, result) && result == RoutineRollbackState.UNDONE
        } == true

    suspend fun removeRoutine(id: String): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val box = load()
            if (box.paused || box.routines.singleOrNull { it.id == id } == null) return@withLock false
            clearRoutineConfirmations()
            if (authority?.remove(id) == false) return@withLock false
            save(box.copy(routines = box.routines.filterNot { it.id == id }))
        }
    }
}
