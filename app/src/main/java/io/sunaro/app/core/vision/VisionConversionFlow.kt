// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vision

import io.sunaro.app.core.mail.MailChecklist
import io.sunaro.app.core.plans.PlanCardTodos
import io.sunaro.app.core.privacy.OutboundPrivacyGateway

internal enum class VisionTargetKind { CHECKLIST, CALENDAR_DRAFT, NOTE, PLAN_CARD }

internal data class VisionCalendarDraft(
    val title: String,
    val dateHint: String,
    val timeHint: String,
    val description: String
)

/**
 * Pure local conversion helpers turning Live Vision text output (posters, whiteboards, receipts,
 * meeting screens) into reviewable drafts. Never makes extra network calls and never auto-writes.
 */
internal object VisionConversionFlow {
    private val dateRegex = Regex("""(?:\d{4}[-/年]\d{1,2}[-/月]\d{1,2}日?|\d{1,2}月\d{1,2}日)""")
    private val timeRegex = Regex("""(?:[01]?\d|2[0-3]):[0-5]\d""")

    fun toChecklistLines(visionText: String): List<String> =
        PlanCardTodos.extractLines(visionText)
            .map { OutboundPrivacyGateway.redact(it).text.trim() }
            .filter { it.isNotEmpty() && MailChecklist.safeItem(it) }

    fun toNoteDraft(visionText: String, defaultTitle: String = "视觉识别笔记"): Pair<String, String> {
        val clean = visionText.trim()
        val lines = clean.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) return defaultTitle to ""
        val first = lines.first().removePrefix("#").trim().take(40).ifBlank { defaultTitle }
        return first to clean
    }

    /** Returns null when no explicit date and time cue is present, rather than guessing. */
    fun toCalendarDraft(visionText: String): VisionCalendarDraft? {
        val date = dateRegex.find(visionText)?.value ?: return null
        val time = timeRegex.find(visionText)?.value ?: return null
        val lines = visionText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val title = lines.firstOrNull()?.take(60)?.ifBlank { "视觉日程草稿" } ?: "视觉日程草稿"
        return VisionCalendarDraft(
            title = title,
            dateHint = date,
            timeHint = time,
            description = OutboundPrivacyGateway.redact(visionText.trim()).text.take(400)
        )
    }

    fun toPlanOfferDraft(visionText: String): Pair<String, String>? {
        val items = toChecklistLines(visionText)
        if (items.size < 2) return null
        val (title, body) = toNoteDraft(visionText, defaultTitle = "视觉整理计划")
        return title to body.take(1200)
    }
}
