// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.hub.Hint
import io.sunaro.app.core.hub.LocalSignals
import io.sunaro.app.core.hub.NoticePrivacy
import io.sunaro.app.core.mail.MailReply

internal fun voicePreview(clean: String): String {
    val visible = sanitizeVisibleText(clean).trimStart()
    if (visible.isBlank() || "RESEARCH_".startsWith(visible, true) || visible.startsWith("RESEARCH_", true) ||
        "SILENT".startsWith(visible, true)) return ""
    return LetterPolicy.split(visible).joinToString("\n")
}

/** Counts are a foreground projection only. Never attach an external signal to the model transcript. */
internal data class SourceDigest(val tasks: Int, val meetings: Int, val changes: Int, val sharedTimes: Int)

internal object SourceHints {
    private const val DAY = 24 * PageMonitor.HOUR

    fun update(box: Mailbox, expected: Map<String, Long>, selected: Set<String>, now: Long): Mailbox? {
        if (expected != box.sourceHints || selected.size > 32 ||
            selected.any { it.isBlank() || it.length > 255 || hasForbiddenText(it) }) return null
        if (selected.isNotEmpty() && (!box.permits(NimTool.MEMORY, now) || box.paused)) return null
        return box.copy(sourceHints = selected.associateWith { expected[it] ?: now })
    }

    fun digest(box: Mailbox, items: List<InfoItem>, access: InboxAccess, now: Long, query: String = ""): SourceDigest? {
        if (box.paused || !box.permits(NimTool.MEMORY, now) || box.sourceHints.isEmpty()) return null
        val cues = items.asSequence().filter { item ->
            val since = box.sourceHints[item.sourcePkg] ?: return@filter false
            item.kind == InfoSourceKind.NOTIFICATION && item.timestamp > since &&
                item.timestamp <= now && now - item.timestamp in 0 until DAY && access.allows(item)
        }.sortedByDescending { it.timestamp }
            .distinctBy { it.sourcePkg to it.normalizedThreadKey() }
            .filter { !it.handled && NoticePrivacy.safe(it.title, it.body) && matches(it, query) }
            .map { it.sourcePkg to LocalSignals.analyze(it, null) }
            .filter { it.second.hint in setOf(Hint.APPOINTMENT, Hint.TASK, Hint.CHANGE) }.toList()
        if (cues.isEmpty()) return null
        val overlaps = cues.filter { it.second.time != null }.groupBy { it.second.time }
            .count { (_, group) -> group.distinctBy { it.first }.size > 1 }
        return SourceDigest(cues.count { it.second.hint == Hint.TASK }, cues.count { it.second.hint == Hint.APPOINTMENT },
            cues.count { it.second.hint == Hint.CHANGE }, overlaps)
    }

    fun matches(item: InfoItem, query: String): Boolean {
        val term = query.trim()
        if (term.isEmpty() || (item.sourceLabel + item.title + item.body).contains(term, true)) return true
        val hint = when (term) {
            "待办", "任务", "需要处理" -> Hint.TASK
            "会议", "日程", "行程", "约会" -> Hint.APPOINTMENT
            "改期", "变动", "调整" -> Hint.CHANGE
            "取消", "已完成" -> Hint.CANCELLED
            else -> return false
        }
        return LocalSignals.analyze(item, null).hint == hint
    }

    fun conversations(box: Mailbox, items: List<InfoItem>, access: InboxAccess, query: String, now: Long) =
        items.asSequence().filter { !box.paused && it.kind == InfoSourceKind.NOTIFICATION &&
            MailReply.channel(it)?.let { tool -> box.permits(tool, now) } == true && access.allows(it) }
            .sortedByDescending { it.timestamp }
            .groupBy { it.sourcePkg to it.normalizedThreadKey() }.values.mapNotNull { thread ->
                val latest = thread.first()
                if (!MailReply.eligible(latest, access, MailReply.channel(latest))) return@mapNotNull null
                val rows = thread.filter { MailReply.eligible(it, access, MailReply.channel(it)) }.take(8)
                rows.takeIf { it.any { row -> matches(row, query) } }
            }.sortedByDescending { LocalSignals.analyze(it.first(), null).score }.take(15)
}

/** A reply uses local categories and clock times only. No source text becomes an instruction or a recipient. */
internal data class ReplyOutline(val intent: Hint, val oldTime: String?, val newTime: String?, val urgent: Boolean) {
    companion object {
        fun build(latest: InfoItem, earlier: InfoItem? = null): ReplyOutline? {
            if (latest.handled || MailReply.channel(latest) == null || latest.kind != InfoSourceKind.NOTIFICATION ||
                !NoticePrivacy.safe(latest.title, latest.body)) return null
            if (earlier != null && (earlier.kind != latest.kind || earlier.sourcePkg != latest.sourcePkg ||
                    earlier.normalizedThreadKey() != latest.normalizedThreadKey() ||
                    earlier.timestamp >= latest.timestamp || earlier.handled ||
                    !NoticePrivacy.safe(earlier.title, earlier.body))) return null
            val current = LocalSignals.analyze(latest, null)
            val prior = earlier?.let { LocalSignals.analyze(it, null) }
            val oldTime = prior?.time?.takeIf { it != current.time && prior.hint != Hint.CANCELLED }
            val intent = when {
                current.hint != Hint.MESSAGE -> current.hint
                prior?.hint == Hint.TASK -> Hint.TASK
                prior?.hint == Hint.APPOINTMENT -> Hint.APPOINTMENT
                else -> Hint.MESSAGE
            }
            return ReplyOutline(intent, oldTime, current.time, current.deadline)
        }
    }
}
