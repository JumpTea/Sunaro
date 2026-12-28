// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.R
import io.sunaro.app.uiString
import io.sunaro.app.core.mail.TemporalSemantics
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Mail changes and availability queries use the same Monday-based week. */
internal data class RelativeWeekday(val day: Int, val nextWeek: Boolean) {
    fun resolve(today: LocalDate): LocalDate? {
        if (day !in 1..7) return null
        val offset = day - today.dayOfWeek.value + if (nextWeek) 7 else 0
        return if (offset < 0) null else today.plusDays(offset.toLong())
    }

    companion object {
        // Consume the entire qualifier so 上周五 and 下下周五 cannot match a valid suffix.
        const val TOKEN = """[上这本下每隔个]*(?:周|星期|礼拜)[一二三四五六日天]"""
        private val supported = Regex("""(?:下个?|这个?|本)?(?:周|星期|礼拜)[一二三四五六日天]""")

        fun parse(text: String): RelativeWeekday? {
            if (!supported.matches(text)) return null
            val day = if (text.last() == '天') 7 else "一二三四五六日".indexOf(text.last()) + 1
            return RelativeWeekday(day, text.startsWith("下"))
        }
    }
}

/** A gap or overlap is not a unique local time. Never move a skipped day to the next one. */
internal fun LocalDateTime.uniqueEpochMillis(zone: ZoneId): Long? {
    val offset = zone.rules.getValidOffsets(this).singleOrNull() ?: return null
    return runCatching { toInstant(offset).toEpochMilli() }.getOrNull()
}

internal enum class DayPart(private val labelRes: Int, val startHour: Int, val endHour: Int) {
    MORNING(R.string.ui_slot_morning, 8, 12),
    NOON(R.string.ui_slot_noon, 12, 14),
    AFTERNOON(R.string.ui_slot_afternoon, 12, 18),
    EVENING(R.string.ui_slot_evening, 18, 22),
    ALL_DAY(R.string.ui_slot_all_day, 8, 22);

    val label get() = uiString(labelRes)
}

internal sealed interface SlotSwitch {
    data object Cancel : SlotSwitch
    data object NextInWindow : SlotSwitch
    data class ChangeWindow(val spec: SlotSpec) : SlotSwitch
}

internal data class SlotQuery(
    val label: String,
    val start: Long,
    val end: Long,
    val durationMinutes: Int,
    val zone: ZoneId
) {
    fun durationLabel(): String = slotDuration(durationMinutes)
}

private fun slotDuration(durationMinutes: Int): String = when (durationMinutes) {
    30 -> uiString(R.string.ui_slot_30_minutes)
    60 -> uiString(R.string.ui_slot_1_hour)
    else -> uiString(R.string.ui_slot_minutes, durationMinutes)
}

internal data class SlotSpec(
    val dayOffset: Int? = null,
    val weekday: Int? = null,
    val nextWeek: Boolean = false,
    val monthDay: Pair<Int, Int>? = null,
    val part: DayPart = DayPart.ALL_DAY,
    val durationMinutes: Int = 60,
    val explicitDateOrDuration: Boolean = false
) {
    fun summary(): String {
        val day = when {
            dayOffset == 0 -> uiString(R.string.ui_slot_today)
            dayOffset == 1 -> uiString(R.string.ui_slot_tomorrow)
            dayOffset == 2 -> uiString(R.string.ui_slot_day_after_tomorrow)
            monthDay != null -> uiString(R.string.ui_slot_month_day, monthDay.first, monthDay.second)
            weekday != null -> uiString(
                if (nextWeek) R.string.ui_slot_next_week else R.string.ui_slot_this_week,
                WEEKDAY_LABELS.getOrNull(weekday - 1)?.let { uiString(it) }.orEmpty()
            )
            else -> uiString(R.string.ui_slot_today)
        }
        val dayPart = if (part == DayPart.ALL_DAY) day else uiString(R.string.ui_slot_day_part, day, part.label)
        val durText = slotDuration(durationMinutes)
        return "$dayPart · $durText"
    }

    fun resolve(now: Long, zone: ZoneId): SlotQuery? {
        if (durationMinutes !in 15..240) return null
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val date = when {
            dayOffset != null -> today.plusDays(dayOffset.toLong())
            monthDay != null -> {
                val (m, d) = monthDay
                val candidate = runCatching { LocalDate.of(today.year, m, d) }.getOrNull() ?: return null
                val resolved = if (candidate.isBefore(today)) {
                    val nextYear = runCatching { LocalDate.of(today.year + 1, m, d) }.getOrNull() ?: return null
                    if (nextYear.toEpochDay() - today.toEpochDay() <= 30) nextYear else return null
                } else candidate
                if (resolved.toEpochDay() - today.toEpochDay() > 30) return null
                resolved
            }
            weekday != null -> RelativeWeekday(weekday, nextWeek).resolve(today) ?: return null
            else -> today
        }

        val start = date.atTime(part.startHour, 0).uniqueEpochMillis(zone) ?: return null
        val end = date.atTime(part.endHour, 0).uniqueEpochMillis(zone) ?: return null
        if (end <= start || end <= now) return null
        if (end - start < durationMinutes * LetterPolicy.MINUTE) return null

        val dayLabel = when (date) {
            today -> uiString(R.string.ui_slot_today)
            today.plusDays(1) -> uiString(R.string.ui_slot_tomorrow)
            today.plusDays(2) -> uiString(R.string.ui_slot_day_after_tomorrow)
            else -> uiString(R.string.ui_slot_month_day, date.monthValue, date.dayOfMonth)
        }
        val dayPart = if (part == DayPart.ALL_DAY) dayLabel else uiString(R.string.ui_slot_day_part, dayLabel, part.label)
        val range = "%02d:00–%02d:00".format(part.startHour, part.endHour)
        return SlotQuery("$dayPart $range", start, end, durationMinutes, zone)
    }

    companion object {
        private val WEEKDAY_LABELS = listOf(
            R.string.ui_slot_monday,
            R.string.ui_slot_tuesday,
            R.string.ui_slot_wednesday,
            R.string.ui_slot_thursday,
            R.string.ui_slot_friday,
            R.string.ui_slot_saturday,
            R.string.ui_slot_sunday
        )
    }
}

internal object SlotParser {
    private val timezoneCue = Regex(
        """时区|北京时间|当地时间|美东时间|美西时间|东部时间|西部时间|太平洋时间|东京时间|伦敦时间|(?<![A-Za-z])(?:UTC|GMT|PST|EST|CST|JST|CET|BST)(?![A-Za-z])""",
        RegexOption.IGNORE_CASE
    )
    private val relativeDay = Regex("""今天|明天|后天""")
    private val weekdayToken = Regex(RelativeWeekday.TOKEN)
    private val monthDayToken = Regex("""(?<!\d)([0-9]{1,2})月([0-9]{1,2})[日号]""")
    private val unsupportedDate = Regex("""大后天|昨天|前天|\d年|\d月|[上下这本每隔]个?(?:周|星期|礼拜)|(?:周|星期|礼拜)[末0-9]""")
    private val partToken = Regex("""上午|早上|清晨|中午|下午|晚上|傍晚""")
    private val durationToken = Regex("""[+\-0-9.零一二三四五六七八九十百两半]+(?:个半?)?(?:分钟|小时|刻钟)半?""")
    private val durationUnit = Regex("""分钟|小时|刻钟""")
    private val changePrefix = Regex("""^(?:请)?(?:帮我)?(?:换成|换到|改到|改为|改成|换|找)(.+)$""")

    private val cancelSet = setOf(
        "取消后续", "不用找空档了", "不用安排了", "先不安排", "算了", "不用了", "不找了", "取消安排"
    )
    private val nextSet = setOf(
        "换时间", "换个时间", "换一个时间", "下一个时间", "换个空档", "再找一个", "换一下"
    )

    private fun durationMinutes(token: String): Int? = when (token) {
        "一刻钟", "十五分钟" -> 15
        "半小时", "半个小时", "三十分钟" -> 30
        "四十五分钟" -> 45
        "一小时", "一个小时" -> 60
        "一个半小时", "1个半小时", "1.5小时" -> 90
        "两小时", "两个小时", "二小时" -> 120
        "三小时", "三个小时" -> 180
        "四小时", "四个小时" -> 240
        else -> when {
            token.endsWith("分钟") -> token.removeSuffix("分钟").toIntOrNull()?.takeIf { it in 15..240 }
            token.endsWith("小时") -> token.removeSuffix("小时").removeSuffix("个")
                .toIntOrNull()?.takeIf { it in 1..4 }?.times(60)
            else -> null
        }
    }

    private val englishSlot = Regex(
        """(?i)(?:please +)?(?:am +i +free|when +am +i +free|find +(?:an? +)?""" +
            """(?:([1-9][0-9]{0,2})[ -]?(minutes?|mins?|hours?|hrs?) +)?(?:free +)?slot) +""" +
            """(today|tomorrow)(?: +(morning|afternoon|evening))?[?.!]?"""
    )

    internal fun english(input: String): SlotSpec? {
        if (input.length > 120 || input.any(Char::isISOControl)) return null
        val (count, unit, day, period) = englishSlot.matchEntire(input.trim().lowercase())?.destructured ?: return null
        val minutes = (count.toIntOrNull() ?: 30) * if (unit.startsWith('h')) 60 else 1
        if (minutes !in 15..240) return null
        val part = when (period) {
            "morning" -> DayPart.MORNING
            "afternoon" -> DayPart.AFTERNOON
            "evening" -> DayPart.EVENING
            else -> DayPart.ALL_DAY
        }
        return SlotSpec(dayOffset = if (day == "today") 0 else 1, part = part,
            durationMinutes = minutes, explicitDateOrDuration = true)
    }

    private fun parseCore(input: String, requireExplicit: Boolean): SlotSpec? {
        val raw = input.trim()
        if (raw.isEmpty() || raw.length > 120) return null
        english(input)?.let { return it }
        if (raw.startsWith("find ", true) || raw.startsWith("am i free", true) ||
            raw.startsWith("when am i", true) || raw.startsWith("please find", true)) return null
        val text = raw.replace(" ", "")
        if (timezoneCue.containsMatchIn(text) || TemporalSemantics.range.containsMatchIn(text)) return null

        val relMatches = relativeDay.findAll(text).toList()
        val weekMatches = weekdayToken.findAll(text).toList()
        val mdMatches = monthDayToken.findAll(text).toList()
        val totalDateTokens = relMatches.size + weekMatches.size + mdMatches.size
        if (totalDateTokens > 1) return null
        // A weekday numeral is part of the date, not a prefix of the duration (周五一小时).
        val withoutDate = text.replace(weekdayToken, " ").replace(monthDayToken, " ")
        if (unsupportedDate.containsMatchIn(withoutDate)) return null

        var dayOffset: Int? = null
        var weekday: Int? = null
        var nextWeek = false
        var monthDay: Pair<Int, Int>? = null
        if (relMatches.size == 1) {
            dayOffset = when (relMatches.single().value) {
                "今天" -> 0
                "明天" -> 1
                "后天" -> 2
                else -> return null
            }
        } else if (weekMatches.size == 1) {
            val day = RelativeWeekday.parse(weekMatches.single().value) ?: return null
            nextWeek = day.nextWeek
            weekday = day.day
        } else if (mdMatches.size == 1) {
            val (mStr, dStr) = mdMatches.single().destructured
            val m = mStr.toIntOrNull() ?: return null
            val d = dStr.toIntOrNull() ?: return null
            if (m !in 1..12 || d !in 1..31) return null
            monthDay = m to d
        }

        val partMatches = partToken.findAll(text).toList()
        if (partMatches.size > 1) return null
        val part = when (partMatches.singleOrNull()?.value) {
            "上午", "早上", "清晨" -> DayPart.MORNING
            "中午" -> DayPart.NOON
            "下午" -> DayPart.AFTERNOON
            "晚上", "傍晚" -> DayPart.EVENING
            null -> DayPart.ALL_DAY
            else -> return null
        }

        val duration = if (durationUnit.containsMatchIn(withoutDate)) {
            if (durationUnit.findAll(withoutDate).count() != 1) return null
            val token = durationToken.find(withoutDate)?.value ?: return null
            durationMinutes(token) ?: return null
        } else null

        val explicit = totalDateTokens > 0 || part != DayPart.ALL_DAY || duration != null
        if (requireExplicit && !explicit) return null
        return SlotSpec(
            dayOffset = dayOffset,
            weekday = weekday,
            nextWeek = nextWeek,
            monthDay = monthDay,
            part = part,
            durationMinutes = duration ?: 60,
            explicitDateOrDuration = explicit
        )
    }

    fun parseExplicit(text: String): SlotSpec? = parseCore(text, requireExplicit = true)

    fun parseOrDefault(text: String): SlotSpec? = parseCore(text, requireExplicit = false)

    fun parseSwitchCommand(input: String): SlotSwitch? {
        val text = input.trim().take(120).replace(" ", "").trimEnd('。', '！', '!', '，', ',')
        if (text.isEmpty()) return null
        if (text in cancelSet) return SlotSwitch.Cancel
        if (text in nextSet) return SlotSwitch.NextInWindow
        val rest = changePrefix.matchEntire(text)?.groupValues?.get(1) ?: return null
        val spec = parseExplicit(rest) ?: return null
        return SlotSwitch.ChangeWindow(spec)
    }
}
