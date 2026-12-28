// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.gallery

import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

internal data class GalleryRecallCard(
    val id: String,
    val title: String,
    val summary: String,
    val coverItemId: Long,
    val itemIds: List<Long>
)

/**
 * Pure local semantic recall & memory-card clustering over [MediaItem] + local [MediaVisionIndex].
 * Runs 100% on-device with zero cloud upload.
 */
internal object GallerySemanticRecall {
    private val wordPattern = Regex("""[a-z0-9]{2,}|[\u4e00-\u9fff]{2,}""")
    private val screenshot = Regex("截图|截屏|屏幕快照|screen[_ -]?shots?")
    private val receipt = Regex("收据|票据|发票|小票|receipts?|invoices?")
    private val photo = Regex("照片|图片|相片儿?|photos?|images?")
    private val video = Regex("视频|录像|videos?|vlog")
    private val month = Regex("""(?<!\d)(?:(\d{4})[年/-])?(1[0-2]|0?[1-9])月|(?<!\d)(\d{4})[-/](1[0-2]|0?[1-9])(?!\d)""")
    private val relative = Regex("""今天|今日|昨天|昨日|前天|上周|上星期|本周|这周|上个月|上月|这个月|本月|最?近\s*(?:一周|[七7]\s*天)|最近|(?:last|past|recent)\s*7\s*days""")
    private val timeOfDay = Regex("清晨|早上|上午|中午|下午|傍晚|晚上|夜间|凌晨")

    private fun period(term: String?, today: LocalDate): ClosedRange<LocalDate>? {
        val monday = today.minusDays(today.dayOfWeek.value - 1L)
        val first = today.withDayOfMonth(1)
        return when (term) {
            null -> null
            "今天", "今日" -> today..today
            "昨天", "昨日" -> today.minusDays(1)..today.minusDays(1)
            "前天" -> today.minusDays(2)..today.minusDays(2)
            "上周", "上星期" -> monday.minusWeeks(1)..monday.minusDays(1)
            "本周", "这周" -> monday..today
            "上个月", "上月" -> first.minusMonths(1)..first.minusDays(1)
            "这个月", "本月" -> first..today
            else -> today.minusDays(6)..today
        }
    }

    private fun tokensOf(text: String): Set<String> {
        val norm = Normalizer.normalize(text.trim(), Normalizer.Form.NFKC).lowercase()
        val out = linkedSetOf<String>()
        for (m in wordPattern.findAll(norm)) {
            val v = m.value
            if (v.first() in '\u4e00'..'\u9fff') {
                if (v.length <= 4) out += v
                v.windowed(2).forEach { out += it }
            } else out += v
        }
        return out
    }

    private fun MediaItem.date(zone: ZoneId) = runCatching {
        Instant.ofEpochSecond(dateModifiedSec).atZone(zone).toLocalDate()
    }.getOrNull()

    private fun seasonLabel(dt: LocalDate): String {
        val season = when (dt.monthValue) {
            in 3..5 -> "春"
            in 6..8 -> "夏"
            in 9..11 -> "秋"
            else -> "冬"
        }
        return "${dt.year}年$season ${dt.year}年${dt.monthValue}月 ${season}季 ${season}天"
    }

    fun search(
        items: List<MediaItem>,
        index: MediaVisionIndex,
        query: String,
        zone: ZoneId = ZoneId.systemDefault(),
        today: LocalDate = LocalDate.now(zone)
    ): List<MediaItem> {
        val qNorm = Normalizer.normalize(query.trim().take(256), Normalizer.Form.NFKC).lowercase()
        if (qNorm.isEmpty()) return emptyList()
        val dates = period(relative.find(qNorm)?.value, today)
        val hours = when (timeOfDay.find(qNorm)?.value) {
            "凌晨" -> 0..5
            "清晨", "早上" -> 5..9
            "上午" -> 6..11
            "中午" -> 11..13
            "下午" -> 12..17
            "傍晚" -> 17..19
            "晚上", "夜间" -> 18..23
            else -> null
        }
        val ym = month.find(qNorm)?.groupValues
        val year = ym?.let { it[1].ifEmpty { it[3] }.toIntOrNull() }
        val monthNumber = ym?.let { it[2].ifEmpty { it[4] }.toInt() }
        val screens = screenshot.containsMatchIn(qNorm)
        val receipts = receipt.containsMatchIn(qNorm)
        val images = screens || photo.containsMatchIn(qNorm)
        val videos = video.containsMatchIn(qNorm)
        val rest = listOf(relative, timeOfDay, month, screenshot, receipt, photo, video)
            .fold(qNorm) { text, pattern -> pattern.replace(text, " ") }
        val phrase = SearchGallerySkill.extractSearchTerms(rest).joinToString(" ")
        val tokens = tokensOf(phrase)
        val constrained = dates != null || hours != null || ym != null || screens || receipts || images || videos
        if (!constrained && phrase.isBlank()) return emptyList()
        return items.mapNotNull { item ->
            if (images != videos && (item.kind == MediaKind.VIDEO) != videos) return@mapNotNull null
            val date = item.date(zone) ?: return@mapNotNull null
            if (hours != null && Instant.ofEpochSecond(item.dateModifiedSec).atZone(zone).hour !in hours) return@mapNotNull null
            if (dates != null && date !in dates || year != null && date.year != year ||
                monthNumber != null && date.monthValue != monthNumber) return@mapNotNull null
            val entry = index.current(item)
            val haystack = buildString {
                append(item.displayName).append(' ')
                append(item.bucketName).append(' ')
                append(seasonLabel(date)).append(' ')
                append(item.mimeType).append(' ')
                if (entry != null) {
                    append(entry.caption).append(' ')
                    append(entry.tags.joinToString(" ")).append(' ')
                    append(entry.mood)
                }
            }.lowercase()
            if (screens && !screenshot.containsMatchIn(haystack) ||
                receipts && !receipt.containsMatchIn(haystack)) return@mapNotNull null
            var score = if (phrase.isBlank()) 1 else 0
            if (phrase.isNotBlank() && haystack.contains(phrase)) score += 30
            tokens.forEach { if (haystack.contains(it)) score += 10 }
            if (score <= 0) null else item to score
        }.sortedWith(compareByDescending<Pair<MediaItem, Int>> { it.second }.thenByDescending { it.first.dateModifiedSec })
            .map { it.first }
    }

    fun buildMemoryCards(items: List<MediaItem>, zone: ZoneId = ZoneId.systemDefault()) =
        buildRecallCards(items, zone)

    fun buildRecallCards(
        items: List<MediaItem>,
        zone: ZoneId = ZoneId.systemDefault()
    ): List<GalleryRecallCard> {
        if (items.isEmpty()) return emptyList()
        return items.groupBy { item ->
            val dt = item.date(zone) ?: return@groupBy ""
            val album = item.bucketName.ifBlank { "相册" }
            "${dt.year}-${"%02d".format(Locale.ROOT, dt.monthValue)}::$album"
        }.entries.filter { it.key.isNotEmpty() }.sortedByDescending { it.value.maxOf { m -> m.dateModifiedSec } }
            .map { (key, group) ->
                val sorted = group.sortedByDescending { it.dateModifiedSec }
                val ym = key.substringBefore("::")
                val album = key.substringAfter("::")
                GalleryRecallCard(
                    id = key,
                    title = "$ym · $album",
                    summary = "共 ${sorted.size} 项回忆（本机整理）",
                    coverItemId = sorted.first().id,
                    itemIds = sorted.map { it.id }
                )
            }
    }
}
