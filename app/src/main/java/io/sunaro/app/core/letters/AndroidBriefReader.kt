// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import io.sunaro.app.core.mail.*
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

internal fun extractMorningMail(row: AccountHeader, body: MailBody, received: Long, now: Long,
    zone: ZoneId = ZoneId.systemDefault()): List<MorningItem>? {
    val text = CaptureDraft.mailText(row, body) ?: return null
    if (received !in (now - BRIEF_LIFETIME + 1)..now) return null
    val header = row.header
    val source = row.account.briefSource().key
    val stamp = briefingDigest(header.key.validity, header.uid, header.subject, header.from, header.date, text)
    val change = MeetingChangeParser.parse(header, text, received, zone)
    return buildList {
        if (change != null && MailChecklist.safeItem(change.title)) {
            val kind = if (change.kind == MeetingChangeKind.CANCEL) BriefAction.CANCEL else BriefAction.MOVE
            add(MorningItem(source, header.uid, stamp, kind, change.title, now, change.oldStart,
                change.newStart, received = received))
        } else if (change == null) {
            projectDateChange(header.subject, text, received, zone)?.let { (name, oldDay, newDay) ->
                add(MorningItem(source, header.uid, stamp, BriefAction.MOVE, name, now, received = received,
                    oldDay = oldDay, newDay = newDay))
            }
            registrationAnnouncement(text)?.let { announcement ->
                add(MorningItem(source, header.uid, stamp, BriefAction.TODO, announcement, now, received = received))
            }
        }
        MailChecklist.extract(text).distinct().forEach { action ->
            add(MorningItem(source, header.uid, stamp, BriefAction.TODO, action, now, received = received))
        }
    }
}

private fun MailAccount.briefSource() = BriefSource(BriefKind.MAIL, id, version)
private fun MailAccount.readable() = incoming == MailCheck.OK && !paused && version.isNotBlank()

/** All calls run on IO. Original bodies, event descriptions and account names stay transient. */
internal class AndroidBriefReader(private val context: Context, private val mail: MailAccounts) : BriefReader {
    private fun permitted() = context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    override suspend fun directory(kinds: Set<BriefKind>): BriefDirectory {
        val choices = mutableListOf<BriefChoice>()
        val unavailable = mutableSetOf<BriefKind>()
        for (kind in kinds) try {
            when (kind) {
                BriefKind.MAIL -> {
                    val current = mail.directory()
                    if (current.unavailable > 0) unavailable += kind
                    choices += current.accounts.filter { it.readable() }.map { BriefChoice(it.briefSource(), it.address) }
                }
                BriefKind.CALENDAR -> if (permitted()) choices += calendars()
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            if (kind != BriefKind.CALENDAR || permitted()) unavailable += kind
        }
        return BriefDirectory(choices, unavailable)
    }

    private fun calendars(): List<BriefChoice> = buildList {
        val fields = arrayOf(Calendars._ID, Calendars.ACCOUNT_NAME, Calendars.ACCOUNT_TYPE, Calendars.OWNER_ACCOUNT,
            Calendars.NAME, Calendars.CALENDAR_DISPLAY_NAME)
        val selection = "${Calendars.VISIBLE} = 1 AND ${Calendars.CALENDAR_ACCESS_LEVEL} >= ?"
        val args = arrayOf(Calendars.CAL_ACCESS_READ.toString())
        checkNotNull(context.contentResolver.query(Calendars.CONTENT_URI, fields, selection, args, null)).use { rows ->
            while (rows.moveToNext()) {
                val version = briefingDigest(rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4))
                val source = BriefSource(BriefKind.CALENDAR, rows.getLong(0).toString(), version)
                val name = rows.getString(5).orEmpty().ifBlank { "日历 ${source.id}" }
                add(BriefChoice(source, listOfNotNull(name, rows.getString(1)).distinct().joinToString(" · ")))
            }
        }
    }

    private suspend fun account(source: BriefSource) = mail.directory().accounts.singleOrNull {
        it.readable() && it.briefSource() == source
    }

    override suspend fun read(source: BriefSource, prior: BriefProgress, now: Long, allowed: () -> Boolean): BriefBatch? {
        if (!allowed()) return null
        if (source.kind == BriefKind.CALENDAR) return calendar(source, now, allowed)
        val account = account(source) ?: return null
        if (!allowed()) return null
        val arrivals = mail.arrivals(account, now - BRIEF_LIFETIME + 1, prior.validity, prior.through) ?: return null
        val key = arrivals.key ?: return null
        if (!allowed() || arrivals.check != MailCheck.OK || !key.belongsTo(account)) return null
        val items = mutableListOf<MorningItem>()
        var skipped = 0
        if (arrivals.uids.isNotEmpty()) {
            val cursor = InboxCursor(key, arrivals.uids.reversed())
            val page = mail.page(account, cursor) ?: return null
            if (page.expired || page.check != MailCheck.OK || page.rows.any { it.key != key } ||
                page.rows.map { it.uid } != cursor.remaining) return null
            for (header in page.rows.asReversed()) {
                if (!allowed()) return null
                val received = arrivals.received[header.uid] ?: return null
                if (received > now) return null // Leave the cursor before a delivery dated in the future.
                val body = mail.body(account, header) ?: return null
                if (body.expired || body.check !in setOf(MailCheck.OK, MailCheck.UNSUPPORTED) || !allowed()) return null
                val extracted = extractMorningMail(AccountHeader(account, header), body, received, now)
                if (extracted == null) skipped++ else items += extracted
            }
        }
        return BriefBatch(items, key.validity, arrivals.through, arrivals.more, skipped)
    }

    private fun calendar(source: BriefSource, now: Long, allowed: () -> Boolean): BriefBatch? {
        fun valid() = allowed() && permitted() && calendars().any { it.source == source }
        if (!valid()) return null
        val zone = ZoneId.systemDefault()
        fun localDay(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneOffset.UTC).toLocalDate()
            .atStartOfDay(zone).toInstant().toEpochMilli()
        val uri = Instances.CONTENT_URI.buildUpon().appendPath((now - BRIEF_DAY).toString())
            .appendPath((now + BRIEF_LIFETIME + BRIEF_DAY).toString()).build()
        val fields = arrayOf(Instances.EVENT_ID, Instances.BEGIN, Instances.END, Events.TITLE, Events.DESCRIPTION,
            Events.STATUS, Events.AVAILABILITY, Events.SELF_ATTENDEE_STATUS, Events.RRULE, Events.RDATE,
            Events.ORIGINAL_ID, Events.ORIGINAL_INSTANCE_TIME, Events.ALL_DAY, Events.EVENT_TIMEZONE, Events.EVENT_LOCATION)
        val result = mutableListOf<MorningItem>()
        val selection = "${Instances.CALENDAR_ID} = ? AND ${Instances.VISIBLE} = 1"
        val rows = context.contentResolver.query(uri, fields, selection, arrayOf(source.id), Instances.BEGIN + " ASC") ?: return null
        rows.use {
            while (rows.moveToNext()) {
                if (!allowed() || result.size >= 1000 || rows.isNull(1) || rows.isNull(2)) return null
                val allDay = rows.getInt(12) != 0
                val start = rows.getLong(1).let { if (allDay) localDay(it) else it }
                val end = rows.getLong(2).let { if (allDay) localDay(it) else it }
                if (end <= now || start >= now + BRIEF_LIFETIME || end <= start ||
                    rows.getInt(7) == android.provider.CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                val ref = if (rows.isNull(10)) rows.getLong(0) else rows.getLong(10)
                val occurrence = when {
                    !rows.isNull(11) -> rows.getLong(11)
                    !rows.getString(8).isNullOrBlank() || !rows.getString(9).isNullOrBlank() -> rows.getLong(1)
                    else -> 0L
                }
                val cancelled = !rows.isNull(5) && rows.getInt(5) == Events.STATUS_CANCELED
                val busy = !cancelled && (rows.isNull(6) || rows.getInt(6) != Events.AVAILABILITY_FREE)
                val title = rows.getString(3)?.takeIf { it.isNotBlank() && it.length <= 120 && MailChecklist.safeItem(it) } ?: "日历事项"
                val stamp = briefingDigest(start, end, *fields.indices.map { rows.getString(it) }.toTypedArray())
                val kind = if (cancelled) BriefAction.CANCEL else BriefAction.EVENT
                result += MorningItem(source.key, ref, stamp, kind, title, now, old = start.takeIf { cancelled },
                    start = start.takeUnless { cancelled }, end = end.takeUnless { cancelled }, busy = busy, occurrence = occurrence)
            }
        }
        if (!valid() || result.distinctBy { it.ref to it.occurrence }.size != result.size) return null
        return BriefBatch(result)
    }

    override suspend fun verify(source: BriefSource, point: BriefProgress, item: MorningItem, now: Long,
        allowed: () -> Boolean): BriefOriginal? {
        if (!allowed() || source.key != item.source || !item.live(now)) return null
        if (source.kind == BriefKind.CALENDAR) {
            val events = calendar(source, now, allowed) ?: return null
            return BriefOriginal(item).takeIf { events.items.any { event -> event.ref == item.ref &&
                event.occurrence == item.occurrence && event.stamp == item.stamp && event.start == item.start } }
        }
        val account = account(source) ?: return null
        val key = InboxKey(account.id, account.version, point.validity)
        if (!allowed()) return null
        val page = mail.page(account, InboxCursor(key, listOf(item.ref))) ?: return null
        if (page.check != MailCheck.OK || page.expired || !allowed()) return null
        val header = page.rows.singleOrNull { it.uid == item.ref && it.key == key } ?: return null
        val row = AccountHeader(account, header)
        val body = mail.body(account, header) ?: return null
        if (!allowed()) return null
        // Seven days govern discovery. A saved suggestion has its own expiry from extraction.
        val fresh = extractMorningMail(row, body, item.received, item.at) ?: return null
        return BriefOriginal(item, row, body).takeIf { fresh.any {
            it.key == item.key && it.start == item.start && it.old == item.old &&
                it.oldDay == item.oldDay && it.newDay == item.newDay
        } }
    }
}
