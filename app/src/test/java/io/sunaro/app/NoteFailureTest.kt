// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.notebook.NoteSaveState
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NoteFailureTest {
    @get:Rule val files = TemporaryFolder()

    /** The store cleans up empty temp directories, so leave a marker until recovery. */
    private fun block(name: String): () -> Unit {
        val directory = File(files.root, "$name.json.tmp")
        assertTrue(directory.mkdir())
        val marker = File(directory, "held")
        marker.writeText("fixture")
        return {
            assertTrue(marker.delete())
            assertTrue(directory.delete())
        }
    }

    @Test fun importReturnsTheCommittedIdWithoutReplacingTheOpenDocument() {
        val store = JsonStore(files.root)
        val repo = NoteRepository(store)
        val open = repo.activeDoc.value
        val one = requireNotNull(repo.importReviewed("同名笔记", "第一篇"))
        val two = requireNotNull(repo.importReviewed("同名笔记", "第二篇"))
        assertNotEquals(one, two)
        assertEquals(open, repo.activeDoc.value)
        val reopened = NoteRepository(store)
        assertEquals(open, reopened.activeDoc.value)
        assertEquals("第二篇", reopened.selectNote(two)?.content)
        assertEquals("第一篇", reopened.selectNote(one)?.content)
        assertTrue(reopened.deleteNote(two))
        assertNull(reopened.selectNote(two))
        assertEquals(one, reopened.activeDoc.value.id)
    }

    @Test fun failedBodyWriteKeepsLatestDraftUntilRetry() {
        val store = JsonStore(files.root)
        val repo = NoteRepository(store)
        val first = repo.activeDoc.value
        val current = repo.createNote("draft", "old")
        val release = block("note_${current.id}")
        repo.updateNote("draft", "intermediate")
        assertFalse(repo.flush())
        assertEquals(NoteSaveState.FAILED, repo.saveState.value)
        assertNull(repo.selectNote(first.id))
        assertEquals(current.id, repo.createNote().id)
        assertFalse(repo.deleteNote(current.id))
        assertFalse(repo.importDraft("copy", "material"))
        assertFalse(repo.replaceReviewed(repo.activeDoc.value, "proposal"))
        repo.updateNote("draft", "latest")
        assertEquals("latest", repo.activeDoc.value.content)
        assertEquals("old", NoteRepository(store).activeDoc.value.content)
        release()
        assertTrue(repo.flush())
        assertEquals(NoteSaveState.SAVED, repo.saveState.value)
        assertEquals("latest", NoteRepository(store).activeDoc.value.content)
        assertEquals(first, repo.selectNote(first.id))
    }

    @Test fun failedIndexWriteDoesNotCommitAnotherDocumentOrConsumeUndo() {
        val store = JsonStore(files.root)
        val repo = NoteRepository(store)
        val first = repo.activeDoc.value
        repo.updateNote("draft", "new")
        val release = block("notes_index")
        assertFalse(repo.undo())
        assertTrue(repo.canUndo.value)
        assertEquals("new", repo.activeDoc.value.content)
        assertFalse(repo.deleteNote(first.id))
        assertEquals("new", NoteRepository(store).activeDoc.value.content)
        release()
        assertTrue(repo.undo())
        assertEquals(first.content, repo.activeDoc.value.content)
        assertTrue(repo.redo())
        assertEquals("new", repo.activeDoc.value.content)
    }

    @Test fun failedMetadataChangeLeavesPreviousSelectionAndIndexOnDisk() {
        val store = JsonStore(files.root)
        val repo = NoteRepository(store)
        val first = repo.activeDoc.value
        val second = repo.createNote("second", "content")
        val index = repo.index.value
        val release = block("notes_index")
        assertNull(repo.selectNote(first.id))
        assertEquals(second, repo.createNote())
        assertFalse(repo.togglePin(second.id))
        assertFalse(repo.deleteNote(second.id))
        assertEquals(index, repo.index.value)
        assertEquals(index, NoteRepository(store).index.value)
        assertEquals(second, NoteRepository(store).activeDoc.value)
        release()
        assertTrue(repo.deleteNote(second.id))
        val releaseAgain = block("notes_index")
        assertFalse(repo.deleteNote(first.id))
        assertEquals(first, NoteRepository(store).activeDoc.value)
        releaseAgain()
    }

    @Test fun failedDebouncedWriteRecoversWithoutWaitingForAnotherEdit() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = JsonStore(files.root)
            val repo = NoteRepository(store, scope)
            val release = block("notes_index")
            repo.updateNote("pending", "user draft")
            withTimeout(5000) { repo.saveState.first { it == NoteSaveState.FAILED } }
            assertEquals(NoteSaveState.FAILED, repo.saveState.value)
            release()
            assertTrue(repo.flush())
            assertEquals("pending", NoteRepository(store).index.value.notes.single().title)
            assertEquals("user draft", NoteRepository(store).activeDoc.value.content)
        } finally {
            scope.cancel()
        }
    }

    @Test fun reviewingOrUndoingCannotReplaceTheIndexedBodyWhenTheShardFails() {
        val store = JsonStore(files.root)
        val repo = NoteRepository(store)
        val original = repo.activeDoc.value
        repo.updateNote("changed", "body")
        val changed = repo.activeDoc.value
        val index = repo.index.value
        val release = block("note_${changed.id}")
        assertFalse(repo.replaceReviewed(changed, "suggested"))
        assertFalse(repo.undo())
        assertEquals(changed, repo.activeDoc.value)
        assertEquals(index, repo.index.value)
        assertEquals(index, NoteRepository(store).index.value)
        assertEquals(changed, NoteRepository(store).activeDoc.value)
        release()
        assertTrue(repo.undo())
        assertEquals(original.content, repo.activeDoc.value.content)
    }

    @Test fun proposalUndoDoesNotEraseTheTypingAroundIt() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo = NoteRepository(JsonStore(files.root), scope)
            repo.createNote("test", "one")
            repo.updateNote("test", "one!")
            repo.applyReplace("two!")
            repo.updateNote("test", "two!?")
            assertTrue(repo.undo())
            assertEquals("two!", repo.activeDoc.value.content)
            assertTrue(repo.undo())
            assertEquals("one!", repo.activeDoc.value.content)
            assertTrue(repo.undo())
            assertEquals("one", repo.activeDoc.value.content)
            assertTrue(repo.redo())
            assertTrue(repo.redo())
            assertTrue(repo.redo())
            assertEquals("two!?", repo.activeDoc.value.content)
        } finally {
            scope.cancel()
        }
    }
}
