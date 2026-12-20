// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.notebook.NoteDocument
import io.sunaro.app.core.notebook.NoteIndex
import io.sunaro.app.core.notebook.NoteLoadIssue
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.store.JsonStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NoteRecoveryTest {
    @get:Rule val files = TemporaryFolder()
    private val store by lazy { JsonStore(files.root) }
    private val index get() = store.fileFor("notes_index")
    private val backup get() = File(files.root, "notes_index.json.bak")

    private fun originalFiles() = files.root.listFiles().orEmpty().associate { it.name to it.readBytes().toList() }

    private fun protectedNotebook(expected: NoteLoadIssue, original: NoteDocument): NoteRepository {
        val originals = originalFiles()
        val repo = NoteRepository(store)
        assertEquals(expected, repo.loadIssue.value)
        assertTrue(repo.activeDoc.value.id.isBlank())
        assertTrue(repo.index.value.notes.isEmpty())
        assertNull(repo.previewNote(original.id))
        assertNull(repo.selectNote(original.id))
        repo.updateNote("replacement", "unverified")
        repo.applyReplace("replacement")
        repo.applyAppend("appended")
        assertFalse(repo.flush())
        assertFalse(repo.undo())
        assertFalse(repo.redo())
        assertFalse(repo.togglePin(original.id))
        assertFalse(repo.deleteNote(original.id))
        assertFalse(repo.importDraft("another", "draft"))
        assertFalse(repo.replaceReviewed(original, "replacement"))
        assertTrue(repo.createNote().id.isBlank())
        assertFalse(repo.retryLoad())
        assertEquals(originals, originalFiles())
        return repo
    }

    @Test fun corruptMainIndexLeavesItAndTheReadableBackupUntouched() {
        val original = NoteRepository(store).createNote("first", "original")
        index.copyTo(backup)
        index.writeText("{")
        val repo = protectedNotebook(NoteLoadIssue.INDEX, original)
        index.writeBytes(backup.readBytes())
        assertTrue(repo.retryLoad())
        assertNull(repo.loadIssue.value)
        assertEquals(original, repo.activeDoc.value)
        repo.updateNote("first", "recovered")
        assertEquals("recovered", NoteRepository(store).activeDoc.value.content)
    }

    @Test fun corruptBackupAloneIsNotANewInstallEvenIfItTemporarilyDisappears() {
        val original = NoteRepository(store).activeDoc.value
        val valid = index.readBytes()
        assertTrue(index.delete())
        backup.writeText("broken")
        val repo = protectedNotebook(NoteLoadIssue.INDEX, original)
        assertTrue(backup.delete())
        assertFalse(repo.retryLoad())
        assertFalse(index.exists())
        backup.writeBytes(valid)
        assertTrue(repo.retryLoad())
        assertEquals(original, repo.activeDoc.value)
        assertEquals(original, NoteRepository(store).activeDoc.value)
        assertTrue(backup.exists())
    }

    @Test fun mismatchedShardCannotReadOrWriteAnotherNotesText() {
        val first = NoteRepository(store)
        val other = first.activeDoc.value
        val original = first.createNote("second", "verified")
        val shard = store.fileFor("note_${original.id}")
        val valid = shard.readBytes()
        shard.writeBytes(store.fileFor("note_${other.id}").readBytes())
        val repo = protectedNotebook(NoteLoadIssue.DOCUMENT, original)
        shard.writeBytes(valid)
        assertTrue(repo.retryLoad())
        assertEquals(original, repo.activeDoc.value)
        assertEquals(other, repo.selectNote(other.id))
    }

    @Test fun missingActiveDocumentWaitsForRecoveryWithoutCreatingAWelcomeNote() {
        val original = NoteRepository(store).activeDoc.value
        val shard = store.fileFor("note_${original.id}")
        val valid = shard.readBytes()
        assertTrue(shard.delete())
        val repo = protectedNotebook(NoteLoadIssue.DOCUMENT, original)
        File(files.root, "${shard.name}.bak").writeBytes(valid)
        assertTrue(repo.retryLoad())
        assertEquals(original, repo.activeDoc.value)
    }

    @Test fun invalidOrAmbiguousIndexCannotSilentlySwitchSelection() {
        val first = NoteRepository(store)
        val valid = first.index.value
        for (malformed in listOf(
            NoteIndex(),
            valid.copy(activeNoteId = "missing"),
            valid.copy(notes = valid.notes + valid.notes)
        )) {
            assertTrue(store.write("notes_index", NoteIndex.serializer(), malformed))
            protectedNotebook(NoteLoadIssue.INDEX, first.activeDoc.value)
        }
    }
}
