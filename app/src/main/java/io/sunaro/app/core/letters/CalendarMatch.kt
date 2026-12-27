// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import android.content.Context
import android.provider.CalendarContract.Events
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class CalendarMatch { NONE, ONE, MANY, DENIED, ERROR }

// Only an unambiguous lookup can substitute for opening the calendar to check manually.
// Completing the step still requires explicit confirmation. Retrying always needs manual review.
internal data class CalendarReview(val reservation: String, val match: CalendarMatch?, val manual: Boolean) {
    fun permits(flow: ToolWorkflow, action: WorkflowAction) =
        flow.pending && reservation == flow.reservation && when (action) {
            WorkflowAction.VERIFY -> manual || match == CalendarMatch.ONE
            WorkflowAction.NOT_DONE -> manual
            else -> false
        }
}

internal fun calendarTitle(text: String): String {
    val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
    val out = StringBuilder()
    var i = 0
    while (i < line.length && out.length < 100) {
        val c = line[i]
        when {
            c.isHighSurrogate() && i + 1 < line.length && line[i + 1].isLowSurrogate() -> {
                if (out.length + 2 > 100) break
                out.append(c).append(line[i + 1])
                i += 2
            }
            c.isHighSurrogate() || c.isLowSurrogate() -> i++
            else -> {
                out.append(c)
                i++
            }
        }
    }
    return out.toString()
}

// A match proves local presence only. Never advance the queue or retain event identifiers.
internal fun ToolWorkflow.calendarArguments(): Array<String>? {
    val step = steps.firstOrNull() ?: return null
    val start = step.start ?: return null
    if (!pending || !step.valid() || step.tool != NimTool.CALENDAR) return null
    return arrayOf(calendarTitle(step.text), start.toString(),
        (start + step.durationMinutes * LetterPolicy.MINUTE).toString())
}

internal suspend fun checkCalendar(context: Context, flow: ToolWorkflow): CalendarMatch {
    val args = flow.calendarArguments() ?: return CalendarMatch.ERROR
    return withTimeoutOrNull(5000) {
        withContext(Dispatchers.IO) {
            try {
                val where = "${Events.TITLE} = ? AND ${Events.DTSTART} = ? AND ${Events.DTEND} = ? " +
                    "AND ${Events.DELETED} = 0 AND (${Events.STATUS} IS NULL OR ${Events.STATUS} != ${Events.STATUS_CANCELED})"
                context.contentResolver.query(Events.CONTENT_URI, arrayOf(Events._ID), where, args, null)?.use {
                    when {
                        !it.moveToFirst() -> CalendarMatch.NONE
                        it.moveToNext() -> CalendarMatch.MANY
                        else -> CalendarMatch.ONE
                    }
                } ?: CalendarMatch.ERROR
            } catch (_: SecurityException) {
                CalendarMatch.DENIED
            } catch (e: RuntimeException) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                CalendarMatch.ERROR
            }
        }
    } ?: CalendarMatch.ERROR
}
