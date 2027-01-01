// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.R
import io.sunaro.app.uiString
import io.sunaro.app.core.mail.AccountHeader
import io.sunaro.app.core.mail.MailBody
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.Base64

internal const val BRIEF_DAY = 86_400_000L
internal const val BRIEF_LIFETIME = 7 * BRIEF_DAY

internal fun briefingDigest(vararg fields: Any?): String {
    val input = fields.joinToString("") { field -> field.toString().let { "${it.length}:$it" } }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(input.toByteArray()))
}

@Serializable
internal enum class BriefKind(val step: RoutineStepKind, private val labelRes: Int) {
    MAIL(RoutineStepKind.READ_MAIL_SUMMARY, R.string.ui_scope_mail), CALENDAR(RoutineStepKind.READ_CALENDAR, R.string.ui_scope_calendar);

    val label get() = uiString(labelRes)
}

@Serializable
internal data class BriefSource(val kind: BriefKind, val id: String, val version: String) {
    val key get() = briefingDigest(kind, id, version)
}

/** Display names and account addresses belong to the live picker, never to a work request. */
internal data class BriefChoice(val source: BriefSource, val label: String)
internal data class BriefDirectory(val choices: List<BriefChoice>, val unavailable: Set<BriefKind> = emptySet())

@Serializable
internal data class BriefGrant(val source: BriefSource, val reviewed: Long)

@Serializable
internal data class BriefProgress(
    val success: Long = 0L, val validity: Long = 0L, val through: Long = 0L,
    val incomplete: Boolean = false, val skipped: Int = 0
)

@Serializable
internal enum class BriefAction { TODO, MOVE, CANCEL, EVENT }

/** The label is a single extracted action or meeting name. No raw mail, description or address. */
@Serializable
internal data class MorningItem(
    val source: String, val ref: Long, val stamp: String, val kind: BriefAction, val label: String,
    val at: Long, val old: Long? = null, val start: Long? = null, val end: Long? = null,
    val done: Boolean = false, val busy: Boolean = false, val occurrence: Long = 0L,
    val received: Long = 0L,
    // Date-only changes never acquire an invented appointment time or a calendar write handle.
    val oldDay: Long? = null, val newDay: Long? = null
) {
    val key get() = briefingDigest(source, ref, occurrence, stamp, kind, label)
    val important get() = kind == BriefAction.MOVE || kind == BriefAction.CANCEL
    fun live(now: Long) = at in (now - BRIEF_LIFETIME + 1)..now
}

@Serializable
internal data class BriefState(
    val grants: Map<String, BriefGrant> = emptyMap(),
    // Absent = follow. An explicitly empty set must never expand to newly granted sources.
    val scopes: Map<String, Set<String>> = emptyMap(),
    val minute: Int? = null,
    val progress: Map<String, BriefProgress> = emptyMap(),
    val items: List<MorningItem> = emptyList(),
    val published: Long? = null, val checked: Long = 0L,
    val missing: Set<String> = emptySet(), val lastImportant: Set<String> = emptySet()
) {
    fun sourceKeys(rule: NimRoutine): Set<String> = grants.filter { (key, grant) ->
        scopes[rule.id]?.contains(key) != false && rule.steps.any { it.effectiveAutoRun && it.kind == grant.source.kind.step }
    }.keys

    fun sourceCount(rule: NimRoutine, kind: BriefKind) = sourceKeys(rule).count { grants[it]?.source?.kind == kind }

    fun needsReview(now: Long) = grants.values.any { now - it.reviewed >= 30 * BRIEF_DAY }
    fun pending(now: Long) = items.filter { it.live(now) && !it.done && it.kind != BriefAction.EVENT }

    fun retain(keys: Set<String>, now: Long): BriefState {
        val kept = items.filter { it.source in keys && it.live(now) }
        return copy(grants = grants.filterKeys { it in keys }, scopes = scopes.mapValues { it.value intersect keys },
            progress = progress.filterKeys { it in keys }, items = kept, missing = missing intersect keys,
            lastImportant = lastImportant intersect kept.map { it.key }.toSet(),
            minute = minute.takeIf { keys.isNotEmpty() }, checked = if (keys.isEmpty()) 0L else checked)
    }

    fun merge(source: BriefSource, batch: BriefBatch, now: Long): BriefState {
        val key = source.key
        val prior = progress[key] ?: BriefProgress()
        val rotated = prior.validity != batch.validity
        val oldItems = if (rotated) emptyList() else items.filter { it.source == key && it.live(now) }
        val same = oldItems.associateBy { it.key }
        val fresh = batch.items.map { item ->
            same[item.key]?.takeIf { it.start == item.start && it.end == item.end } ?: if (source.kind == BriefKind.CALENDAR && item.kind == BriefAction.EVENT) {
                val previous = oldItems.singleOrNull { it.ref == item.ref && it.occurrence == item.occurrence &&
                    it.kind in listOf(BriefAction.EVENT, BriefAction.MOVE) }
                when {
                    previous?.start != null && previous.start != item.start -> item.copy(kind = BriefAction.MOVE, old = previous.start)
                    previous?.kind == BriefAction.MOVE && previous.start == item.start ->
                        previous.copy(stamp = item.stamp, end = item.end, label = item.label, busy = item.busy)
                    else -> item
                }
            } else item
        }
        val merged = if (source.kind == BriefKind.MAIL) (fresh + oldItems).distinctBy { it.key } else fresh
        val mark = BriefProgress(if (!batch.more) now else if (rotated) 0L else prior.success, batch.validity, batch.through,
            batch.more, batch.skipped + if (prior.incomplete && !rotated) prior.skipped else 0)
        return copy(progress = progress + (key to mark), items = items.filterNot { it.source == key } + merged,
            missing = if (batch.more) missing + key else missing - key)
    }
}

internal data class BriefBatch(val items: List<MorningItem>, val validity: Long = 0L, val through: Long = 0L,
    val more: Boolean = false, val skipped: Int = 0)

/** Transient, foreground-only recheck. Never put this in a saved state, chat or model request. */
internal class BriefOriginal(val item: MorningItem, val row: AccountHeader? = null, val body: MailBody? = null)
internal interface BriefReader {
    suspend fun directory(kinds: Set<BriefKind>): BriefDirectory
    suspend fun read(source: BriefSource, prior: BriefProgress, now: Long, allowed: () -> Boolean): BriefBatch?
    suspend fun verify(source: BriefSource, point: BriefProgress, item: MorningItem, now: Long,
        allowed: () -> Boolean): BriefOriginal?
}

internal data class BriefSlots(val conflicts: List<MorningItem>, val alternatives: List<Long>)

/** Never claim a free slot with partial, missing or expired calendar coverage. */
internal fun BriefState.slots(item: MorningItem, now: Long, zone: ZoneId = ZoneId.systemDefault()): BriefSlots? {
    val start = item.start ?: return null
    val calendars = grants.filterValues { it.source.kind == BriefKind.CALENDAR }.keys
    val duration = item.end?.minus(start)?.takeIf { it in 1L..BRIEF_DAY } ?: 3600000L
    if (start <= now || calendars.isEmpty() || calendars.any { it in missing ||
            (progress[it]?.success ?: 0) !in (now - BRIEF_DAY)..now ||
            start + duration > (progress[it]?.success ?: 0) + BRIEF_LIFETIME }) return null
    val coverageEnd = calendars.minOf { progress.getValue(it).success } + BRIEF_LIFETIME
    val occupied = items.filter { it.busy && it.key != item.key && it.source in calendars }
    if (occupied.any { !it.live(now) || it.start == null || it.end == null || it.end <= it.start }) return null
    val original = occupied.singleOrNull { item.old != null && it.start == item.old && it.label == item.label }
    val busy = occupied.filterNot { it == original }
    fun overlaps(at: Long) = busy.filter { it.start!! < at + duration && it.end!! > at }
    val conflict = overlaps(start)
    if (conflict.isEmpty()) return BriefSlots(emptyList(), emptyList())
    val day = Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
    val end = day.atTime(18, 0).atZone(zone).toInstant().toEpochMilli()
    val free = (0 until 18).map { day.atTime(9, 0).plusMinutes(it * 30L).atZone(zone).toInstant().toEpochMilli() }
        .filter { it > now && it + duration <= minOf(end, coverageEnd) && overlaps(it).isEmpty() }.take(3)
    return BriefSlots(conflict, free)
}
