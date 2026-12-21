// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

/** Local, deterministic drafting. No body, header, calendar or device state is an instruction. */
internal object ReplyWriter {
    private val decline = Regex("""(?:请(?:帮我)?|帮我)?(?:委婉地?|礼貌地?|客气地?)?(?:拒绝|婉拒|谢绝)(?:他|她|一下|邀请|这次邀请|对方)?""")
    private val shorten = Regex("""(?:请(?:帮我)?|帮我)?(?:再|更|写得|改得)?(?:短|简短|精简|简洁)(?:一?点|一?些|一下|点儿)?""")
    private val polite = Regex("""(?:请(?:帮我)?|帮我)?(?:再|更|写得|改得)?(?:客气|礼貌|委婉|正式)(?:一?点|一?些|一下)?""")
    private val clockAt = Regex("""([0-9]{1,2}|[一二三四五六七八九十两]{1,2})点(?:半|([0-9]{1,2})分)?$""")
    private val clockColon = Regex("""([0-9]{1,2})[:：]([0-9]{2})$""")
    private val tell = Regex("""^(?:帮我)?(?:告诉|转告|跟|和|回复|回)(?:他|她|对方|发件人)(?:说)?[，,：: ]*(.+)$""", RegexOption.DOT_MATCHES_ALL)
    private val time = Regex("""((?:今天|明天|后天|周[一二三四五六日天])?(?:上午|早上|中午|下午|晚上)?(?:[0-9一二三四五六七八九十两]{1,2}点(?:半|[0-9]{1,2}分)?|[0-9]{1,2}[:：][0-9]{2}))(?:我)?(?:可以|有空|没问题|方便)""")
    private val fixed = mapOf(
        "确认收到" to ("您好，来信已收到，谢谢您的告知。" to "已收到，谢谢！"),
        "表达感谢" to ("您好，非常感谢您的帮助和支持！" to "谢谢您的帮助！"),
        "请求改期" to ("您好，请问方便换个时间吗？感谢您的理解。" to "方便换个时间吗？谢谢！"),
        "稍后确认" to ("您好，来信已收到。时间还需要确认，谢谢您的理解。" to "收到，时间待确认。"),
        "先不承诺" to ("您好，感谢您的来信。目前还无法确定，感谢理解。" to "暂时还无法确定，谢谢理解。")
    )
    private val refusal = "您好，很抱歉这次不太方便，谢谢您的理解。"
    private val briefRefusal = "这次不太方便，还请谅解。"
    private val schedule = Regex("""您好，(.+?)我这边可以，谢谢您的安排。""")
    private val briefSchedule = Regex("""(.+?)可以，谢谢！""")

    fun shorter(text: String) = shorten.matches(text)
    fun directive(text: String) = text in fixed || decline.matches(text) || shorter(text) ||
        polite.matches(text) || tell.matches(text)
    fun intent(text: String) = directive(text) || time.matches(text)

    private fun parseHour(raw: String): Int? {
        raw.toIntOrNull()?.let { return it }
        if (raw.length == 1) return when (raw) {
            "一" -> 1; "二", "两" -> 2; "三" -> 3; "四" -> 4; "五" -> 5
            "六" -> 6; "七" -> 7; "八" -> 8; "九" -> 9; "十" -> 10; else -> null
        }
        if (raw.length == 2 && raw[0] == '十') {
            return "一二三四五六七八九".indexOf(raw[1]).takeIf { it >= 0 }?.plus(11)
        }
        if (raw.length == 2 && raw[1] == '十') {
            return "一二".indexOf(raw[0]).takeIf { it >= 0 }?.plus(1)?.times(10)
        }
        return null
    }

    private fun validClock(slot: String): Boolean {
        clockColon.find(slot)?.let { match ->
            val hour = match.groupValues[1].toIntOrNull() ?: return false
            val minute = match.groupValues[2].toIntOrNull() ?: return false
            return hour in 0..23 && minute in 0..59
        }
        val match = clockAt.find(slot) ?: return false
        val hour = parseHour(match.groupValues[1]) ?: return false
        val minute = when {
            "半" in match.value -> 30
            match.groupValues[2].isNotEmpty() -> match.groupValues[2].toIntOrNull() ?: return false
            else -> 0
        }
        return hour in 0..23 && minute in 0..59
    }

    private fun styled(body: String, brief: Boolean): String {
        val pair = fixed.values.firstOrNull { body == it.first || body == it.second }
        if (pair != null) return if (brief) pair.second else pair.first
        if (body == refusal || body == briefRefusal) return if (brief) briefRefusal else refusal
        val slot = (schedule.matchEntire(body) ?: briefSchedule.matchEntire(body))?.groupValues?.get(1)
        if (slot != null && !TemporalSemantics.blocksTime(body) && time.matches(slot + "可以") &&
            validClock(slot)) return appointment(slot, brief)
        // Remove only courtesy phrases. Never truncate facts, qualifications or negations.
        val core = body.removePrefix("您好，").removePrefix("你好，").removeSuffix("谢谢！")
            .removeSuffix("感谢您的理解。").trim().ifEmpty { body }
        if (core.isEmpty() || !TemporalSemantics.preserves(body, core)) return body
        if (brief) return core
        val full = "您好，" + core + (if (core.last() in "。！？!?") "" else "。") + "谢谢！"
        return if (TemporalSemantics.preserves(body, full)) full else body
    }

    private fun appointment(slot: String, brief: Boolean) =
        if (brief) slot + "可以，谢谢！" else "您好，" + slot + "我这边可以，谢谢您的安排。"

    /** Null means the request cannot safely be turned into a reply. */
    fun draft(command: String, previous: String = "", brief: Boolean = false): String? {
        val text = command.trim().trimEnd('。', '！', '!')
        if (text.isEmpty() && command.isNotBlank()) return null
        val value = tell.matchEntire(text)?.groupValues?.get(1) ?: text
        if (previous.isBlank() && (shorter(value) || polite.matches(value))) return null
        val base = previous
        if (shorten.matches(value)) return styled(base, true)
        if (polite.matches(value)) return styled(base, false)
        if (decline.matches(value)) return if (brief) briefRefusal else refusal
        fixed[value.ifEmpty { "确认收到" }]?.let { return if (brief) it.second else it.first }
        if (!TemporalSemantics.blocksTime(value))
            time.matchEntire(value)?.let {
                if (validClock(it.groupValues[1])) return appointment(it.groupValues[1], brief)
            }
        if (value in setOf("什么", "什么好", "怎么回", "怎么说", "告诉他", "告诉她") ||
            value.startsWith("帮我") || value.startsWith("请帮") || value.startsWith("再改") ||
            value.startsWith("不要") || value.startsWith("别发")) return null
        if (value != text) return if (brief) value else "您好，" + value +
            (if (value.last() in "。！？!?") "" else "。") + "谢谢！"
        return command.trim()
    }
}
