// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.R
import io.sunaro.app.uiString
import java.text.Normalizer
import java.time.ZoneId

internal enum class BriefCategory { CHANGED, DECISION, URGENT, CHECKLIST, MAIL }

internal data class BriefItem(
    val category: BriefCategory,
    val title: String,
    val detail: String,
    val taskId: String? = null
)

/**
 * Prioritizes and deduplicates brief items across changed monitors, pending decisions,
 * urgent reminders, checklists, and mail subjects so the same topic is not repeated.
 */
internal object DayBriefRanker {
    private const val LIMIT = 6
    private val stripPunct = Regex("""[\s\p{P}\p{S}]+""")
    private val hidden = Regex("""[\p{Cf}\p{Cc}]""")
    private val spaces = Regex("""\s+""")
    private val subjectPrefixes = Regex(
        """^(?:(?:(?:re|fwd?|回复|转发|改期|取消|变更|会议改期|会议取消) *:|【 *(?:改期|取消|会议改期|会议取消|会议变更|变更|通知) *】) *)++""",
        RegexOption.IGNORE_CASE
    )

    // Compare the full topic. Meeting and brief display titles may be clipped at 80 characters.
    private fun fullTitle(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .replace(hidden, "").trim().replace(spaces, " ").replaceFirst(subjectPrefixes, "")

    fun normalizedTopic(text: String): String = topicKey(fullTitle(text))

    private fun topicKey(title: String) = title.replace(stripPunct, "").lowercase()

    private fun safeTake(text: String, limit: Int): String {
        if (text.length <= limit) return text
        if (limit <= 0) return ""
        val cut = if (text[limit - 1].isHighSurrogate() && text[limit].isLowSurrogate()) limit - 1 else limit
        return text.substring(0, cut)
    }

    fun rank(
        box: Mailbox,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        mailSubjects: List<String> = emptyList()
    ): List<BriefItem> {
        if (box.paused) return emptyList()
        val raw = mutableListOf<BriefItem>()

        // 1. Items with detected changes.
        for (monitor in box.monitors.filter { it.change.isNotEmpty() }) {
            val title = monitor.keyword.ifBlank { monitor.change }.trim()
            raw += BriefItem(BriefCategory.CHANGED, title, uiString(R.string.ui_brief_changed, safeTake(title, 80)))
        }

        // 2. Pending decisions (meeting confirmation or task decision).
        box.meeting?.takeIf { it.valid(now) }?.let { meeting ->
            raw += BriefItem(
                BriefCategory.DECISION,
                meeting.title,
                uiString(R.string.ui_brief_confirm_meeting, safeTake(meeting.title, 70)),
                taskId = meeting.id
            )
        }
        for (task in box.tasks.filter { !it.offline && !it.handled && it.needsDecision }) {
            val title = task.goal.lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { task.goal }
            raw += BriefItem(
                BriefCategory.DECISION,
                title,
                uiString(R.string.ui_brief_confirm, safeTake(title, 80)),
                taskId = task.id
            )
        }

        // 3. Urgent / expiring reminders and remaining checklists.
        val urgentCutoff = now + 6L * 3_600_000L
        val checklistTopics = mutableSetOf<String>()
        for (task in NimAgenda.pending(box.tasks)) {
            val title = if (task.kind == TaskKind.CHECKLIST) {
                val remaining = DraftProtocol.pendingItems(task.goal)
                    .filterIndexed { i, _ -> i !in task.checked }
                remaining.mapTo(checklistTopics, ::normalizedTopic)
                remaining.joinToString("、").ifBlank { task.goal }
            } else {
                task.goal.lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { task.goal }
            }
            val isUrgent = task.kind == TaskKind.REMINDER && (task.awaitsUser || task.due in 1..urgentCutoff)
            val category = if (isUrgent) BriefCategory.URGENT else BriefCategory.CHECKLIST
            val prefix = when {
                task.awaitsUser -> uiString(R.string.ui_brief_pending)
                isUrgent -> uiString(R.string.ui_brief_due)
                task.kind == TaskKind.CHECKLIST -> uiString(R.string.ui_brief_checklist)
                else -> uiString(R.string.ui_brief_task)
            }
            raw += BriefItem(category, title, "$prefix ${safeTake(title, 80)}", taskId = task.id)
        }

        // Reserve space for each urgent reminder, even when separate deadlines share a title.
        // Other sources can fill the remaining slots in the usual presentation order.
        val seen = mutableSetOf<String>()
        val result = mutableListOf<BriefItem>()
        for (item in raw.sortedBy { if (it.category == BriefCategory.URGENT) -1 else it.category.ordinal }) {
            val topic = normalizedTopic(item.title)
            if (topic.isNotEmpty() && !seen.add(topic) && item.category != BriefCategory.URGENT) continue
            result += item
            if (result.size >= LIMIT) break
        }
        result.sortBy { it.category.ordinal }

        // 4. Compare mail against individual pending lines as well as whole local titles.
        seen += checklistTopics
        for (subject in mailSubjects) {
            if (result.size >= LIMIT) break
            val title = fullTitle(subject)
            val topic = topicKey(title)
            if (topic.isEmpty() || !seen.add(topic)) continue
            val clean = subject.replace(hidden, "").trim()
            result += BriefItem(BriefCategory.MAIL, safeTake(title, 80), uiString(R.string.ui_brief_mail, safeTake(clean, 80)))
        }
        return result
    }

    fun formatTasksSummary(
        box: Mailbox,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        mailSubjects: List<String> = emptyList()
    ): String {
        if (box.paused) return uiString(R.string.ui_brief_paused)
        val items = rank(box, now, zone, mailSubjects).filter { it.category != BriefCategory.MAIL }
        if (items.isEmpty()) return uiString(R.string.ui_brief_empty)
        return uiString(R.string.ui_brief_count, items.size) + items.joinToString("\n") { "• ${it.detail}" }
    }
}
