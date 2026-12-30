// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Only direct user drafts enter this parser. A match is an editable proposal, never an action. */
internal data class NimErrand(
    val kind: TaskKind,
    val text: String = "",
    val whenAt: Long? = null,
    val repeat: Int = 0
) {
    fun proposal(now: Long): AgentTaskState? {
        val goal = if (kind == TaskKind.CHECKLIST) items(text).joinToString("\n") else text.trim()
        if (goal.isBlank() || goal.length > 600 || repeat !in setOf(0, 1, 7) ||
            kind == TaskKind.DRAFT || goal.any { it.isISOControl() && it !in "\n\r\t" }) return null
        val due = whenAt ?: now.takeIf { kind == TaskKind.CHECKLIST } ?: return null
        if (due < now || due <= 0 || kind == TaskKind.CHECKLIST && repeat != 0) return null
        return AgentTaskState(goal, kind, due, repeatDays = repeat)
    }

    companion object {
        private val separate = Regex("[，、,；;\\n\\r]+")
        private val check = Regex("^(?:请|麻烦)?(?:帮我)?(?:列|做|写|记|建|整理)?(?:一?[个份张])?(?:购物|出门|待办|行李)?清单[\\s：:,，]*")
        private val reminder = Regex("提醒我一下|提醒(?:一下)?我|提醒下我|提醒一下|叫我")
        private val cautious = Regex("别提醒|不(?:要|用|想|必|需要)提醒|忘了提醒|取消提醒|不要叫我|[?？]|如果|假如|例如|比如|为什么|怎么|能否")
        private val polite = Regex("^(?:请你?|麻烦你帮我|麻烦你?|帮我)?(?:在)?")
        private const val NUMBER = "[0-9零〇一二三四五六七八九十两]{1,4}"
        private val relative = Regex("^($NUMBER|半)(?:个)?(分钟|小时|分|天)(?:以|之)?后")
        private val dayClock = Regex("^(今天|明天|明早|明晚|今晚|今早|后天|每天)?(凌晨|早上|上午|中午|下午|傍晚|晚上)?" +
            "($NUMBER)(?:点(?:钟)?(半|$NUMBER)?(?:分)?|[:：]([0-9]{1,2}))")
        private val scheduleOnly = Regex("^(?:[0-9零〇一二三四五六七八九十两]|今晚|今早|明天|明晚|明早|今天|后天|每天|每周|下周|周|星期|上午|下午|中午|傍晚|晚上|等下|过会|稍后|半小时)")
        private val digits = "零一二三四五六七八九"
        private val leadTime = Regex(
            "^(?:半个?小时|($NUMBER)(?:个半小时|个?小时(?:(半)|($NUMBER)分钟?)?)|($NUMBER)分钟?)$"
        )
        private val event = Regex("出发|出门|开会|面试|上课|考试|登机|起飞|开车|发车|开场|开演|开播")
        private val advanceAmount = Regex("提前(?:$NUMBER|半|一会|几|多久)")

        fun items(text: String): List<String> =
            DraftProtocol.pendingItems(text.replace(separate, "\n"))

        fun tomorrowMorning(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
            runCatching {
                Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(1)
                    .atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
            }.getOrNull()?.takeIf { it > 0L } ?: Long.MAX_VALUE

        private val englishReminder = Regex(
            """(?i)(?:please +)?remind +me +in +([1-9][0-9]{0,4}) +(mins?|minutes?|hrs?|hours?|days?) +to +(.+)"""
        )
        private val englishList = Regex("""(?i)(?:please +)?(?:create|make|add) +(?:a +)?(?:checklist|to-?do list) *: *(.+)""")
        private val wake = Regex(
            """(?:请)?(?:帮我)?((?:明早|(?:今天|明天|后天|每天)(?:早上|上午|晚上|下午))""" +
                """(?:0?[1-9]|1[01]|[一二两三四五六七八九]|十一?)(?:点(?:半|[0-5]?[0-9]分)?|[:：][0-5][0-9]))""" +
                """(?:叫我起床|叫醒我)[。！!]?"""
        )
        private val englishWake = Regex(
            """(?i)(?:please +)?wake +me +up +(today|tomorrow) +at +(0?[1-9]|1[0-2])(?::([0-5][0-9]))? *(am|pm)[.!]?"""
        )

        /** A dated wake-up uses the existing reviewable reminder. Clock handoffs only carry a time of day. */
        fun wakeUp(text: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): NimErrand? {
            if (!text.isDirectRequest()) return null
            val user = text.trim()
            val english = englishWake.matchEntire(user)
            val moment = if (english == null) {
                wake.matchEntire(user.replace(" ", ""))?.groupValues?.get(1) ?: return null
            } else {
                val (day, hour, minute, period) = english.destructured
                val h = hour.toInt() % 12 + if (period.equals("pm", true)) 12 else 0
                (if (day.equals("tomorrow", true)) "明天" else "今天") + h + ":" + minute.ifEmpty { "00" }
            }
            val due = findTime(moment, now, zone)?.takeIf { it.length == moment.length } ?: return null
            return NimErrand(TaskKind.REMINDER, if (english == null) "起床" else "Wake up", due.at, due.repeat)
        }

        fun from(text: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): NimErrand? {
            val user = text.trim()
            if (user.isEmpty() || user.length > 600 || cautious.containsMatchIn(user)) return null
            if (englishWake.matches(user) || "叫醒我" in user || "叫我起床" in user) return wakeUp(text, now, zone)
            if (text.length <= 600 && !text.any(LetterPolicy::unsafeChar) && LetterPolicy.wellFormed(text)) {
                englishReminder.matchEntire(user)?.destructured?.let { (count, unit, action) ->
                    if (LetterPolicy.sensitive(action) || Regex("""(?i)\b(?:remind me|if|unless|instead)\b""").containsMatchIn(action)) return null
                    val minutes = count.toInt() * when (unit.lowercase().first()) {
                        'd' -> 1440
                        'h' -> 60
                        else -> 1
                    }
                    if (minutes !in 1..31 * 1440) return null
                    val due = runCatching { Math.addExact(now, minutes * LetterPolicy.MINUTE) }.getOrNull() ?: return null
                    return NimErrand(TaskKind.REMINDER, action.trim(), due)
                }
                englishList.matchEntire(user)?.let {
                    val items = it.groupValues[1].trim()
                    if (items.isBlank() || LetterPolicy.sensitive(items)) return null
                    return NimErrand(TaskKind.CHECKLIST, items)
                }
            }
            val list = check.find(user)
            if (list != null) {
                val items = user.drop(list.value.length).trim()
                if ("待办清单" in list.value && (items.isEmpty() || !text.isDirectRequest())) return null
                return NimErrand(TaskKind.CHECKLIST, items)
            }
            val cleaned = user.replaceFirst(polite, "").trim()
            val intent = reminder.find(cleaned) ?: return null
            if (intent.value == "叫我" && !text.isDirectRequest()) return null
            val before = cleaned.take(intent.range.first).trimEnd('，', ',', ' ')
            val after = cleaned.drop(intent.range.last + 1).trimStart('：', ':', '，', ',', ' ')
            if (before.startsWith("提前")) {
                val schedule = after.trimEnd('。', '！', '!') + before
                return advanceReminder(schedule.replace(" ", ""), "", now, zone)
                    ?: NimErrand(TaskKind.REMINDER, user)
            }
            if (before.isNotEmpty() && !scheduleOnly.containsMatchIn(before) && !before.startsWith("半个小时")) return null
            val schedule = (before.ifEmpty { after }).replace(" ", "")
            if ("提前" in schedule && (before.isNotEmpty() || isAdvanceRequest(schedule))) {
                return advanceReminder(schedule, if (before.isEmpty()) "" else after, now, zone)
                    ?: NimErrand(TaskKind.REMINDER, user)
            }
            val time = findTime(schedule, now, zone)
            if (time == null || before.isNotEmpty() && time.length != schedule.length) {
                // Never guess an ambiguous time or silently roll an expired time forward.
                return NimErrand(TaskKind.REMINDER, if (before.isEmpty()) after else cleaned)
            }
            val action = if (before.isNotEmpty()) after else {
                var consumed = 0
                after.dropWhile { it == ' ' || ++consumed <= time.length }
                    .trimStart('：', ':', '，', ',', ' ')
            }
            return NimErrand(TaskKind.REMINDER, action, time.at, time.repeat)
        }

        private data class Parsed(val length: Int, val at: Long, val repeat: Int = 0)

        private fun isAdvanceRequest(schedule: String): Boolean {
            // In “提醒我九点提前交作业”, 提前 belongs to the action.
            val clock = dayClock.find(schedule)?.value ?: return true
            return !schedule.startsWith("提前", clock.length) || advanceAmount.containsMatchIn(schedule)
        }

        // Resolve one explicit event into one reminder. Never fall back to the event time.
        private fun advanceReminder(
            schedule: String, after: String, now: Long, zone: ZoneId
        ): NimErrand? {
            val clock = dayClock.find(schedule)?.value ?: return null
            val anchor = findTime(clock, now, zone)?.takeIf { it.repeat == 0 } ?: return null
            val subject = schedule.substring(clock.length).substringBefore("提前").removeSuffix("，").removeSuffix(",")
            if (subject.isNotEmpty() && !event.matches(subject)) return null
            val duration = schedule.substringAfter("提前").trimEnd('。', '！', '!')
            val offset = leadMinutes(duration)?.takeIf { it in 1..1440 } ?: return null
            val due = runCatching {
                Math.subtractExact(anchor.at, offset * LetterPolicy.MINUTE)
            }.getOrNull() ?: return null
            val local = Instant.ofEpochMilli(due).atZone(zone).toLocalDateTime()
            if (due <= now || epoch(local, zone) != due) return null
            val action = after.trimEnd('。', '！', '!')
            if (reminder.containsMatchIn(action) || "提前" in action) return null
            val goal = action.ifBlank {
                if (subject.isEmpty()) return null
                // Relative words like "tomorrow" go stale by the time the reminder is delivered.
                val at = Instant.ofEpochMilli(anchor.at).atZone(zone)
                at.format(DateTimeFormatter.ofPattern("MM-dd HH:mm")) + " " + subject
            }
            return NimErrand(TaskKind.REMINDER, goal, due)
        }

        internal fun leadMinutes(duration: String): Int? {
            val match = leadTime.matchEntire(duration) ?: return null
            val (hours, half, extra, minutes) = match.destructured
            return when {
                duration.startsWith("半") -> 30
                minutes.isNotEmpty() -> minutes.toCount() ?: return null
                else -> {
                    val h = hours.toCount()?.takeIf { it > 0 } ?: return null
                    val m = when {
                        half.isNotEmpty() || duration.endsWith("个半小时") -> 30
                        extra.isEmpty() -> 0
                        else -> extra.toCount()?.takeIf { it in 0..59 } ?: return null
                    }
                    h * 60 + m
                }
            }
        }

        private fun findTime(value: String, now: Long, zone: ZoneId): Parsed? {
            relative.find(value)?.let { match ->
                val (number, unit) = match.destructured
                val minutes = if (number == "半" && unit == "小时") 30 else {
                    val count = number.toCount() ?: return null
                    count * when (unit) { "天" -> 1440; "小时" -> 60; else -> 1 }
                }
                if (minutes !in 1..31 * 1440) return null
                val at = runCatching {
                    Math.addExact(now, minutes * LetterPolicy.MINUTE)
                }.getOrNull() ?: return null
                return Parsed(match.value.length, at)
            }
            val match = dayClock.find(value) ?: return null
            val (day, part, hours, minutes, digital) = match.destructured
            val hour = hours.toCount() ?: return null
            val minute = when {
                digital.isNotEmpty() -> digital.toInt()
                minutes == "半" -> 30
                minutes.isEmpty() -> 0
                else -> minutes.toCount() ?: return null
            }
            if (hour !in 0..23 || minute !in 0..59) return null
            val pm = day in setOf("今晚", "明晚") || part in setOf("下午", "晚上", "傍晚", "中午")
            val am = day in setOf("今早", "明早") || part in setOf("凌晨", "早上", "上午")
            if (pm && am || (am && hour > 12) || (pm && hour == 0)) return null
            val h = when {
                am && hour == 12 -> 0
                part == "中午" && hour == 11 -> 11
                pm && hour < 12 -> hour + 12
                else -> hour
            }
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val date = when (day) {
                "明天", "明早", "明晚" -> today.plusDays(1)
                "后天" -> today.plusDays(2)
                else -> today
            }
            var local = date.atTime(h, minute)
            if (day == "每天" && epoch(local, zone)?.let { it <= now } == true) local = local.plusDays(1)
            val time = epoch(local, zone) ?: return null
            if (time <= now) return null
            return Parsed(match.value.length, time, if (day == "每天") 1 else 0)
        }

        private fun epoch(local: LocalDateTime, zone: ZoneId): Long? = runCatching {
            zone.rules.getValidOffsets(local).singleOrNull()?.let { local.toInstant(it).toEpochMilli() }
        }.getOrNull()

        private fun String.toCount(): Int? {
            toIntOrNull()?.let { return it }
            val raw = replace('两', '二').replace('〇', '零')
            if ('十' !in raw) return raw.map { digits.indexOf(it).takeIf { digit -> digit >= 0 } ?: return null }
                .joinToString("").toIntOrNull()
            val pieces = raw.split('十')
            if (pieces.size != 2 || pieces.any { it.length > 1 }) return null
            val tens = if (pieces.first().isEmpty()) 1 else digits.indexOf(pieces.first())
            val ones = if (pieces.last().isEmpty()) 0 else digits.indexOf(pieces.last())
            return (tens * 10 + ones).takeIf { tens > 0 && ones >= 0 }
        }
    }
}
