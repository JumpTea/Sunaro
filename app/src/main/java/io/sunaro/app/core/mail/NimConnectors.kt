// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.R
import io.sunaro.app.uiString
import io.sunaro.app.core.letters.DayPart
import io.sunaro.app.core.letters.SlotParser
import io.sunaro.app.core.letters.isDirectRequest
import io.sunaro.app.core.letters.uniqueEpochMillis
import io.sunaro.app.core.hub.BusySlot
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Shared local cues for negated, rescheduled, ranged or deadline-bound times. */
internal object TemporalSemantics {
    val negation = Regex("""不行|不可以|没空|不方便|不能参加|不能去|不能来|参加不了|来不了|去不了|不参加|不来了|不去了|不开了|取消|拒绝|婉拒|不能|无法""")
    val reschedule = Regex(
        """改到|改在|改至|改为|改成|改(?=(?:周|星期|礼拜|今|明|后|昨|下|这))|""" +
            """改期(?=[^\n]{0,10}(?:周|星期|礼拜|今天|明天|后天|昨日|昨天|[0-9一二三四五六七八九十]{1,2}\s*[月日号点时]|[0-9]{1,2}[:：][0-9]{2}))|""" +
            """调整到|调整至|推迟到|推迟至|延后到|延后至|提前到|提前至|顺延到|顺延至|另约|推迟|延后|提前|顺延|延期"""
    )
    val deadline = Regex("""以前|之后|以后|截止|期限|之前|回复截止|(?<![当目])前(?=\s*(?:回复|提交|确认|答复|反馈|完成|截止|$))""")
    val range = Regex("""(?:到|至|或|还是|~|～|-|—)\s*(?:[0-9一二三四五六七八九十两]{1,3}\s*(?:点|时)|[0-9]{1,2}[:：][0-9]{2})""")
    private val categories = listOf(negation, reschedule, deadline, range)

    fun negatedOrRescheduled(text: String) = negation.containsMatchIn(text) || reschedule.containsMatchIn(text)
    fun blocksTime(text: String) = negatedOrRescheduled(text) || deadline.containsMatchIn(text) ||
        range.containsMatchIn(text)
    fun preserves(source: String, result: String) = categories.all {
        !it.containsMatchIn(source) || it.containsMatchIn(result)
    }
}

/** Only the user's composer is parsed. Neither a header nor a body can start an action. */
internal data class CalendarWindow(val label: String, val start: Long, val end: Long,
    val gapMinutes: Int = 0, val zone: ZoneId = ZoneId.systemDefault(), val schedule: Boolean = false) {
    /** A single instant is stale once its start passed; a range stays useful until its end. */
    fun expired(now: Long): Boolean = if (gapMinutes > 0 || schedule) now >= end else now >= start

    fun openings(slots: List<BusySlot>?, now: Long): String {
        if (slots == null || gapMinutes <= 0) return uiString(R.string.ui_slot_incomplete_availability_data_cannot_check)
        if (expired(now)) return uiString(R.string.ui_slot_time_has_passed)
        val free = mutableListOf<String>()
        var cursor = maxOf(start, now)
        fun clock(at: Long) = Instant.ofEpochMilli(at).atZone(zone).toLocalTime().toString()
        fun gap(limit: Long) {
            val left = (cursor + 59_999) / 60_000 * 60_000
            val right = limit / 60_000 * 60_000
            if (right - left >= gapMinutes * 60_000L) free.add(clock(left) + "–" + clock(right))
        }
        for (slot in slots.sortedBy { it.start }) {
            if (slot.start >= end || slot.end <= cursor || slot.end <= slot.start) continue
            gap(slot.start)
            cursor = maxOf(cursor, slot.end)
        }
        gap(end)
        return if (free.isEmpty()) uiString(R.string.ui_slot_no_openings_minutes_on_visible, gapMinutes)
            else uiString(R.string.ui_slot_available_periods_least_minutes_n, gapMinutes) + free.joinToString(uiString(R.string.ui_calendar_list_separator))
    }
}
internal data class MailFollow(val index: Int, val reply: Boolean, val text: String)

internal object NimConnectors {
    private fun number(value: String): Int? {
        value.toIntOrNull()?.let { return it }
        if (value.isEmpty()) return null
        val mapped = value.replace('两', '二')
        val numerals = "一二三四五六七八九"
        var total = 0L
        var digit: Int? = null
        var lastUnit = Int.MAX_VALUE
        var zero = false
        for (ch in mapped) {
            when {
                ch == '零' -> {
                    if (digit != null || zero) return null
                    zero = true
                }
                ch in numerals -> {
                    if (digit != null) return null
                    digit = numerals.indexOf(ch) + 1
                    zero = false
                }
                ch == '十' || ch == '百' -> {
                    if (zero) return null
                    val unit = if (ch == '十') 10 else 100
                    if (unit >= lastUnit) return null
                    val d = digit ?: 1
                    total += d.toLong() * unit
                    if (total > Int.MAX_VALUE) return null
                    digit = null
                    lastUnit = unit
                }
                else -> return null
            }
        }
        if (zero) return null
        total += (digit ?: 0).toLong()
        if (total > Int.MAX_VALUE) return null
        return total.toInt().takeIf { it > 0 }
    }
    private val reference = Regex("""^(?:请)?(?:帮我)?(?:给)?(回复|回|打开|看看|查看|读)?第([0-9]{1,3}|[零一二三四五六七八九十百两]{1,6})封(?:邮件)?(.*)$""", RegexOption.DOT_MATCHES_ALL)
    private val clock = Regex("""(今天|明天|后天)(上午|中午|下午|晚上|早上)?([0-9]{1,2}|十[一二]?|[一二三四五六七八九两])(?:[点时](半|一刻|[0-5]?[0-9]分?|[零〇一二两三四五六七八九十]{1,3}分)?|[:：]([0-5][0-9]))""")
    private val availability = Regex("""有(?:没有)?空|空闲|日历|有(?:没有)?安排|忙不忙|有(?:没有)?时间|有(?:没有)?冲突|有会吗""")
    private val availabilityQuestion = Regex("""(?:有(?:没有)?(?:空|时间|冲突|安排)|有会|忙不忙|空闲|日历有冲突)(?:吗|呢)?""")

    /** An explicit number wins. Never guess the first message of a list without a selection. */
    fun mailIndex(ordinal: String, selected: Int, count: Int): Int? {
        val index = when {
            ordinal.isNotEmpty() -> follow("第" + ordinal + "封")?.index
            selected >= 0 -> selected
            count == 1 -> 0
            else -> null
        }
        return index?.takeIf { it in 0 until count }
    }

    private val ordinals = listOf("first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth")
    private val englishReference = Regex(
        """(?i)(?:please +)?(read|open|show|reply(?: +to)?) +(?:the +)?([a-z]{3,7}) +(?:email|mail)[.!]?"""
    )

    fun englishOrdinal(word: String): Int? = ordinals.indexOf(word.lowercase()).takeIf { it >= 0 }

    fun follow(input: String): MailFollow? {
        if (input.length <= 100 && !input.any(Char::isISOControl)) {
            englishReference.matchEntire(input.trim())?.destructured?.let { (action, word) ->
                return MailFollow(englishOrdinal(word) ?: return null, action.startsWith("reply", true), "")
            }
        }
        val (verb, ordinal, suffix) = reference.matchEntire(input.trim())?.destructured ?: return null
        val index = number(ordinal)?.takeIf { it >= 1 }?.minus(1) ?: return null
        val tail = suffix.trimStart('，', ',', ' ', '：', ':')
        val action = Regex("""^(?:帮我)?(?:回复|回)(?:一下)?[，,：: ]*""").find(tail)
            ?.takeUnless { ReplyWriter.intent(tail) }
        val reply = verb.startsWith("回") || action != null || ReplyWriter.intent(tail)
        val text = if (!reply || availability.containsMatchIn(suffix) && !ReplyWriter.intent(tail)) "" else
            tail.drop(action?.value?.length ?: 0).removePrefix("说").trimStart('，', ',', ' ', '：', ':')
        return MailFollow(index, reply, text)
    }

    // A selected/numbered reply may ask about availability. Never search an arbitrary mail body for a time.
    private val replyPrefix = Regex(
        """^(?:请)?(?:帮我)?(?:回复?|回复?第[0-9一二三四五六七八九十百两]{1,6}封(?:邮件)?|""" +
            """第[0-9一二三四五六七八九十百两]{1,6}封(?:邮件)?(?:帮我)?回复?)[，,] *"""
    )
    private val queryPrefix = Regex("""^(?:请)?(?:帮我|给我)?(?:查一下|查查|查看|查询|检查|查|看一下|看看|看|列出|显示)? *""")
    private const val DATE = """(今天|今日|明天|后天)(早上|上午|中午|下午|晚上)?"""
    private val schedule = Regex(
        """(?:我的?)?$DATE(?:的|有什么|有哪些|有啥|有没有)?(?:日程安排|日程|安排|日历|会议)(?:有哪些|有什么|吗|呢)?"""
    )
    private val englishSchedule = Regex(
        """(?i)(?:please +)?(?:what(?:['’]s| +is) +on +my|(?:check|show(?: +me)?|list|open) +(?:my|the)) +""" +
            """(?:calendar|schedule)(?: +for)? +(today|tomorrow)(?: +(morning|afternoon|evening))?"""
    )
    private val gaps = Regex(
        """(?:找找|找一下|找个|找)?${DATE}的?(?:有哪(?:些|个)|有?什么|什么时候|几点|哪段时间|有|有没有|找个|找)?""" +
            """(?:连续)?(半小时|30分钟|一小时|一个小时|60分钟)?的?(?:空档|空闲时间|空闲时段|空闲|有空|时间有空)吗?"""
    )
    private val free = Regex("""(?:我)?$DATE(?:我)?${availabilityQuestion.pattern}""")
    private val undatedGaps = Regex(
        """(?:找)? *(?:我的)? *(?:日历|日程)(?:空档|空闲时间)|""" +
            """(?:please +)?(?:(?:check|find|show|list) +)?(?:my +)?(?:calendar|schedule) (?:gaps?|availability)""",
        RegexOption.IGNORE_CASE
    )

    fun window(input: String, today: LocalDate, zone: ZoneId): CalendarWindow? =
        parseWindow(input, today, zone, allowReply = true)

    /** The permission card and the actual read use the same whole-request grammar. */
    fun directWindow(input: String, today: LocalDate, zone: ZoneId): CalendarWindow? =
        parseWindow(input, today, zone, allowReply = false)

    private fun parseWindow(input: String, today: LocalDate, zone: ZoneId, allowReply: Boolean): CalendarWindow? {
        if (!input.isDirectRequest()) return null
        val line = input.trim().let { if (allowReply) it.replaceFirst(replyPrefix, "") else it }
        val text = line.trimEnd('?', '？', '。', '.', '!', '！')
        fun dayAfter(token: String): LocalDate? = runCatching {
            today.plusDays(when (token.lowercase()) {
                "明天", "tomorrow" -> 1L
                "后天" -> 2L
                else -> 0L
            })
        }.getOrNull()
        fun dayPart(period: String) = when (period.lowercase()) {
            "早上", "上午", "morning" -> DayPart.MORNING
            "中午" -> DayPart.NOON
            "下午", "afternoon" -> DayPart.AFTERNOON
            "晚上", "evening" -> DayPart.EVENING
            else -> DayPart.ALL_DAY
        }
        fun range(date: LocalDate, part: DayPart, minutes: Int): CalendarWindow? {
            if (minutes == 0 && part == DayPart.ALL_DAY) {
                val tomorrow = runCatching { date.plusDays(1) }.getOrNull() ?: return null
                val start = date.atStartOfDay().uniqueEpochMillis(zone) ?: return null
                val end = tomorrow.atStartOfDay().uniqueEpochMillis(zone) ?: return null
                return CalendarWindow(date.toString(), start, end, zone = zone, schedule = true)
            }
            val start = date.atTime(part.startHour, 0).uniqueEpochMillis(zone) ?: return null
            val end = date.atTime(part.endHour, 0).uniqueEpochMillis(zone) ?: return null
            if (end - start != (part.endHour - part.startHour) * 3_600_000L) return null
            val label = "$date ${part.startHour}:00–${part.endHour}:00"
            return CalendarWindow(label, start, end, minutes, zone, schedule = minutes == 0)
        }
        val query = text.replaceFirst(queryPrefix, "")
        val agenda = schedule.matchEntire(query) ?: englishSchedule.matchEntire(text)
        if (agenda != null) {
            val (day, period) = agenda.destructured
            return range(dayAfter(day) ?: return null, dayPart(period), 0)
        }
        if (undatedGaps.matches(query)) return range(today, DayPart.ALL_DAY, 30)
        SlotParser.english(text)?.let { spec ->
            val date = runCatching { today.plusDays(requireNotNull(spec.dayOffset).toLong()) }.getOrNull() ?: return null
            return range(date, spec.part, spec.durationMinutes)
        }
        // “我明天有空” is a statement. A read needs a question, an explicit request or a named gap.
        val asking = text != query || line.endsWith('?') || line.endsWith('？') ||
            text.endsWith("吗") || text.endsWith("呢") || "有没有" in query || "忙不忙" in query
        free.matchEntire(query)?.destructured?.let { (day, period) ->
            if (!asking) return null
            return range(dayAfter(day) ?: return null, dayPart(period), 30)
        }
        gaps.matchEntire(query)?.destructured?.let { (day, period, duration) ->
            val minutes = if (duration in listOf("一小时", "一个小时", "60分钟")) 60 else 30
            return range(dayAfter(day) ?: return null, dayPart(period), minutes)
        }
        val match = clock.matchAt(query, 0) ?: return null
        if (!asking || !availabilityQuestion.matches(query.substring(match.value.length))) return null
        val (day, part, value, fraction, digital) = match.destructured
        var hour = number(value) ?: return null
        if (hour !in 0..23 || (part.isNotEmpty() && hour !in 1..12)) return null
        // 上午/下午/晚上十二点 cannot be mapped without guessing noon versus midnight.
        if (hour == 12 && part in setOf("上午", "下午", "晚上", "早上")) return null
        if (part in setOf("中午", "下午", "晚上") && hour < 12) hour += 12
        val minute = when {
            fraction.isEmpty() && digital.isEmpty() -> 0
            fraction == "半" -> 30
            fraction == "一刻" -> 15
            digital.isNotEmpty() -> digital.toIntOrNull() ?: return null
            else -> {
                val raw = fraction.removeSuffix("分")
                if (raw.all { it in '0'..'9' }) raw.toIntOrNull() ?: return null
                else number(raw) ?: return null
            }
        }
        if (minute !in 0..59) return null
        val date = dayAfter(day) ?: return null
        val local = date.atTime(hour, minute)
        val start = local.uniqueEpochMillis(zone) ?: return null
        if (start > Long.MAX_VALUE - 3_600_000L) return null
        return CalendarWindow("$day " + local.toLocalTime() + " 起一小时", start, start + 3_600_000L, 0, zone)
    }

    /** A meeting with a past or missing day needs a choice, never an implicit rollover. */
    data class DateChoice(val start: Int, val end: Int, val localDay: LocalDate, val zone: ZoneId,
        val past: Boolean, val next: LocalDate, val unclearHalfDay: Boolean = false) {
        fun applyTo(body: String, day: LocalDate): String =
            body.replaceRange(start, end, day.toString() + " ")
    }

    private val meeting = Regex("会议|开会|见面|面谈|约在|面试|会面|碰面|讨论|参会|出席")
    private val undated = Regex("""(?<![0-9])(?:上午|中午|下午|晚上|早上)?(?:[0-9]{1,2}|十[一二]?|[一二三四五六七八九两])(?:点(?:半|[0-5]?[0-9]分)?|[:：][0-5][0-9])""")
    private val explicitDay = Regex("""昨天|昨日|明天|后天|今天|(?:周|星期|礼拜)[一二三四五六日天]|(?<!\d)(?:(\d{4})[年/-])?(\d{1,2})[月/-](\d{1,2})(?:日|号)?(?!\d)""")
    private val unclearClock = Regex("""^(?:十[一二]?|[一二三四五六七八九两]|0?[1-9]|1[0-2])\s*(?:点|[:：])""")

    private fun unclearHalfDay(value: String): Boolean {
        if (Regex("""^(?:凌晨|早上|上午|中午|下午|晚上)""").containsMatchIn(value)) return false
        return unclearClock.containsMatchIn(value)
    }

    private fun resolveDay(match: MatchResult, today: LocalDate): LocalDate? = when (match.value) {
        "今天" -> today
        "明天" -> today.plusDays(1)
        "后天" -> today.plusDays(2)
        "昨天", "昨日" -> today.minusDays(1)
        else -> if (match.value.first() in "周星礼") {
            val target = when (match.value.last()) {
                '一' -> 1; '二' -> 2; '三' -> 3; '四' -> 4; '五' -> 5; '六' -> 6; else -> 7
            }
            var delta = target - today.dayOfWeek.value
            if (delta < -3) delta += 7
            today.plusDays(delta.toLong())
        } else {
            val g = match.groupValues
            runCatching { LocalDate.of(g[1].toIntOrNull() ?: today.year, g[2].toInt(), g[3].toInt()) }.getOrNull()
        }
    }

    private fun replaceEnd(body: String, tokenLast: Int): Int {
        var end = tokenLast + 1
        while (end < body.length && body[end] in " \t，,") end++
        return end
    }

    fun dateChoice(draft: MailDraft, now: Long, zone: ZoneId): DateChoice? {
        val body = draft.body
        if (!meeting.containsMatchIn(draft.subject + " " + body)) return null
        val times = undated.findAll(body).toList()
        if (times.isEmpty()) return null
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val first = times.first()
        // Multiple undated times or a negation/reschedule must block instead of failing open.
        if (times.size > 1 || TemporalSemantics.negatedOrRescheduled(body) ||
            TemporalSemantics.negatedOrRescheduled(draft.subject))
            return DateChoice(first.range.first, first.range.first, today, zone, false, today, unclearHalfDay = true)
        val unclear = unclearHalfDay(first.value)
        val slot = window("今天" + first.value + "有空吗", today, zone)
            ?: return DateChoice(first.range.first, first.range.first, today, zone, false, today, unclearHalfDay = true)
        val token = explicitDay.findAll(body).filter { it.range.last < first.range.first }.lastOrNull()
            ?: explicitDay.findAll(body).lastOrNull()
        if (token == null) {
            if (unclear) return DateChoice(first.range.first, first.range.first, today, zone, false, today, unclearHalfDay = true)
            val past = slot.start <= now
            return DateChoice(first.range.first, first.range.first, today, zone, past,
                if (past) today.plusDays(1) else today)
        }
        val day = resolveDay(token, today)
            ?: return DateChoice(first.range.first, first.range.first, today, zone, false, today, unclearHalfDay = true)
        if (day.isAfter(today)) {
            return if (unclear) DateChoice(first.range.first, first.range.first, today, zone, false, today, true) else null
        }
        val past = day.isBefore(today) || slot.start <= now
        if (!past) {
            return if (unclear) DateChoice(first.range.first, first.range.first, today, zone, false, today, true) else null
        }
        val next = if (day.isBefore(today) && slot.start > now) today else today.plusDays(1)
        if (unclear) return DateChoice(first.range.first, first.range.first, today, zone, true, next, true)
        return DateChoice(token.range.first, replaceEnd(body, token.range.last), today, zone, true, next)
    }

    fun likelyNotification(header: InboxHeader) =
        Regex("""(?i)no[-_ ]?reply|do[-_ ]?not[-_ ]?reply|系统通知|自动通知|请勿回复|无需回复""")
            .containsMatchIn(header.from + " " + header.subject)

    fun category(header: InboxHeader): String = when {
        Regex("会议|日程|开会|邀请|meeting", RegexOption.IGNORE_CASE).containsMatchIn(header.subject) -> "日程"
        !header.answeredFlag && Regex("请回复|请确认|请问|[？?]").containsMatchIn(header.subject) -> "待回应"
        else -> "其他"
    }
}

internal fun AccountHeader.replyOrigin(body: MailBody?): ReplyOrigin? {
    if (body == null || body.expired || body.check != MailCheck.OK || !header.key.belongsTo(account)) return null
    return body.reply?.takeIf { it.uid == header.uid && it.validity == header.key.validity &&
        it.current(account, it.replyTo) && account.outgoing == MailCheck.OK }
}

/** The confirmation covers exactly the displayed sender, source message, recipient and draft. */
internal suspend fun MailAccounts.submitReply(row: AccountHeader, origin: ReplyOrigin, mail: MailDraft,
    allowed: () -> Boolean = { true }): Delivery? {
    if (!allowed() || mail.body.isBlank() || mail.multiple || mail.attachment != null || mail.to != origin.replyTo ||
        !origin.sameMessage(row.replyOrigin(body(row.account, row.header)))) return null
    if (!allowed()) return null
    val before = draft(row.account) ?: return null
    if (before.completedSend) {
        if (before.reply?.sameMessage(origin) == true || !startNextLetter(row.account, before, mail, origin, allowed)) return null
    } else if (before.raw != null || editDraft(row.account, before, mail, origin, allowed = allowed) != MailChange.SAVED) return null
    val saved = draft(row.account) ?: return null
    if (saved.dispatch != null || saved.draft != mail || !origin.sameMessage(saved.reply)) return null
    return sendConfirmed(row.account, saved, allowed)
}

/** A completed send remains immutable until a distinct draft is explicitly saved or confirmed. */
internal val DraftSlot.completedSend get() = !damaged && remote == null && draft != null &&
    dispatch?.result in setOf(Delivery.ACCEPTED, Delivery.CHECKED_SENT)

/** A chat card may only own a plain, single-recipient draft with no dispatch history. */
internal fun DraftSlot.plainLetter(): MailDraft? = draft?.takeIf {
    reply == null && forward == null && remote == null && dispatch == null &&
        !it.multiple && it.attachment == null
}

internal suspend fun MailAccounts.saveLetter(account: MailAccount, expected: DraftSlot, mail: MailDraft,
    allowed: () -> Boolean = { true }): DraftSlot? {
    if (expected.raw != null && !expected.completedSend && expected.plainLetter() == null) return null
    if (mail.multiple || mail.attachment != null || !mail.validTo || !mail.validSubject ||
        !mail.validBody || mail.body.isBlank()) return null
    if (expected.completedSend) {
        if (!startNextLetter(account, expected, mail, allowed = allowed)) return null
    } else if (editDraft(account, expected, mail, allowed = allowed) != MailChange.SAVED) return null
    return draft(account)?.takeIf { it.plainLetter() == mail }
}
