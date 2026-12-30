// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors

import io.sunaro.app.core.connectors.providers.ConnectorProvider
import io.sunaro.app.core.connectors.providers.WorkspaceWriteAction
import io.sunaro.app.core.connectors.providers.validGmailSubject
import io.sunaro.app.core.letters.RelativeWeekday
import io.sunaro.app.core.letters.uniqueEpochMillis
import io.sunaro.app.core.mail.MailDraft
import io.sunaro.app.core.mail.MailIntake
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import java.time.*
import java.time.format.DateTimeFormatter

data class WorkspaceActionProposal(
    val providerId: String,
    val requiredApprovalActionId: String,
    val action: WorkspaceWriteAction,
    val displaySummary: String,
)

/** A whole user utterance can propose a single operation. No tokens, model tools or execution here. */
object WorkspaceActionParser {
    private const val SERVICE = """飞书|Feishu|Lark|钉钉|DingTalk|Gmail|谷歌邮箱|Google +Mail|Google *(?:Calendar|日历|Drive|云盘|云端硬盘)|谷歌(?:云盘|云端硬盘|日历)"""
    private val direct = pattern(
        """(?:(?:请|麻烦)?(?:帮我|给我)?(?:在|用|通过)?|(?:please +)?(?:use +)?) *[@＠]?($SERVICE) *(?:上|里|中)? *(?:帮我|请)? *(.+)"""
    )
    private val english = pattern(
        """(?:please +)?((?:create|add|make|schedule|send|draft|write) +(?:an? +)?""" +
            """(?:task|to-?do|event|meeting|file|message|email|draft)) +(?:on|in|via|using|with) +($SERVICE)( .+|[:：].+)"""
    )
    private val unsafe = Regex("""[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}\p{Pi}\p{Pf}"'“”‘’「」『』《》<>＜＞`]""")
    private val pasted = pattern(
        """(?:^|[ :：,，])(?:from|to|cc|bcc|subject|reply-to|body|system|assistant|user|发件人|收件人|主题|邮件正文|正文|原文|引用|转发|抄送|密送) *[:：]""" +
            """|原始邮件|转发邮件|forwarded message|original message|%(?:25)*(?:0d|0a)"""
    )
    private const val ID = """([a-zA-Z0-9][a-zA-Z0-9._-]{0,199})"""
    private val cnMessage = pattern("""(?:给|向) *$ID *发(?:送)?(?:一条)?消息 *[:：] *(.+)""")
    private val enMessage = pattern("""send +(?:a +)?message +to +$ID *[:：] *(.+)""")
    private val mail = pattern(
        """(发(?:送)?(?:一封)?邮件|写(?:邮件)?草稿|起草邮件|send +(?:an? +)?(?:email|mail)|(?:write +(?:a +)?)?draft(?: +(?:an? +)?email)?)""" +
            """ *(?:给|to +) *([^ ]+) +(?:主题|(?:with +)?subject) +([^:：]+)[:：] *(.+)"""
    )
    private val task = pattern("""(?:(?:创建|新建|添加)(?:一个|个)?(?:任务|待办)|(?:create|add|make) +(?:a +)?(?:task|to-?do))(?: *[:：] *| +)(.+)""")
    private val file = pattern("""(?:(?:创建|新建)(?:一个|个)?文件|(?:create|make) +(?:a +)?file)(?: *[:：] *| +)(.+)""")
    private val event = pattern("""(?:(?:安排|新建|创建|添加)(?:一个|个)?(?:日程|会议)|(?:create|add|schedule) +(?:an? +)?(?:event|meeting))(?: *[:：] *| +)(.+)""")

    private fun pattern(value: String) = Regex(value, RegexOption.IGNORE_CASE)

    fun parse(prompt: String): WorkspaceActionProposal? = parse(prompt, System.currentTimeMillis(), ZoneId.systemDefault())

    fun parse(prompt: String, nowMillis: Long, zone: ZoneId): WorkspaceActionProposal? {
        if (prompt.length !in 1..256 || unsafe.containsMatchIn(prompt)) return null
        val input = prompt.trim(' ')
        val englishCommand = english.matchEntire(input)
        val (service, request) = if (englishCommand != null) {
            val (verb, app, fields) = englishCommand.destructured
            app to (verb + fields)
        } else {
            val (app, fields) = direct.matchEntire(input)?.destructured ?: return null
            app to fields
        }
        val provider = when (service.lowercase().replace(" ", "")) {
            "飞书", "feishu", "lark" -> ConnectorProvider.FEISHU
            "钉钉", "dingtalk" -> ConnectorProvider.DINGTALK
            "gmail", "googlemail", "谷歌邮箱" -> ConnectorProvider.GOOGLE_GMAIL
            "googlecalendar", "google日历", "谷歌日历" -> ConnectorProvider.GOOGLE_CALENDAR
            "googledrive", "google云盘", "google云端硬盘", "谷歌云盘", "谷歌云端硬盘" -> ConnectorProvider.GOOGLE_DRIVE
            else -> return null
        }
        val addressCount = if (provider == ConnectorProvider.GOOGLE_GMAIL) 1 else 0
        if ('＠' in request || request.count { it == '@' } != addressCount) return null
        val action = command(provider, request, nowMillis, zone) ?: return null
        val preview = OutboundPrivacyGateway.redact(action.content).text
        return WorkspaceActionProposal(provider.id, action.approvalActionId ?: return null, action, preview)
    }

    private fun String.safeField() = isNotBlank() && !pasted.containsMatchIn(this) && !MailIntake.startsQuotedMail(this)

    private fun command(provider: ConnectorProvider, text: String, now: Long, zone: ZoneId): WorkspaceWriteAction? {
        if (provider == ConnectorProvider.GOOGLE_GMAIL) {
            val (verb, to, rawSubject, body) = mail.matchEntire(text)?.destructured ?: return null
            val subject = rawSubject.trim()
            if (!MailDraft.validAddress(to) || !validGmailSubject(subject) || !subject.safeField() || !body.safeField()) return null
            return if (verb.startsWith("发") || verb.startsWith("send", true))
                WorkspaceWriteAction.GoogleGmailSend(to, subject, body)
            else WorkspaceWriteAction.GoogleGmailDraft(to, subject, body)
        }
        if (provider == ConnectorProvider.FEISHU) {
            (cnMessage.matchEntire(text) ?: enMessage.matchEntire(text))?.let {
                val (id, body) = it.destructured
                if (".." in id || !body.safeField()) return null
                val type = when {
                    id.startsWith("ou_") -> "open_id"
                    id.startsWith("on_") -> "union_id"
                    else -> "chat_id"
                }
                return WorkspaceWriteAction.FeishuMessage(id, body, type)
            }
        }
        if (provider == ConnectorProvider.GOOGLE_DRIVE) {
            val name = file.matchEntire(text)?.groupValues?.get(1)?.trim() ?: return null
            if (!name.safeField() || name in setOf(".", "..") || '/' in name || '\\' in name) return null
            return WorkspaceWriteAction.GoogleDriveFile(name)
        }
        task.matchEntire(text)?.let {
            val title = it.groupValues[1].trim()
            if (!title.safeField()) return null
            return when (provider) {
                ConnectorProvider.FEISHU -> WorkspaceWriteAction.FeishuTask(title)
                ConnectorProvider.DINGTALK -> WorkspaceWriteAction.DingTalkTodo(title)
                else -> null
            }
        }
        val fields = event.matchEntire(text)?.groupValues?.get(1) ?: return null
        val (title, start, end) = parseEvent(fields, now, zone) ?: return null
        if (!title.safeField()) return null
        val format = DateTimeFormatter.ISO_OFFSET_DATE_TIME
        return when (provider) {
            ConnectorProvider.FEISHU -> WorkspaceWriteAction.FeishuCalendarEvent(
                summary = title, startTimestampSec = start.toEpochSecond(), endTimestampSec = end.toEpochSecond())
            ConnectorProvider.DINGTALK -> WorkspaceWriteAction.DingTalkCalendarEvent(title, start.format(format), end.format(format))
            ConnectorProvider.GOOGLE_CALENDAR -> WorkspaceWriteAction.GoogleCalendarEvent(
                summary = title, startIso = start.format(format), endIso = end.format(format))
            else -> null
        }
    }

    private const val DAY = """[0-9]{4}-[0-9]{2}-[0-9]{2}|今天|明天|后天|today|tomorrow|${RelativeWeekday.TOKEN}"""
    private const val CLOCK = """(?:早上|上午|下午|晚上|中午)? *(?:[0-9]{1,2}[:：][0-9]{2}(?::[0-9]{2})?""" +
        """|[一二三四五六七八九十两0-9]{1,3}点(?:半|[0-9]{1,2}分)?|[0-9]{1,2}(?= *(?:am|pm)))(?: *(?:am|pm))?"""
    // In ISO timestamps "-08:00" is an offset. In local "09:00-10:30" it ends a range.
    private val iso = pattern("""(.+?) +(?:at +)?([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:]+(?:Z|[+-][0-9]{2}:[0-9]{2}))""")
    private val times = pattern(
        """(.+?) +(?:at +|于 *)?(?:($DAY)(?:T| +(?:at +)?|(?=[早上下晚中0-9])))?($CLOCK)""" +
            """(Z|\+[0-9]{2}:[0-9]{2})?(?: *(?:-|–|至|到|to) *($CLOCK))?"""
    )
    private val clock = pattern("""(早上|上午|下午|晚上|中午)? *([一二三四五六七八九十两0-9]{1,3})(?:[:：]([0-9]{2})(?::([0-9]{2}))?|点(半|[0-9]{1,2}分)?)? *(am|pm)?""")

    private fun parseEvent(raw: String, now: Long, zone: ZoneId): Triple<String, OffsetDateTime, OffsetDateTime>? {
        return try {
            iso.matchEntire(raw)?.let {
                val (title, timestamp) = it.destructured
                val start = OffsetDateTime.parse(timestamp)
                val end = start.plusHours(1)
                if (start.toEpochSecond() <= 0 || end.year > 9999) return null
                return Triple(title.trim(), start, end)
            }
            val (title, day, from, offset, until) = times.matchEntire(raw)?.destructured ?: return null
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val date = when (day.lowercase()) {
                "", "今天", "today" -> today
                "明天", "tomorrow" -> today.plusDays(1)
                "后天" -> today.plusDays(2)
                else -> RelativeWeekday.parse(day)?.resolve(today) ?: LocalDate.parse(day)
            }
            val localZone = if (offset.isEmpty()) zone else ZoneOffset.of(offset)
            fun instant(value: String): OffsetDateTime? {
                val local = date.atTime(parseClock(value) ?: return null)
                val millis = local.uniqueEpochMillis(localZone) ?: return null
                return Instant.ofEpochMilli(millis).atZone(localZone).toOffsetDateTime()
            }
            val start = instant(from) ?: return null
            val end = if (until.isEmpty()) start.toInstant().plusSeconds(3600).atZone(localZone).toOffsetDateTime()
                else instant(until) ?: return null
            if (!start.isBefore(end) || start.toEpochSecond() <= 0 || end.year > 9999) return null
            Triple(title.trim(), start, end)
        } catch (_: DateTimeException) {
            null
        }
    }

    private fun parseClock(text: String): LocalTime? {
        val (part, h, minute, seconds, mark, ampm) = clock.matchEntire(text)?.destructured ?: return null
        val hour = h.toIntOrNull() ?: listOf("零", "一", "二", "三", "四", "五", "六", "七", "八", "九", "十", "十一", "十二")
            .indexOf(h.replace('两', '二')).takeIf { it > 0 } ?: return null
        if (part.isNotEmpty() && ampm.isNotEmpty()) return null
        val normalized = when ((part + ampm).lowercase()) {
            "" -> hour
            "早上", "上午", "am" -> if (hour in 1..12) hour % 12 else return null
            "中午" -> if (hour in 11..12) hour else if (hour in 1..2) hour + 12 else return null
            else -> if (hour in 1..12) hour % 12 + 12 else return null
        }
        val minutes = minute.toIntOrNull() ?: if (mark == "半") 30 else mark.removeSuffix("分").toIntOrNull() ?: 0
        return LocalTime.of(normalized, minutes, seconds.toIntOrNull() ?: 0)
    }
}
