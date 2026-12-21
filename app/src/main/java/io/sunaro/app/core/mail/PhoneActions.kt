// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import android.provider.AlarmClock
import io.sunaro.app.core.hub.BusySlot
import io.sunaro.app.core.letters.AppStep
import io.sunaro.app.core.letters.NimTool
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Only direct requests may supply a destination. Never accept an arbitrary URI or package. */
internal sealed class PhoneAction(val label: String, val detail: String, val result: String) {
    class Map(val place: String) : PhoneAction("地图", place, "已交给地图查找")
    class Timer(val seconds: Int, duration: String) : PhoneAction("计时器", duration, "已交给时钟，请在那里查看计时状态")
    class Draft(val step: AppStep, label: String, detail: String) :
        PhoneAction(label, detail, when (step.tool) {
            NimTool.PHONE -> "已打开拨号盘，尚未拨出"
            NimTool.CALENDAR -> "已打开日历草稿，请在日历里保存"
            else -> "已打开草稿，请在应用里发送"
        })

    fun intent(): Intent = when (this) {
        is Map -> Intent(Intent.ACTION_VIEW, ("geo:0,0?q=" + Uri.encode(place)).toUri())
        is Timer -> Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds).putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        is Draft -> step.intent()
    }

    companion object {
        private val prefix = Regex("""^(?:(?:请|麻烦你?|帮我|给我|帮忙)\s*)+""")
        private val cancelled = Regex("""^(?:不要|不用|别再|别(?!的)|取消|勿|请勿|无需|不需要|不想|算了)""")
        private val control = Regex("""[\p{Cc}\p{Cf}]""")

        // Atomic keyword group: a bare command such as 地图搜索 must fail instead of backtracking to 地图搜 + 索.
        private val map = Regex(
            """(?>(?:打开|用|查一下|查查|查|看看|看一下)?(?:高德|百度|腾讯|系统)?地图""" +
            """(?:搜索|搜一下|搜搜|搜|查找|查一下|查查|查|找一下|找)?""" +
            """|在地图上(?:搜索|搜一下|搜搜|搜|查找|找一下|找)?""" +
            """|导航到|导航去|带我去|带我到""" +
            """|(?:搜一下|搜搜|搜|找一下|找找|找|查一下|查查)(?=附近|周围|周边))""" +
            """[：:\s]*(.{1,80})"""
        )

        private val dial = Regex(
            """^(?:(?:打开拨号盘|拨号|拨打|呼叫|打(?:个)?电话给?|打)|拨(?!号))\s*(\+?[0-9]{3,15})$""" +
            """|^给\s*(\+?[0-9]{3,15})\s*(?:打(?:个)?电话|拨电话|呼叫)$"""
        )

        // Order A: 发[个/条]短信给 10086 ...; Order B: 给 10086 发[个/条]短信 ...
        private val smsOutgoing = Regex("""^(?:发(?:个|条|封)?)?短信(?:给)?\s*(\+?[0-9]{3,15})(.*)$""")
        private val smsIncoming = Regex(
            """^给\s*(\+?[0-9]{3,15})\s*(?:发(?:个|条|封)?|写(?:个|条)?)?短信(.*)$"""
        )
        private val smsSeparator = Regex("""^[，,：:\s]+""")
        private val smsSpeech = Regex("""^(?:说(?:一下)?|内容是?|内容|写(?:的是)?)\s*[：:]?\s*""")

        private val event = Regex(
            """(?:添加日程|安排日程|新建日程|创建日程|添加到日历|日历添加|加个日程|加日程|记一下日程|记个日程|安排|预约|约)[：:\s]*""" +
            """((?:今天|明天|后天)(?:上午|下午|晚上|早上|中午)""" +
            """(?:\d{1,2}|十[一二]?|[一二三四五六七八九两])(?:[点时](?:半|一刻|[0-5]?\d分|[零〇一二两三四五六七八九十]{1,3}分)?|[:：][0-5]\d))""" +
            """[，,:：\s]*(.{1,80})"""
        )
        private val ambiguousHour = Regex("""(?:晚上|上午|早上|下午)(?:十二|12)""")
        private val clockValue = """(?:\d{1,2}|十[一二]?|[一二三四五六七八九两])"""
        private val anotherTime = Regex(
            """今天|明天|后天|今晚|明早|明晚""" +
            """|(?:上午|中午|下午|晚上|早上|凌晨|傍晚)\s*$clockValue\s*(?:[点时]|[:：])""" +
            """|$clockValue\s*[点时]""" +
            """|\d{1,2}[:：]\d{2}""" +
            """|$clockValue\s*(?:分钟|小时|秒钟?)""" +
            """|^(?:半|分|到|至|改|或|和|[0-9])"""
        )

        private val durationPart = Regex(
            """^(\d+(?:\.\d+)?|[零〇一二两三四五六七八九十百]+)(?:个)?(小时|钟头|分钟|分|秒钟|秒)"""
        )
        private val zhDigits = mapOf(
            '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3,
            '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
        )

        fun parse(input: String, now: Long, zone: ZoneId): PhoneAction? {
            if (input.length !in 2..600 || control.containsMatchIn(input) || MailIntake.blocked(input) != null) return null
            val command = input.trim().replaceFirst(prefix, "").trim()
            if (command.isEmpty() || cancelled.containsMatchIn(command)) return null
            parseSms(command)?.let { return it }
            command.trimEnd('。').let { cleaned ->
                parseDial(cleaned)?.let { return it }
                parseMap(cleaned)?.let { return it }
            }
            parseTimer(command)?.let { return it }
            parseEvent(command, now, zone)?.let { return it }
            return null
        }

        private fun parseSms(command: String): PhoneAction? {
            val (to, tail) = smsOutgoing.matchEntire(command)?.let { it.groupValues[1] to it.groupValues[2] }
                ?: smsIncoming.matchEntire(command)?.let { it.groupValues[1] to it.groupValues[2] }
                ?: return null
            val body = smsBody(tail) ?: return null
            val step = AppStep(NimTool.SMS, to, body)
            return if (step.valid()) Draft(step, "短信", "$to\n" + step.text) else null
        }

        /** Only the boundary between the number/keyword and the body is structural; body words and punctuation are kept. */
        private fun smsBody(tail: String): String? {
            val sep = smsSeparator.find(tail)?.value.orEmpty()
            var rest = tail.substring(sep.length)
            val speech = smsSpeech.find(rest)
            if (sep.isEmpty() && speech == null) return null
            if (speech != null) rest = rest.substring(speech.value.length)
            return rest.trim().takeIf { it.length in 1..500 }
        }

        private fun parseDial(command: String): PhoneAction? {
            val match = dial.matchEntire(command) ?: return null
            val to = match.groupValues[1].ifEmpty { match.groupValues[2] }
            val step = AppStep(NimTool.PHONE, to, "")
            return if (step.valid()) Draft(step, "电话", to) else null
        }

        private fun parseMap(command: String): PhoneAction? {
            val match = map.matchEntire(command) ?: return null
            val query = match.groupValues[1].trim()
            if (query.isEmpty() || query.all { it.isWhitespace() || it in "。.,，、!！?？:：;；" }) return null
            if (query.first() in ":： " || "://" in command || query.startsWith("//")) return null
            return Map(query)
        }

        private fun parseTimer(command: String): PhoneAction? {
            val s = trimTimerTail(command)
            if (s.isEmpty()) return null
            val start = listOf("倒计时", "计时器", "计时").firstOrNull { s.startsWith(it) }
            if (start != null) {
                var rest = s.removePrefix(start).trim()
                listOf("的倒计时", "的计时器", "的计时", "倒计时", "计时器", "计时")
                    .firstOrNull { rest.length > it.length && rest.endsWith(it) }
                    ?.let { rest = rest.removeSuffix(it).trim() }
                val (seconds, label) = parseDuration(rest) ?: return null
                return Timer(seconds, label)
            }
            val verb = listOf("设置", "设定", "开启", "启动", "开始", "设", "定", "开").firstOrNull { s.startsWith(it) }
                ?: return null
            var rest = s.removePrefix(verb).trim()
            if (rest.startsWith("一个")) rest = rest.removePrefix("一个").trimStart()
            else if (rest.startsWith("个")) rest = rest.removePrefix("个").trimStart()
            val suffix = listOf("的倒计时", "的计时器", "的计时", "倒计时", "计时器", "计时")
                .firstOrNull { rest.length > it.length && rest.endsWith(it) } ?: return null
            val (seconds, label) = parseDuration(rest.removeSuffix(suffix).trim()) ?: return null
            return Timer(seconds, label)
        }

        private fun trimTimerTail(input: String): String {
            var s = input.trim().trimEnd('。', '.', '！', '!').trim()
            while (true) {
                val tail = listOf("谢谢", "一下", "吧").firstOrNull { s.endsWith(it) } ?: break
                s = s.removeSuffix(tail).trim().trimEnd('。', '.', '！', '!', '，', ',', ' ').trim()
            }
            return s
        }

        private fun parseDuration(raw: String): Pair<Int, String>? {
            val compact = raw.trim().replace(Regex("""\s+"""), "").replace('．', '.')
            if (compact.isEmpty()) return null
            val label = raw.trim()
            val halfHour = Regex("""^(.+?)个半(?:小时|钟头)$""").matchEntire(compact)
            val seconds = when {
                compact == "一刻钟" -> 15.0 * 60
                compact == "半小时" || compact == "半个小时" || compact == "半个钟头" -> 30.0 * 60
                halfHour != null -> {
                    val hours = countValue(halfHour.groupValues[1]) ?: return null
                    (hours * 60.0 + 30.0) * 60.0
                }
                else -> {
                    var rest = compact
                    var total = 0.0
                    while (rest.isNotEmpty()) {
                        val part = durationPart.find(rest) ?: return null
                        val value = countValue(part.groupValues[1]) ?: return null
                        val factor = when (part.groupValues[2]) {
                            "小时", "钟头" -> 3600.0
                            "分钟", "分" -> 60.0
                            else -> 1.0
                        }
                        total += value * factor
                        rest = rest.drop(part.value.length)
                    }
                    total
                }
            }
            if (!seconds.isFinite() || seconds <= 0) return null
            val whole = seconds.toLong()
            if (whole.toDouble() != seconds || whole !in 1..86400) return null
            return whole.toInt() to label
        }

        private fun countValue(raw: String): Double? {
            raw.toDoubleOrNull()?.let { return it }
            val s = raw.replace('两', '二').replace('〇', '零')
            if (s.isEmpty()) return null
            var total = 0L
            var digit: Int? = null
            var lastUnit = Int.MAX_VALUE
            var zero = false
            for (c in s) {
                when {
                    c == '零' -> {
                        if (digit != null || zero) return null
                        zero = true
                    }
                    c in zhDigits && zhDigits[c] != 0 -> {
                        if (digit != null) return null
                        digit = zhDigits[c]
                        zero = false
                    }
                    c == '十' || c == '百' -> {
                        if (zero) return null
                        val unit = if (c == '十') 10 else 100
                        if (unit >= lastUnit) return null
                        val d = digit ?: 1
                        total += d.toLong() * unit
                        digit = null
                        lastUnit = unit
                    }
                    else -> return null
                }
            }
            if (zero) return null
            total += (digit ?: 0).toLong()
            return total.toDouble()
        }

        private fun parseEvent(command: String, now: Long, zone: ZoneId): PhoneAction? {
            val match = event.matchEntire(command) ?: return null
            val moment = match.groupValues[1]
            val title = match.groupValues[2].trim().trimEnd('。')
            if (title.isBlank() || anotherTime.containsMatchIn(title) || ambiguousHour.containsMatchIn(moment)) return null
            val today = runCatching { Instant.ofEpochMilli(now).atZone(zone).toLocalDate() }.getOrNull() ?: return null
            val start = NimConnectors.window(moment + "有空吗", today, zone)?.start ?: return null
            if (start <= now) return null
            val step = AppStep(NimTool.CALENDAR, "", title, start)
            return if (step.valid()) Draft(step, "日历", "$moment · $title") else null
        }
    }
}

internal object DayBrief {
    fun requested(text: String) = text.trim().trimEnd('？', '?', '。') in setOf(
        "今日简报", "今天的简报", "早间简报", "今天有什么要处理", "今天有什么要处理的", "今天要忙什么",
        "今天有什么安排", "今天有哪些安排", "看看今天的邮件和日程", "汇总今天的邮件和待办", "今日概览", "今天要做什么"
    )

    fun calendar(now: Long, zone: ZoneId, slots: List<BusySlot>?): String {
        if (slots == null) return "日历暂时读不到"
        val day = runCatching { Instant.ofEpochMilli(now).atZone(zone).toLocalDate() }.getOrNull()
            ?: return "日历暂时读不到"
        val end = runCatching { day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() }
            .getOrDefault(Long.MAX_VALUE)
        val busy = slots.filter { it.end > now && it.start < end && it.end > it.start }.sortedBy { it.start }
        if (busy.isEmpty()) return "今天接下来没有忙碌时段"
        val fmt = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)
        fun clock(at: Long) = if (at >= end) "24:00" else fmt.format(Instant.ofEpochMilli(at))
        return "日历 · " + busy.take(3).joinToString("、") {
            (if (it.start <= now) "现在" else clock(it.start)) + "–" + clock(it.end)
        } + if (busy.size > 3) " 等 " + busy.size + " 项" else ""
    }
}
