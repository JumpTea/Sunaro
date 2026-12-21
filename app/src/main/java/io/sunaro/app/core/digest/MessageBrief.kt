// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.digest

/** Exact excerpts, ranked locally. No model, storage, permission or command execution. */
internal object MessageBrief {
    const val INPUT_LIMIT = 24_000
    private const val PREVIEW = 140
    enum class Kind { CHANGE, REPLY, TODO, TIME, NOTE }
    data class Point(val kind: Kind, val text: String, val source: Int)
    data class Result(val points: List<Point>, val hidden: Boolean, val inputLines: Int)

    private val split = Regex("""(?<=[。！？!?；;])|(?<=\.)\s+|[\r\n]+""")
    private val blanks = Regex("""[\s\u3000]+""")
    private val sensitive = Regex(
        """验证码|校验码|安全码|密码|口令|动态码|登录码|取款码|支付码|密钥|(?<![A-Za-z])(?:otp|pin|passcode|password|token|api[ _-]?key|(?:verification|security|login|sign[ -]?in)[ -]?code|one[ -]time (?:code|password))(?![A-Za-z])""",
        RegexOption.IGNORE_CASE
    )
    private val detachedCode = Regex("""(?:[0-9０-９][ \t-]?){4,10}(?![0-9０-９])|^[A-Za-z0-9_+./=-]{4,128}$""")
    private val change = Regex("""改到|改成|取消|推迟|延期|改期|改为|延后|变更|提前到|暂停|不再|作废|不用来了|已解决|已完成|cancelled|canceled|postponed|rescheduled""", RegexOption.IGNORE_CASE)
    private val reply = Regex("""请.{0,12}(?:确认|回复|告知|答复|回电)|回我|回复一下|需要确认|能否|方便吗|可以吗|是否参加|请问|please (?:reply|confirm)|rsvp""", RegexOption.IGNORE_CASE)
    private val task = Regex("""记得|记着|别忘|麻烦|请在|请于|请带|请提交|请查收|务必|待办|需要|必须|截止|最迟|尽快|缴费|签收|领取|取件|提交|带上|deadline|action required""", RegexOption.IGNORE_CASE)
    private val time = Regex("""今天|今日|今晚|明早|明天|明晚|后天|(?:本|下)?(?:周|星期)[一二三四五六日天末]|上午|下午|中午|晚上|\d{1,2}(?:[:：]\d{2}|月\d{1,2}[日号]|点|号)|tomorrow|today""", RegexOption.IGNORE_CASE)
    private val skip = Regex("""(?:好的?|嗯+|噢+|收到|谢谢|辛苦了|明白|知道了|ok|thanks)[。!！,.，~～ ]*""", RegexOption.IGNORE_CASE)

    private fun kind(s: String): Kind = when {
        change.containsMatchIn(s) -> Kind.CHANGE
        listOf("无需", "不用", "不必", "不要", "不需要", "已提交").any(s::contains) -> Kind.NOTE
        reply.containsMatchIn(s) -> Kind.REPLY
        task.containsMatchIn(s) -> Kind.TODO
        time.containsMatchIn(s) -> Kind.TIME
        else -> Kind.NOTE
    }

    fun summarize(input: String): Result {
        require(input.length <= INPUT_LIMIT)
        val points = linkedMapOf<String, Point>()
        var hidden = false
        val lines = input.lineSequence().filterNot(String::isBlank).toList()
        val privateLines = lines.map(sensitive::containsMatchIn)
        val hasSecret = privateLines.any { it }
        lines.forEachIndexed { index, raw ->
            val besideSecret = privateLines.getOrNull(index - 1) == true || privateLines.getOrNull(index + 1) == true
            if (privateLines[index] || ((besideSecret || hasSecret) && detachedCode.containsMatchIn(raw.trim()))) {
                hidden = true
                return@forEachIndexed
            }
            for (piece in raw.split(split)) {
                val text = piece.replace(blanks, " ").trim()
                if (text.length < 2 || skip.matches(text) ||
                    (text.indexOf('：') in 1..16 && skip.matches(text.substringAfter('：').trim()))
                ) continue
                val key = text.trimEnd('。', '！', '.', '!', '，', ';', '；').lowercase()
                if (key.isBlank()) continue
                val category = kind(text)
                val summary = if (text.length <= PREVIEW) text else {
                    val offset = when (category) {
                        Kind.CHANGE -> change.find(text)
                        Kind.REPLY -> reply.find(text)
                        Kind.TODO -> task.find(text)
                        Kind.TIME -> time.find(text)
                        Kind.NOTE -> null
                    }?.range?.first ?: 0
                    val start = (offset - 42).coerceIn(0, text.length - PREVIEW)
                    val end = start + PREVIEW
                    val safeStart = if (text[start].isLowSurrogate()) start + 1 else start
                    val safeEnd = if (text[end - 1].isHighSurrogate()) end - 1 else end
                    (if (start > 0) "…" else "") + text.substring(safeStart, safeEnd) + (if (end < text.length) "…" else "")
                }
                points.putIfAbsent(key, Point(category, summary, index + 1))
            }
        }
        val ranked = points.values.sortedWith(compareBy<Point> { it.kind.ordinal }.thenByDescending { it.source })
        val picked = (ranked.distinctBy { it.kind } + ranked).distinct().take(6)
        return Result(picked.sortedWith(compareBy<Point> { it.kind.ordinal }.thenBy { it.source }), hidden, lines.size)
    }

    private val shortcuts = setOf(
        "消息摘要", "整理消息", "整理一段消息", "整理通知", "整理一下通知", "汇总消息",
        "提取消息重点", "提取重点", "摘录分析", "消息摘录分析", "看看消息", "总结消息",
        "重要通知", "有哪些重要消息", "今天有什么重要消息"
    )
    private val excerptRequest = Regex(
        """(?:提取重点|总结|摘要|分析|整理)(?:一下)?(?:这些|这段|以下|一段)?(?:消息|通知|聊天记录|文字)?"""
    )

    /** Match the same shortcut with or without pasted content. Never parse the excerpt as a command. */
    fun fromHome(text: String): String? {
        val raw = text.trimStart()
        val splitAt = raw.indexOfAny(charArrayOf('：', ':', '\r', '\n'))
        val command = (if (splitAt < 0) raw else raw.take(splitAt)).trimEnd().trimEnd('。', '!', '！')
            .removePrefix("请").trimStart().removePrefix("帮我").trimStart()
        if (splitAt < 0) return if (command in shortcuts) "" else null
        if (command !in shortcuts && !excerptRequest.matches(command)) return null
        // Keep this route even for oversized input. Returning null would send a private excerpt to chat.
        return raw.drop(splitAt + 1).trim()
    }
}
