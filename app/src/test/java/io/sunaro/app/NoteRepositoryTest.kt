// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class NoteRepositoryTest {
    @Test fun reviewedEditsDoNotDisplaceTheEditorAndRejectStalePreviews() {
        val dir = Files.createTempDirectory("nim-note-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = NoteRepository(JsonStore(dir), scope)
            val first = repo.createNote("draft", "initial")
            val current = repo.createNote("open", "other")
            val preview = requireNotNull(repo.previewNote(first.id))
            assertEquals(current, repo.activeDoc.value)
            assertTrue(repo.replaceReviewed(preview, "revision"))
            assertFalse(repo.replaceReviewed(preview, "late"))
            assertEquals(current, repo.activeDoc.value)
            assertEquals("revision", repo.selectNote(first.id)?.content)
            repo.undo()
            assertEquals("initial", repo.activeDoc.value.content)
            repo.updateNote("draft", "pending")
            assertFalse(repo.replaceReviewed(preview, "lost edit"))
            val pending = requireNotNull(repo.previewNote(first.id))
            assertTrue(repo.replaceReviewed(pending, "reviewed"))
            repo.flush()
            assertEquals("reviewed", NoteRepository(JsonStore(dir)).previewNote(first.id)?.content)
            repo.undo()
            assertEquals("pending", repo.activeDoc.value.content)
            repo.deleteNote(first.id)
            assertFalse(repo.replaceReviewed(pending, "deleted"))
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test fun previewShowsTheActualChangedLines() {
        val diff = io.sunaro.app.core.letters.NoteDifference.compare("title\nold\nlast", "title\nnew\nlast")
        assertEquals(1, diff.prefix)
        assertEquals(1, diff.suffix)
        assertEquals("old\n", diff.removed)
        assertEquals("new\n", diff.added)
    }


    @Test
    fun noteRepository_supportsUndoRedoPinSearchAndDelete() {
        val dir = Files.createTempDirectory("sunaro_note_test").toFile()
        try {
            val repo = NoteRepository(JsonStore(dir))
            val first = repo.activeDoc.value

            repo.updateNote("标题一", "内容 A")
            repo.updateNote("标题一", "内容 B")
            assertTrue(repo.canUndo.value)
            assertFalse(repo.canRedo.value)

            repo.undo()
            assertEquals("内容 A", repo.activeDoc.value.content)
            assertTrue(repo.canRedo.value)

            repo.redo()
            assertEquals("内容 B", repo.activeDoc.value.content)

            // New edit clears redo stack
            repo.undo()
            repo.updateNote("标题一", "内容 C")
            assertFalse(repo.canRedo.value)

            val second = repo.createNote("置顶笔记", "重要内容")
            repo.togglePin(second.id)
            assertEquals(second.id, repo.index.value.notes.first().id)
            assertEquals(1, repo.search("置顶").size)

            repo.deleteNote(second.id)
            repo.deleteNote(first.id)
            assertEquals(1, repo.index.value.notes.size)
            assertTrue(repo.index.value.notes.none { it.id == first.id || it.id == second.id })
            assertEquals(repo.activeDoc.value.id, repo.index.value.notes.first().id)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun noteRepository_flushPersistsDebouncedEditImmediately() {
        val dir = Files.createTempDirectory("sunaro_note_flush_test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val repo = NoteRepository(JsonStore(dir), persistScope = scope)
            repo.updateNote("草稿", "最后一句")
            repo.flush()

            val reloaded = NoteRepository(JsonStore(dir))
            assertEquals("草稿", reloaded.activeDoc.value.title)
            assertEquals("最后一句", reloaded.activeDoc.value.content)
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }
}
