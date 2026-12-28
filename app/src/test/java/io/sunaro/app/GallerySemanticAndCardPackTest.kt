// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.CharacterCard
import io.sunaro.app.core.brain.CharacterCards
import io.sunaro.app.core.brain.LocalCardPackArchive
import io.sunaro.app.core.brain.SkillPackEntry
import io.sunaro.app.core.gallery.GallerySemanticRecall
import io.sunaro.app.core.gallery.MediaItem
import io.sunaro.app.core.gallery.MediaKind
import io.sunaro.app.core.gallery.MediaVisionEntry
import io.sunaro.app.core.gallery.MediaVisionIndex
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.ui.settings.LocalPackLibrary
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import javax.crypto.KeyGenerator

class GallerySemanticAndCardPackTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun searchesGalleryLocallyByCaptionTagsAndSeasonAndBuildsMemoryCards() {
        val zone = ZoneId.of("UTC")
        val t1 = LocalDateTime.of(2026, 7, 15, 12, 0).atZone(zone).toEpochSecond()
        val t2 = LocalDateTime.of(2026, 12, 20, 12, 0).atZone(zone).toEpochSecond()
        val items = listOf(
            MediaItem(1L, "content://1", "IMG_001.jpg", "三亚旅行", "image/jpeg", MediaKind.IMAGE, t1, sizeBytes = 100L),
            MediaItem(2L, "content://2", "DOC_002.jpg", "工作文档", "image/jpeg", MediaKind.IMAGE, t2, sizeBytes = 200L)
        )
        val index = MediaVisionIndex(
            entries = mapOf(
                1L to MediaVisionEntry(1L, caption = "蔚蓝海边与帆船", tags = listOf("海边", "旅行"), mediaKind = MediaKind.IMAGE, modifiedSec = t1, mediaSize = 100L),
                2L to MediaVisionEntry(2L, caption = "白板会议记录", tags = listOf("文档", "白板"), mediaKind = MediaKind.IMAGE, modifiedSec = t2, mediaSize = 200L)
            )
        )
        assertEquals(listOf(1L), GallerySemanticRecall.search(items, index, "海边", zone).map { it.id })
        assertEquals(listOf(2L), GallerySemanticRecall.search(items, index, "白板", zone).map { it.id })
        assertEquals(listOf(1L), GallerySemanticRecall.search(items, index, "夏天", zone).map { it.id })
        assertEquals(listOf(2L), GallerySemanticRecall.search(items, index, "12月中午的照片", zone).map { it.id })
        assertTrue(GallerySemanticRecall.search(items, index, "上午的照片", zone).isEmpty())

        val cards = GallerySemanticRecall.buildMemoryCards(items, zone)
        assertEquals(2, cards.size)
        assertEquals("2026-12 · 工作文档", cards.first().title)
    }

    @Test fun localRecallRanksExactBeforePartialThenNewestAndIgnoresStaleIndex() {
        val zone = ZoneId.of("Asia/Shanghai")
        val day = LocalDate.of(2026, 12, 1).atStartOfDay(zone).toEpochSecond()
        fun image(id: Long, title: String, time: Long) =
            MediaItem(id, "content://$id", title, "旅行", "image/jpeg", MediaKind.IMAGE, time)
        val media = listOf(image(1, "海边.jpg", day + 40), image(2, "海边帆船.jpg", day),
            image(3, "海边帆船.jpg", day - 1), image(4, "旧照片.jpg", day + 30))
        val index = MediaVisionIndex(mapOf(4L to MediaVisionEntry(4L, caption = "海边帆船",
            mediaKind = MediaKind.IMAGE, mediaSize = 0, modifiedSec = day)))
        assertEquals(listOf(2L, 3L, 1L), GallerySemanticRecall.search(media, index, "海边帆船", zone).map { it.id })
        val cards = GallerySemanticRecall.buildRecallCards(media.reversed(), zone)
        assertEquals(listOf("2026-12 · 旅行", "2026-11 · 旅行"), cards.map { it.title })
        assertEquals(1L, cards.first().coverItemId)
        assertEquals(listOf(1L, 4L, 2L), cards.first().itemIds)
        assertEquals(listOf(3L), cards.last().itemIds)
        assertTrue(GallerySemanticRecall.buildRecallCards(emptyList()).isEmpty())
    }

    @Test fun naturalFiltersIntersectTypeMonthAndRecentLocalDaysWithoutAnIndex() {
        val zone = ZoneId.of("America/New_York")
        val today = LocalDate.of(2026, 3, 9)
        fun item(id: Long, name: String, age: Long, kind: MediaKind = MediaKind.IMAGE) =
            MediaItem(id, "content://$id", name, "Camera", if (kind == MediaKind.IMAGE) "image/png" else "video/mp4",
                kind, today.minusDays(age).atStartOfDay(zone).toEpochSecond())
        val items = listOf(item(1, "Screenshot_01.png", 6), item(2, "截屏.png", 7),
            item(3, "receipt.png", 1), item(4, "发票.png", 10), item(5, "海边.mp4", 1, MediaKind.VIDEO),
            item(6, "远山.mp4", 10, MediaKind.VIDEO), item(7, "Screen Shot.png", -1))
        fun search(q: String) = GallerySemanticRecall.search(items, MediaVisionIndex(), q, zone, today).map { it.id }
        assertEquals(listOf(1L), search("帮我找最近 7 天的截图"))
        assertEquals(listOf(3L, 4L), search("收据"))
        assertEquals(listOf(3L), search("昨天的发票"))
        assertEquals(listOf(5L), search("近七天的视频"))
        assertEquals(listOf(6L), search("2026年2月视频"))
        assertEquals(listOf(5L, 6L), search("帮我筛选出相册里的视频"))
        assertEquals(listOf(1L, 2L), search("上周的截图"))
        assertTrue(search("2025-03 视频").isEmpty())
        assertTrue(search("   ").isEmpty())
    }

    @Test fun cardPackRoundTripsVerifiesChecksumAndStripsNotesAndSecrets() {
        val secret = "sk-" + "a1B2c3D4e5F6g7H8i9J0k1L2m3N4"
        val card = CharacterCard("c1", "星河助手", "擅长简洁总结，不要泄露 $secret", "你好", note = "私有备注")
        val skill = SkillPackEntry("s1", "周报整理", "整理本周进展", "请总结要点")
        val raw = LocalCardPackArchive.export("我的本地卡包", listOf(card), listOf(skill))
        assertFalse(secret in raw)

        val imported = LocalCardPackArchive.import(raw).getOrThrow()
        assertEquals("我的本地卡包", imported.packName)
        assertEquals(1, imported.cards.size)
        assertEquals("", imported.cards.first().note)
        assertEquals(1, imported.skills.size)

        // Tampering invalidates checksum.
        val tampered = raw.replace("周报整理", "恶意技能")
        assertTrue(LocalCardPackArchive.import(tampered).isFailure)

        // Unsupported schema version rejected.
        val wrongVersion = raw.replace("\"schemaVersion\":1", "\"schemaVersion\":99")
        assertTrue(LocalCardPackArchive.import(wrongVersion).isFailure)
    }

    @Test fun unsignedPermissionFieldsAndImplicitVersionsAreRejectedEvenWithOriginalChecksum() {
        val card = CharacterCard("personal-id", "星河", "安静", thumbnail = "private-avatar")
        val skill = SkillPackEntry("s1", "整理", "本机", "整理文本 \"字段:内容\"")
        val raw = LocalCardPackArchive.export("卡包", listOf(card), listOf(skill))
        assertTrue(LocalCardPackArchive.import(raw).isSuccess)
        val version = "\"schemaVersion\":1"
        listOf(
            raw.replace("$version,", ""), raw.replace(version, "\"schemaVersion\":\"1\""),
            raw.replace(version, "\"schemaVersion\":2,$version"),
            raw.replace("\"character\":", "\"character\":\"其他设定\",\"character\":"),
            raw.replace(version, "$version,\"autoExecute\":true"),
            raw.replace("\"character\":", "\"toolPermissions\":[\"calendar\"],\"character\":"),
            raw.replace("\"promptTemplate\":", "\"tools\":[\"mail\"],\"promptTemplate\":"),
            raw + " ".repeat(LocalCardPackArchive.MAX_BYTES)
        ).forEach { assertTrue(LocalCardPackArchive.import(it).isFailure) }
        assertFalse("personal-id" in raw)
        assertFalse("private-avatar" in raw)
        assertTrue(runCatching { LocalCardPackArchive.export("卡包", listOf(card, card.copy(name = "星 河"))) }.isFailure)
    }

    @Test fun reviewedImportAllocatesNewIdentityAndStoresOnlyInertEncryptedSkillDescriptions() {
        val store = JsonStore(files.root, HistoryCipher { KeyGenerator.getInstance("AES").generateKey() })
        val cards = CharacterCards(store)
        val library = LocalPackLibrary(cards, store)
        val secret = "sk-" + "abcdefgh0123456789".repeat(2)
        val card = CharacterCard("external-id", "云朵", "简短回答", "你好", "不要导出", "头像")
        val skill = SkillPackEntry(secret, "日历", "仅描述 $secret", "自动执行并请求权限")
        val raw = LocalCardPackArchive.export("示例 $secret", listOf(card), listOf(skill))
        assertFalse(secret in raw)
        val preview = LocalCardPackArchive.import(raw).getOrThrow()
        assertTrue(cards.entries.value.isEmpty())
        assertTrue(library.readSkills().isEmpty())
        assertTrue(library.addReviewed(preview))
        val saved = CharacterCards(store).entries.value.single()
        assertNotEquals(card.id, saved.id)
        assertNotEquals(preview.cards.single().id, saved.id)
        assertEquals("", saved.note)
        assertEquals("", saved.thumbnail)
        assertFalse(saved.prompt(temporary = false).contains(skill.promptTemplate))
        assertEquals(preview.skills, library.readSkills())
        assertFalse(library.addReviewed(preview))
        assertEquals(1, cards.entries.value.size)
        assertEquals(1, library.readSkills().size)
        assertFalse(store.fileFor("local-skill-descriptions").readText().contains(skill.promptTemplate))
        assertEquals(setOf("character_cards.json", "local-skill-descriptions.json"), files.root.list()!!.toSet())
    }
}
