// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.core.letters.NimErrand

/** Only typed or dictated requests may choose a message and reminder. Mail content is never a command. */
internal data class MeetingCommand(val ordinal: String, val lead: Int?, val unclear: Boolean) {
    fun index(selected: Int, count: Int): Int? {
        val index = when {
            ordinal.isNotEmpty() -> NimConnectors.follow("第" + ordinal + "封")?.index
            selected >= 0 -> selected
            count == 1 -> 0
            else -> null
        }
        return index?.takeIf { it in 0 until count }
    }

    companion object {
        private val request = Regex(
            """^(?:请你?|麻烦你?)?(?:帮我)?(?:把|将)?""" +
                """(?:(?:第([0-9一二三四五六七八九十两]{1,3})|这|刚才那|那)封(?:邮件|信)?(?:里|中)?(?:的)?|这个|这场)?""" +
                """(?:会议邀请|会议|邀请|日程)?(?:添加到|加到|加入|放进|放到|记到|存到)(?:我的|系统)?日历(.*)$"""
        )
        private val reminder = Regex("""^[，,、]?(?:并且|并|再|然后|顺便)?(?:在)?(?:会前|提前)(.{1,16})提醒(?:一下)?我?(?:一下)?$""")

        fun parse(input: String): MeetingCommand? {
            if (input.length !in 4..160 || input.any { it.isISOControl() }) return null
            val text = input.trimEnd('。', '！', '!').replace(" ", "")
            val (ordinal, suffix) = request.matchEntire(text)?.destructured ?: return null
            if (suffix.isEmpty()) return MeetingCommand(ordinal, null, false)
            if ("提醒" !in suffix && "提前" !in suffix && "会前" !in suffix) return null
            // Keep malformed compound instructions local. Never silently drop a second action.
            val lead = reminder.matchEntire(suffix)?.groupValues?.get(1)?.let(NimErrand::leadMinutes)
                ?.takeIf { it in 1..1440 }
            return MeetingCommand(ordinal, lead, lead == null)
        }
    }
}
