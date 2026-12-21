// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import io.sunaro.app.core.digest.InfoItem
import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.Instant

internal data class CalendarDraft(val title: String, val start: Long) {
    override fun toString() = "[calendar draft]"
}

internal data class NoticeDetail(val token: Long, val title: String, val body: String, val draft: CalendarDraft?) {
    override fun toString() = "[notification detail]"
}

/** Only explicit, single future local dates with an unambiguous clock can reach the preview. */
internal object DraftParser {
    private val day = Regex("""今天|明天|后天|(?<!\d)(?:(\d{4})[年/-])?(\d{1,2})[月/-](\d{1,2})(?:日|号)?(?!\d)""")
    private val clock = Regex("""(?<!\d)([01]?\d|2[0-3])[:：]([0-5]\d)(?!\d)""")
    private val ambiguous = Regex(
        """取消|延期|推迟到另|待定|另行|作废|已结束|已完成|不用|不要|无需|撤销|忽略|改期|改到|改为|推迟|延后|提前|顺延|不开了|不参加|不能参加|截止|期限|以前|之前|点|上午|下午|晚上|凌晨|时区|当地时间|北京时间|[?？]|(?i:am\b|pm\b|UTC|GMT|cancel|postponed)"""
    )
    private val hidden = Regex("""[\p{Cf}\p{Cc}]""")

    private fun normalized(value: String): String? {
        // Treat tabs and line breaks as ordinary whitespace; reject every other control or
        // format code point so zero-width characters cannot hide cancellation words.
        if (hasUnpairedSurrogate(value)) return null
        val visible = value.filterNot { it == '\t' || it == '\n' || it == '\r' }
        if (hidden.containsMatchIn(visible)) return null
        val norm = Normalizer.normalize(value, Normalizer.Form.NFKC)
        if (hasUnpairedSurrogate(norm)) return null
        if (hidden.containsMatchIn(norm.filterNot { it == '\t' || it == '\n' || it == '\r' })) return null
        return norm
    }

    fun parse(item: InfoItem, now: Long, zone: ZoneId = ZoneId.systemDefault()): CalendarDraft? {
        if (item.body.length >= 220 || !NoticePrivacy.safe(item.title, item.body)) return null
        return parseFields(item.title, item.body, item.timestamp, now, zone)
    }

    fun fromMailbox(title: String, body: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): CalendarDraft? {
        if (title.length > 160 || body.length >= 220) return null
        val cleanTitle = normalized(title) ?: return null
        val cleanBody = normalized(body) ?: return null
        val date = day.findAll("$cleanTitle $cleanBody").singleOrNull() ?: return null
        // Only mask the one explicit date for the privacy check. A four-digit year would
        // otherwise look like a verification code. All other sensitive fields still block.
        if (date.groupValues[1].isEmpty() || date.value !in cleanBody || !NoticePrivacy.safe(cleanTitle,
                cleanBody.replace(date.value, " "))) return null
        return parseFields(cleanTitle, cleanBody, now, now, zone)
    }

    private fun parseFields(subject: String, body: String, timestamp: Long, now: Long, zone: ZoneId): CalendarDraft? {
        val cleanSubject = normalized(subject) ?: return null
        val cleanBody = normalized(body) ?: return null
        val text = cleanSubject + " " + cleanBody
        if (ambiguous.containsMatchIn(text)) return null
        val date = day.findAll(text).singleOrNull() ?: return null
        val time = clock.findAll(text).singleOrNull() ?: return null
        val base = Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate()
        val dayValue = when (date.value) {
            "今天" -> base
            "明天" -> base.plusDays(1)
            "后天" -> base.plusDays(2)
            else -> runCatching {
                LocalDate.of(date.groupValues[1].toIntOrNull() ?: base.year,
                    date.groupValues[2].toInt(), date.groupValues[3].toInt())
            }.getOrNull() ?: return null
        }
        val local = dayValue.atTime(LocalTime.of(time.groupValues[1].toInt(), time.groupValues[2].toInt()))
        val offset = zone.rules.getValidOffsets(local).singleOrNull() ?: return null
        val start = runCatching { local.toInstant(offset).toEpochMilli() }.getOrNull() ?: return null
        if (start <= now || start <= timestamp) return null
        val title = truncated(cleanSubject.replace(hidden, "").trim(), 80)
        if (title.isBlank()) return null
        return CalendarDraft(title, start)
    }

    private fun truncated(value: String, max: Int): String {
        if (value.length <= max) return value
        val end = if (max > 0 && value[max - 1].isHighSurrogate()) max - 1 else max
        return if (end <= 0) "" else value.substring(0, end)
    }
}

internal class HubDetails(
    val handle: (String, Boolean) -> Boolean = { _, _ -> false },
    val open: (CalendarDraft) -> Boolean = { false }
) {
    var handled: Entry? = null
    var pending: NoticeDetail? = null
    fun clear() { handled = null; pending = null }
}

private fun MobileHub.current(token: Long): Entry? {
    if (!config.allows(Scene.INBOX) || !access()) return null
    return inbox.entry(token)?.takeIf { row -> row.fresh(now()) && visible().any { it == row.item && !it.handled } }
}

private fun MobileHub.snapshot(token: Long): NoticeDetail? {
    val row = current(token) ?: return null
    val draft = if (config.allows(Scene.CONTENT) && row.safe && row.follow?.closed != true &&
        row.contentAt > config.contentSince &&
        row.local?.hint in setOf(Hint.TASK, Hint.APPOINTMENT, Hint.CHANGE)) {
        DraftParser.parse(row.item, now())
    } else null
    return NoticeDetail(token, row.item.title, row.item.body, draft)
}

internal suspend fun MobileHub.detail(token: Long) = locked {
    snapshot(token).also { details.pending = it }
}

internal suspend fun MobileHub.dismissDetail(preview: NoticeDetail) = locked {
    if (details.pending === preview) details.pending = null
}

internal suspend fun MobileHub.confirmCalendar(preview: NoticeDetail) = locked {
    val draft = preview.draft ?: return@locked false
    if (preview !== details.pending) return@locked false
    details.pending = null
    if (snapshot(preview.token) != preview) return@locked false
    details.open(draft)
}

internal suspend fun MobileHub.handled(token: Long) = locked {
    val row = current(token) ?: return@locked false
    if (!details.handle(row.item.id, true)) return@locked false
    details.handled = row.copy(cloud = null)
    details.pending = null
    inbox.reconcile(visible(), now())
    queue.prune()
    true
}

internal suspend fun MobileHub.undoHandled(token: Long) = locked {
    val row = details.handled?.takeIf { it.token == token } ?: return@locked false
    if (!config.allows(Scene.INBOX) || !access() ||
        visible().none { it == row.item.copy(handled = true) } || !inbox.restorable(row, now())) return@locked false
    if (!details.handle(row.item.id, false)) return@locked false
    details.handled = null
    inbox.restore(row)
    true
}
