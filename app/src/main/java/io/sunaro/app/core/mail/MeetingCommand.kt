// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.core.letters.NimErrand

internal enum class MeetingCommandMode { ADD, UPDATE, CANCEL }

/** Only typed or dictated requests may choose a message and reminder. Mail content is never a command. */
internal data class MeetingCommand(
    val ordinal: String,
    val lead: Int?,
    val unclear: Boolean,
    val mode: MeetingCommandMode = MeetingCommandMode.ADD
) {
    fun index(selected: Int, count: Int) = NimConnectors.mailIndex(ordinal, selected, count)

    companion object {
        private val request = Regex(
            """^(?:请你?|麻烦你?)?(?:帮我)?(?:把|将)?""" +
                """(?:(?:第([0-9一二三四五六七八九十两]{1,3})|这|刚才那|那)封(?:邮件|信)?(?:里|中)?(?:的)?|这个|这场)?""" +
                """(?:会议邀请|会议|邀请|日程)?(?:添加到|加到|加入|放进|放到|记到|存到)(?:我的|系统)?日历(.*)$"""
        )
        private val updateRequest = Regex(
            """^(?:请你?|麻烦你?)?(?:帮我)?(?:把|将|按|根据)?""" +
                """(?:(?:第([0-9一二三四五六七八九十两]{1,3})|这|刚才那|那)封(?:邮件|信)?(?:里|中)?(?:的)?)""" +
                """(?:(?:会议|日程|邀请)(?:改期|变更|更新)|(?:更新|同步)(?:会议|日程)(?:提醒|变更)?)(.*)$"""
        )
        private val cancelRequest = Regex(
            """^(?:请你?|麻烦你?)?(?:帮我)?(?:把|将|按|根据)?""" +
                """(?:(?:第([0-9一二三四五六七八九十两]{1,3})|这|刚才那|那)封(?:邮件|信)?(?:里|中)?(?:的)?)""" +
                """(?:(?:会议|日程|邀请)取消|取消(?:会议|日程)(?:提醒)?)(.*)$"""
        )
        private val reminder = Regex("""^[，,、]?(?:并且|并|再|然后|顺便)?(?:在)?(?:会前|提前)(.{1,16})提醒(?:一下)?我?(?:一下)?$""")

        fun parse(input: String): MeetingCommand? {
            if (input.length !in 4..160 || input.any { it.isISOControl() }) return null
            val text = input.trimEnd('。', '！', '!').replace(" ", "")
            cancelRequest.matchEntire(text)?.destructured?.let { (ordinal, suffix) ->
                return MeetingCommand(ordinal, null, suffix.isNotEmpty(), MeetingCommandMode.CANCEL)
            }
            updateRequest.matchEntire(text)?.destructured?.let { (ordinal, suffix) ->
                if (suffix.isEmpty()) return MeetingCommand(ordinal, null, false, MeetingCommandMode.UPDATE)
                if ("提醒" !in suffix && "提前" !in suffix && "会前" !in suffix) {
                    return MeetingCommand(ordinal, null, true, MeetingCommandMode.UPDATE)
                }
                val lead = reminder.matchEntire(suffix)?.groupValues?.get(1)?.let(NimErrand::leadMinutes)
                    ?.takeIf { it in 1..1440 }
                return MeetingCommand(ordinal, lead, lead == null, MeetingCommandMode.UPDATE)
            }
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
