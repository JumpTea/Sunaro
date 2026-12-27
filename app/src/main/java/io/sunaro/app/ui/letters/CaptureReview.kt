// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.sunaro.app.core.connectors.proactive.CalendarGap
import io.sunaro.app.core.letters.AgentTaskState
import io.sunaro.app.core.letters.AgendaSnapshot
import io.sunaro.app.core.letters.AppStep
import io.sunaro.app.core.letters.LetterPolicy
import io.sunaro.app.core.letters.NimTool
import io.sunaro.app.core.letters.SlotQuery
import io.sunaro.app.core.letters.SlotSpec
import io.sunaro.app.core.letters.calendarTitle
import io.sunaro.app.core.letters.hasForbiddenText
import io.sunaro.app.core.mail.AccountHeader
import io.sunaro.app.core.mail.CaptureDraft
import io.sunaro.app.core.mail.FollowUpSlotPlan
import io.sunaro.app.core.mail.MailAccounts
import io.sunaro.app.core.mail.MailBody
import io.sunaro.app.core.mail.MailCheck
import io.sunaro.app.core.mail.MeetingChange
import io.sunaro.app.core.mail.MeetingMatch
import java.time.ZoneId

internal enum class CaptureSource { CURRENT, RETRY, INVALID }

internal sealed interface CaptureReceipt {
    class Note(val id: String) : CaptureReceipt
    data object Checklist : CaptureReceipt
}

internal sealed interface CaptureCommit {
    class Saved(val receipt: CaptureReceipt) : CaptureCommit
    data object StaleAgenda : CaptureCommit
    data object Paused : CaptureCommit
    data object Failed : CaptureCommit
}

/** Pending reviewed reschedule or cancellation notice for an existing local reminder. */
internal data class PendingMeetingChange(
    val row: AccountHeader,
    val original: MailBody,
    val openedAt: Long,
    val zone: ZoneId,
    val change: MeetingChange,
    val match: MeetingMatch,
    val selectedTask: AgentTaskState? = (match as? MeetingMatch.Unique)?.task,
    val leadMinutes: Int? = null,
    val newDue: Long? = null,
    val applied: Boolean = false,
    val status: String = ""
) {
    fun expired(now: Long) = now < openedAt || now - openedAt !in 0L until 900_000L
}

/** Step 2 state for a chained mail-todo -> calendar slot flow. Never auto-writes calendar. */
internal data class PendingSlotPlan(
    val itemTitle: String,
    val itemIndex: Int,
    val spec: SlotSpec,
    val query: SlotQuery?,
    val slot: CalendarGap? = null,
    val excludedStarts: Set<Long> = emptySet(),
    val conflict: Boolean = false,
    val needsPermission: Boolean = false,
    val handedOff: Boolean = false,
    val status: String = "",
    val zone: ZoneId
) {
    fun calendarStep(): AppStep? {
        val chosen = slot ?: return null
        if (conflict || handedOff || query == null) return null
        val text = calendarTitle(itemTitle)
        if (text != itemTitle.trim() || text.length > 90 || LetterPolicy.sensitive(text)) return null
        return AppStep(NimTool.CALENDAR, "", text, chosen.startAt, durationMinutes = query.durationMinutes)
            .takeIf { it.valid() && !hasForbiddenText(text) }
    }
}

/** Held only while the editor is on screen. The source stays separate from the editable copy. */
internal class CaptureReview(
    val initial: CaptureDraft,
    val row: AccountHeader? = null,
    val original: MailBody? = null,
    val openedAt: Long = 0L,
    val agenda: AgendaSnapshot? = null,
    val followUpSlot: FollowUpSlotPlan? = null,
    initialError: String = ""
) {
    var error by mutableStateOf(initialError)
    var writing by mutableStateOf(false)
    fun expired(now: Long) = row != null && (now < openedAt || now - openedAt !in 0 until 900_000L)

    suspend fun checkSource(accounts: MailAccounts): CaptureSource {
        val source = row ?: return CaptureSource.CURRENT
        val before = CaptureDraft.mailText(source, original) ?: return CaptureSource.INVALID
        if (accounts.directory(retry = true).accounts.none { it == source.account }) return CaptureSource.INVALID
        // Reopen the same UID under the same account revision. Never send edits to the mailbox.
        val fresh = accounts.body(source.account, source.header)
        if (accounts.directory().accounts.none { it == source.account } || fresh?.expired == true)
            return CaptureSource.INVALID
        if (fresh == null || fresh.check == MailCheck.NETWORK || fresh.check == MailCheck.TLS)
            return CaptureSource.RETRY
        return if (CaptureDraft.mailText(source, fresh) == before) CaptureSource.CURRENT else CaptureSource.INVALID
    }
}
