// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.R

/** Small, deterministic suggestions. No user text or templates are interpreted as commands. */
internal object LocalInitiative {
    // An imminent plan is useful only while the person can still act on the suggestion.
    private const val SOON_WINDOW = 15 * LetterPolicy.MINUTE
    private val immediate = Regex("马上|快要|就要|正要|一会儿?|待会儿?|等会儿?|出门前|出发前")
    private val later = Regex("明天|后天|下周|下个月|周末|以后|改天")
    private val travel = Regex("出差|坐飞机|赶飞机|去机场|航班|高铁|火车站|收拾行李|短途旅行|出远门|去旅行|去旅游|去坐火车|出差清单|行李清单")
    private val interview = Regex("面试|应聘")
    private val appointment = Regex("去开会|开会前|做汇报|准备汇报|讲演|上台演讲")
    private val shopping = Regex("买菜|去超市|去菜场")
    private val outing = Regex("出门|出发")
    private val school = Regex("去上学|去学校|开学|上学前")
    private val gym = Regex("去健身|去游泳|去打球|去跑步")
    private val plan = Regex("我(?:们)?(?:马上|明天|准备|今晚|打算|等下|要|想去)|出门前|出发前|清单|带什么|准备什么|怎么收拾")
    private val explicit = Regex("清单|要带什么|该带什么|需要带哪些|该准备什么|需要准备什么|帮我收拾")
    private val refuse = Regex("不去|别去|没去|还没决定|不需要|不要|别帮|不用|不想|未必|不确定|不打算|如果|例如|假如|取消|已经|(?:别|不)列")
    private val negative = Regex("已经|不打算|不用|不需要|不必|无需|别再|取消|不想|不准备|决定不|不去|不会去|假如|如果|(?i:password|secret|token)|[@]")
    private val courtesy = Regex("^(行啊?|嗯+|好的?|好的呀|收到|了解|没问题|明白了?|知道了|谢谢你?|辛苦了|你好|早安|晚安|再见|再聊|ok|thanks)[\\p{P}\\s]*$", RegexOption.IGNORE_CASE)
    private val closedPlan = Regex(
        """^(?:好吧[，, ]*)?(?:我(?:们)?)?(?:这次|今天|现在|刚刚|刚)?(?:已经|已)?""" +
            """(?:(?:行程|计划|安排|航班|活动|会议|面试)?(?:已(?:经)?)?(?:取消|结束|完成)|""" +
            """(?:不去|不用去|不出门|不用出门|不打算去|不想去)(?:[\p{L}]{1,10}了)?|""" +
            """(?:到达|抵达|到)(?:了)?(?:机场|车站|高铁站|火车站|目的地|家|学校|公司|会场|超市|健身房)?|""" +
            """办好|弄好|处理好|搞定|出发|出门)(?:了|啦|了呀)?[。！!\s]*$"""
    )

    fun resolved(text: String): Boolean = closedPlan.matches(text.trim()) &&
        listOf("了", "啦", "已", "取消", "完成", "搞定", "刚", "不去", "不出门").any(text::contains)

    fun soon(text: String): Boolean =
        immediate.containsMatchIn(text) && !later.containsMatchIn(text) && !negative.containsMatchIn(text)

    fun expiresAt(text: String, created: Long): Long =
        if (soon(text)) if (created > Long.MAX_VALUE - SOON_WINDOW) Long.MAX_VALUE else created + SOON_WINDOW
        else Long.MAX_VALUE

    fun smallTalk(text: String): Boolean = courtesy.matches(text.trim())

    private fun supplies(text: String) = when {
        travel.containsMatchIn(text) -> R.string.nim_travel_check
        interview.containsMatchIn(text) -> R.string.nim_interview_check
        appointment.containsMatchIn(text) -> R.string.nim_meeting_check
        shopping.containsMatchIn(text) -> R.string.nim_shopping_check
        school.containsMatchIn(text) -> R.string.nim_school_check
        gym.containsMatchIn(text) -> R.string.nim_gym_check
        outing.containsMatchIn(text) -> R.string.nim_list_default
        else -> null
    }

    /** Provide an editable starting point. Never use a template in place of a list the user supplied. */
    fun checklist(text: String, allowPlans: Boolean, strings: (Int) -> String): NimErrand? {
        val line = text.trim().trimEnd('。', '！', '!', '?', '？')
        if (line.length !in 2..72 || line.any { it in "：:，,、\n" || LetterPolicy.unsafeChar(it) } ||
            !LetterPolicy.wellFormed(line)) return null
        if (negative.containsMatchIn(line) || refuse.containsMatchIn(line) ||
            LetterPolicy.sensitive(line) || "提醒" in line) return null
        val template = when (line.lowercase().removePrefix("please ").removePrefix("make a ")) {
            "packing checklist", "travel checklist" -> R.string.nim_travel_check
            "shopping checklist" -> R.string.nim_shopping_check
            "interview checklist" -> R.string.nim_interview_check
            "meeting checklist" -> R.string.nim_meeting_check
            else -> null
        }
        if (template != null) return NimErrand(TaskKind.CHECKLIST, strings(template))
        if (!explicit.containsMatchIn(line) && !(allowPlans && plan.containsMatchIn(line))) return null
        if ("清单" in line && !line.endsWith("清单")) return null
        return supplies(line)?.let { NimErrand(TaskKind.CHECKLIST, strings(it)) }
    }

    fun suggestion(text: String, strings: (Int) -> String): PartnerReply {
        val clean = LetterPolicy.normalized(text)
        if (negative.containsMatchIn(clean) || refuse.containsMatchIn(clean) ||
            LetterPolicy.sensitive(text)) return PartnerReply(emptyList())
        val topic = LetterPolicy.topic(text)
        val items = if (topic == 2) supplies(clean) else null
        if (items != null) {
            val list = strings(items)
            val lines = LetterPolicy.split(strings(R.string.nim_thought_of_list) + "\n" + list)
            if (lines.isEmpty()) return PartnerReply(emptyList())
            return PartnerReply(lines, checklist = LetterPolicy.sanitize(list, 360))
        }
        val template = when (topic) {
            1 -> R.string.mail_choice
            2 -> R.string.mail_plan
            3 -> R.string.mail_interest
            else -> return PartnerReply(emptyList())
        }
        val plain = LetterPolicy.safePrefix(text, 64)
        return PartnerReply(LetterPolicy.split(strings(template).replace("%1\$s", plain)))
    }
}
