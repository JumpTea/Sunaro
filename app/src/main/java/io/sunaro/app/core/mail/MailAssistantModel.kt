// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import java.util.Locale

/** Mail previews are ephemeral. No account access, network, background work or new inbox store. */
internal data class MailPreview(
    val sender: String,
    val address: String,
    val subject: String,
    val body: String,
    val highlight: String,
    val timeCue: String,
    val important: Boolean,
    val needsReply: Boolean,
    val noReply: Boolean = false,
    val ambiguousReply: Boolean = false,
    val timeBlocked: Boolean = false
) {
    val canConfirmTime get() = !timeBlocked && timeCue.isNotBlank() &&
        !timeCue.endsWith("前") && !timeCue.endsWith("截止")
}

internal data class MailNotice(val item: InfoItem, val preview: MailPreview)
internal enum class MailBlock { EMPTY, TOO_LONG, SENSITIVE, INVALID }

internal object MailIntake {
    const val LIMIT = 12_000
    private val mailApps = setOf(
        "com.google.android.gm", "com.microsoft.office.outlook", "com.tencent.androidqqmail",
        "com.netease.mail", "com.netease.mobimail", "com.alibaba.cloudmail", "com.android.email",
        "com.samsung.android.email.provider", "com.huawei.email", "com.corp21cn.mail189",
        "com.yahoo.mobile.client.android.mail", "me.proton.android.mail", "ch.protonmail.android",
        "net.thunderbird.android", "com.fsck.k9", "com.fastmail.app", "com.readdle.spark"
    )
    private val sensitive = Regex(
        "验证码|安全码|校验码|登录码|登陆码|动态(?:密码|口令|码)|短信码|找回密码|密码重置|重置密码|一次性密码|密钥|私钥|访问令牌|" +
            "verification[ -]?code|one[ -]?time|passcode|sign[ -]?in[ -]?(?:code|link)|login[ -]?(?:code|link)|" +
            "security[ -]?code|reset.{0,16}password|password.{0,16}reset|\\botp\\b|\\b2fa\\b|\\bmfa\\b|" +
            "(?:password|bearer|token|apikey|api_key|secret|密码)[\\s:=：]++\\S|-----BEGIN [^-]{0,24}KEY-----",
        RegexOption.IGNORE_CASE
    )
    private val header = Regex("^(发件人|发信人|来自|from|sender|主题|标题|subject|to|收件人|抄送|cc|bcc|日期|时间|date|sent|发送时间|回复至|reply-to)\\s*[:：]\\s*(.*)$",
        RegexOption.IGNORE_CASE)
    private val senderHeaders = setOf("发件人", "发信人", "来自", "from", "sender")
    private val subjectHeaders = setOf("主题", "标题", "subject")
    private val quoted = Regex("^(?:>|[-—]{2,}\\s*(?:原始邮件|转发邮件|original message|forwarded message)|on .{1,160} wrote:|在.{1,160}写道[:：])",
        RegexOption.IGNORE_CASE)
    private val grouped = Regex("^(?:\\d+\\s*+(?:封|条)?\\s*+(?:新邮件|未读邮件|new messages|new emails|unread)|收件箱\\s*+\\(\\d+\\))",
        RegexOption.IGNORE_CASE)
    private val robot = Regex("不(?:要|必|用|需(?:要)?)回复|无需(?:直接)?回复|请勿(?:直接)?回复|切勿回复|系统自动发送|no[ ._-]?reply|do not reply|please don.t reply|no response (?:is )?required",
        RegexOption.IGNORE_CASE)
    private val respond = Regex("请.{0,12}(?:回复|答复|回应|告知|确认|反馈|提供|提交|发给|回信)|能否|是否|方便.{0,8}[吗么]|期待.{0,8}回复|[？?]|" +
        "\\b(?:reply|confirm|rsvp|let me know|please send|could you|can you|respond)\\b", RegexOption.IGNORE_CASE)
    private val urgent = Regex("紧急|尽快|重要|截止|最后期限|到期|改期|取消|延期|变更|调整为|改到|今天.{0,6}前|明天.{0,6}前|" +
        "\\b(?:urgent|deadline|asap|rescheduled|cancelled|canceled|due today|action required)\\b", RegexOption.IGNORE_CASE)
    private val calendar = Regex(
        "(?:今天|明天|后天|今晚|今早|明早|明晚|(?:本|下|这)?(?:周|星期)[一二三四五六日天]|\\d{1,2}月\\d{1,2}[号日])" +
            "(?:\\s*+(?:凌晨|上午|中午|下午|晚上)?\\s*+(?:\\d{1,2}[:：]\\d{2}|[一二三四五六七八九十两0-9]{1,3}点(?:半|\\d{1,2}分)?))?" +
            "(?:之?前|截止)?|(?:凌晨|上午|中午|下午|晚上)\\s*+\\d{1,2}(?:[:：]\\d{2}|点半?)")
    private val sentence = Regex("(?<=[。？！!?])|\\n+|(?<=\\.)\\s+")
    private val blank = Regex("\\s+")

    private fun hidden(ch: Char): Boolean {
        if (ch.isISOControl() && ch !in "\t\r\n") return true
        return when (Character.getType(ch)) {
            Character.FORMAT.toInt(), Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt() -> true
            else -> false
        }
    }

    fun startsQuotedMail(line: String) = quoted.containsMatchIn(line)

    fun blocked(raw: String): MailBlock? = when {
        raw.length > LIMIT -> MailBlock.TOO_LONG
        raw.isBlank() -> MailBlock.EMPTY
        raw.any { hidden(it) } ||
            runCatching { raw.encodeToByteArray(throwOnInvalidSequence = true) }.isFailure -> MailBlock.INVALID
        sensitive.containsMatchIn(raw) -> MailBlock.SENSITIVE
        else -> null
    }

    /** Recognize providers by the OS package, never by an app-chosen name or arbitrary notification text. */
    fun allows(item: InfoItem, access: InboxAccess) = item.kind == InfoSourceKind.NOTIFICATION &&
        item.sourcePkg in mailApps && access.notifications && access.allows(item)

    fun notifications(items: List<InfoItem>, access: InboxAccess): List<MailNotice> {
        if (!access.notifications) return emptyList()
        return items.asSequence().filter { allows(it, access) }
            .filterNot { grouped.containsMatchIn(it.title.trim()) }
            .mapNotNull { item ->
                val combined = item.title + "\n" + item.body
                if (blocked(combined) != null || item.body.isBlank()) null
                else MailNotice(item, preview(item.body.trim(), item.title.trim()))
            }.distinctBy { listOf(it.item.sourcePkg, it.preview.sender, it.preview.subject, it.preview.body) }
            .sortedWith(compareBy<MailNotice> { it.item.handled }
                .thenByDescending { it.preview.needsReply }.thenByDescending { it.preview.important }
                .thenByDescending { it.item.timestamp })
            .take(40).toList()
    }

    fun parse(raw: String): MailPreview? =
        if (blocked(raw) == null) preview(raw.trim(), null) else null

    // “周五” and “周五下午三点” agree. If there are multiple dates, never confirm the first one by guess.
    private fun unambiguousTime(text: String): String {
        var time = ""
        for (match in calendar.findAll(text)) {
            val candidate = match.value
            if (time.startsWith(candidate)) continue
            if (!candidate.startsWith(time)) return ""
            time = candidate
        }
        return time
    }

    private fun preview(text: String, title: String?): MailPreview {
        val content = mutableListOf<String>()
        val senders = mutableListOf<String>()
        var named = ""
        var headers = true
        var explicitReplyTo = false
        var recipientHeader = false
        for ((index, value) in text.lines().withIndex()) {
            val line = value.trim()
            if (startsQuotedMail(line) && (index > 0 || line.startsWith('>'))) break
            val parts = header.matchEntire(line)?.destructured
            if (headers && index < 14 && parts != null) {
                val (key, detail) = parts
                when (key.lowercase(Locale.ROOT)) {
                    in senderHeaders -> senders += detail
                    in subjectHeaders -> if (named.isBlank()) named = detail
                    "reply-to", "回复至" -> explicitReplyTo = true
                    "to", "收件人", "cc", "抄送", "bcc" -> recipientHeader = true
                }
                continue
            }
            if (index == 0 && title == null && MailDraft.addressFrom(line).isNotEmpty()) {
                senders += line
                continue
            }
            headers = false
            if (line.isNotEmpty()) content += line
        }
        // A notification's body can contain quoted or forged headers. It cannot identify the reply target.
        val sender = title ?: senders.firstOrNull().orEmpty()
        val body = content.joinToString("\n")
        val subject = named.ifBlank { content.firstOrNull().orEmpty() }.replace(blank, " ").short(120)
        val relevant = named + "\n" + body
        val automatic = robot.containsMatchIn(sender + "\n" + relevant) || senders.any(robot::containsMatchIn)
        val ambiguous = explicitReplyTo || senders.size > 1 || sender.count { it == '@' } > 1 ||
            (title != null && (senders.isNotEmpty() || recipientHeader))
        val address = if (automatic || ambiguous) "" else MailDraft.addressFrom(sender)
        val summary = sentence.split(body).map(String::trim).filter(String::isNotBlank)
        val highlight = summary.firstOrNull { respond.containsMatchIn(it) || urgent.containsMatchIn(it) }
            ?: summary.firstOrNull { it != subject } ?: summary.firstOrNull().orEmpty()
        val rescheduled = TemporalSemantics.negatedOrRescheduled(relevant)
        val timeCue = if (rescheduled) "" else unambiguousTime(relevant).replace(blank, " ").trim().short(120)
        val timeBlocked = rescheduled || TemporalSemantics.deadline.containsMatchIn(relevant) ||
            TemporalSemantics.range.containsMatchIn(relevant)
        return MailPreview(
            sender = sender.short(96), address = address, subject = subject, body = body,
            highlight = highlight.short(190), timeCue = timeCue,
            important = urgent.containsMatchIn(relevant),
            needsReply = !automatic && respond.containsMatchIn(relevant), noReply = automatic,
            ambiguousReply = ambiguous, timeBlocked = timeBlocked
        )
    }

    private fun String.short(size: Int) = if (length <= size) this
        else take(size - 1).dropLastWhile(Char::isHighSurrogate) + "…"
}
