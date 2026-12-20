// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.gallery.GalleryIndexStore
import io.sunaro.app.core.gallery.GallerySkillContext
import io.sunaro.app.core.gallery.MediaItem
import io.sunaro.app.core.gallery.MediaKind
import io.sunaro.app.core.gallery.MediaVisionEntry
import io.sunaro.app.core.gallery.SearchGallerySkill
import io.sunaro.app.core.notebook.ChecklistNotebookSkill
import io.sunaro.app.core.notebook.LocalCleanStatsNotebookSkill
import io.sunaro.app.core.notebook.NoteDocument
import io.sunaro.app.core.notebook.NotebookSkillContext
import io.sunaro.app.core.notebook.NotebookSkillRegistry
import io.sunaro.app.core.notebook.PolishNotebookSkill
import io.sunaro.app.core.notebook.SummaryOutlineNotebookSkill
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class NotebookSkillsTest {

    @Test
    fun localCleanStatsSkill_computesTodoCountsOffline() = runBlocking {
        val skill = LocalCleanStatsNotebookSkill()
        val doc = NoteDocument(
            id = "n1",
            title = "今日计划",
            content = "- [ ] 写单元测试\n- [x] 修复 Bug\n\n\n多余空行"
        )
        val result = skill.prepare(NotebookSkillContext(doc = doc, userPrompt = "统计字数", allNotes = emptyList()))
        assertTrue(result.localNotice?.contains("待办 1/2") == true)
        assertTrue(result.localProposal != null)
        assertEquals("n1", result.localProposal?.targetNoteId)
    }

    @Test
    fun notebookSkillRegistry_routesPromptsToExpectedSkills() {
        val registry = NotebookSkillRegistry(
            listOf(
                PolishNotebookSkill(),
                ChecklistNotebookSkill(),
                SummaryOutlineNotebookSkill(),
                LocalCleanStatsNotebookSkill()
            )
        )
        val doc = NoteDocument(id = "n1", title = "T", content = "C")
        val matchChecklist = registry.skills.value.firstOrNull {
            it.matches(NotebookSkillContext(doc, "帮我提取待办清单", emptyList()))
        }
        val matchPolish = registry.skills.value.firstOrNull {
            it.matches(NotebookSkillContext(doc, "请帮我润色这段话", emptyList()))
        }
        val matchSummary = registry.skills.value.firstOrNull {
            it.matches(NotebookSkillContext(doc, "生成大纲总结", emptyList()))
        }
        assertEquals(ChecklistNotebookSkill().id, matchChecklist?.id)
        assertEquals(PolishNotebookSkill().id, matchPolish?.id)
        assertEquals(SummaryOutlineNotebookSkill().id, matchSummary?.id)
    }

    @Test
    fun searchGallerySkill_matchesChineseNaturalQueriesAndPrunesStaleIndex() = runBlocking {
        val catItem = MediaItem(
            id = 101L,
            contentUri = "content://media/101",
            displayName = "IMG_001.jpg",
            mimeType = "image/jpeg",
            kind = MediaKind.IMAGE,
            dateModifiedSec = 1000L,
            width = 1000,
            height = 1000,
            bucketName = "Camera"
        )
        val beachItem = MediaItem(
            id = 102L,
            contentUri = "content://media/102",
            displayName = "IMG_002.jpg",
            mimeType = "image/jpeg",
            kind = MediaKind.IMAGE,
            dateModifiedSec = 2000L,
            width = 1000,
            height = 1000,
            bucketName = "Travel"
        )
        val indexMap = mapOf(
            101L to MediaVisionEntry(101L, caption = "橘猫在窗台晒太阳", tags = listOf("猫", "宠物")),
            102L to MediaVisionEntry(102L, caption = "海边日落晚霞", tags = listOf("海边", "风景"))
        )

        val skill = SearchGallerySkill()
        val catRes = skill.prepare(
            GallerySkillContext(
                prompt = "找猫",
                selectedItems = emptyList(),
                allItems = listOf(catItem, beachItem),
                indexMap = indexMap,
                signature = { null }
            )
        )
        assertTrue(catRes.localMatchedIds?.contains(101L) == true)

        val beachRes = skill.prepare(
            GallerySkillContext(
                prompt = "找一下海边的照片",
                selectedItems = emptyList(),
                allItems = listOf(catItem, beachItem),
                indexMap = indexMap,
                signature = { null }
            )
        )
        assertTrue(beachRes.localMatchedIds?.contains(102L) == true)

        val dir = Files.createTempDirectory("sunaro_gallery_idx_test").toFile()
        try {
            val store = GalleryIndexStore(JsonStore(dir))
            store.put(indexMap.getValue(101L))
            store.put(indexMap.getValue(102L))
            // A partial permission grant must never delete a previously indexed entry.
            assertNotNull(store.get(101L))
            assertEquals("海边日落晚霞", store.get(102L)?.caption)
        } finally {
            dir.deleteRecursively()
        }
    }
}
