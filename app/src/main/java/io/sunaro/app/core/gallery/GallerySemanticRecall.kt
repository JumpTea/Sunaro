// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.gallery

import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId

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

    private fun seasonLabel(epochSec: Long, zone: ZoneId): String {
        val dt = Instant.ofEpochSecond(epochSec).atZone(zone)
        val season = when (dt.monthValue) {
            in 3..5 -> "春"
            in 6..8 -> "夏"
            in 9..11 -> "秋"
            else -> "冬"
        }
        return "${dt.year}年$season ${dt.year}年${dt.monthValue}月"
    }

    fun search(
        items: List<MediaItem>,
        index: MediaVisionIndex,
        query: String,
        zone: ZoneId = ZoneId.systemDefault()
    ): List<MediaItem> {
        val tokens = tokensOf(query)
        val qNorm = Normalizer.normalize(query.trim(), Normalizer.Form.NFKC).lowercase()
        if (qNorm.isEmpty()) return emptyList()
        return items.mapNotNull { item ->
            val entry = index.current(item)
            val haystack = buildString {
                append(item.displayName).append(' ')
                append(item.bucketName).append(' ')
                append(seasonLabel(item.dateModifiedSec, zone)).append(' ')
                if (entry != null) {
                    append(entry.caption).append(' ')
                    append(entry.tags.joinToString(" ")).append(' ')
                    append(entry.mood)
                }
            }.lowercase()
            var score = 0
            if (haystack.contains(qNorm)) score += 30
            tokens.forEach { if (haystack.contains(it)) score += 10 }
            if (score <= 0) null else item to score
        }.sortedWith(compareByDescending<Pair<MediaItem, Int>> { it.second }.thenByDescending { it.first.dateModifiedSec })
            .map { it.first }
    }

    fun buildMemoryCards(
        items: List<MediaItem>,
        zone: ZoneId = ZoneId.systemDefault()
    ): List<GalleryRecallCard> {
        if (items.isEmpty()) return emptyList()
        return items.groupBy { item ->
            val dt = Instant.ofEpochSecond(item.dateModifiedSec).atZone(zone)
            val album = item.bucketName.ifBlank { "相册" }
            "${dt.year}-${"%02d".format(dt.monthValue)}::$album"
        }.entries.sortedByDescending { it.value.maxOf { m -> m.dateModifiedSec } }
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
