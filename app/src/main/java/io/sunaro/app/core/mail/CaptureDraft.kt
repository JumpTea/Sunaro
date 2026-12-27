// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.core.letters.DraftProtocol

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
            return if (kind == CaptureKind.NOTE) CaptureDraft(kind, subject, text)
            else CaptureDraft(kind, "", MailChecklist.extract(text).joinToString("\n"))
        }
    }
}

/** Only explicit action sections, unchecked boxes and TODO labels. Stop at quoted threads. */
internal object MailChecklist {
    private val header = Regex(
        """^(?:待办(?:事项|清单)?|行动项|任务清单|需要完成的事|todo(?:s)?|action items?)(?:\s*[:：]\s*(.*))?$""",
        RegexOption.IGNORE_CASE
    )
    private val marker = Regex("""^(?:[-*•·]\s+|[0-9一二三四五六七八九十]{1,3}[.、)）]\s*)""")
    private val unchecked = Regex("""^(?:\[\s?]|☐|□)\s*""")
    private val done = Regex("""^(?:\[[xX✓√]]|[✓√✔☑✅]|已完成(?:[：:\s]|$)|完成[：:]|已取消|无需处理)""")
    private val oldMail = Regex("""^(?:发件人|发信人|From|Sent|转发邮件|原始邮件|On .{1,200} wrote)\s*[:：]""", RegexOption.IGNORE_CASE)
    private val endings = setOf("--", "此致", "此致敬礼", "谢谢", "谢谢！", "祝好", "祝好！")

    fun extract(text: String): List<String> {
        val items = linkedSetOf<String>()
        var section = false
        for (raw in text.lineSequence()) {
            var line = raw.trim()
            if (line in endings || MailIntake.startsQuotedMail(line) || oldMail.containsMatchIn(line)) break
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
            val box = unchecked.find(line)
            if (box != null) line = line.drop(box.value.length).trim()
            if (line.isBlank() || done.containsMatchIn(line)) continue
            if (label == null && box == null && (!section || bullet == null)) {
                section = false
                continue
            }
            if (label != null && box == null) {
                line.split('；', ';').map { it.trim() }.filterTo(items) { it.isNotEmpty() && !done.containsMatchIn(it) }
            } else items += line
        }
        return items.toList()
    }
}
