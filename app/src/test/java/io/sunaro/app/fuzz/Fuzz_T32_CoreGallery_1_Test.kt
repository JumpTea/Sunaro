// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.gallery.CritiqueGallerySkill
import io.sunaro.app.core.gallery.DuplicateGallerySkill
import io.sunaro.app.core.gallery.GalleryAccess
import io.sunaro.app.core.gallery.GalleryAction
import io.sunaro.app.core.gallery.GalleryAgent
import io.sunaro.app.core.gallery.GalleryNotice
import io.sunaro.app.core.gallery.GallerySkillContext
import io.sunaro.app.core.gallery.GallerySkillRegistry
import io.sunaro.app.core.gallery.GallerySkillResult
import io.sunaro.app.core.gallery.GallerySummary
import io.sunaro.app.core.gallery.GeneralVisionSkill
import io.sunaro.app.core.gallery.MediaItem
import io.sunaro.app.core.gallery.MediaKind
import io.sunaro.app.core.gallery.MediaVisionEntry
import io.sunaro.app.core.gallery.MediaVisionIndex
import io.sunaro.app.core.gallery.MemoryStoryGallerySkill
import io.sunaro.app.core.gallery.RetouchAdviceGallerySkill
import io.sunaro.app.core.gallery.SearchGallerySkill
import io.sunaro.app.core.gallery.GalleryIndexStore
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.vision.VisualSignature
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlin.random.Random

class Fuzz_T32_CoreGallery_1_Test {

    private val weirdStrings = listOf(
        "", " ", "\u3000", "\u0000", "\u0000\u0001\u001F\u007F", "a".repeat(5000),
        "😀🎉👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "\uD83D\uDE00",
        "\u202Eabc\u200F", "../".repeat(20) + "etc/passwd", "..\\..\\windows\\system32",
        "\"}\\{[]", "{\"entries\":{\"1\":{\"mediaId\":1}}}",
        "<memory_story title=\"测试\">正文</memory_story>", "</memory_story>",
        "\r\n\t", "ﬁ", "𝕏", "İı", "e\u0301", "\uFEFFbom", "日本語",
        "今天", "昨天", "前天", "上周", "上星期", "本周", "这周", "上个月", "上月",
        "这个月", "本月", "最近", "近一周", "近七天", "近7天",
        "找", "搜", "筛选", "有没有", "查找", "筛出", "查一下",
        "照片", "图片", "相片", "视频", "录像", "vlog", "截图", "screenshot",
        "相似", "重复", "连拍", "去重", "查重", "挑一张", "选最好",
        "点评", "评价", "分析", "描述", "这张", "看图", "识别", "解读", "画面", "比较",
        "修图", "调色", "构图", "裁剪", "裁切", "曝光", "色温", "后期", "滤镜",
        "回忆", "故事", "游记", "日记", "写成笔记", "纪念", "回忆录",
        "NaN", "Infinity", "-Infinity", "9223372036854775807", "-9223372036854775808",
        "1e309", "-0.0", "screenshot -_ 截图"
    )

    private val serializableWeirdStrings = listOf(
        "", " ", "\u0000", "\u0001\u001F\u007F", "a".repeat(5000),
        "😀🎉👨‍👩‍👧‍👦", "\uD83D\uDE00", "\u202Eabc\u200F",
        "main/../../etc/passwd", "..\\..\\secret", "\"}\\{[]",
        "<memory_story title=\"标题\">正文</memory_story>",
        "\r\n\t", "ﬁ", "𝕏", "İı", "e\u0301", "\uFEFFbom", "日本語",
        "line1\nline2", "👩‍🚀🏳️‍🌈", "\u0000tail"
    )

    private val specialLongs = longArrayOf(
        Long.MIN_VALUE, Long.MAX_VALUE, -1L, 0L, 1L, -8L, 8L, -9L, 9L,
        -1_000_000_000_000L, 1_000_000_000_000L,
        0x7FFF_FFFFL, 0x8000_0000L, 1_700_000_000_000L
    )

    private fun pickLong(rnd: Random): Long = when (rnd.nextInt(8)) {
        0 -> specialLongs[rnd.nextInt(specialLongs.size)]
        1 -> rnd.nextLong()
        2 -> rnd.nextLong(-10_000_000_000L, 10_000_000_000L)
        3 -> rnd.nextLong(0L, 100L)
        4 -> rnd.nextLong(-100L, 100L)
        5 -> Long.MIN_VALUE
        6 -> Long.MAX_VALUE
        else -> rnd.nextLong()
    }

    private fun nullableLong(rnd: Random): Long? =
        if (rnd.nextInt(5) == 0) null else pickLong(rnd)

    private fun randomWeirdString(rnd: Random, maxPieces: Int = 20): String {
        if (rnd.nextInt(12) == 0) return weirdStrings[rnd.nextInt(weirdStrings.size)]
        val pieces = listOf(
            "a", "我", "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "\u0000", "\u0001", "\u001F", "\u007F",
            "\u202E", "\u200F", "\n", "\r", "\t", "?", "？", "，", "。", "！", ";", "；", " ",
            "\u3000", "../", "..\\", "/", "\"", "\\", "`", "{", "}", "[", "]", "<", ">",
            "<memory_story>", "</memory_story>", "title=\"x\"", "今天", "昨天", "最近", "照片",
            "视频", "截图", "找", "搜", "相似", "重复", "修图", "构图", "回忆", "故事",
            "NaN", "Infinity", "null", "-1", "9223372036854775807", "İ", "ı", "的"
        )
        val sb = StringBuilder()
        val count = rnd.nextInt(0, maxPieces + 1)
        repeat(count) { sb.append(pieces[rnd.nextInt(pieces.size)]) }
        return sb.toString()
    }

    private fun randomShortWeird(rnd: Random): String = randomWeirdString(rnd, maxPieces = 5)

    private fun randomItem(rnd: Random, id: Long): MediaItem = MediaItem(
        id = id,
        contentUri = if (rnd.nextBoolean()) "content://media/external/images/media/$id" else randomShortWeird(rnd),
        displayName = randomWeirdString(rnd, 8),
        bucketName = randomWeirdString(rnd, 5),
        mimeType = listOf(
            "image/jpeg", "video/mp4", "", "application/octet-stream",
            "image/../../svg", "text/html", "😀/😀", "image/; charset=utf-8"
        )[rnd.nextInt(8)],
        kind = if (rnd.nextBoolean()) MediaKind.IMAGE else MediaKind.VIDEO,
        dateModifiedSec = pickLong(rnd),
        durationMs = pickLong(rnd),
        width = rnd.nextInt(),
        height = rnd.nextInt(),
        orientationDeg = listOf(
            Int.MIN_VALUE, -720, -361, -360, -1, 0, 1, 359, 360, 361, Int.MAX_VALUE, rnd.nextInt()
        )[rnd.nextInt(12)],
        sizeBytes = pickLong(rnd)
    )

    private fun randomEntry(rnd: Random, mediaId: Long): MediaVisionEntry = MediaVisionEntry(
        mediaId = mediaId,
        caption = randomWeirdString(rnd, 8),
        tags = List(rnd.nextInt(0, 7)) { randomWeirdString(rnd, 4) },
        mood = randomWeirdString(rnd, 4),
        indexedAt = pickLong(rnd),
        mediaKind = if (rnd.nextBoolean()) MediaKind.values()[rnd.nextInt(2)] else null,
        modifiedSec = nullableLong(rnd),
        mediaSize = nullableLong(rnd)
    )

    private fun describe(s: String, max: Int = 90): String {
        val cleaned = s.replace("\u0000", "\\0").replace("\n", "\\n").replace("\r", "\\r")
            .replace("\u202E", "<RLO>")
        return if (cleaned.length <= max) cleaned else cleaned.take(max) + "...(len=${s.length})"
    }

    private fun assertNoFailures(title: String, failures: List<String>) {
        assertTrue(
            "$title found ${failures.size} issue(s):\n" + failures.take(10).joinToString("\n"),
            failures.isEmpty()
        )
    }

    @Test
    fun fuzzGallerySkillsMalformedPrompts() = runTest {
        val rnd = Random(0x7A32C0DE)
        val zone = ZoneId.of("Asia/Shanghai")
        val clock = Clock.fixed(Instant.parse("2026-12-20T04:00:00Z"), zone)
        val skills = listOf(
            SearchGallerySkill(clock),
            CritiqueGallerySkill(),
            DuplicateGallerySkill(),
            RetouchAdviceGallerySkill(),
            MemoryStoryGallerySkill(),
            GeneralVisionSkill()
        )
        val registry = GallerySkillRegistry(skills)
        val failures = mutableListOf<String>()

        repeat(400) { round ->
            val prompt = if (round < weirdStrings.size) {
                weirdStrings[round]
            } else {
                randomWeirdString(rnd, 40)
            }
            val items = List(rnd.nextInt(0, 9)) { idx ->
                randomItem(rnd, round * 100L + idx)
            }
            val indexMap = items.associate { it.id to randomEntry(rnd, it.id) }
            val selected = if (rnd.nextInt(4) == 0) {
                items.take(rnd.nextInt(0, items.size + 1))
            } else {
                emptyList()
            }
            val ctx = GallerySkillContext(prompt, selected, items, indexMap)
            try {
                val matchedById = skills.associate { skill -> skill.id to skill.matches(ctx) }
                if (!matchedById.getValue("gallery.general")) {
                    failures += "round=$round general skill did not match"
                }
                val resolved = registry.resolve(ctx)
                val result = resolved.prepare(ctx)
                if (resolved.id == "gallery.search") {
                    val matched = result.localMatchedIds
                    if (matched == null) {
                        failures += "round=$round search result had null localMatchedIds prompt=${describe(prompt)}"
                    } else {
                        val allIds = items.mapTo(hashSetOf()) { it.id }
                        if (!allIds.containsAll(matched)) {
                            failures += "round=$round search returned unknown ids=$matched all=$allIds"
                        }
                        if (result.checked != items.size) {
                            failures += "round=$round search checked=${result.checked} expected=${items.size}"
                        }
                    }
                    if (result.action != GalleryAction.SEARCH) {
                        failures += "round=$round search action=${result.action}"
                    }
                }
                val terms = SearchGallerySkill.extractSearchTerms(prompt.lowercase())
                if (terms.any { it.isBlank() }) {
                    failures += "round=$round blank term in $terms prompt=${describe(prompt)}"
                }
                if (terms.size != terms.distinct().size) {
                    failures += "round=$round duplicate term in $terms prompt=${describe(prompt)}"
                }
            } catch (t: Throwable) {
                failures += "round=$round prompt=${describe(prompt)} threw ${t::class.java.name}: ${t.message}"
            }
        }
        assertNoFailures("gallery skills malformed prompt fuzz", failures)
    }

    private val dateWordRegex =
        Regex("今天|今日|昨天|昨日|前天|上周|上星期|本周|这周|上个月|上月|这个月|本月|最近|近一周|近七天|近7天")

    private fun expectedDateRange(query: String, today: LocalDate): ClosedRange<LocalDate>? {
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val month = today.withDayOfMonth(1)
        return when (dateWordRegex.find(query.lowercase())?.value) {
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

    private fun epochToLocalDate(epochSec: Long, zone: ZoneId): LocalDate? = runCatching {
        Instant.ofEpochSecond(epochSec).atZone(zone).toLocalDate()
    }.getOrNull()

    @Test
    fun fuzzSearchSkillDateRangesAndExtremeEpochs() = runTest {
        val zone = ZoneId.of("Asia/Shanghai")
        val today = LocalDate.of(2026, 12, 21)
        val clock = Clock.fixed(today.atTime(12, 0).atZone(zone).toInstant(), zone)
        val skill = SearchGallerySkill(clock)
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val month = today.withDayOfMonth(1)

        fun epoch(date: LocalDate, offsetSec: Long = 0L): Long =
            date.atStartOfDay(zone).toEpochSecond() + offsetSec

        data class LabeledItem(val label: String, val item: MediaItem)

        val labeled = listOf(
            LabeledItem("todayStart", MediaItem(1, "u1", "today_start.jpg", "Camera", "image/jpeg", MediaKind.IMAGE, epoch(today))),
            LabeledItem("todayEnd", MediaItem(2, "u2", "today_end.mp4", "Camera", "video/mp4", MediaKind.VIDEO, epoch(today, 86_399))),
            LabeledItem("yesterday", MediaItem(3, "u3", "yesterday.jpg", "Camera", "image/jpeg", MediaKind.IMAGE, epoch(today.minusDays(1), 43_200))),
            LabeledItem("dayBefore", MediaItem(4, "u4", "before.jpg", "Camera", "image/jpeg", MediaKind.IMAGE, epoch(today.minusDays(2)))),
            LabeledItem("thisMonday", MediaItem(5, "u5", "monday.jpg", "Camera", "image/jpeg", MediaKind.IMAGE, epoch(monday))),
            LabeledItem("lastSunday", MediaItem(6, "u6", "sunday.mp4", "Camera", "video/mp4", MediaKind.VIDEO, epoch(monday.minusDays(1)))),
            LabeledItem("lastMonday", MediaItem(7, "u7", "lastmon.jpg", "Camera", "image/jpeg", MediaKind.IMAGE, epoch(monday.minusWeeks(1)))),
            LabeledItem("monthStart", MediaItem(8, "u8", "month.jpg", "Camera", "image/jpeg", MediaKind.IMAGE, epoch(month))),
            LabeledItem("prevMonthEnd", MediaItem(9, "u9", "prevend.mp4", "Camera", "video/mp4", MediaKind.VIDEO, epoch(month.minusDays(1), 80_000))),
            LabeledItem("prevMonthStart", MediaItem(10, "u10", "prevstart.jpg", "Camera", "image/jpeg", MediaKind.IMAGE, epoch(month.minusMonths(1)))),
            LabeledItem("epoch", MediaItem(11, "u11", "epoch.jpg", "Camera", "image/jpeg", MediaKind.IMAGE, 0L)),
            LabeledItem("negative", MediaItem(12, "u12", "negative.jpg", "Camera", "image/jpeg", MediaKind.IMAGE, -1L)),
            LabeledItem("extremeMin", MediaItem(13, "u13", "min.jpg", "Camera", "image/jpeg", MediaKind.IMAGE, Long.MIN_VALUE)),
            LabeledItem("extremeMax", MediaItem(14, "u14", "max.mp4", "Camera", "video/mp4", MediaKind.VIDEO, Long.MAX_VALUE))
        )
        val items = labeled.map { it.item }
        val ctxBase = { q: String -> GallerySkillContext(q, emptyList(), items, emptyMap()) }

        val exactCases = listOf(
            "找今天照片", "找今日的视频", "找昨天照片", "找昨日照片", "找前天照片",
            "找上周照片", "找上星期照片", "找本周照片", "找这周照片",
            "找上个月照片", "找上月照片", "找这个月照片", "找本月照片",
            "找最近照片", "找近一周照片", "找近七天照片", "找近7天照片",
            "找最近视频", "找昨天视频"
        )
        for (query in exactCases) {
            val range = expectedDateRange(query, today)
            assertNotNull("test oracle missing range for $query", range)
            val wantVideo = query.contains("视频")
            val expected = items.filter { it.kind == if (wantVideo) MediaKind.VIDEO else MediaKind.IMAGE }
                .filter { item ->
                    val d = epochToLocalDate(item.dateModifiedSec, zone)
                    d != null && d in range!!
                }
                .mapTo(linkedSetOf()) { it.id }
            val result = skill.prepare(ctxBase(query))
            assertEquals("query=$query matched=${result.localMatchedIds} expected=$expected", expected, result.localMatchedIds)
            assertEquals(items.size, result.checked)
        }

        val rnd = Random(0x32DA7E5)
        val videoRegex = Regex("视频|录像|vlog")
        val photoRegex = Regex("照片|图片|相片|相片儿")
        val failures = mutableListOf<String>()
        val dateWords = listOf(
            "今天", "今日", "昨天", "昨日", "前天", "上周", "上星期", "本周", "这周",
            "上个月", "上月", "这个月", "本月", "最近", "近一周", "近七天", "近7天"
        )
        repeat(300) { round ->
            val prefix = randomShortWeird(rnd)
            val middle = if (rnd.nextBoolean()) "" else randomShortWeird(rnd)
            val suffix = listOf("照片", "视频", "截图", "照片和视频", "vlog", "Screenshot", "图片" + randomShortWeird(rnd))[rnd.nextInt(7)]
            val tail = if (rnd.nextInt(3) == 0) randomShortWeird(rnd) else ""
            val prompt = prefix + dateWords[rnd.nextInt(dateWords.size)] + middle + suffix + tail
            try {
                val result = skill.prepare(ctxBase(prompt))
                val matched = result.localMatchedIds ?: emptySet()
                val allIds = items.mapTo(hashSetOf()) { it.id }
                if (!allIds.containsAll(matched)) {
                    failures += "round=$round unknown ids prompt=${describe(prompt)}"
                }
                if (result.checked != items.size) {
                    failures += "round=$round checked=${result.checked}"
                }
                val range = expectedDateRange(prompt, today)
                if (range != null) {
                    for (id in matched) {
                        val item = items.first { it.id == id }
                        val d = epochToLocalDate(item.dateModifiedSec, zone)
                        if (d == null || d !in range) {
                            failures += "round=$round id=$id date=${item.dateModifiedSec} outside $range prompt=${describe(prompt)}"
                        }
                    }
                }
                val lower = prompt.lowercase()
                val videoFlag = videoRegex.containsMatchIn(lower)
                val photoFlag = photoRegex.containsMatchIn(lower)
                if (videoFlag != photoFlag) {
                    val wantKind = if (videoFlag) MediaKind.VIDEO else MediaKind.IMAGE
                    for (id in matched) {
                        val item = items.first { it.id == id }
                        if (item.kind != wantKind) {
                            failures += "round=$round id=$id kind=${item.kind} expected=$wantKind prompt=${describe(prompt)}"
                        }
                    }
                }
            } catch (t: Throwable) {
                failures += "round=$round prompt=${describe(prompt)} threw ${t::class.java.name}: ${t.message}"
            }
        }
        assertNoFailures("search date range fuzz", failures)
    }

    private fun randomSignature(rnd: Random): VisualSignature = VisualSignature.sample { _, _ ->
        rnd.nextInt(0, 1 shl 24)
    }

    private fun solidSignature(pixel: Int): VisualSignature = VisualSignature.sample { _, _ -> pixel }

    private fun nearThresholdSignature(): VisualSignature {
        // 10 bright pixels, each with a dark right/down neighbour => 10 h-bits + 10 v-bits = edge distance 20.
        // Colour distance to solid black: 10 * (10*3) / (81*3) = 300/243 = 1.
        val bright = setOf(
            0 to 0, 2 to 0, 4 to 0, 6 to 0,
            0 to 2, 2 to 2, 4 to 2, 6 to 2,
            0 to 4, 2 to 4
        )
        return VisualSignature.sample { x, y ->
            if ((x to y) in bright) 0x0A0A0A else 0x000000
        }
    }

    @Test
    fun fuzzDuplicateSkillStructuralInvariants() = runTest {
        val rnd = Random(0x7A32D0E5)
        val skill = DuplicateGallerySkill()
        val pool = List(6) { randomSignature(rnd) }
        val failures = mutableListOf<String>()

        repeat(300) { round ->
            val count = rnd.nextInt(0, 16)
            val images = List(count) { idx ->
                val item = MediaItem(
                    id = round * 100L + idx,
                    contentUri = "content://media/${round}_$idx",
                    displayName = "img_$idx.jpg",
                    bucketName = "Camera",
                    mimeType = "image/jpeg",
                    kind = if (rnd.nextInt(5) == 0) MediaKind.VIDEO else MediaKind.IMAGE,
                    dateModifiedSec = pickLong(rnd),
                    sizeBytes = pickLong(rnd)
                )
                item
            }
            val signatureById = images.filter { it.kind == MediaKind.IMAGE }
                .associate { it.id to (if (rnd.nextInt(5) == 0) null else pool[rnd.nextInt(pool.size)]) }
            val ctx = GallerySkillContext(
                prompt = "去重",
                selectedItems = emptyList(),
                allItems = images,
                indexMap = emptyMap(),
                signature = { item -> signatureById[item.id] }
            )
            try {
                val result = skill.prepare(ctx)
                if (result.action != GalleryAction.DUPLICATES) {
                    failures += "round=$round action=${result.action}"
                }
                val scannedImages = images.filter { it.kind == MediaKind.IMAGE }
                val checkedExpected = scannedImages.count { signatureById[it.id] != null }
                if (result.checked != checkedExpected) {
                    failures += "round=$round checked=${result.checked} expected=$checkedExpected"
                }
                if (result.skipped != scannedImages.size - checkedExpected) {
                    failures += "round=$round skipped=${result.skipped} expected=${scannedImages.size - checkedExpected}"
                }
                if (result.clusters.any { it.size <= 1 }) {
                    failures += "round=$round singleton cluster=${result.clusters}"
                }
                val flattened = result.clusters.flatten()
                if (flattened.size != flattened.toSet().size) {
                    failures += "round=$round overlapping clusters=${result.clusters}"
                }
                if (result.localMatchedIds != flattened.toSet()) {
                    failures += "round=$round localMatchedIds=${result.localMatchedIds} vs ${flattened.toSet()}"
                }
                val imageIds = scannedImages.mapTo(hashSetOf()) { it.id }
                if (!imageIds.containsAll(flattened)) {
                    failures += "round=$round non-image id in clusters=${result.clusters}"
                }
                if (result.groups != result.clusters.size) {
                    failures += "round=$round groups=${result.groups} size=${result.clusters.size}"
                }
            } catch (t: Throwable) {
                failures += "round=$round threw ${t::class.java.name}: ${t.message}"
            }
        }
        assertNoFailures("duplicate skill structural fuzz", failures)
    }

    @Test
    fun duplicateSkillTimestampOverflowTreatedAsBurst() = runTest {
        val base = solidSignature(0x000000)
        val near = nearThresholdSignature()
        assertTrue("precondition: near signature must pass only burst mode", near.similarTo(base, burst = true))
        assertTrue("precondition: near signature must fail non-burst mode", !near.similarTo(base, burst = false))

        val overflowPairs = listOf(
            0L to Long.MIN_VALUE,
            Long.MIN_VALUE to 0L,
            Long.MAX_VALUE to Long.MIN_VALUE,
            Long.MIN_VALUE to Long.MAX_VALUE,
            (Long.MIN_VALUE + 4L) to Long.MAX_VALUE,
            (Long.MAX_VALUE - 4L) to Long.MIN_VALUE
        )
        val rnd = Random(0x0B0E5F10)
        val skill = DuplicateGallerySkill()
        var incorrectClusters = 0
        var sampleInput = ""

        repeat(250) { round ->
            val (dateA, dateB) = overflowPairs[rnd.nextInt(overflowPairs.size)]
            val idA = round * 2L + 1
            val idB = round * 2L + 2
            val itemA = MediaItem(idA, "uA", "a.jpg", "Cam", "image/jpeg", MediaKind.IMAGE, dateA)
            val itemB = MediaItem(idB, "uB", "b.jpg", "Cam", "image/jpeg", MediaKind.IMAGE, dateB)
            val signatures = mapOf(idA to base, idB to near)
            val ctx = GallerySkillContext(
                prompt = "去重",
                selectedItems = emptyList(),
                allItems = listOf(itemA, itemB),
                indexMap = emptyMap(),
                signature = { signatures[it.id] }
            )
            val result = skill.prepare(ctx)
            if (result.clusters.isNotEmpty()) {
                incorrectClusters++
                if (sampleInput.isEmpty()) {
                    sampleInput = "pair=($dateA,$dateB) clusters=${result.clusters}"
                }
            }
        }
        assertTrue(
            "Long subtraction overflow in abs(dateA - dateB) treated extreme timestamps as an 8s burst " +
                "in $incorrectClusters/250 rounds; sample=$sampleInput",
            incorrectClusters == 0
        )
    }

    @Test
    fun fuzzGalleryIndexStorePersistenceAndCorruptRecovery() = runTest {
        val rnd = Random(0x32C0FFEE)
        val root = Files.createTempDirectory("fuzz-t32-index").toFile()
        try {
            val dir = File(root, "roundtrip").apply { mkdirs() }
            val store = JsonStore(dir)
            val indexStore = GalleryIndexStore(store)
            val expected = linkedMapOf<Long, MediaVisionEntry>()

            repeat(200) { round ->
                val id = when (rnd.nextInt(10)) {
                    0 -> Long.MIN_VALUE
                    1 -> Long.MAX_VALUE
                    2 -> 0L
                    3 -> -1L
                    else -> round.toLong() * 17L + rnd.nextInt(0, 5)
                }
                val entry = MediaVisionEntry(
                    mediaId = id,
                    caption = randomSerializableString(rnd),
                    tags = List(rnd.nextInt(0, 7)) { randomSerializableString(rnd, maxPieces = 8) },
                    mood = randomSerializableString(rnd, maxPieces = 8),
                    indexedAt = pickLong(rnd),
                    mediaKind = if (rnd.nextBoolean()) MediaKind.values()[rnd.nextInt(2)] else null,
                    modifiedSec = nullableLong(rnd),
                    mediaSize = nullableLong(rnd)
                )
                assertTrue("round=$round put returned false", indexStore.put(entry))
                expected[id] = entry
                assertEquals("round=$round get mismatch", entry, indexStore.get(id))
            }
            assertEquals(expected, indexStore.index.value.entries)
            val reloaded = GalleryIndexStore(JsonStore(dir))
            assertEquals("persistence roundtrip mismatch", expected, reloaded.index.value.entries)
            assertTrue("clear failed", indexStore.clear())
            assertTrue(indexStore.index.value.entries.isEmpty())
            assertTrue(GalleryIndexStore(JsonStore(dir)).index.value.entries.isEmpty())

            val corruptDir = File(root, "corrupt").apply { mkdirs() }
            val badStore = JsonStore(corruptDir)
            val target = badStore.fileFor("gallery_vision_index")
            val corruptPayloads = listOf(
                "", " ", "\u0000", "null", "[]", "{}", "{", "{\"entries\":null}",
                "{\"entries\":[]}", "{\"entries\":123}", "{\"entries\":{\"1\":\"x\"}}",
                "{\"entries\":{\"1\":{\"mediaId\":\"notlong\"}}}",
                "{\"entries\":{\"1\":{\"mediaId\":1,\"tags\":\"notlist\"}}}",
                "{\"entries\":{\"1\":{\"mediaId\":99999999999999999999999999999}}}",
                "{\"schema\":1e999}",
                "{\"schema\":NaN}",
                "{\"entries\":{}} trailing",
                "[\"a\",{\"b\":[1,2,3,{},null]}]",
                "{\"entries\":{\"1\":{\"mediaId\":1,\"caption\":\"\\ud83d\"}}}"
            )
            val failures = mutableListOf<String>()
            repeat(200) { round ->
                val payload = if (round < corruptPayloads.size) {
                    corruptPayloads[round]
                } else {
                    when (rnd.nextInt(6)) {
                        0 -> "{\"entries\":{" + "\"1\":".repeat(rnd.nextInt(1, 50)) + "}}"
                        1 -> "[".repeat(rnd.nextInt(10, 3000)) + "]".repeat(rnd.nextInt(10, 3000))
                        2 -> "{\"entries\":{\"1\":{\"mediaId\":" + pickLong(rnd) + ",\"tags\":[" + randomShortWeird(rnd) + "]}},\"schema\":\"x\"}"
                        3 -> randomShortWeird(rnd)
                        4 -> "{\"entries\":{\"-1\":{\"mediaId\":-1,\"indexedAt\":Infinity}},\"schema\":2147483648}"
                        else -> "{\"schema\":-1,\"entries\":{\"0\":{\"mediaId\":0,\"caption\":\"\u0000\u0001\"}}}"
                    }
                }
                try {
                    target.writeText(payload, Charsets.UTF_8)
                    val persisted = target.readText(Charsets.UTF_8)
                    val decoded = runCatching {
                        CoreJson.decodeFromString(MediaVisionIndex.serializer(), persisted)
                    }.getOrNull()
                    val loaded = GalleryIndexStore(badStore)
                    if (decoded == null) {
                        assertEquals("round=$round payload=${describe(persisted)} should fall back empty", MediaVisionIndex(), loaded.index.value)
                    } else {
                        // MediaVisionEntry.indexedAt defaults to System.currentTimeMillis(), so payloads that
                        // omit the field decode to different timestamps on each independent parse.
                        fun MediaVisionIndex.withoutDefaultTimestamp(): MediaVisionIndex =
                            copy(entries = entries.mapValues { (_, e) -> e.copy(indexedAt = 0L) })
                        assertEquals(
                            "round=$round payload=${describe(persisted)} decoded mismatch",
                            decoded.withoutDefaultTimestamp(),
                            loaded.index.value.withoutDefaultTimestamp()
                        )
                    }
                } catch (t: Throwable) {
                    failures += "round=$round payload=${describe(payload)} threw ${t::class.java.name}: ${t.message}"
                }
            }
            assertNoFailures("corrupt gallery index JSON fuzz", failures)

            val recover = GalleryIndexStore(badStore)
            val recoveredEntry = MediaVisionEntry(mediaId = 42L, caption = "recovered", indexedAt = 7L)
            assertTrue("store should recover by overwriting corrupt file", recover.put(recoveredEntry))
            assertEquals(recoveredEntry, recover.get(42L))
        } finally {
            root.deleteRecursively()
        }
    }

    private fun randomSerializableString(rnd: Random, maxPieces: Int = 20): String {
        if (rnd.nextInt(12) == 0) return serializableWeirdStrings[rnd.nextInt(serializableWeirdStrings.size)]
        val pieces = listOf(
            "a", "我", "😀", "👨‍👩‍👧‍👦", "\uD83D\uDE00", "\u0000", "\u0001", "\u001F", "\u007F",
            "\u202E", "\u200F", "\n", "\r", "\t", " ", "\u3000", "../", "..\\", "/", "\"", "\\",
            "{", "}", "[", "]", "<memory_story>", "</memory_story>", "ﬁ", "𝕏", "İ", "e\u0301", "日本語"
        )
        val sb = StringBuilder()
        repeat(rnd.nextInt(0, maxPieces + 1)) { sb.append(pieces[rnd.nextInt(pieces.size)]) }
        return sb.toString()
    }

    @Test
    fun galleryIndexStoreTieEvictionDropsInsertedEntry() {
        val rnd = Random(0x71332E71)
        val root = Files.createTempDirectory("fuzz-t32-tie").toFile()
        try {
            val tie = 1_700_000_000_000L
            val seedEntries = (0L until 1000L).associateWith { id ->
                MediaVisionEntry(mediaId = id, caption = "seed_$id", indexedAt = tie)
            }
            val seedStore = JsonStore(root)
            assertTrue(
                "failed to seed gallery index",
                seedStore.write("gallery_vision_index", MediaVisionIndex.serializer(), MediaVisionIndex(entries = seedEntries))
            )
            val indexStore = GalleryIndexStore(JsonStore(root))
            assertEquals(1000, indexStore.index.value.entries.size)

            var dropped = 0
            var sample = ""
            repeat(200) { round ->
                val id = 10_000L + round
                val entry = MediaVisionEntry(
                    mediaId = id,
                    caption = randomShortWeird(rnd),
                    tags = listOf(randomShortWeird(rnd)),
                    mood = randomShortWeird(rnd),
                    indexedAt = tie
                )
                val ok = indexStore.put(entry)
                val got = indexStore.get(id)
                if (!ok || got != entry) {
                    dropped++
                    if (sample.isEmpty()) {
                        sample = "id=$id ok=$ok got=${got != null} indexedAt=$tie size=${indexStore.index.value.entries.size}"
                    }
                }
            }
            assertTrue(
                "put() returned true but equal-indexedAt eviction dropped the just-inserted entry in " +
                    "$dropped/200 rounds; sample=$sample",
                dropped == 0
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun fuzzGalleryModelsAndAccessInvariants() {
        val rnd = Random(0x320D315)
        val failures = mutableListOf<String>()
        val variants = listOf(
            listOf(false, false, false),
            listOf(false, false, true),
            listOf(false, true, false),
            listOf(false, true, true),
            listOf(true, false, false),
            listOf(true, false, true),
            listOf(true, true, false),
            listOf(true, true, true)
        )
        repeat(300) { round ->
            val (images, videos, partial) = if (round < variants.size) {
                val v = variants[round]
                Triple(v[0], v[1], v[2])
            } else {
                Triple(rnd.nextBoolean(), rnd.nextBoolean(), rnd.nextBoolean())
            }
            val access = GalleryAccess(images, videos, partial)
            try {
                if (access.any != (images || videos || partial)) {
                    failures += "round=$round any mismatch for $access"
                }
                if (access.full != (images && videos)) {
                    failures += "round=$round full mismatch for $access"
                }
                if (access.allows(MediaKind.IMAGE) != (partial || images)) {
                    failures += "round=$round IMAGE allows mismatch for $access"
                }
                if (access.allows(MediaKind.VIDEO) != (partial || videos)) {
                    failures += "round=$round VIDEO allows mismatch for $access"
                }
                if (access.any != (access.allows(MediaKind.IMAGE) || access.allows(MediaKind.VIDEO))) {
                    failures += "round=$round any/allows consistency mismatch for $access"
                }

                val item = randomItem(rnd, pickLong(rnd))
                val exact = MediaVisionEntry(
                    mediaId = item.id,
                    caption = randomWeirdString(rnd, 6),
                    tags = List(rnd.nextInt(0, 5)) { randomWeirdString(rnd, 3) },
                    mood = randomWeirdString(rnd, 3),
                    indexedAt = pickLong(rnd),
                    mediaKind = item.kind,
                    modifiedSec = item.dateModifiedSec,
                    mediaSize = item.sizeBytes
                )
                val index = MediaVisionIndex(entries = mapOf(item.id to exact), schema = rnd.nextInt())
                if (index.current(item) != exact) {
                    failures += "round=$round exact index entry was rejected item=$item"
                }
                val emptyIndex = MediaVisionIndex()
                if (emptyIndex.current(item) != null) {
                    failures += "round=$round empty index returned entry"
                }
                val wrongMediaId = exact.copy(mediaId = if (item.id != Long.MAX_VALUE) item.id + 1 else item.id - 1)
                if (MediaVisionIndex(mapOf(item.id to wrongMediaId)).current(item) != null) {
                    failures += "round=$round mismatched mediaId accepted"
                }
                val wrongKind = exact.copy(mediaKind = if (item.kind == MediaKind.IMAGE) MediaKind.VIDEO else MediaKind.IMAGE)
                if (MediaVisionIndex(mapOf(item.id to wrongKind)).current(item) != null) {
                    failures += "round=$round mismatched kind accepted"
                }
                val wrongModified = exact.copy(
                    modifiedSec = if (item.dateModifiedSec != Long.MAX_VALUE) item.dateModifiedSec + 1 else item.dateModifiedSec - 1
                )
                if (MediaVisionIndex(mapOf(item.id to wrongModified)).current(item) != null) {
                    failures += "round=$round mismatched modifiedSec accepted"
                }
                val wrongSize = exact.copy(
                    mediaSize = if (item.sizeBytes != Long.MAX_VALUE) item.sizeBytes + 1 else item.sizeBytes - 1
                )
                if (MediaVisionIndex(mapOf(item.id to wrongSize)).current(item) != null) {
                    failures += "round=$round mismatched size accepted"
                }
                val wrongKey = if (item.id != Long.MAX_VALUE) item.id + 1 else item.id - 1
                if (MediaVisionIndex(mapOf(wrongKey to exact)).current(item) != null) {
                    failures += "round=$round entry under wrong map key accepted"
                }

                val clusters = List(rnd.nextInt(0, 4)) { List(rnd.nextInt(0, 4)) { pickLong(rnd) } }
                val localIds: Set<Long>? = if (rnd.nextBoolean()) {
                    List(rnd.nextInt(0, 6)) { pickLong(rnd) }.toSet()
                } else {
                    null
                }
                val result = GallerySkillResult(
                    action = GalleryAction.values()[rnd.nextInt(GalleryAction.values().size)],
                    localMatchedIds = localIds,
                    checked = rnd.nextInt(),
                    clusters = clusters,
                    skipped = rnd.nextInt()
                )
                if (result.groups != clusters.size) {
                    failures += "round=$round groups=${result.groups} expected=${clusters.size}"
                }
                val summary = GallerySummary(result)
                if (summary.count != (localIds?.size ?: 0)) {
                    failures += "round=$round summary.count=${summary.count} expected=${localIds?.size ?: 0}"
                }
            } catch (t: Throwable) {
                failures += "round=$round threw ${t::class.java.name}: ${t.message}"
            }
        }
        assertNoFailures("gallery models/access fuzz", failures)
    }

    @Test
    fun staticAuditMarker() {
        // GalleryAgent depends on concrete ScopedConversationEngine/BrainRouter/MemoryStore graphs and
        // Android-backed production wiring; its state machine is audited statically in the T32 report.
        assertEquals(12, GalleryAgent.MAX_SELECTED)
        assertEquals(4, GalleryAgent.MAX_CHAT)
        val notices = GalleryNotice.values().map { it.name }.toSet()
        for (expected in listOf(
            "PICK_MEDIA", "LIMIT_SELECTED", "LIMIT_CHAT", "MODEL_NEEDED", "STALE", "READ_FAILED",
            "INDEX_CURRENT", "INDEX_STOPPED", "INDEX_FAILED", "WRITE_FAILED", "INDEX_COMPLETE", "SAVE_FAILED"
        )) {
            assertTrue("missing notice $expected", expected in notices)
        }
        val actions = GalleryAction.values().map { it.name }.toSet()
        assertEquals(setOf("SEARCH", "DUPLICATES", "CRITIQUE", "STORY", "RETOUCH", "INDEX", "HELP"), actions)
        assertNull(MediaVisionIndex().entries[0L])
    }
}
