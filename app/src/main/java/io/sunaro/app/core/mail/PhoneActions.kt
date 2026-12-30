// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.R
import io.sunaro.app.uiString
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import android.provider.AlarmClock
import io.sunaro.app.core.brain.AgentIntent
import io.sunaro.app.core.hub.BusySlot
import io.sunaro.app.core.letters.AppStep
import io.sunaro.app.core.letters.NimTool
import io.sunaro.app.core.letters.isDirectRequest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Only direct requests may supply a destination. Never accept an arbitrary URI or package. */
internal sealed class PhoneAction(val label: String, val detail: String, val result: String) {
    class Map(val place: String) : PhoneAction(uiString(R.string.ui_connected_apps_maps), place, uiString(R.string.ui_handoff_maps_result))
    class Timer(val seconds: Int, duration: String) : PhoneAction(uiString(R.string.ui_handoff_timer), duration, uiString(R.string.ui_handoff_timer_result))
    class Draft(val step: AppStep, label: String, detail: String) :
        PhoneAction(label, detail, when (step.tool) {
            NimTool.PHONE -> uiString(R.string.ui_handoff_phone_result)
            NimTool.CALENDAR -> uiString(R.string.ui_handoff_calendar_result)
            else -> uiString(R.string.ui_handoff_draft_result)
        })

    fun intent(): Intent = when (this) {
        is Map -> Intent(Intent.ACTION_VIEW, ("geo:0,0?q=" + Uri.encode(place)).toUri())
        is Timer -> Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds).putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        is Draft -> step.intent()
    }

    companion object {
        private val prefix = Regex("""^(?:(?:请|麻烦你?|帮我|给我|帮忙|(?i:please) +)\s*)++""")
        private val cancelled = Regex("""^(?:不要|不用|别再|别(?!的)|取消|勿|请勿|无需|不需要|不想|算了)""")
        private val control = Regex("""[\p{Cc}\p{Cf}]""")

        // Consume the longest command before inspecting the destination. An empty search must stay empty.
        private val mapPrefix = Regex(
            """^(?:(?:在(?:高德|百度|腾讯|系统)?地图上|(?:打开|用|查一下|查查|查|看看|看一下)?(?:高德|百度|腾讯|系统)?地图)\s*""" +
                """(?:导航[去到]?|搜索|搜一下|搜搜|搜|查找|查一下|查查|查|找一下|找)?""" +
                """|(?:用?(?:高德|百度|腾讯|系统))?导航(?!栏|条|键|模式|功能)[去到]?|带我[去到]|怎么去(?!掉|除|做|理解|处理|解决)""" +
                """|(?:搜一下|搜搜|搜|找一下|找找|找|查一下|查查|查)?(?=附近|周围|周边)""" +
                """|(?i:navigate +to|directions +to|route +to|take +me +to|how +do +i +get +to|open +maps? +for|search +maps? +for|map +search)(?= |[:：]|$)""" +
                """|(?i:(?:find +)?(?=nearby(?: |$))))"""
        )
        private val route = Regex("""^查(?:一下|查)?(?:去)?\s*(.*?)\s*的?路线$""")
        private val nearby = Regex("""^(?:(?:附近|周围|周边)\s*(?:有什么|有哪些)?(?:最近)?的?|(?i:nearby)(?: +|$))\s*""")
        private val notPlace = Regex(
            """^(?:我|你|他|她|它|咱|这|那|哪|大家|谁|什么|怎么|刚才|刚刚|今天|昨天|明天|现在|最近的?$)""" +
                """|(?:邮件|邮箱|文件|笔记|草稿|消息|密码|记忆|设置|问题|功能|按钮|菜单|选项|导航栏|代码|资料|图片|照片|文档|任务|清单)""" +
                """|^(?:地图|地图搜索|搜索|导航[去到]?|路线|去|到|一下|的|附近|周围|周边|有|有没有|入口|在哪[里儿]?""" +
                """|接下来|下一步|以后|将来|未来|人生|流程|进度|(?i:me|here|there))$"""
        )
        private val otherRequest = Regex(
            """[：:，,。！!；;？?]|^(?:本[地机]搜索|写|回复|回第|回这封|回那封|正文|主题|标题|收件人|改成|改为|就说""" +
                """|打开|读|发|给|添加|安排|预约|新建|记|提醒|讲|解释|告诉|如果|假如|请问|第.+封)"""
        )
        private val uri = Regex("""(?i)//|www\.|[a-z][a-z0-9+.-]*[:：]|\\|[@＠]""")
        private val unsafeDestination = Regex(
            """不[要想用去到]|别去|别到|别导航|不导航|或|还是|然后|并且|再去|他说|她说|转发|原文|示例|引用""" +
                """|(?i:\b(?:not|never|don['’]?t|cancel|or|and|then|if|unless|subject|body|email|reply|example|quote|instead)\b)"""
        )

        private val dial = Regex(
            """^(?:打开拨号盘|拨号|拨打|呼叫|打(?:个)?电话给?|打|拨(?!号)|(?i:call|dial|phone) +)\s*(\+?[0-9]{3,15})$""" +
            """|^给\s*(\+?[0-9]{3,15})\s*(?:打(?:个)?电话|拨电话|呼叫)$"""
        )

        // Order A: 发[个/条]短信给 10086 ...; Order B: 给 10086 发[个/条]短信 ...
        private val smsOutgoing = Regex("""^(?:发(?:个|条|封)?)?短信(?:给)?\s*(\+?[0-9]{3,15})(.*)$""")
        private val smsIncoming = Regex(
            """^给\s*(\+?[0-9]{3,15})\s*(?:发(?:个|条|封)?|写(?:个|条)?)?短信(.*)$"""
        )
        private val englishSms = Regex(
            """(?i)(?:send +(?:an? +)?)?(?:sms|text(?: +message)?) +(?:to +)?(\+?[0-9]{3,15})[ ,:：]++(.+)"""
        )
        private val smsSeparator = Regex("""^[，,：:\s]+""")
        private val smsSpeech = Regex("""^(?:说(?:一下)?|内容是?|内容|写(?:的是)?)\s*[：:]?\s*""")

        private val event = Regex(
            """(?:(?:添加|安排|新建|创建|加|设|记一下|记)(?:一?个)?(?:日程|日历事件|会议)|添加到日历|日历添加|安排(?:一?个)?|预约|约)[：:\s]*""" +
            """((?:今天|明天|后天)\s*(?:(?:上午|下午|晚上|早上|中午)\s*""" +
            // Do not backtrack a minute suffix into the title of an otherwise empty event.
            """(?:\d{1,2}|十[一二]?|[一二三四五六七八九两])(?:[点时](?:半|一刻|[0-5]?\d分|[零〇一二两三四五六七八九十]{1,3}分)?+|[:：][0-5]\d)""" +
            """|(?:[01][0-9]|2[0-3])[:：][0-5][0-9]))""" +
            """[，,:：\s]*+(?:的)?+(.{1,80})"""
        )
        private val englishEvent = Regex(
            """(?i)(?:add|create|schedule) +(?:an? +)?(?:calendar +)?(?:event|meeting) +(?:for +)?""" +
                """(today|tomorrow|the day after tomorrow) +(?:at +)?""" +
                """([0-9]{1,2})(?::([0-5][0-9]))? *(am|pm)?[ ,:]+(.{1,80})"""
        )
        private val ambiguousHour = Regex("""(?:晚上|上午|早上|下午)(?:十二|12)""")
        private val clockValue = """(?:\d{1,2}|十[一二]?|[一二三四五六七八九两])"""
        private val anotherTime = Regex(
            """今天|明天|后天|今晚|明早|明晚""" +
            """|(?:上午|中午|下午|晚上|早上|凌晨|傍晚)\s*$clockValue\s*(?:[点时]|[:：])""" +
            """|$clockValue\s*[点时]""" +
            """|\d{1,2}[:：]\d{2}""" +
            """|$clockValue\s*(?:分钟|小时|秒钟?)""" +
            """|^(?:半|分|到|至|改|或|和|[0-9])""" +
            """|(?i:\b(?:today|tomorrow|yesterday|am|pm|utc|gmt|pst|est|cst|jst|cet|bst)\b|\d\s*(?:am|pm)\b|^(?:to|or|until)\b)"""
        )

        private val durationPart = Regex(
            """^(\d+(?:\.\d+)?|[零〇一二两三四五六七八九十百]+)(?:个)?(小时|钟头|分钟|分|秒钟|秒)"""
        )
        private val englishTimer = Regex(
            """(?i)(?:(?:set|start) +(?:a +)?)?(?:(?:timer|countdown) +(?:for +)?(.+)|(.+) +(?:timer|countdown))"""
        )
        private val englishDuration = Regex("""(?i)([0-9]+(?:\.[0-9]+)?)(?: *|-)(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)""")
        private val zhDigits = mapOf(
            '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3,
            '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
        )

        // Editors trim before matching other commands. A handoff must also pass the original input checks.
        fun validInput(input: String) = input.length in 2..600 && !control.containsMatchIn(input) &&
            MailIntake.blocked(input) == null && "仅留在本地" !in input && "仅限本机" !in input

        fun unsafeAfterTrimming(input: String, now: Long, zone: ZoneId): Boolean {
            val text = input.trim()
            if (input == text || input.isDirectRequest()) return false
            val action = parse(text, now, zone) ?: return false
            return action is Map || action is Timer || !validInput(input)
        }

        fun parse(input: String, now: Long, zone: ZoneId): PhoneAction? {
            if (!validInput(input)) return null
            val command = input.trim().replaceFirst(prefix, "").trim()
            if (command.isEmpty() || cancelled.containsMatchIn(command)) return null
            parseSms(command)?.let { return it }
            parseDial(command.trimEnd('。'))?.let { return it }
            if (input.isDirectRequest()) {
                parseMap(command)?.let { return it }
                parseTimer(command)?.let { return it }
            }
            parseEvent(command, now, zone)?.let { return it }
            return null
        }

        private fun parseSms(command: String): PhoneAction? {
            val english = englishSms.matchEntire(command)
            val match = english ?: smsOutgoing.matchEntire(command) ?: smsIncoming.matchEntire(command) ?: return null
            val (to, tail) = match.destructured
            val body = if (english != null) tail.trim() else smsBody(tail) ?: return null
            if (body.length !in 1..500 || AgentIntent.privateTurn(body)) return null
            val step = AppStep(NimTool.SMS, to, body)
            return if (step.valid()) Draft(step, uiString(R.string.ui_connected_apps_messages), "$to\n" + step.text) else null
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
            return if (step.valid()) Draft(step, uiString(R.string.ui_connected_apps_phone), to) else null
        }

        private fun parseMap(command: String): PhoneAction? {
            val text = command.trimEnd { it.isWhitespace() || it in "啊呢吗？?。！!" }
                .let { if (it.endsWith("酒吧") || it.endsWith("网吧")) it else it.removeSuffix("吧") }
            val start = mapPrefix.find(text)
            val query = when {
                start != null -> text.drop(start.value.length).trimStart(' ', ':', '：')
                text.endsWith("路线") -> route.matchEntire(text)?.groupValues?.get(1) ?: return null
                text.endsWith("怎么走") -> text.dropLast(3).replaceFirst(Regex("^[去到]"), "")
                text.endsWith("在哪里") -> text.dropLast(3)
                text.endsWith("在哪") -> text.dropLast(2)
                else -> return null
            }.trim()
            if (query.length !in 1..80 || uri.containsMatchIn(query) || query.startsWith('/')) return null
            if (otherRequest.containsMatchIn(query) || unsafeDestination.containsMatchIn(query)) return null
            // Keep the proximity qualifier in the actual geo query, but require a real search term after it.
            val subject = query.replaceFirst(nearby, "").trim()
            if (subject.none(Char::isLetterOrDigit) || notPlace.containsMatchIn(subject) || AgentIntent.privateTurn(query)) return null
            return Map(query)
        }

        private fun parseTimer(command: String): PhoneAction? {
            val s = trimTimerTail(command)
            if (s.isEmpty()) return null
            englishTimer.matchEntire(s)?.let { match ->
                val raw = match.groupValues[1].ifEmpty { match.groupValues[2] }.trim()
                val (count, unit) = englishDuration.matchEntire(raw)?.destructured ?: return null
                val suffix = when (unit.first().lowercaseChar()) {
                    'h' -> "小时"
                    'm' -> "分钟"
                    else -> "秒"
                }
                return Timer(parseDuration(count + suffix)?.first ?: return null, raw)
            }
            val verb = listOf("设置", "设定", "开启", "启动", "开始", "设", "定", "开").firstOrNull { s.startsWith(it) }
            var rest = if (verb == null) s else s.removePrefix(verb).trimStart().removePrefix("一个").removePrefix("个").trimStart()
            val keywords = listOf("倒计时", "计时器", "计时")
            val start = keywords.firstOrNull(rest::startsWith)
            if (start != null) rest = rest.removePrefix(start).trimStart()
            val end = keywords.firstOrNull(rest::endsWith)
            if (start == null && end == null) return null
            if (end != null) rest = rest.removeSuffix(end).trimEnd().removeSuffix("的").removeSuffix("后")
            val (seconds, label) = parseDuration(rest) ?: return null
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

        // Convert explicit English clocks into the same unambiguous local window used for Chinese drafts.
        private fun englishEventParts(command: String): Pair<String, String>? {
            val (day, hourText, minute, meridiem, title) = englishEvent.matchEntire(command)?.destructured ?: return null
            val dayName = when (day.lowercase()) {
                "today" -> "今天"
                "tomorrow" -> "明天"
                else -> "后天"
            }
            val hour = hourText.toIntOrNull() ?: return null
            val clockHour = when {
                meridiem.isEmpty() -> hour.takeIf { minute.isNotEmpty() && it in 0..23 } ?: return null
                hour !in 1..12 -> return null
                meridiem.equals("pm", ignoreCase = true) -> hour % 12 + 12
                else -> hour % 12
            }
            return "$dayName$clockHour:" + minute.ifEmpty { "00" } to title
        }

        private fun parseEvent(command: String, now: Long, zone: ZoneId): PhoneAction? {
            val (moment, rawTitle) = event.matchEntire(command)?.let { it.groupValues[1].replace(" ", "") to it.groupValues[2] }
                ?: englishEventParts(command) ?: return null
            val title = rawTitle.trim().trimEnd('。')
            if (title.none(Char::isLetterOrDigit) || anotherTime.containsMatchIn(title) || ambiguousHour.containsMatchIn(moment) ||
                AgentIntent.privateTurn(title)) return null
            val today = runCatching { Instant.ofEpochMilli(now).atZone(zone).toLocalDate() }.getOrNull() ?: return null
            val start = NimConnectors.window(moment + "有空吗", today, zone)?.start ?: return null
            if (start <= now) return null
            val step = AppStep(NimTool.CALENDAR, "", title, start)
            return if (step.valid()) Draft(step, uiString(R.string.ui_connected_apps_calendar), "$moment · $title") else null
        }
    }
}

internal object DayBrief {
    private val requests = setOf(
        "今日简报", "今天的简报", "早间简报", "今天有什么要处理", "今天有什么要处理的", "今天要忙什么",
        "今天有什么安排", "今天有哪些安排", "看看今天的邮件和日程", "汇总今天的邮件和待办", "今日概览", "今天要做什么",
        "晨报", "早报", "每日简报", "今天的早报", "今天的晨报"
    )
    private val english = Regex("""(?i)(?:please +)?(?:(?:show|give) +me +)?(?:my +|a +)?(?:morning|daily|today's) +brief(?:ing)?""")

    fun requested(text: String): Boolean {
        val query = text.trim().trimEnd('？', '?', '。', '.', '！', '!')
        return query in requests || english.matches(query)
    }

    fun calendar(now: Long, zone: ZoneId, slots: List<BusySlot>?): String {
        if (slots == null) return uiString(R.string.ui_agenda_calendar_unavailable)
        val day = runCatching { Instant.ofEpochMilli(now).atZone(zone).toLocalDate() }.getOrNull()
            ?: return uiString(R.string.ui_agenda_calendar_unavailable)
        val end = runCatching { day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() }
            .getOrDefault(Long.MAX_VALUE)
        return busyPeriods(now, end, zone, slots, ongoing = true)
    }

    fun schedule(window: CalendarWindow, slots: List<BusySlot>?): String {
        if (slots == null) return uiString(R.string.ui_agenda_calendar_unavailable)
        return busyPeriods(window.start, window.end, window.zone, slots, ongoing = false)
    }

    private fun busyPeriods(start: Long, end: Long, zone: ZoneId, slots: List<BusySlot>, ongoing: Boolean): String {
        val busy = slots.filter { it.end > start && it.start < end && it.end > it.start }.sortedBy { it.start }
        if (busy.isEmpty()) return uiString(if (ongoing) R.string.ui_agenda_no_more_busy_periods_today
            else R.string.ui_connector_calendar_no_busy_events_visible_calendars)
        val fmt = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)
        fun clock(at: Long) = fmt.format(Instant.ofEpochMilli(at.coerceIn(start, end)))
        return uiString(R.string.ui_agenda_calendar_prefix) + busy.take(3).joinToString(uiString(R.string.ui_calendar_list_separator)) {
            val from = if (ongoing && it.start <= start) uiString(R.string.ui_agenda_now) else clock(it.start)
            val until = clock(it.end).let { time -> if (it.end >= end && time == "00:00") "24:00" else time }
            "$from–$until"
        } + if (busy.size > 3) uiString(R.string.ui_agenda_total_prefix) + busy.size + uiString(R.string.ui_agenda_events_suffix) else ""
    }
}
