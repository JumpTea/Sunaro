// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.extract

import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

private fun String.safePreviewTake(limit: Int): String {
    if (limit <= 0) return ""
    val taken = if (length > limit) {
        val end = if (this[limit - 1].isHighSurrogate()) limit - 1 else limit
        substring(0, end)
    } else {
        this
    }
    // Regex captures capped by {0,N} may already end on a high surrogate boundary.
    return if (taken.isNotEmpty() && taken.last().isHighSurrogate()) taken.dropLast(1) else taken
}

enum class FormFieldKind { TEXT, DATE, CHOICE, SIGNATURE, PAYMENT, CONTACT, OTHER }

data class FormFieldItem(
    val label: String,
    val value: String = "",
    val required: Boolean = true,
    val kind: FormFieldKind = FormFieldKind.OTHER,
)

enum class FormPreviewState { ACTIVE, CANCELLED, EXPIRED }

data class MailFormPreview(
    val title: String,
    val deadline: String? = null,
    val location: String? = null,
    val fields: List<FormFieldItem>,
    val state: FormPreviewState = FormPreviewState.ACTIVE,
    val statusNote: String = "",
    val readOnlyPreview: Boolean = true,
    val truncated: Boolean = false,
)

internal class MailInput(subject: String, body: String) {
    private var remaining = 24_000
    var truncated = false
        private set

    val title = clean(subject).trim()
    val text = clean(body).trim()

    // Bound work before normalization, and bound the result again for expanding ligatures.
    private fun clean(source: String): String {
        val limit = remaining
        val raw = source.prefix(limit)
        val normalized = Normalizer.normalize(
            raw.replace("\r\n", "\n").replace('\r', '\n')
                .replace('\t', ' ').replace(controls, ""),
            Normalizer.Form.NFKC,
        )
        val result = normalized.prefix(limit)
        remaining -= maxOf(raw.length, result.length)
        return result
    }

    private fun String.prefix(limit: Int): String {
        if (length <= limit) return this
        truncated = true
        val end = if (limit > 0 && this[limit - 1].isHighSurrogate()) limit - 1 else limit
        return substring(0, end)
    }

    companion object {
        private val controls = Regex("""[\p{Cf}\p{Cc}&&[^\n]]""")
    }
}

internal object MailDates {
    private val months = java.time.Month.values().map { it.name.lowercase() }
    private val monthNames = months.joinToString("|") { "${it.take(3)}(?:${it.drop(3)})?" }
    val date = Regex(
        """(?<!\d)(?:(\d{4})[-/.年](\d{1,2})[-/.月](\d{1,2})日?|""" +
            """\b($monthNames)\.? +(\d{1,2})(?:st|nd|rd|th)?,? +(\d{4}))(?!\d)""",
        RegexOption.IGNORE_CASE,
    )
    val clock = Regex("""(?<!\d)(\d{1,2}):(\d{2})(?::(\d{2}))?(?!\d)(?: *(am|pm)\b)?""", RegexOption.IGNORE_CASE)

    fun day(match: MatchResult): LocalDate? {
        val g = match.groupValues
        return runCatching {
            if (g[1].isNotEmpty()) LocalDate.of(g[1].toInt(), g[2].toInt(), g[3].toInt())
            else LocalDate.of(g[6].toInt(), months.indexOfFirst { it.startsWith(g[4].lowercase()) } + 1, g[5].toInt())
        }.getOrNull()
    }

    fun time(match: MatchResult): LocalTime? {
        val g = match.groupValues
        var hour = g[1].toInt()
        if (g[4].isNotEmpty()) {
            if (hour !in 1..12) return null
            hour = hour % 12 + if (g[4].equals("pm", true)) 12 else 0
        }
        return runCatching { LocalTime.of(hour, g[2].toInt(), g[3].toIntOrNull() ?: 0) }.getOrNull()
    }
}

object MailFormExtractor {
    private fun pattern(source: String) = Regex(source, RegexOption.IGNORE_CASE)

    private val form = pattern(
        """报名|回执|同意书|授权书|问卷|表单|登记表|申请表|填写|""" +
            """\b(?:forms?|registration|register|permission slip|consent|survey|questionnaire|rsvp|sign[ -]?up)\b""",
    )
    private val event = pattern("""活动|春游|秋游|研学|郊游|\b(?:event|field trip|excursion)\b""")
    private val cancellation = pattern("""已取消|取消报名|活动取消|\bcancel(?:l?ed|lation)\b""")
    private val deadlineLabel = pattern(
        """截止(?:日期|时间|到|至)?|最晚|请于|\b(?:deadline|due(?: date)?|(?:submit|return|register|respond|rsvp) by)\b""",
    )
    private val place = pattern("""(?:活动地点|集合地点|地点|地址|location|venue|where|meeting point) *: *([^;\n。]{1,180})""")
    private val optional = pattern("""选填|可选|非必填|\boptional\b""")
    private val field = pattern(
        """(?:学生|家长|监护人|孩子|儿童|紧急联系人)?姓名|紧急联系人(?:电话)?|联系电话|联系方式|电话|手机号?|电子邮箱|邮箱|""" +
            """过敏(?:信息|情况|史)?|饮食禁忌|健康状况|班级|年级|出生日期|参加日期|是否(?:参加|同意)|""" +
            """(?:家长|监护人)?签(?:字|名)|费用|付款|缴费|备注|""" +
            """\b(?:(?:(?:student|child|parent|guardian|full|first|last)(?:'s)? +)?name|emergency contact(?: phone)?|""" +
            """(?:contact |parent |mobile )?phone(?: number)?|e-?mail(?: address)?|allerg(?:ies|y)(?: information)?|""" +
            """dietary restrictions|class|grade|date of birth|birth date|attendance|(?:parent(?:al)? |guardian )?signature|fees?|payment|comments)\b""",
    )
    private val explicitField = pattern("""^[-*\d.) ]*+([\p{L}][\p{L} ]{0,45}?) *+(?:\((?:选填|必填|optional|required)\))? *+\*? *+: *(.*)$""")
    private val metadata = pattern("""截止|地点|地址|日期$|标题|时间|说明|主题|^(?:title|subject|date|time|where|venue|location|deadline|due date|instructions)$""")
    private val valuePrefix = pattern("""^ *+(?:\((?:选填|必填|optional|required)\))? *+\*? *+: *+([^;,\n。]{0,120})""")

    fun extract(subject: String, body: String, nowEpochMillis: Long = System.currentTimeMillis()): MailFormPreview? {
        val input = MailInput(subject, body)
        val text = "${input.title}\n${input.text}"
        val cancelled = cancellation.containsMatchIn(text)
        if (!form.containsMatchIn(text) && !(event.containsMatchIn(text) &&
                (cancelled || field.containsMatchIn(text) || deadlineLabel.containsMatchIn(text)))) return null

        val fields = linkedMapOf<String, FormFieldItem>()
        var deadline: String? = null
        var expired = false
        val now = Instant.ofEpochMilli(nowEpochMillis).atZone(ZoneId.systemDefault()).toLocalDateTime()
        for (line in text.lineSequence()) {
            val marker = deadlineLabel.find(line)
            if (marker != null && deadline == null) {
                val tail = line.substring(marker.range.last + 1).take(100)
                val date = MailDates.date.find(tail)
                if (date != null) {
                    val rest = tail.substring(date.range.last + 1)
                    val clock = MailDates.clock.find(rest)?.takeIf {
                        rest.take(it.range.first).trim().lowercase() in
                            listOf("", "t", "at", ",", "下午", "上午")
                    }
                    deadline = date.value + (clock?.let { " ${it.value}" } ?: "")
                    val day = MailDates.day(date)
                    val time = clock?.let(MailDates::time)?.let {
                        when {
                            "下午" in rest && it.hour < 12 -> it.plusHours(12)
                            "上午" in rest && it.hour == 12 -> it.minusHours(12)
                            else -> it
                        }
                    } ?: LocalTime.MAX
                    if (day != null) expired = now.isAfter(day.atTime(time))
                }
            }
            if (fields.size >= 100) continue
            for (part in line.split(';', '、', ',')) {
                val known = field.findAll(part).toList()
                val custom = if (known.isEmpty()) explicitField.matchEntire(part) else null
                if (custom != null && !metadata.containsMatchIn(custom.groupValues[1]) &&
                    !deadlineLabel.containsMatchIn(part) && !form.containsMatchIn(custom.groupValues[1])) {
                    addField(fields, custom.groupValues[1], custom.groupValues[2], part)
                }
                for ((index, match) in known.withIndex()) {
                    val end = known.getOrNull(index + 1)?.range?.first ?: part.length
                    val suffix = part.substring(match.range.last + 1, end)
                    val value = valuePrefix.find(suffix)?.groupValues?.get(1).orEmpty()
                    addField(fields, match.value, value, if (known.size == 1) part else suffix)
                }
                if (fields.size >= 100) break
            }
        }
        val state = when {
            cancelled -> FormPreviewState.CANCELLED
            expired -> FormPreviewState.EXPIRED
            else -> FormPreviewState.ACTIVE
        }
        return MailFormPreview(
            title = input.title.ifBlank { input.text.substringBefore('\n') }.safePreviewTake(200),
            deadline = deadline,
            location = place.find(text)?.groupValues?.get(1)?.trim()?.substringBefore(" 截止")?.safePreviewTake(180),
            fields = fields.values.toList(),
            state = state,
            statusNote = when (state) {
                FormPreviewState.CANCELLED -> "已取消"
                FormPreviewState.EXPIRED -> "已过截止日期"
                FormPreviewState.ACTIVE -> ""
            },
            truncated = input.truncated,
        )
    }

    private fun addField(fields: MutableMap<String, FormFieldItem>, label: String, raw: String, context: String) {
        val key = label.trim().lowercase()
        val value = raw.trim().safePreviewTake(120).trim('_', ' ').safePreviewTake(120)
        if (fields[key]?.value?.isNotEmpty() == true) return
        val kind = when {
            signature.containsMatchIn(key) -> FormFieldKind.SIGNATURE
            payment.containsMatchIn(key) -> FormFieldKind.PAYMENT
            contact.containsMatchIn(key) -> FormFieldKind.CONTACT
            dateField.containsMatchIn(key) -> FormFieldKind.DATE
            choice.containsMatchIn(key) -> FormFieldKind.CHOICE
            else -> FormFieldKind.TEXT
        }
        fields[key] = FormFieldItem(label.trim(), value, !optional.containsMatchIn(context), kind)
    }

    private val signature = pattern("签字|签名|signature")
    private val payment = pattern("费|付款|fee|payment")
    private val contact = pattern("联系|电话|手机|邮箱|phone|mail|contact")
    private val dateField = pattern("日期|date")
    private val choice = pattern("是否|attendance")
}
