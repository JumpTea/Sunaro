// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.hub.BusySlot
import io.sunaro.app.core.hub.CalendarDraft

/** Only a preview. Text from an attachment cannot create an executable queue. */
internal object ToolPlan {
    private val instruction = Regex("""^(?:(?:先|再|然后|最后|请|帮我)\s*)*(邮件|发邮件|短信|发短信|日历|安排日历|打电话|拨号|Slack)(?:给)?[ ：:]+(.+)$""",
        RegexOption.IGNORE_CASE)
    private val recipient = Regex("""^([^ ：:]+)[ ：:]+(.+)$""")

    fun parse(input: String): List<AppStep> {
        if (input.length !in 1..2000) return emptyList()
        val lines = input.split('\n', '；').map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size !in 1..5) return emptyList()
        val steps = mutableListOf<AppStep>()
        for (line in lines) {
            val prefix = Regex("""^等([1-5](?:、[1-5])*)完成后[， ]*""").find(line)
            val dependencies = prefix?.groupValues?.get(1)?.split("、")?.map { it.toInt() }.orEmpty()
            if (dependencies.any { it > steps.size } || dependencies.distinct().size != dependencies.size)
                return emptyList()
            val (verb, value) = instruction.matchEntire(line.drop(prefix?.value?.length ?: 0))?.destructured ?: return emptyList()
            val step = when (verb) {
                "日历", "安排日历" -> AppStep(NimTool.CALENDAR, "", value)
                "打电话", "拨号" -> AppStep(NimTool.PHONE, value, "")
                "邮件", "发邮件", "短信", "发短信" -> {
                    val (to, body) = recipient.matchEntire(value)?.destructured ?: return emptyList()
                    AppStep(if (verb.endsWith("邮件")) NimTool.EMAIL else NimTool.SMS, to, body)
                }
                else -> AppStep(NimTool.SLACK, "", value)
            }
            val expanded = if (step.text == "同上") step.copy(text = steps.lastOrNull()?.text ?: return emptyList())
                else step
            if (!expanded.valid() || steps.any { it.copy(requires = emptySet()) == expanded }) return emptyList()
            val required = dependencies.toSet() + if (step.text == "同上") setOf(steps.size) else emptySet()
            steps += expanded.copy(requires = required)
        }
        return steps
    }

    fun calendar(draft: CalendarDraft) = AppStep(NimTool.CALENDAR, "", draft.title, draft.start)

    fun conflict(start: Long, slots: List<BusySlot>?): Boolean? {
        val end = if (start > Long.MAX_VALUE - 60 * LetterPolicy.MINUTE) Long.MAX_VALUE
            else start + 60 * LetterPolicy.MINUTE
        return slots?.any { it.start < end && it.end > start }
    }

    fun checklist(text: String): List<String> = text.lineSequence().map(String::trim)
        .filter { it.startsWith("- [ ] ") || it.startsWith("□") || it.startsWith("待办：") }
        .map { it.removePrefix("- [ ] ").removePrefix("□").removePrefix("待办：").trim() }
        .filter { it.isNotBlank() }.distinct().take(12).toList()
}
