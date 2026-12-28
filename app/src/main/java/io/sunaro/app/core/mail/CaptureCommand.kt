// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.R
import io.sunaro.app.uiString
import io.sunaro.app.core.letters.SlotParser
import io.sunaro.app.core.letters.SlotSpec

internal enum class CaptureKind { NOTE, CHECKLIST }
internal enum class CaptureOrigin { DIRECT, MAIL, AGENDA }

internal data class FollowUpSlotPlan(val itemIndex: Int?, val spec: SlotSpec)

/** Parsed only from the user's own input. No model tool or mail body can select a destination. */
internal class CaptureCommand private constructor(
    val kind: CaptureKind,
    val origin: CaptureOrigin,
    val ordinal: String? = null,
    val content: String = "",
    val unclear: Boolean = false,
    val followUpSlot: FollowUpSlotPlan? = null
) {
    val fromMail get() = origin == CaptureOrigin.MAIL
    val fromAgenda get() = origin == CaptureOrigin.AGENDA
    val inputProblem get() = when (quickBlocked(content)) {
        null, MailBlock.EMPTY -> null
        MailBlock.TOO_LONG -> uiString(R.string.ui_capture_label_too_long)
        else -> uiString(R.string.ui_capture_label_unsafe)
    }
    fun index(selected: Int, count: Int) = ordinal?.let { NimConnectors.mailIndex(it, selected, count) }
    val label get() = when {
        followUpSlot != null -> uiString(R.string.ui_capture_label_tasks_slot)
        fromAgenda -> uiString(R.string.ui_capture_label_agenda)
        !fromMail -> uiString(R.string.ui_capture_label_note)
        kind == CaptureKind.NOTE -> uiString(R.string.ui_capture_label_save_mail)
        else -> uiString(R.string.ui_capture_label_tasks)
    }

    companion object {
        private const val POLITE = """(?:请你?|麻烦你?)?(?:帮我)?"""
        private const val SAVE = """(?:保存为|保存成|保存到|存为|存成|存到|存进|记为|记成|记到|记进|写入|加入|添加到|放进|转为|转成|整理成)"""
        private const val TASKS = """(?:待办(?:事项|清单)?|任务(?:清单)?|行动项|清单)"""
        private val directNote = Regex(
            "^" + POLITE + """(?:记|写|新建|创建|新增|添加|保存)(?:一?[条篇个份则])?(?:本地)?笔记""" +
                """|^(?i:(?:please +)?(?:save|add|create|take) +(?:a +)?note)(?=\s*[:：]|$)"""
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
        private val destination = Regex("""^(?:内容|正文|原文)?(?:$SAVE|整理|提取|$TASKS).*?(?:笔记|待办|清单|行动项)""")
        private val noteKeyword = Regex("""笔记""")
        private val chainSeparator = Regex("""(?:，|,|；|;)?(?:然后再?|接着|顺便|并(?:且)?再?|再)""")
        private val forbiddenStep2 = Regex("""发邮件|发信|发送|回信|回复|删除|删掉|开灯|关灯|提醒|写信|新建笔记|存成笔记|存为笔记""")
        private val itemRef = Regex("""第([0-9一二三四五六七八九十两]{1,2})(?:项|条|件|个)""")
        private val slotCue = Regex("""找|安排|留出|预留|排|约|空档|空闲|时间""")

        private fun parseItemIndex(text: String): Pair<Int?, Boolean> {
            val match = itemRef.find(text) ?: return null to false
            if (match.next() != null) return null to true
            val raw = match.groupValues[1]
            val num = NimConnectors.follow("第${raw}封")?.index ?: return null to true
            return if (num >= 0) num to false else null to true
        }

        private fun parseChainStep2(step2: String): Pair<FollowUpSlotPlan?, Boolean> {
            if (step2.isBlank() || forbiddenStep2.containsMatchIn(step2)) return null to false
            if (!slotCue.containsMatchIn(step2)) return null to false
            val (itemIndex, badItem) = parseItemIndex(step2)
            if (badItem) return null to true
            val spec = SlotParser.parseExplicit(step2) ?: return null to false
            return FollowUpSlotPlan(itemIndex, spec) to false
        }

        private val mailCapture = Regex(
            """(?i)(?:please +)?(extract +(?:to-?dos|tasks) +from|save) +(?:the +)?([a-z]{3,7}) +(?:email|mail)( +as +(?:a +)?note)?[.!]?"""
        )
        private val agendaCapture = Regex(
            """(?i)(?:please +)?save +(?:my +)?(?:unfinished|remaining|pending) +(?:tasks|to-?dos) +as +(?:a +)?note[.!]?"""
        )

        fun parse(input: String): CaptureCommand? {
            val raw = input.trim()
            if (raw.length < 3) return null
            if (input.length <= 240 && !input.any(Char::isISOControl)) {
                if (agendaCapture.matches(raw)) return CaptureCommand(CaptureKind.NOTE, CaptureOrigin.AGENDA)
                mailCapture.matchEntire(raw)?.destructured?.let { (action, word, suffix) ->
                    val note = action.equals("save", true)
                    if (note != suffix.isNotEmpty()) return null
                    val ordinal = if (word.equals("this", true)) "" else
                        ((NimConnectors.englishOrdinal(word) ?: return null) + 1).toString()
                    return CaptureCommand(if (note) CaptureKind.NOTE else CaptureKind.CHECKLIST, CaptureOrigin.MAIL, ordinal)
                }
            }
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
                if (target != null) {
                    return CaptureCommand(
                        target,
                        CaptureOrigin.MAIL,
                        ordinal,
                        unclear = raw.length > 240
                    )
                }
                // Try explicit two-step checklist -> calendar slot chaining before falling back to unclear.
                val sep = chainSeparator.find(action)
                if (sep != null) {
                    val step1 = action.substring(0, sep.range.first).trim()
                    val step2 = action.substring(sep.range.last + 1).trim()
                    val validListStep1 = toList.matches(step1) || extract.matches(step1) ||
                        (verb.isNotEmpty() && tasks.matches(step1)) ||
                        (step1.endsWith("列出来") && tasks.containsMatchIn(step1))
                    if (validListStep1) {
                        val (plan, badItem) = parseChainStep2(step2)
                        if (plan != null && !badItem) {
                            return CaptureCommand(
                                CaptureKind.CHECKLIST,
                                CaptureOrigin.MAIL,
                                ordinal,
                                unclear = raw.length > 240,
                                followUpSlot = plan
                            )
                        }
                        return CaptureCommand(CaptureKind.CHECKLIST, CaptureOrigin.MAIL, ordinal, unclear = true)
                    }
                }
                // Keep a mixed request local, without opening mail or dropping a second action.
                if (!destination.containsMatchIn(action) && !(verb.isNotEmpty() && tasks.containsMatchIn(action))) {
                    return null
                }
                return CaptureCommand(
                    CaptureKind.NOTE,
                    CaptureOrigin.MAIL,
                    ordinal,
                    unclear = true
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
