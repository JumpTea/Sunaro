// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import java.time.ZoneId

/** Preset local check intervals (all within [PageMonitor]'s existing 1..168 hour bounds). */
internal enum class MonitorCadencePreset(val hours: Int, val label: String) {
    HOURLY(1, "每 1 小时"),
    EVERY_6_HOURS(6, "每 6 小时"),
    DAILY(24, "每天"),
    EVERY_3_DAYS(72, "每 3 天"),
    WEEKLY(168, "每周");

    companion object {
        fun validHours(hours: Int): Boolean = hours in 1..168
    }
}

/** Deterministic local keyword delta between two page snapshots. */
internal data class MonitorKeywordDelta(
    val keywords: List<String>,
    val addedMatches: List<String>,
    val removedMatches: List<String>,
    val provenanceUrl: String,
    val checkedAt: Long,
    val quietHoursSuppressed: Boolean
) {
    val hasChange: Boolean get() = addedMatches.isNotEmpty() || removedMatches.isNotEmpty()

    fun formatSummary(): String {
        if (!hasChange) return "无关键词变化"
        return buildString {
            if (addedMatches.isNotEmpty()) append("新增匹配 ${addedMatches.size} 条：${addedMatches.first()}")
            if (addedMatches.isNotEmpty() && removedMatches.isNotEmpty()) append(" · ")
            if (removedMatches.isNotEmpty()) append("移除匹配 ${removedMatches.size} 条")
            if (quietHoursSuppressed) append("（安静时段静默，次日 08:15 后提醒）")
            if (provenanceUrl.isNotBlank()) append("\n来源：$provenanceUrl")
        }
    }
}

internal object MonitorDelta {
    private val splitRegex = Regex("""[,，;；\s]+""")
    private const val MAX_SNIPPET = 120

    fun parseKeywords(raw: String): List<String> =
        raw.split(splitRegex).map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(8)

    fun evaluate(
        previousText: String,
        currentText: String,
        rawKeywords: String,
        url: String,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): MonitorKeywordDelta {
        val keywords = parseKeywords(rawKeywords)
        fun matchedLines(text: String): Set<String> {
            if (keywords.isEmpty()) return emptySet()
            return text.lineSequence()
                .map { OutboundPrivacyGateway.redact(cleanLetterText(it).trim()).text }
                .filter { line -> line.isNotEmpty() && keywords.any { kw -> line.contains(kw, ignoreCase = true) } }
                .map { it.take(MAX_SNIPPET).dropLastWhile(Char::isHighSurrogate) }
                .toSet()
        }
        val before = matchedLines(previousText)
        val after = matchedLines(currentText)
        val quiet = LetterPolicy.daytime(now, zone) != now
        return MonitorKeywordDelta(
            keywords = keywords,
            addedMatches = (after - before).toList().take(6),
            removedMatches = (before - after).toList().take(6),
            provenanceUrl = cleanLetterText(url).trim().take(200),
            checkedAt = now,
            quietHoursSuppressed = quiet
        )
    }
}
