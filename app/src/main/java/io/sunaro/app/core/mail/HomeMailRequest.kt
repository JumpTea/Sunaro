// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.core.brain.AgentIntent

/** Explicit local requests only. Never infer recipients, credentials or consent from free text. */
internal class HomeMailRequest private constructor(val filter: String, val invalid: Boolean,
    val period: MailPeriod? = null, val compose: MailDraft? = null, val replyText: String? = null,
    val invalidDraft: Boolean = false, val person: String = "", val instruction: String = "",
    val senderOnly: Boolean = false) {
    companion object {
        fun inbox(period: MailPeriod? = null) = HomeMailRequest("", false, period)
        internal fun sender(name: String, period: MailPeriod?) = HomeMailRequest(name, false, period, senderOnly = true)
        fun newLetter(address: String = "") = HomeMailRequest("", false, compose = MailDraft(address, "", ""))

        private val exact = setOf("查收件箱", "查看收件箱", "看看最近邮件", "查看最近邮件", "合并查看邮件", "查邮件", "搜索邮件", "/mail")
        private val search = Regex("""^(?:搜索邮件|查邮件|/mail)[\s:：]+(.*)$""", RegexOption.DOT_MATCHES_ALL)

        private val daily = Regex("""(?:请)?(?:帮我)?(?:看看|看下|看一下|查看|查一下|查查|查下|查|汇总|总结)?(今天|今日|昨天|昨日|近[七7]天|最近[七7]天)(?:的)?(?:有谁给我发了邮件|谁给我发了邮件|谁发来了什么|有新邮件吗|有什么(?:新)?邮件|收到(?:了)?什么邮件|收到(?:了)?哪些邮件|收到的邮件|有哪些邮件|邮件|邮箱|新邮件|来信)(?:汇总)?""")

        fun nim(input: String): HomeMailRequest? {
            writing(input.trim())?.let { return it }
            val text = input.trim().trimEnd('？', '?', '。')
            daily.matchEntire(text)?.let {
                val period = when (it.groupValues[1]) {
                    "今天", "今日" -> MailPeriod.TODAY
                    "昨天", "昨日" -> MailPeriod.YESTERDAY
                    else -> MailPeriod.WEEK
                }
                return HomeMailRequest("", false, period)
            }
            if (text in setOf("查信", "查邮箱", "看看邮箱", "查看邮箱", "查一下邮箱", "查看邮件", "看看邮件", "看看新邮件", "有新邮件吗", "查一下邮件"))
                return HomeMailRequest("", false)
            if (input.none(Char::isISOControl)) DirectToolIntent.inbox(text)?.let { return it }
            // Keep English punctuation and controls intact until intent validation.
            return when (text.firstOrNull()) {
                in 'A'..'Z', in 'a'..'z' -> english(input)
                else -> parse(text)
            }
        }

        // Offline and structured field entry. Online routing does not require a match here.
        private const val NEW_MAIL = """(?:写|撰写|发(?:送)?)(?:一?[封个])?(?:新(?:的)?)?(?:电子)?(?:邮件|邮箱|信件)"""
        private val write = Regex("""^(?:请)?(?:帮我)?($NEW_MAIL|回复邮件|回邮件|给\s*[^\s，,]+?\s*$NEW_MAIL)""")

        private fun regexSpace(ch: Char) = ch == ' ' || ch == '\t' || ch == '\n' ||
            ch == '\u000B' || ch == '\u000C' || ch == '\r'

        // Linear-time equivalent of the structured "address 主题：subject 正文：body" form.
        private fun parseFields(text: String): Triple<String, String, String>? {
            val length = text.length
            var i = 0
            while (i < length && !regexSpace(text[i]) && text[i] != '，' && text[i] != ',') i++
            if (i == 0) return null
            val address = text.substring(0, i)
            val sepStart = i
            while (i < length && (regexSpace(text[i]) || text[i] == '，' || text[i] == ',')) i++
            if (i == sepStart) return null
            if (!text.startsWith("主题", i)) return null
            i += 2
            if (i >= length || (text[i] != '：' && text[i] != ':')) return null
            i++
            while (i < length && regexSpace(text[i])) i++
            if (i >= length || text[i] == '\r' || text[i] == '\n') return null
            val subjectBegin = i
            var j = subjectBegin + 1
            while (j <= length) {
                if (j == length) return null
                val ch = text[j]
                if (ch == '\r' || ch == '\n') return null
                if (regexSpace(ch) || ch == '，' || ch == ',') {
                    var k = j
                    while (k < length && (regexSpace(text[k]) || text[k] == '，' || text[k] == ',')) k++
                    if (text.startsWith("正文", k)) {
                        val colon = k + 2
                        if (colon < length && (text[colon] == '：' || text[colon] == ':')) {
                            var bodyStart = colon + 1
                            var q = bodyStart
                            while (q < length && regexSpace(text[q])) q++
                            if (q < length) bodyStart = q
                            else if (bodyStart < length) bodyStart = length - 1
                            else return null
                            return Triple(address, text.substring(subjectBegin, j), text.substring(bodyStart))
                        }
                    }
                    j = k
                    continue
                }
                j++
            }
            return null
        }

        // Keep explicit mail commands local even when an address or field is malformed.
        private fun writing(text: String): HomeMailRequest? {
            val match = write.find(text) ?: return null
            val command = match.groupValues[1]
            val rest = text.substring(match.value.length).trimStart(' ', '：', ':', '，', ',', '\n')
            fun invalid() = HomeMailRequest("", true, invalidDraft = true)
            if (text.length > 2600 || quickBlocked(text) != null) return invalid()
            if (command.startsWith("回")) {
                if (rest.isNotEmpty() && !MailDraft("", "", rest).validBody) return invalid()
                return HomeMailRequest("", false, replyText = rest)
            }
            fun letter(address: String, body: String): HomeMailRequest {
                val named = address.matches(Regex("""[\p{L}·]{1,24}""")) && address != "给"
                val recipient = if (named) "" else address
                if (recipient.isNotEmpty() && !MailDraft.validAddress(recipient) || body.contains('@') ||
                    Regex("""(?i)^(?:cc|bcc|to|from|抄送|密送|收件人|主题)\s*[:：]""", RegexOption.MULTILINE).containsMatchIn(body)) return invalid()
                val content = LetterWriting.content(body)
                val person = if (named) address else ""
                if (LetterWriting.requested(content)) return HomeMailRequest("", false,
                    compose = MailDraft(recipient, "", ""), person = person, instruction = content)
                if (body.isNotBlank() && content.isBlank()) return invalid()
                val subject = if (content.isBlank()) "" else "来信"
                val mail = MailDraft(recipient, subject, content)
                return if (content.isEmpty() || mail.validBody) HomeMailRequest("", false, compose = mail, person = person) else invalid()
            }
            val requested = if (command.startsWith("给")) {
                val address = command.drop(1).replace(Regex("""\s*$NEW_MAIL$"""), "").trim()
                if (rest.startsWith("主题")) "$address $rest" else return letter(address, rest)
            } else rest.removePrefix("给").trimStart()
            if (LetterWriting.requested(requested) && !requested.contains('@') ||
                requested.startsWith("内容") || requested.startsWith("就说")) return letter("", requested)
            if (requested.trimEnd('。', '！', '!', '?', '？').isBlank()) return newLetter()
            val parts = parseFields(requested)
            if (parts == null) Regex("""^([^\s，,]+)[，,] *(.+)$""").matchEntire(requested)?.let {
                return letter(it.groupValues[1], it.groupValues[2])
            }
            if (parts == null && requested.matches(Regex("""[\p{L}·]{1,24}"""))) return letter(requested, "")
            val draft = if (parts == null) MailDraft(requested, "", "")
                else MailDraft(parts.first, parts.second.trim(), parts.third)
            if (!draft.validTo || (parts != null && (!draft.validBody || !draft.validSubject))) return invalid()
            if (LetterWriting.requested(draft.body)) return HomeMailRequest("", false,
                compose = draft.copy(body = ""), instruction = draft.body)
            return HomeMailRequest("", false, compose = draft)
        }

        private val inboxQuery = Regex(
            """(?i)(?:please +)?(?:(?:check|show|read|open|show me) +)?(?:my +)?""" +
                """(?:(today['’]s|yesterday['’]s|recent|new) +)?(?:emails?|mail|inbox)(?: +(today|yesterday))?[?.!]?"""
        )
        private val composeQuery = Regex("""(?i)(?:please +)?(?:write|compose|draft) +(?:an? +)?(?:new +)?(?:email|mail)[.!]?""")
        private val replyQuery = Regex("""(?i)(?:please +)?reply +(?:to +)?(?:this +|the +)?(?:email|mail)[.!]?""")

        // Never infer an address, reply body, selection or authorization to send.
        private fun english(input: String): HomeMailRequest? {
            if (input.length > 100 || input.any(Char::isISOControl)) return null
            val query = input.trim()
            if (composeQuery.matches(query)) return newLetter()
            if (replyQuery.matches(query)) return HomeMailRequest("", false, replyText = "")
            val (prefix, suffix) = inboxQuery.matchEntire(query)?.destructured ?: return null
            if (prefix.isNotEmpty() && suffix.isNotEmpty()) return null
            return inbox(when {
                (prefix + suffix).startsWith("today", true) -> MailPeriod.TODAY
                (prefix + suffix).startsWith("yesterday", true) -> MailPeriod.YESTERDAY
                else -> null
            })
        }

        fun parse(input: String): HomeMailRequest? {
            english(input)?.let { return it }
            val text = input.trim()
            if (text in exact) return HomeMailRequest("", false)
            if (listOf("查邮件", "搜索邮件", "/mail").none { text.startsWith(it) }) return null
            if (input.any(Char::isISOControl) || text.any(Char::isISOControl)) return HomeMailRequest("", true)
            val value = search.matchEntire(text)?.groupValues?.get(1)?.trim() ?: return HomeMailRequest("", true)
            if (value.length !in 1..100 || value.any(Char::isISOControl) || hasInvisibleMark(value) ||
                quickBlocked(value) != null)
                return HomeMailRequest("", true)
            return HomeMailRequest(value, false)
        }
    }
}

internal fun invisibleMark(ch: Char): Boolean {
    val category = ch.category
    return category == CharCategory.FORMAT ||
        category == CharCategory.LINE_SEPARATOR ||
        category == CharCategory.PARAGRAPH_SEPARATOR
}

internal fun hasInvisibleMark(value: String) = value.any(::invisibleMark)

// Collapse long ASCII space runs to bound sensitive-pattern backtracking without changing matches.
internal fun quickBlocked(raw: String): MailBlock? {
    if (raw.length > MailIntake.LIMIT || raw.length <= 256) return MailIntake.blocked(raw)
    val normalized = buildString(raw.length) {
        var spaces = 0
        for (ch in raw) {
            if (ch == ' ') {
                if (spaces < 25) {
                    append(ch)
                    spaces++
                }
            } else {
                spaces = 0
                append(ch)
            }
        }
    }
    return MailIntake.blocked(normalized)
}

internal object LetterWriting {
    fun content(input: String) = input.trim().replaceFirst(
        Regex("""^(?:内容|正文|就说|告诉他|告诉她)(?:是|为)?[：:，, ]*"""), "").trim()
    fun requested(text: String) = Regex("""自由发挥|代拟|代写|帮我(?:写|拟|润色|改写)|^给我(?:写|拟)几句|(?:你|模型)(?:来|帮忙)?(?:写|拟|发挥|决定)|润色一下|重新写|写得|写一封|改得|扩写|重写""")
        .containsMatchIn(text)
    fun safe(text: String) = text.length in 1..600 && !AgentIntent.privateTurn(text) && !hasInvisibleMark(text) &&
        !Regex("""@|授权码|密码|验证码|收件人|发件人|转发|原信|刚才的邮件|[0-9]{7,}""").containsMatchIn(text)

    fun generated(raw: String?, base: MailDraft): MailDraft? {
        if (raw != null && hasInvisibleMark(raw)) return null
        val output = raw?.trim() ?: return null
        if ('\n' !in output || '\uFFFD' in output || '@' in output || hasInvisibleMark(output) ||
            Regex("""(?im)^(?:to|cc|bcc|from|收件人|发件人|抄送|密送)[:：]|自由发挥|确认发送""").containsMatchIn(output)) return null
        val title = output.substringBefore('\n').trim().removePrefix("主题：").removePrefix("主题:").trim()
        val body = output.substringAfter('\n').trim().removePrefix("正文：").removePrefix("正文:").trim()
        return base.copy(subject = title, body = body).takeIf { it.validSubject && it.validBody && body.isNotBlank() }
    }
}
