// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.gallery

import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

class CritiqueGallerySkill : GallerySkill {
    override val id = "gallery.critique"
    override val title = "视觉点评与解读"

    override fun matches(ctx: GallerySkillContext) =
        ctx.selectedItems.isNotEmpty() || VISUAL.containsMatchIn(ctx.prompt)

    override suspend fun prepare(ctx: GallerySkillContext) =
        GallerySkillResult(GalleryAction.CRITIQUE)

    companion object {
        internal val VISUAL = Regex("点评|评价|分析|描述|这[张些段]|看图|识别|解读|好看吗|画面|比较")
    }
}

/** Match only accessible, local metadata. Times follow the gallery timeline (last modification). */
class SearchGallerySkill(private val clock: Clock? = null) : GallerySkill {
    override val id = "gallery.search"
    override val title = "本机搜图与找视频"

    override fun matches(ctx: GallerySkillContext): Boolean {
        val q = ctx.prompt.trim()
        if (q.isEmpty()) return false // Never treat a blank prompt as a match-all search.
        if (SEARCH.containsMatchIn(q)) return true
        if (ctx.selectedItems.isNotEmpty() || CritiqueGallerySkill.VISUAL.containsMatchIn(q) ||
            OTHER_INTENT.containsMatchIn(q)
        ) return false
        return true // A bare term such as “海边” is a local search, even with a configured model.
    }

    override suspend fun prepare(ctx: GallerySkillContext): GallerySkillResult {
        val q = ctx.prompt.lowercase()
        val video = VIDEO.containsMatchIn(q)
        val photo = PHOTO.containsMatchIn(q) || SCREENSHOT.containsMatchIn(q)
        val screenshot = SCREENSHOT.containsMatchIn(q)
        val terms = extractSearchTerms(q)
        val time = clock ?: Clock.systemDefaultZone()
        val today = LocalDate.now(time)
        val dates = dateRange(q, today)
        val matches = ctx.allItems.filter { item ->
            if (video != photo && (item.kind == MediaKind.VIDEO) != video) return@filter false
            if (dates != null) {
                val date = runCatching {
                    Instant.ofEpochSecond(item.dateModifiedSec).atZone(time.zone).toLocalDate()
                }.getOrNull() ?: return@filter false
                if (date !in dates) return@filter false
            }
            val entry = ctx.indexMap[item.id]
            val fields = listOfNotNull(
                item.displayName, item.bucketName, entry?.caption, entry?.mood
            ) + entry?.tags.orEmpty()
            if (screenshot && fields.none { SCREENSHOT.containsMatchIn(it.lowercase()) }) return@filter false
            terms.all { term -> fields.any { it.contains(term, ignoreCase = true) } }
        }
        return GallerySkillResult(
            action = GalleryAction.SEARCH,
            localMatchedIds = matches.mapTo(linkedSetOf()) { it.id },
            checked = ctx.allItems.size
        )
    }

    private fun dateRange(query: String, today: LocalDate): ClosedRange<LocalDate>? {
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val month = today.withDayOfMonth(1)
        return when (DATE.find(query)?.value) {
            "今天", "今日" -> today..today
            "昨天", "昨日" -> today.minusDays(1)..today.minusDays(1)
            "前天" -> today.minusDays(2)..today.minusDays(2)
            "上周", "上星期" -> monday.minusWeeks(1)..monday.minusDays(1)
            "本周", "这周" -> monday..today
            "上个月", "上月" -> month.minusMonths(1)..month.minusDays(1)
            "这个月", "本月" -> month..today
            "最近", "近一周", "近七天", "近7天" -> today.minusDays(6)..today
            else -> null
        }
    }

    companion object {
        private val SEARCH = Regex("找|搜|筛选|有没有|查找|筛出|查一下")
        private val OTHER_INTENT = Regex("回忆|故事|游记|日记|写成笔记|纪念|修图|调色|构图|裁剪|裁切|曝光|色温|后期|滤镜|怎么用|能做什么|帮助")
        private val PHOTO = Regex("照片|图片|相片|相片儿")
        private val VIDEO = Regex("视频|录像|vlog")
        private val SCREENSHOT = Regex("截图|截屏|screenshot|screen[_ -]?shot")
        private val DATE = Regex("今天|今日|昨天|昨日|前天|上周|上星期|本周|这周|上个月|上月|这个月|本月|最近|近一周|近七天|近7天")
        private val FILLER = Regex("请帮我|帮我|请给我|给我|请|查找|寻找|搜索|搜一搜|找一找|筛选出|筛选|筛出|查一下|找|搜|一下|看看|有没有|相册里[面的]*|拍摄?的|录制的|包含|有关|所有|全部|一张|几张|一段|几段|哪张|哪些|哪段|以及|或者|的")
        private val SPLIT = Regex("[\\s\\u3000，。！？,.!?、]+")

        internal fun extractSearchTerms(query: String): List<String> =
            listOf(DATE, PHOTO, VIDEO, SCREENSHOT, FILLER)
                .fold(query) { rest, regex -> regex.replace(rest, " ") }
                .split(SPLIT).filter(String::isNotBlank).distinct()
    }
}

class GeneralVisionSkill : GallerySkill {
    override val id = "gallery.general"
    override val title = "相册使用帮助"
    override fun matches(ctx: GallerySkillContext) = true
    override suspend fun prepare(ctx: GallerySkillContext) = GallerySkillResult(GalleryAction.HELP)
}
