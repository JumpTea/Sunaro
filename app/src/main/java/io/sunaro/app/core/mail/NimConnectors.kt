// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.R
import io.sunaro.app.uiString
import io.sunaro.app.core.letters.SlotParser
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
    val gapMinutes: Int = 0, val zone: ZoneId = ZoneId.systemDefault()) {
    /** A single instant is stale once its start passed; a range stays useful until its end. */
    fun expired(now: Long): Boolean = if (gapMinutes > 0) now >= end else now >= start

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
    private val period = Regex("""(今天|明天|后天)(上午|下午|晚上)(?=有|忙|空|的?日历)""")
    private val timezoneCue = Regex(
        """时区|北京时间|当地时间|美东时间|美西时间|东部时间|西部时间|太平洋时间|东京时间|伦敦时间|(?<![A-Za-z])(?:UTC|GMT|PST|EST|CST|JST|CET|BST)(?![A-Za-z])""",
        RegexOption.IGNORE_CASE
    )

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

    private val undatedGaps = Regex(
        """(?:请)?(?:帮我)?(?:查一下|查查|查|查看|看一下|看看|看|找)?\s*(?:我的)?\s*(?:日历|日程)(?:空档|空闲时间)|""" +
            """(?:please +)?(?:(?:check|find|show|list) +)?(?:my +)?(?:calendar|schedule) (?:gaps?|availability)""",
        RegexOption.IGNORE_CASE
    )

    fun window(input: String, today: LocalDate, zone: ZoneId): CalendarWindow? {
        if (input.length <= 80 && undatedGaps.matches(input.trim(' ').trimEnd('?', '？', '。', '.'))) {
            val start = today.atTime(8, 0).uniqueEpochMillis(zone) ?: return null
            val end = today.atTime(22, 0).uniqueEpochMillis(zone) ?: return null
            if (end - start != 14 * 3_600_000L) return null
            return CalendarWindow("$today 08:00–22:00", start, end, 30, zone)
        }
        SlotParser.english(input)?.let { spec ->
            val date = runCatching { today.plusDays(spec.dayOffset!!.toLong()) }.getOrNull() ?: return null
            val start = date.atTime(spec.part.startHour, 0).uniqueEpochMillis(zone) ?: return null
            val end = date.atTime(spec.part.endHour, 0).uniqueEpochMillis(zone) ?: return null
            if (end - start != (spec.part.endHour - spec.part.startHour) * 3_600_000L) return null
            return CalendarWindow("$date ${spec.part.startHour}:00–${spec.part.endHour}:00", start, end, spec.durationMinutes, zone)
        }
        if (timezoneCue.containsMatchIn(input)) return null
        if (TemporalSemantics.range.containsMatchIn(input)) return null
        if (Regex("今天|明天|后天").findAll(input).count() > 1) return null
        fun dayAfter(token: String): LocalDate? =
            runCatching { today.plusDays(listOf("今天", "明天", "后天").indexOf(token).toLong()) }.getOrNull()
        fun epoch(date: LocalDate, hour: Int, minute: Int): Long? =
            runCatching { date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
        val gaps = Regex("""(?:请)?(?:帮我)?(?:看看|查查|查一下|找找|找一下|找个|找)?(今天|明天|后天)(上午|下午|晚上)?(?:的)?(?:有哪(?:些|个)|什么|什么时候|几点|哪段时间|有|有没有|找个|找)?(?:连续)?(半小时|30分钟|一小时|一个小时|60分钟)?(?:的)?(?:空档|空闲时间|空闲时段|空闲|有空|时间有空)(?:吗)?[?？。]?""")
            .matchEntire(input)
        if (gaps != null && (gaps.groupValues[3].isNotEmpty() ||
            listOf("空档", "空闲时间", "空闲时段", "什么时候", "几点", "哪段时间").any(input::contains))) {
            val (day, part, duration) = gaps.destructured
            val date = dayAfter(day) ?: return null
            val (from, until) = when (part) {
                "上午" -> 8 to 12
                "下午" -> 12 to 18
                "晚上" -> 18 to 22
                else -> 8 to 22
            }
            val start = epoch(date, from, 0) ?: return null
            val end = epoch(date, until, 0) ?: return null
            if (end - start != (until - from) * 3_600_000L) return null
            val minutes = if (duration in listOf("一小时", "一个小时", "60分钟")) 60 else 30
            return CalendarWindow("$day $from:00–$until:00", start, end, minutes, zone)
        }
        if (!availability.containsMatchIn(input)) return null
        val match = clock.find(input) ?: return period.find(input)?.let {
            if (it.next() != null) return null
            val (day, part) = it.destructured
            val date = dayAfter(day) ?: return null
            val hours = when (part) {
                "上午" -> 8 to 12
                "下午" -> 12 to 18
                else -> 18 to 22
            }
            val start = epoch(date, hours.first, 0) ?: return null
            val end = epoch(date, hours.second, 0) ?: return null
            CalendarWindow("$day " + hours.first + ":00–" + hours.second + ":00",
                start, end, 0, zone)
        }
        if (match.next() != null) return null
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
        if (zone.rules.getValidOffsets(local).size != 1) return null
        val start = epoch(date, hour, minute) ?: return null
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
