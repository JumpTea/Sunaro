// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.core.hub.NoticePrivacy
import io.sunaro.app.core.letters.AgentTaskState
import io.sunaro.app.core.letters.LetterPolicy
import io.sunaro.app.core.letters.TaskKind
import io.sunaro.app.core.letters.awaitsUser
import java.security.MessageDigest
import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Base64

internal enum class MeetingChangeKind { RESCHEDULE, CANCEL }

internal data class MeetingChange(
    val kind: MeetingChangeKind,
    val title: String,
    val oldStart: Long? = null,
    val newStart: Long? = null,
    val mailVersion: String
)

internal sealed interface MeetingMatch {
    data object None : MeetingMatch
    data class Unique(val task: AgentTaskState, val inferredLeadMinutes: Int?) : MeetingMatch
    data class Ambiguous(val candidates: List<AgentTaskState>) : MeetingMatch
}

/**
 * Parses explicit reschedule or cancellation notices from plain-text emails without ever
 * weakening DraftParser.fromMailbox (which continues rejecting them so no duplicate meeting
 * is created).
 */
internal object MeetingChangeParser {
    private val prefixStrip = Regex(
        """^(?:(?:Re|Fwd|FW)\s*[:：]\s*|(?:回复|转发)\s*[:：]\s*|【(?:改期|取消|会议取消|会议变更|变更|通知)】\s*|(?:改期|取消|变更|会议改期|会议取消)\s*[:：]\s*)+""",
        RegexOption.IGNORE_CASE
    )
    private val oldMail = Regex(
        """^(?:发件人|发信人|From|Sent|原始邮件|转发邮件|On .{1,200} wrote)\s*[:：]""",
        RegexOption.IGNORE_CASE
    )
    private val hidden = Regex("""[\p{Cf}\p{Cc}]""")
    private val timezoneCue = Regex(
        """时区|北京时间|当地时间|美东时间|美西时间|东部时间|西部时间|太平洋时间|东京时间|伦敦时间|(?<![A-Za-z])(?:UTC|GMT|PST|EST|CST|JST|CET|BST)(?![A-Za-z])""",
        RegexOption.IGNORE_CASE
    )
    private val uncertainCue = Regex("""如果|假如|待定|另行通知|另行安排|可能|也许|或者|或|[?？]""")
    private val meetingCue = Regex("""会议|评审|例会|面试|讨论|日程|邀请|会面|开会|(?i:meeting)""")
    private val cancelCue = Regex("""取消|不开了|作废|撤销|已取消|(?i:cancel(?:led|ed)?)""")
    private val rescheduleCue = Regex(
        """改期|改到|改为|改至|改在|调整到|调整至|推迟到|推迟至|延后到|延后至|提前到|提前至|顺延到|顺延至|延期至|延期到|(?i:reschedul(?:ed|e))"""
    )
    private val dateMask = Regex("""(?<!\d)\d{4}[年/-]\d{1,2}[月/-]\d{1,2}[日号]?(?!\d)""")
    private val fullDateTime = Regex(
        """(?<!\d)(\d{4})[年/-](\d{1,2})[月/-](\d{1,2})[日号]?\s*(?:[（(][^）)]{1,6}[）)])?\s*([01]?\d|2[0-3])[:：]([0-5]\d)(?!\d)"""
    )

    private fun hasUnpairedSurrogate(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isHighSurrogate()) {
                if (i + 1 < text.length && text[i + 1].isLowSurrogate()) i += 2 else return true
            } else if (c.isLowSurrogate()) {
                return true
            } else {
                i++
            }
        }
        return false
    }

    private fun safeNormalize(value: String): String? {
        if (hasUnpairedSurrogate(value)) return null
        if (hidden.containsMatchIn(value.filterNot { it == '\t' || it == '\n' || it == '\r' })) return null
        val norm = Normalizer.normalize(value, Normalizer.Form.NFKC)
        if (hasUnpairedSurrogate(norm)) return null
        if (hidden.containsMatchIn(norm.filterNot { it == '\t' || it == '\n' || it == '\r' })) return null
        return norm
    }

    fun cleanTitle(subject: String): String {
        val stripped = Normalizer.normalize(subject, Normalizer.Form.NFKC)
            .replace(hidden, "")
            .trim()
            .replace(prefixStrip, "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return if (stripped.length <= 80) stripped else stripped.take(80).dropLastWhile(Char::isHighSurrogate)
    }

    private fun trimQuoted(raw: String): String {
        val out = StringBuilder()
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            if (MailIntake.startsQuotedMail(trimmed) || oldMail.containsMatchIn(trimmed)) break
            if (out.isNotEmpty()) out.append('\n')
            out.append(line)
        }
        return out.toString()
    }

    private fun parseEpoch(match: MatchResult, zone: ZoneId): Long? {
        val y = match.groupValues[1].toIntOrNull() ?: return null
        val m = match.groupValues[2].toIntOrNull() ?: return null
        val d = match.groupValues[3].toIntOrNull() ?: return null
        val hh = match.groupValues[4].toIntOrNull() ?: return null
        val mm = match.groupValues[5].toIntOrNull() ?: return null
        val date = runCatching { LocalDate.of(y, m, d) }.getOrNull() ?: return null
        val local = LocalDateTime.of(date, LocalTime.of(hh, mm))
        val offset = zone.rules.getValidOffsets(local).singleOrNull() ?: return null
        return runCatching { local.toInstant(offset).toEpochMilli() }.getOrNull()
    }

    private fun versionOf(header: InboxHeader, body: String): String {
        val key = header.key
        val digest = MessageDigest.getInstance("SHA-256")
        for (field in listOf(
            "mailbox-change-v1", key.accountId, key.version, key.folder, key.validity.toString(),
            header.uid.toString(), header.subject, header.from, header.date, body
        )) {
            digest.update(field.length.toString().toByteArray())
            digest.update(':'.code.toByte())
            digest.update(field.toByteArray())
        }
        return Base64.getEncoder().encodeToString(digest.digest())
    }

    fun parse(
        header: InboxHeader,
        body: String,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): MeetingChange? {
        if (header.subject.length > 160 || body.length >= 600) return null
        val cleanSubject = safeNormalize(header.subject) ?: return null
        val trimmedBody = trimQuoted(body)
        val cleanBody = safeNormalize(trimmedBody) ?: return null
        val combined = "$cleanSubject $cleanBody"
        if (timezoneCue.containsMatchIn(combined) || uncertainCue.containsMatchIn(combined)) return null
        val maskedBody = dateMask.replace(cleanBody, " ")
        if (!NoticePrivacy.safe(cleanSubject, maskedBody)) return null
        if (!meetingCue.containsMatchIn(combined)) return null

        val hasCancel = cancelCue.containsMatchIn(combined)
        val hasReschedule = rescheduleCue.containsMatchIn(combined)
        if (hasCancel == hasReschedule) return null

        val title = cleanTitle(cleanSubject)
        if (title.isBlank()) return null

        val matches = fullDateTime.findAll(cleanBody).toList()
        val version = versionOf(header, body)

        if (hasCancel) {
            if (matches.size > 1) return null
            val oldStart = matches.singleOrNull()?.let { parseEpoch(it, zone) ?: return null }
            return MeetingChange(MeetingChangeKind.CANCEL, title, oldStart = oldStart, newStart = null, mailVersion = version)
        }

        // Reschedule: require unambiguous future new time.
        val cueMatch = rescheduleCue.find(cleanBody) ?: rescheduleCue.find(cleanSubject) ?: return null
        val inBody = rescheduleCue.find(cleanBody)
        return when (matches.size) {
            2 -> {
                val firstMatch = matches[0]
                val secondMatch = matches[1]
                val first = parseEpoch(firstMatch, zone) ?: return null
                val second = parseEpoch(secondMatch, zone) ?: return null
                if (inBody != null && !(firstMatch.range.last < inBody.range.first && secondMatch.range.first >= inBody.range.last)) {
                    return null
                }
                if (second <= now || second == first) return null
                MeetingChange(MeetingChangeKind.RESCHEDULE, title, oldStart = first, newStart = second, mailVersion = version)
            }
            1 -> {
                val onlyMatch = matches[0]
                if (inBody != null && onlyMatch.range.first < inBody.range.first) return null
                val newTime = parseEpoch(onlyMatch, zone) ?: return null
                if (newTime <= now) return null
                // Ensure cueMatch was used meaningfully
                if (cueMatch.value.isEmpty()) return null
                MeetingChange(MeetingChangeKind.RESCHEDULE, title, oldStart = null, newStart = newTime, mailVersion = version)
            }
            else -> null
        }
    }

    fun match(change: MeetingChange, tasks: List<AgentTaskState>): MeetingMatch {
        val eligible = tasks.filter {
            it.kind == TaskKind.REMINDER && !it.offline && !it.handled &&
                it.repeatDays == 0 && (it.runnable || it.awaitsUser)
        }
        val primary = eligible.filter { cleanTitle(it.goal).equals(change.title, ignoreCase = true) }
        val candidates = if (change.oldStart != null) {
            val range = (change.oldStart - 1440 * LetterPolicy.MINUTE)..change.oldStart
            val narrowed = primary.filter { it.scheduled in range }
            when {
                narrowed.isNotEmpty() -> narrowed
                primary.isEmpty() -> eligible.filter { it.scheduled in range }
                else -> primary
            }
        } else {
            primary
        }
        return when (candidates.size) {
            0 -> MeetingMatch.None
            1 -> {
                val task = candidates.single()
                val inferredLead = change.oldStart?.let { old ->
                    ((old - task.scheduled) / LetterPolicy.MINUTE).toInt().takeIf { it in 1..1440 }
                }
                MeetingMatch.Unique(task, inferredLead)
            }
            else -> MeetingMatch.Ambiguous(candidates.sortedBy { it.due })
        }
    }
}
