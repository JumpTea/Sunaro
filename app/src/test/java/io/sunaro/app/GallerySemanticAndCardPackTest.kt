// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.CharacterCard
import io.sunaro.app.core.brain.LocalCardPackArchive
import io.sunaro.app.core.brain.SkillPackEntry
import io.sunaro.app.core.gallery.GallerySemanticRecall
import io.sunaro.app.core.gallery.MediaItem
import io.sunaro.app.core.gallery.MediaKind
import io.sunaro.app.core.gallery.MediaVisionEntry
import io.sunaro.app.core.gallery.MediaVisionIndex
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class GallerySemanticAndCardPackTest {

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

        val cards = GallerySemanticRecall.buildMemoryCards(items, zone)
        assertEquals(2, cards.size)
        assertEquals("2026-12 · 工作文档", cards.first().title)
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
}
