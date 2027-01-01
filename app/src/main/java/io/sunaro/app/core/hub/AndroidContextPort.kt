// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.provider.CalendarContract
import android.provider.CallLog
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

internal object CalendarRead {
    const val MAX_SLOTS = 128
    const val MAX_ROWS = 512

    fun validRange(start: Long, until: Long) = until > start

    /** Null means "unknown / do not claim free", never an empty busy list. */
    fun complete(slots: List<BusySlot>?, permitted: Boolean, visibleCalendar: Boolean): List<BusySlot>? =
        slots?.takeIf { permitted && visibleCalendar && it.size < MAX_SLOTS }

    fun busy(slots: List<BusySlot>, start: Long, until: Long): Boolean =
        slots.any { it.start < until && it.end > start }
}

internal class AndroidContextPort(private val app: Context) : ContextPort {
    /** Open only the launcher. No recipient, message text or draft crosses this boundary. */
    fun openWeChat(): Boolean = runCatching {
        val intent = app.packageManager.getLaunchIntentForPackage("com.tencent.mm") ?: return false
        app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)

    override val calendarPermission get() = app.checkSelfPermission(Manifest.permission.READ_CALENDAR) ==
        PackageManager.PERMISSION_GRANTED
    override val callPermission get() = app.checkSelfPermission(Manifest.permission.READ_CALL_LOG) ==
        PackageManager.PERMISSION_GRANTED

    override fun read(config: HubConfig, now: Long): HubContext {
        val calendar = calendarPermission
        val calls = callPermission
        val slots = if (calendar && config.allows(Scene.CALENDAR)) readBusy(now) else null
        val count = if (calls && config.allows(Scene.MISSED)) missed(config.missedSince, now) else null
        return HubContext(calendar, calls, slots, count)
    }

    fun busyDuring(start: Long, until: Long): Boolean? {
        if (!calendarPermission || !CalendarRead.validRange(start, until)) return null
        val slots = calendarSlots(start, until) ?: return null
        return CalendarRead.busy(slots, start, until)
    }

    fun calendarSlots(start: Long, until: Long): List<BusySlot>? {
        if (!calendarPermission || !CalendarRead.validRange(start, until)) return null
        return readBusy(start, until)
    }

    private fun readBusy(now: Long, until: Long = saturatingAdd(now, LOOKAHEAD)): List<BusySlot>? {
        if (!calendarPermission || !CalendarRead.validRange(now, until)) return null
        val visible = hasVisibleCalendar() ?: return null
        if (!visible) return null
        val slots = runCatching {
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(uri, now)
            ContentUris.appendId(uri, until)
            val fields = arrayOf(CalendarContract.Instances.BEGIN, CalendarContract.Instances.END)
            val selection = "(availability IS NULL OR availability != ?) AND " +
                "(selfAttendeeStatus IS NULL OR selfAttendeeStatus != ?) AND " +
                "(eventStatus IS NULL OR eventStatus != ?) AND visible = 1"
            val args = arrayOf(CalendarContract.Events.AVAILABILITY_FREE.toString(),
                CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED.toString(),
                CalendarContract.Events.STATUS_CANCELED.toString())
            app.contentResolver.query(uri.build(), fields, selection, args, CalendarContract.Instances.BEGIN + " ASC")
                ?.use { cursor ->
                    val found = mutableListOf<BusySlot>()
                    var scanned = 0
                    while (cursor.moveToNext()) {
                        if (++scanned > CalendarRead.MAX_ROWS) return@use null
                        val start = cursor.getLong(0)
                        val end = cursor.getLong(1)
                        if (start < end && end > now) {
                            found += BusySlot(start, end)
                            if (found.size >= CalendarRead.MAX_SLOTS) return@use null
                        }
                    }
                    found
                }
        }.getOrNull() ?: return null
        return CalendarRead.complete(slots, calendarPermission, visible)
    }

    /** An empty Instances result is only trustworthy when at least one visible calendar exists. */
    private fun hasVisibleCalendar(): Boolean? = runCatching {
        app.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID),
            "${CalendarContract.Calendars.VISIBLE} = 1",
            null,
            null
        )?.use { it.moveToFirst() } ?: false
    }.getOrNull()

    /** The cursor count is sufficient. Do not project or inspect names, numbers or recording data. */
    private fun missed(since: Long, now: Long): Int? = runCatching {
        app.contentResolver.query(CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls._ID),
            "type = ? AND date > ? AND date <= ? AND is_read = 0",
            arrayOf(CallLog.Calls.MISSED_TYPE.toString(), maxOf(since, saturatingSub(now, DAY)).toString(), now.toString()),
            null)?.use { it.count }
    }.getOrNull()

    override fun changes(calendar: Boolean, calls: Boolean) = callbackFlow {
        val resolver = app.contentResolver
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) { trySend(Unit) }
        }
        if (calendar && calendarPermission) runCatching {
            resolver.registerContentObserver(CalendarContract.CONTENT_URI, true, observer)
        }
        if (calls && callPermission) runCatching {
            resolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, observer)
        }
        trySend(Unit)
        awaitClose { runCatching { resolver.unregisterContentObserver(observer) } }
    }.conflate()

    private companion object {
        const val DAY = 86_400_000L
        const val LOOKAHEAD = 3 * DAY
        fun saturatingAdd(value: Long, delta: Long): Long =
            if (value > Long.MAX_VALUE - delta) Long.MAX_VALUE else value + delta
        fun saturatingSub(value: Long, delta: Long): Long =
            if (value < Long.MIN_VALUE + delta) Long.MIN_VALUE else value - delta
    }
}
