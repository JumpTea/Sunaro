// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vision

import io.sunaro.app.core.letters.AppStep
import io.sunaro.app.core.letters.LetterPolicy.safePrefix
import io.sunaro.app.core.letters.NimTool
import io.sunaro.app.core.letters.calendarTitle
import io.sunaro.app.core.mail.MailChecklist
import io.sunaro.app.core.plans.PlanCardTodos
import io.sunaro.app.core.plans.PlanOffer
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import java.time.LocalDate
import java.time.ZoneId

internal enum class VisionTargetKind { CHECKLIST, CALENDAR_DRAFT, NOTE, PLAN_CARD }

internal data class VisionCalendarDraft(
    val title: String,
    val dateHint: String,
    val timeHint: String,
    val description: String,
    val start: Long
) {
    fun calendarStep() = AppStep(NimTool.CALENDAR, "", description, start)
}

/**
 * Pure local conversion helpers turning Live Vision text output (posters, whiteboards, receipts,
 * meeting screens) into reviewable drafts. Never makes extra network calls and never auto-writes.
 */
internal object VisionConversionFlow {
    private val dateRegex = Regex("""(?<!\d)(?:(\d{4})[年/-])?(\d{1,2})[月/-](\d{1,2})[日号]?(?!\d)""")
    private val timeRegex = Regex("""(?<!\d)(?<!\d[:：])([01]?\d|2[0-3])[:：]([0-5]\d)(?!\d|[:：]\d)""")
    private val ambiguous = Regex("""上午|下午|晚上|凌晨|取消|改期|待定|(?i:(?<![a-z])(?:am|pm|utc|gmt)(?![a-z]))""")

    private fun String.multilinePrefix(limit: Int) = take(limit).dropLastWhile { it.isHighSurrogate() }

    fun toChecklistLines(visionText: String): List<String> =
        PlanCardTodos.extractLines(visionText)
            .map { OutboundPrivacyGateway.redact(it).text.trim() }
            .filter { it.isNotEmpty() && MailChecklist.safeItem(it) }

    fun toNoteDraft(visionText: String, defaultTitle: String = "视觉识别笔记"): Pair<String, String> {
        val clean = visionText.trim()
        val lines = clean.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) return defaultTitle to ""
        val first = safePrefix(lines.first().removePrefix("#").trim(), 40).ifBlank { defaultTitle }
        return first to clean
    }

    /** Returns null when no explicit date and time cue is present, rather than guessing. */
    fun toCalendarDraft(
        visionText: String, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone)
    ): VisionCalendarDraft? {
        val clean = OutboundPrivacyGateway.redact(visionText.trim()).text
        if (ambiguous.containsMatchIn(clean)) return null
        val date = dateRegex.findAll(clean).singleOrNull() ?: return null
        val time = timeRegex.findAll(clean).singleOrNull() ?: return null
        val (year, month, day) = date.destructured
        if (year.isEmpty() && '月' !in date.value) return null
        val local = runCatching {
            LocalDate.of(year.toIntOrNull() ?: today.year, month.toInt(), day.toInt())
                .atTime(time.groupValues[1].toInt(), time.groupValues[2].toInt())
        }.getOrNull() ?: return null
        val offset = zone.rules.getValidOffsets(local).singleOrNull() ?: return null
        val description = clean.multilinePrefix(400)
        return VisionCalendarDraft(
            title = calendarTitle(description), dateHint = date.value, timeHint = time.value,
            description = description, start = local.toInstant(offset).toEpochMilli()
        ).takeIf { it.calendarStep().valid() }
    }

    fun toPlanOfferDraft(visionText: String): Pair<String, String>? {
        val clean = OutboundPrivacyGateway.redact(visionText.trim()).text.multilinePrefix(1200)
        val items = toChecklistLines(clean)
        if (items.size < 2) return null
        return toNoteDraft(clean, defaultTitle = "视觉整理计划")
    }

    fun toPlanOffer(visionText: String, session: String): PlanOffer? =
        toPlanOfferDraft(visionText)?.let { (title, body) -> PlanOffer(session, "vision", title, body) }
}
