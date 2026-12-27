// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.mail.TemporalSemantics
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

internal enum class DayPart(val label: String, val startHour: Int, val endHour: Int) {
    MORNING("上午", 8, 12),
    NOON("中午", 12, 14),
    AFTERNOON("下午", 12, 18),
    EVENING("晚上", 18, 22),
    ALL_DAY("全天", 8, 22)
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
    fun durationLabel(): String = when (durationMinutes) {
        30 -> "半小时"
        60 -> "一小时"
        else -> "${durationMinutes} 分钟"
    }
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
            dayOffset == 0 -> "今天"
            dayOffset == 1 -> "明天"
            dayOffset == 2 -> "后天"
            monthDay != null -> "${monthDay.first}月${monthDay.second}日"
            weekday != null -> (if (nextWeek) "下周" else "本周") + WEEKDAY_LABELS.getOrNull(weekday - 1).orEmpty()
            else -> "今天"
        }
        val partText = if (part == DayPart.ALL_DAY) "" else part.label
        val durText = when (durationMinutes) {
            30 -> "半小时"
            60 -> "一小时"
            else -> "${durationMinutes} 分钟"
        }
        return "$day$partText · $durText"
    }

    fun resolve(now: Long, zone: ZoneId): SlotQuery? {
        if (durationMinutes !in 15..240) return null
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val date = when {
            dayOffset != null -> runCatching { today.plusDays((dayOffset as Int).toLong()) }.getOrNull()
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
            weekday != null -> {
                val thisMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                val target = if (nextWeek) {
                    thisMonday.plusWeeks(1).plusDays(((weekday as Int) - 1).toLong())
                } else {
                    val candidate = thisMonday.plusDays(((weekday as Int) - 1).toLong())
                    // Never silently roll a past weekday into next week.
                    if (candidate.isBefore(today)) return null else candidate
                }
                target
            }
            else -> today
        } ?: return null

        val start = runCatching { date.atTime(part.startHour, 0).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
            ?: return null
        val end = runCatching { date.atTime(part.endHour, 0).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
            ?: return null
        if (end <= start || end <= now) return null
        if (end - start < durationMinutes * LetterPolicy.MINUTE) return null

        val dayLabel = when (date) {
            today -> "今天"
            today.plusDays(1) -> "明天"
            today.plusDays(2) -> "后天"
            else -> "${date.monthValue}月${date.dayOfMonth}日"
        }
        val partLabel = if (part == DayPart.ALL_DAY) " " else "${part.label} "
        val range = "%02d:00–%02d:00".format(part.startHour, part.endHour)
        return SlotQuery("$dayLabel$partLabel$range", start, end, durationMinutes, zone)
    }

    companion object {
        private val WEEKDAY_LABELS = listOf("一", "二", "三", "四", "五", "六", "日")
    }
}

internal object SlotParser {
    private val timezoneCue = Regex(
        """时区|北京时间|当地时间|美东时间|美西时间|东部时间|西部时间|太平洋时间|东京时间|伦敦时间|(?<![A-Za-z])(?:UTC|GMT|PST|EST|CST|JST|CET|BST)(?![A-Za-z])""",
        RegexOption.IGNORE_CASE
    )
    private val relativeDay = Regex("""今天|明天|后天""")
    private val weekdayToken = Regex("""(下|这|本)?(?:周|星期|礼拜)([一二三四五六日天])""")
    private val monthDayToken = Regex("""([0-9]{1,2})月([0-9]{1,2})[日号]""")
    private val partToken = Regex("""上午|早上|清晨|中午|下午|晚上|傍晚""")
    private val numericMinutes = Regex("""([0-9]{1,4})分钟""")
    private val numericHours = Regex("""([0-9]{1,2})个?小时""")
    private val changePrefix = Regex("""^(?:请)?(?:帮我)?(?:换成|换到|改到|改为|改成|换|找)(.+)$""")

    private val cancelSet = setOf(
        "取消后续", "不用找空档了", "不用安排了", "先不安排", "算了", "不用了", "不找了", "取消安排"
    )
    private val nextSet = setOf(
        "换时间", "换个时间", "换一个时间", "下一个时间", "换个空档", "再找一个", "换一下"
    )

    private fun weekdayOf(ch: String): Int? = when (ch) {
        "一" -> 1
        "二" -> 2
        "三" -> 3
        "四" -> 4
        "五" -> 5
        "六" -> 6
        "日", "天" -> 7
        else -> null
    }

    private fun parseDuration(text: String): Pair<Int?, Boolean> {
        // Returns (minutes, invalidDurationFound)
        when {
            "一刻钟" in text || "15分钟" in text || "十五分钟" in text -> return 15 to false
            "一个半小时" in text || "1个半小时" in text || "1.5小时" in text || "90分钟" in text -> return 90 to false
            "半小时" in text || "半个小时" in text || "30分钟" in text || "三十分钟" in text -> return 30 to false
            "45分钟" in text || "四十五分钟" in text -> return 45 to false
            "两小时" in text || "两个小时" in text || "2小时" in text || "2个小时" in text || "120分钟" in text ->
                return 120 to false
            "一小时" in text || "一个小时" in text || "1小时" in text || "1个小时" in text || "60分钟" in text ->
                return 60 to false
        }
        numericMinutes.find(text)?.let { match ->
            val m = match.groupValues[1].toIntOrNull() ?: return null to true
            return if (m in 15..240) m to false else null to true
        }
        numericHours.find(text)?.let { match ->
            val h = match.groupValues[1].toIntOrNull() ?: return null to true
            return if (h in 1..4) (h * 60) to false else null to true
        }
        return null to false
    }

    private fun parseCore(input: String, requireExplicit: Boolean): SlotSpec? {
        val raw = input.trim()
        if (raw.isEmpty() || raw.length > 120) return null
        val text = raw.replace(" ", "")
        if (timezoneCue.containsMatchIn(text) || TemporalSemantics.range.containsMatchIn(text)) return null

        val relMatches = relativeDay.findAll(text).toList()
        val weekMatches = weekdayToken.findAll(text).toList()
        val mdMatches = monthDayToken.findAll(text).toList()
        val totalDateTokens = relMatches.size + weekMatches.size + mdMatches.size
        if (totalDateTokens > 1) return null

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
            val (prefix, dayChar) = weekMatches.single().destructured
            nextWeek = prefix == "下"
            weekday = weekdayOf(dayChar) ?: return null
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

        val (duration, invalidDuration) = parseDuration(text)
        if (invalidDuration) return null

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
