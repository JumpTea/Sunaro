// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

internal enum class CaptureKind { NOTE, CHECKLIST }
internal enum class CaptureOrigin { DIRECT, MAIL, AGENDA }

/** Parsed only from the user's own input. No model tool or mail body can select a destination. */
internal class CaptureCommand private constructor(
    val kind: CaptureKind,
    val origin: CaptureOrigin,
    val ordinal: String? = null,
    val content: String = "",
    val unclear: Boolean = false
) {
    val fromMail get() = origin == CaptureOrigin.MAIL
    val fromAgenda get() = origin == CaptureOrigin.AGENDA
    val inputProblem get() = when (quickBlocked(content)) {
        null, MailBlock.EMPTY -> null
        MailBlock.TOO_LONG -> "笔记内容过长，请分段保存。"
        else -> "内容包含敏感信息或不可见字符，请修改后再试。"
    }
    fun index(selected: Int, count: Int) = ordinal?.let { NimConnectors.mailIndex(it, selected, count) }
    val label get() = when {
        fromAgenda -> "把剩余待办存成笔记"
        !fromMail -> "记笔记"
        kind == CaptureKind.NOTE -> "把邮件存为笔记"
        else -> "整理邮件待办"
    }

    companion object {
        private const val POLITE = """(?:请你?|麻烦你?)?(?:帮我)?"""
        private const val SAVE = """(?:保存为|保存成|保存到|存为|存成|存到|存进|记为|记成|记到|记进|写入|加入|添加到|放进|转为|转成|整理成)"""
        private const val TASKS = """(?:待办(?:事项|清单)?|任务(?:清单)?|行动项|清单)"""
        private val directNote = Regex(
            "^" + POLITE + """(?:记|写|新建|创建|新增|添加|保存)(?:一?[条篇个份则])?(?:本地)?笔记"""
        )
        private val mail = Regex(
            "^" + POLITE + """(?:把|将|从)?(整理一下|整理|提取|列出|找出)?""" +
                """(?:第([0-9一二三四五六七八九十两]{1,3})|这|刚才那|那)封(?:电子)?(?:邮件|信)?(?:里|中)?(?:的)?(.*)$""",
            RegexOption.DOT_MATCHES_ALL
        )
        private val negation = Regex("""^(?:不用|别|不要|不需要|不想|不必)""")
        private val agenda = Regex(
            "^" + POLITE + """(?:把|将)?(?:(?:还?没(?:有)?(?:完成|办完|做完|做|办)|未完成|剩余|剩下|待处理|我的)的?)?""" +
                """(?:待办(?:事项|清单)?|提醒(?:和清单)?|清单)(?:里|中)?(?:的)?(.*)$""",
            RegexOption.DOT_MATCHES_ALL
        )
        private val agendaGeneric = Regex(
            "^" + POLITE + """(?:把|将)?(?:还?没(?:有)?(?:完成|办完|做完|做|办)|未完成|剩余|剩下|待处理)的?""" +
                """(?:事|事项|任务)(?:里|中)?(?:的)?(.*)$""",
            RegexOption.DOT_MATCHES_ALL
        )
        private val toNote = Regex("""(?:内容|正文|原文)?$SAVE(?:一?[条篇个份则])?(?:我的|本地)?笔记本?""")
        private val toList = Regex("""(?:$TASKS)?(?:$SAVE|列成|生成)(?:一?[个份张])?$TASKS""")
        private val tasks = Regex(TASKS)
        private val extract = Regex("""(?:(?:提取|整理|列出|找出)(?:一下)?$TASKS|$TASKS(?:列出来|整理一下|提取出来))""")
        private val destination = Regex("""^(?:内容|正文|原文)?(?:$SAVE|整理|提取|$TASKS).*?(?:笔记|待办|清单|行动项|空档|空闲|安排|小时|分钟|时间)""")
        private val noteKeyword = Regex("""笔记""")

        fun parse(input: String): CaptureCommand? {
            val raw = input.trim()
            if (raw.length < 3) return null
            directNote.find(raw)?.let { match ->
                val rest = raw.substring(match.value.length)
                if (rest.isEmpty() || rest in setOf("。", "！", "!")) {
                    return CaptureCommand(CaptureKind.NOTE, CaptureOrigin.DIRECT)
                }
                if (rest.first() !in "：:，, \t\r\n") return null
                val content = rest.trimStart().let {
                    if (it.firstOrNull() in listOf('：', ':', '，', ',')) it.drop(1).trim() else it
                }
                return CaptureCommand(CaptureKind.NOTE, CaptureOrigin.DIRECT, content = content)
            }
            val text = raw.take(240).replace(" ", "").trimEnd('。', '！', '!')
            mail.matchEntire(text)?.destructured?.let { (verb, ordinal, action) ->
                val target = when {
                    verb.isEmpty() && toNote.matches(action) -> CaptureKind.NOTE
                    toList.matches(action) || extract.matches(action) || verb.isNotEmpty() && tasks.matches(action) ->
                        CaptureKind.CHECKLIST
                    else -> null
                }
                // Keep a mixed request local, without opening mail or dropping a second action.
                if (target == null && !destination.containsMatchIn(action) && !(verb.isNotEmpty() && tasks.containsMatchIn(action))) {
                    return null
                }
                return CaptureCommand(
                    target ?: CaptureKind.NOTE,
                    CaptureOrigin.MAIL,
                    ordinal,
                    unclear = target == null || raw.length > 240
                )
            }
            if (raw.contains('？') || raw.contains('?') || negation.containsMatchIn(text)) return null
            if ('封' in text || "邮件" in text || '信' in text) return null
            val agendaAction = agenda.matchEntire(text)?.groupValues?.get(1)
                ?: agendaGeneric.matchEntire(text)?.groupValues?.get(1)
                ?: return null
            return when {
                toNote.matches(agendaAction) ->
                    CaptureCommand(CaptureKind.NOTE, CaptureOrigin.AGENDA, unclear = raw.length > 240)
                toNote.containsMatchIn(agendaAction) || noteKeyword.containsMatchIn(agendaAction) ->
                    CaptureCommand(CaptureKind.NOTE, CaptureOrigin.AGENDA, unclear = true)
                else -> null
            }
        }
    }
}
