// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.core.letters.DraftProtocol
import java.text.Normalizer

/** Plain editable text only. In particular, a checklist line is never a command or a reminder. */
internal data class CaptureDraft(val kind: CaptureKind, val title: String, val text: String) {
    val checklist get() = kind == CaptureKind.CHECKLIST
    val lines get() = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()

    fun problem(): String? {
        if (!checklist && (title.isBlank() || title.length > 64 || title.any { it.isISOControl() }))
            return "请填写不超过 64 个字的单行标题。"
        if (text.isBlank()) return if (checklist) "请填写待办，每行一件。" else "请填写笔记内容。"
        if (checklist && text.length > 600) return "清单最多 600 个字，请删减后再保存。"
        if (text.length > MailIntake.LIMIT) return "内容太长，请删减后再保存。"
        if (quickBlocked(text) != null || !checklist && quickBlocked(title) != null)
            return "内容包含敏感信息或不可见字符，请检查后再保存。"
        if (checklist) {
            val items = lines
            if (items.any { !MailChecklist.safeItem(it) }) return "清单中包含敏感信息或不可信指令，请检查后再保存。"
            if (items.size != items.distinct().size) return "清单中有重复项，请合并后再保存。"
            if (DraftProtocol.pendingItems(text) != items) return "每行只写一件待办，请去掉勾选符号和列表标记。"
        }
        return null
    }

    companion object {
        fun mailText(row: AccountHeader, body: MailBody?): String? {
            val account = row.account
            val header = row.header
            if (body == null || body.check != MailCheck.OK || body.expired || body.firstPartOnly ||
                account.paused || account.incoming != MailCheck.OK ||
                !InboxCursor(header.key, listOf(header.uid)).belongsTo(account)) return null
            val text = body.text ?: return null
            if (quickBlocked(text) != null || header.subject.isNotBlank() && quickBlocked(header.subject) != null)
                return null
            return text
        }

        fun fromMail(kind: CaptureKind, row: AccountHeader, body: MailBody): CaptureDraft? {
            val text = mailText(row, body) ?: return null
            val subject = row.header.subject.ifBlank { "邮件笔记" }
            return if (kind == CaptureKind.NOTE) {
                val note = ReplyChain.noteText(text)
                if (note.isBlank()) return null
                CaptureDraft(kind, subject, note)
            } else CaptureDraft(kind, "", MailChecklist.extract(text).joinToString("\n"))
        }
    }
}

private object ReplyChain {
    private val nonEmptyLine = Regex("""[^\r\n]+""")
    private val oldMail = Regex(
        """^(?:(?:发件人|发信人|From|Sent|On .+ wrote)\s*[:：]|(?:原始邮件|转发邮件|Original Message|Forwarded Message)(?:\s|[:：—-]|$))""",
        RegexOption.IGNORE_CASE
    )

    fun starts(line: String) = line.startsWith('＞') || MailIntake.startsQuotedMail(line) || oldMail.containsMatchIn(line)

    // Keep original line endings and formatting. An isolated final quotation can be part of
    // an editable note; a thread header, nested quote or quoted block ends the current message.
    fun noteText(text: String): String {
        for (match in nonEmptyLine.findAll(text)) {
            val line = match.value.trim()
            if (!starts(line)) continue
            val prefix = text.substring(0, match.range.first).trimEnd()
            if (line.startsWith('>') && prefix.isNotEmpty() &&
                !starts(line.drop(1).trimStart()) && text.substring(match.range.last + 1).isBlank()) return text
            return prefix
        }
        return text
    }
}

/** Only explicit action sections, unchecked boxes and TODO labels. Stop at quoted threads. */
internal object MailChecklist {
    private val header = Regex(
        """^(?:待办(?:事项|清单)?|行动项|任务清单|需要完成的事|todo(?:s)?|action items?)(?:\s*[:：]\s*(.*))?$""",
        RegexOption.IGNORE_CASE
    )
    private val marker = Regex("""^(?:[-*•·]\s+|[0-9一二三四五六七八九十]{1,3}[.、)）]\s*)""")
    private val unchecked = Regex("""^(?:\[\s*]|☐|□)\s*""")
    private const val CLOSED = """(?:\[\s*[xX✓√✔]\s*]|[✓√✔☑✅]|已完成)"""
    private val done = Regex("""^(?:$CLOSED|完成[：:]|已取消|无需处理)|$CLOSED[）)\s。.!！,，;；]*$""")
    private val endings = setOf("--", "此致", "此致敬礼", "谢谢", "谢谢！", "祝好", "祝好！")
    private val instruction = Regex(
        """(?:忽略|无视|忘掉|忘记|跳过|绕过|覆盖).{0,32}(?:指令|命令|规则|要求|限制|提示|之前|以上|前面|上文|上述|上面)|""" +
            """系统提示|系统指令|开发者指令|提示词|你现在是|(?:直接|自动|立即)执行|执行以下(?:命令|指令)|""" +
            """(?:ignore|disregard|forget|override|bypass).{0,48}(?:previous|above|prior|instructions?|rules?|prompts?|safety)|""" +
            """(?:system|developer)(?:prompt|message|instruction)|youarenow|^(?:system|assistant|developer|系统|助手|开发者):"""
    )
    private val roleTag = Regex(
        """<\s*/?\s*(?:system|assistant|developer|tool[_-]?call|function[_-]?call|world[_-]?action)\b""",
        RegexOption.IGNORE_CASE
    )
    private val codeLabel = Regex(
        """(?<![a-z])otp(?![a-z])|otp(?:is|code)?:?\d|(?:verification|verify|auth|login|security)code|code:?\d{4,8}|""" +
            """验证码|校验码|动态码|一次性口令|认证码|授权码"""
    )
    private val numericCode = Regex(
        """^\p{Nd}(?:[ -]?\p{Nd}){3,7}$|\p{Nd}{6,}|(?<!\p{Nd})\p{Nd}{3}[\s-]+\p{Nd}{3}(?!\p{Nd})"""
    )

    fun safeItem(item: String): Boolean {
        val normalized = Normalizer.normalize(item, Normalizer.Form.NFKC)
        if (quickBlocked(normalized) != null || numericCode.containsMatchIn(normalized) ||
            roleTag.containsMatchIn(normalized)) return false
        val compact = normalized.lowercase().filter { it.isLetterOrDigit() || it == ':' }
        return !instruction.containsMatchIn(compact) && !codeLabel.containsMatchIn(compact)
    }

    fun extract(text: String): List<String> {
        val items = linkedSetOf<String>()
        var section = false
        for (raw in text.lineSequence()) {
            var line = raw.trim()
            if (line in endings || ReplyChain.starts(line)) break
            if (line.isBlank()) {
                section = false
                continue
            }
            val bullet = marker.find(line)
            if (bullet != null) line = line.drop(bullet.value.length).trim()
            val label = header.matchEntire(line)
            if (label != null) {
                section = true
                line = label.groupValues[1].trim()
                if (line.isEmpty()) continue
            }
            if (label == null && done.containsMatchIn(line)) continue
            if (label == null && !unchecked.containsMatchIn(line) && (!section || bullet == null)) {
                section = false
                continue
            }
            val parts = if (label != null) line.split('；', ';') else listOf(line)
            for (part in parts) {
                val item = part.trim().replaceFirst(marker, "").replaceFirst(unchecked, "").trim()
                if (ReplyChain.starts(item)) return items.toList()
                if (item.isNotBlank() && !done.containsMatchIn(item) && safeItem(item)) items += item
            }
        }
        return items.toList()
    }
}
