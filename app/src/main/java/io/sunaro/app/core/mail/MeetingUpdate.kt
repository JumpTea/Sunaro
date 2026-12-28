// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.core.hub.NoticePrivacy
import io.sunaro.app.core.letters.AgentTaskState
import io.sunaro.app.core.letters.LetterPolicy
import io.sunaro.app.core.letters.RelativeWeekday
import io.sunaro.app.core.letters.TaskKind
import io.sunaro.app.core.letters.awaitsUser
import io.sunaro.app.core.letters.uniqueEpochMillis
import java.security.MessageDigest
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64
import kotlin.math.abs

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
    private val uncertainCue = Regex("""如果|假如|待定|另行通知|另行安排|可能|也许|或|备选|候选|暂定|不改|不是|[?？]""")
    private val meetingCue = Regex("""会议|评审|例会|面试|讨论|日程|邀请|会面|开会|(?i:meeting)""")
    private val cancelCue = Regex("""取消|不开了|作废|撤销|已取消|(?i:cancel(?:led|ed)?)""")
    private val rescheduleCue = Regex(
        """改期|改到|改为|改至|改在|改成|调整到|调整至|推迟到|推迟至|延后到|延后至|提前到|提前至|顺延到|顺延至|延期至|延期到|(?i:reschedul(?:ed|e))"""
    )
    private val originalCue = Regex("""原定|原时间|原计划|原安排|旧时间""")
    private val newCue = Regex("""新时间|新安排|现定|调整后""")
    private val dateMask = Regex("""(?<!\d)\d{4}[年/-]\d{1,2}[月/-]\d{1,2}[日号]?(?!\d)""")

    // Normalize first. Parentheses may contain only a weekday verified against the resolved date.
    private val dateTime = Regex(
        """(?<![\d年/])(?:(\d{4})[年/-](\d{1,2})[月/-](\d{1,2})[日号]?(?!\d)|""" +
            """(\d{1,2})月(\d{1,2})[日号]?(?!\d)|(${RelativeWeekday.TOKEN}))""" +
            """\s*(?:\(((?:周|星期|礼拜)[一二三四五六日天])\)\s*)?""" +
            """([01]?\d|2[0-3]):([0-5]\d)(?![\d:]|\s*(?:[+-]\d|(?i:am|pm|z)\b))"""
    )
    private val leftoverTime = Regex(
        """\d{1,4}\s*[年/月.-]\s*\d|[0-9一二三四五六七八九十两]{1,3}\s*[月日号点时]|""" +
            """(?:周|星期|礼拜)[一二三四五六日天末0-9]|今天|明天|后天|昨天|前天|\d{1,2}:\d"""
    )

    // Do not reinterpret an already past meeting as a new one almost a year away.
    private const val MAX_ROLLOVER_DAYS = 90L
    private const val MAX_ORIGINAL_GAP_DAYS = 180L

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

    private fun fullTitle(subject: String): String = Normalizer.normalize(subject, Normalizer.Form.NFKC)
        .replace(hidden, "")
        .trim()
        .replace(prefixStrip, "")
        .replace(Regex("""\s+"""), " ")
        .trim()

    fun cleanTitle(subject: String): String = fullTitle(subject).take(80).dropLastWhile(Char::isHighSurrogate)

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

    private fun resolveTime(match: MatchResult, today: LocalDate, zone: ZoneId, originalAnchor: LocalDate? = null): Long? {
        val (year, month, day, shortMonth, shortDay, weekday, annotation, hour, minute) = match.destructured
        val date = when {
            year.isNotEmpty() -> runCatching { LocalDate.of(year.toInt(), month.toInt(), day.toInt()) }.getOrNull()
            weekday.isNotEmpty() -> RelativeWeekday.parse(weekday)?.resolve(today)
            else -> {
                fun inYear(y: Int) = runCatching { LocalDate.of(y, shortMonth.toInt(), shortDay.toInt()) }.getOrNull()
                if (originalAnchor == null) {
                    inYear(today.year)?.takeUnless { it.isBefore(today) }
                        ?: inYear(today.year + 1)?.takeIf { it.toEpochDay() - today.toEpochDay() <= MAX_ROLLOVER_DAYS }
                } else {
                    // A meeting moved earlier may have its original date *after* the target.
                    // A window under half a year can contain at most one candidate.
                    (originalAnchor.year - 1..originalAnchor.year + 1).mapNotNull { inYear(it) }.singleOrNull {
                        abs(it.toEpochDay() - originalAnchor.toEpochDay()) <= MAX_ORIGINAL_GAP_DAYS
                    }
                }
            }
        } ?: return null
        if (annotation.isNotEmpty() && RelativeWeekday.parse(annotation)?.day != date.dayOfWeek.value) return null
        return date.atTime(hour.toInt(), minute.toInt()).uniqueEpochMillis(zone)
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
        val cleanBody = trimQuoted(safeNormalize(body) ?: return null)
        val combined = "$cleanSubject $cleanBody"
        if (timezoneCue.containsMatchIn(combined) || uncertainCue.containsMatchIn(combined)) return null
        val maskedBody = dateMask.replace(cleanBody, " ")
        if (!NoticePrivacy.safe(cleanSubject, maskedBody)) return null
        if (!meetingCue.containsMatchIn(combined)) return null

        val hasCancel = cancelCue.containsMatchIn(combined)
        val hasReschedule = rescheduleCue.containsMatchIn(combined)
        if (hasCancel == hasReschedule) return null

        val title = fullTitle(cleanSubject)
        if (title.isBlank()) return null
        // Never pick one of several alternatives, including an extra day or clock in the subject.
        if (leftoverTime.containsMatchIn(cleanSubject) || leftoverTime.containsMatchIn(dateTime.replace(cleanBody, " "))) {
            return null
        }
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val matches = dateTime.findAll(cleanBody).toList()
        if (hasCancel) {
            if (matches.size > 1) return null
            val old = matches.singleOrNull()?.let { resolveTime(it, today, zone, today) ?: return null }
            return MeetingChange(MeetingChangeKind.CANCEL, title, oldStart = old, mailVersion = versionOf(header, body))
        }

        if (matches.size !in 1..2) return null
        val target = matches.last()
        val prefix = cleanBody.substring(0, matches.first().range.first)
        if (rescheduleCue.containsMatchIn(cleanBody.substring(target.range.last + 1))) return null
        val newTime = resolveTime(target, today, zone)?.takeIf { it > now } ?: return null
        val oldTime = if (matches.size == 2) {
            // A subject-only change cue does not turn two new candidates into an old/new pair.
            val between = cleanBody.substring(matches.first().range.last + 1, target.range.first)
            if (newCue.containsMatchIn(prefix) || rescheduleCue.containsMatchIn(prefix)) return null
            if (!rescheduleCue.containsMatchIn(between) &&
                !(originalCue.containsMatchIn(prefix) && newCue.containsMatchIn(between))) return null
            val anchor = Instant.ofEpochMilli(newTime).atZone(zone).toLocalDate()
            val original = resolveTime(matches.first(), today, zone, anchor) ?: return null
            if (newTime == original || ("提前" in between && newTime > original) ||
                (("推迟" in between || "延后" in between || "顺延" in between || "延期" in between) && newTime < original)) {
                return null
            }
            original
        } else {
            if (originalCue.containsMatchIn(prefix)) return null
            null
        }
        return MeetingChange(MeetingChangeKind.RESCHEDULE, title, oldTime, newTime, versionOf(header, body))
    }

    fun match(change: MeetingChange, tasks: List<AgentTaskState>): MeetingMatch {
        // Neither a coincident time nor a truncated subject is sufficient to change a reminder.
        val window = change.oldStart?.let { (it - 1440 * LetterPolicy.MINUTE)..it }
        val candidates = tasks.filter {
            it.kind == TaskKind.REMINDER && !it.offline && !it.handled &&
                it.repeatDays == 0 && (it.runnable || it.awaitsUser) &&
                fullTitle(it.goal).equals(change.title, ignoreCase = true) &&
                (window == null || it.scheduled in window)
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
