// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.notebook

import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.abs

enum class NoteSaveState { SAVED, PENDING, FAILED }

/**
 * Multi-document sharded Markdown notebook repository backed by [JsonStore].
 * Stores metadata in `notes_index.json` and each document in `note_<id>.json`,
 * with per-note Undo/Redo stacks.
 */
class NoteRepository(
    private val store: JsonStore,
    private val persistScope: CoroutineScope? = null
) {

    private data class Snapshot(val title: String, val content: String)

    private val lock = Any()
    private val undoStacks = mutableMapOf<String, ArrayDeque<Snapshot>>()
    private val redoStacks = mutableMapOf<String, ArrayDeque<Snapshot>>()
    @Volatile
    private var pendingSaveJob: Job? = null
    private var pendingDocToSave: NoteDocument? = null
    private var lastEditUndoAtMs: Long = 0L
    private val _saveState = MutableStateFlow(NoteSaveState.SAVED)
    val saveState: StateFlow<NoteSaveState> = _saveState.asStateFlow()

    private val _loadIssue = MutableStateFlow<NoteLoadIssue?>(null)
    val loadIssue: StateFlow<NoteLoadIssue?> = _loadIssue.asStateFlow()

    private val _index = MutableStateFlow(NoteIndex())
    val index: StateFlow<NoteIndex> = _index.asStateFlow()

    private val _activeDoc = MutableStateFlow(loadInitialActiveDoc())
    val activeDoc: StateFlow<NoteDocument> = _activeDoc.asStateFlow()

    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()

    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()

    /** Returns the document that remains open. A failed create never displaces the editor. */
    fun createNote(title: String = DEFAULT_TITLE, content: String = ""): NoteDocument = synchronized(lock) {
        if (!flushPendingSaveLocked()) return _activeDoc.value
        val doc = createNoteLocked(title, content) ?: return _activeDoc.value
        _activeDoc.value = doc
        lastEditUndoAtMs = 0
        refreshUndoFlagsLocked(doc.id)
        doc
    }

    /** Save a reviewed draft without displacing the document currently open in the editor. */
    fun importDraft(title: String, content: String): Boolean = importReviewed(title, content) != null

    /** Return the committed document's identity, even when another note has the same title. */
    internal fun importReviewed(title: String, content: String): String? = synchronized(lock) {
        if (!flushPendingSaveLocked()) return null
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val doc = NoteDocument(id, normalizeTitle(title), content, updatedAt = now)
        if (!store.write(shardName(id), NoteDocument.serializer(), doc)) return null
        val meta = NoteMeta(
            id = id, title = doc.title, preview = previewOf(content),
            createdAt = now, updatedAt = now
        )
        val current = _index.value
        val next = current.copy(notes = sortNotes(listOf(meta) + current.notes))
        if (!store.write(INDEX_STORE, NoteIndex.serializer(), next)) {
            store.delete(shardName(id))
            return null
        }
        _index.value = next
        id
    }

    /** Explicit selection only. A preview never changes the open editor or flushes pending edits. */
    internal fun previewNote(id: String): NoteDocument? = synchronized(lock) {
        if (_index.value.notes.none { it.id == id }) return null
        _activeDoc.value.takeIf { it.id == id } ?: store.readNote(id)
    }

    /** Compare against the exact reviewed revision. Undo uses the normal per-document stack. */
    internal fun replaceReviewed(before: NoteDocument, content: String): Boolean = synchronized(lock) {
        if (content.isBlank() || content == before.content || previewNote(before.id) != before) return false
        if (!flushPendingSaveLocked()) return false
        val after = before.copy(content = content, updatedAt = nextUpdatedAt(before.updatedAt))
        if (!saveRevisionLocked(after)) return false
        pushUndoLocked(before.id, Snapshot(before.title, before.content))
        redoStacks[before.id]?.clear()
        if (_activeDoc.value.id == before.id) {
            _activeDoc.value = after
            lastEditUndoAtMs = 0
            refreshUndoFlagsLocked(after.id)
        }
        true
    }

    /**
     * CAS-safe append by note id and reviewed [expectedUpdatedAt]. Rejects stale revisions,
     * preserves the per-note Undo stack, and updates `_activeDoc` when the target is open.
     */
    internal fun appendReviewed(noteId: String, expectedUpdatedAt: Long, addition: String): NoteDocument? =
        synchronized(lock) {
            if (_loadIssue.value != null || addition.isBlank() || !flushPendingSaveLocked()) return null
            val current = _activeDoc.value.takeIf { it.id == noteId }
                ?: if (_index.value.notes.any { it.id == noteId }) store.readNote(noteId) else null
            if (current == null || current.updatedAt != expectedUpdatedAt) return null
            val newContent = NoteContinuity.appendContent(current, addition)
            if (newContent == current.content) return null
            val after = current.copy(content = newContent, updatedAt = nextUpdatedAt(current.updatedAt))
            if (!saveRevisionLocked(after)) return null
            pushUndoLocked(current.id, Snapshot(current.title, current.content))
            redoStacks[current.id]?.clear()
            if (_activeDoc.value.id == current.id) {
                _activeDoc.value = after
                lastEditUndoAtMs = 0
                refreshUndoFlagsLocked(after.id)
            }
            after
        }

    fun selectNote(noteId: String): NoteDocument? = synchronized(lock) {
        if (!flushPendingSaveLocked()) return null
        if (_activeDoc.value.id == noteId) return _activeDoc.value
        val current = _index.value
        if (current.notes.none { it.id == noteId }) return null
        val doc = store.readNote(noteId) ?: return null
        if (!commitIndexLocked(current.copy(activeNoteId = noteId))) return null
        _activeDoc.value = doc
        lastEditUndoAtMs = 0
        refreshUndoFlagsLocked(noteId)
        doc
    }

    fun updateNote(title: String, content: String, recordUndo: Boolean = true): Unit = synchronized(lock) {
        if (_loadIssue.value != null) return
        val cur = _activeDoc.value
        val cleanTitle = normalizeTitle(title)
        if (cur.title == cleanTitle && cur.content == content) return
        val now = System.currentTimeMillis()
        if (recordUndo) {
            val shouldCoalesce = persistScope != null &&
                undoStacks[cur.id]?.isNotEmpty() == true &&
                abs(content.length - cur.content.length) <= 2 &&
                (now - lastEditUndoAtMs) < UNDO_COALESCE_MS
            if (!shouldCoalesce) {
                pushUndoLocked(cur.id, Snapshot(cur.title, cur.content))
                lastEditUndoAtMs = now
            }
            redoStacks[cur.id]?.clear()
        }
        val next = cur.copy(title = cleanTitle, content = content, updatedAt = nextUpdatedAt(cur.updatedAt, now))
        _index.value = indexForLocked(next)
        _activeDoc.value = next
        refreshUndoFlagsLocked(cur.id)
        pendingDocToSave = next
        pendingSaveJob?.cancel()
        if (_saveState.value != NoteSaveState.FAILED) _saveState.value = NoteSaveState.PENDING
        if (persistScope == null) {
            flushPendingSaveLocked()
        } else {
            pendingSaveJob = persistScope.launch(Dispatchers.IO) {
                delay(SAVE_DEBOUNCE_MS)
                synchronized(lock) {
                    if (pendingDocToSave === next) flushPendingSaveLocked(cancelJob = false)
                }
            }
        }
    }

    fun flush() = synchronized(lock) {
        flushPendingSaveLocked(cancelJob = true)
    }

    fun applyReplace(newContent: String) = applyProposal { newContent }

    fun applyAppend(extraContent: String) = applyProposal { current ->
        when {
            current.isEmpty() -> extraContent
            current.endsWith("\n\n") -> current + extraContent
            current.endsWith('\n') -> current + "\n" + extraContent
            else -> current + "\n\n" + extraContent
        }
    }

    /** Check and write under the same editor lock, including changes made after the preview opened. */
    internal fun applyReviewed(proposal: NoteEditProposal, append: Boolean): Boolean = synchronized(lock) {
        if (_loadIssue.value != null || !proposal.matches(_activeDoc.value) || proposal.suggestedText.isBlank()) {
            return false
        }
        if (append) applyAppend(proposal.suggestedText) else applyReplace(proposal.suggestedText)
        true
    }

    /** An approved change and typing on either side of it must be independently undoable. */
    private fun applyProposal(edit: (String) -> String) = synchronized(lock) {
        val cur = _activeDoc.value
        lastEditUndoAtMs = 0
        updateNote(cur.title, edit(cur.content))
        lastEditUndoAtMs = 0
    }

    fun undo(): Boolean = synchronized(lock) { restoreHistoryLocked(undo = true) }

    fun redo(): Boolean = synchronized(lock) { restoreHistoryLocked(undo = false) }

    private fun restoreHistoryLocked(undo: Boolean): Boolean {
        if (!flushPendingSaveLocked()) return false
        val cur = _activeDoc.value
        val stack = (if (undo) undoStacks else redoStacks)[cur.id] ?: return false
        val snapshot = stack.lastOrNull() ?: return false
        val restored = cur.copy(
            title = snapshot.title, content = snapshot.content,
            updatedAt = nextUpdatedAt(cur.updatedAt)
        )
        if (!saveRevisionLocked(restored)) return false
        stack.removeLast()
        val replaced = Snapshot(cur.title, cur.content)
        if (undo) redoStacks.getOrPut(cur.id) { ArrayDeque() }.addLast(replaced)
        else pushUndoLocked(cur.id, replaced)
        _activeDoc.value = restored
        lastEditUndoAtMs = 0
        refreshUndoFlagsLocked(cur.id)
        return true
    }

    fun togglePin(noteId: String): Boolean = synchronized(lock) {
        if (!flushPendingSaveLocked()) return false
        val cur = _index.value
        if (cur.notes.none { it.id == noteId }) return false
        val updated = cur.notes.map { if (it.id == noteId) it.copy(pinned = !it.pinned) else it }
        commitIndexLocked(cur.copy(notes = sortNotes(updated)))
    }

    /** Returns a length-prefixed SHA-256 hex digest binding a note's title and body. */
    fun contentHash(title: String, body: String): String = computeContentHash(title, body)

    /** Capture the committed revision before any editor can modify the new document. */
    internal fun importRoutineDraft(title: String, body: String, authorized: () -> Boolean): NoteDocument? =
        synchronized(lock) {
            if (_loadIssue.value != null || !flushPendingSaveLocked() || !authorized()) return null
            val id = importReviewed(title, body) ?: return null
            val meta = _index.value.notes.single { it.id == id }
            NoteDocument(id, meta.title, body, meta.updatedAt)
        }

    /** A receipt may only remove the original, unpinned creation revision, even after edit + undo. */
    suspend fun deleteIfUnmodified(id: String, expectedHash: String): Boolean = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val created = _index.value.notes.singleOrNull { it.id == id }?.createdAt ?: return@synchronized false
            deleteIfUnmodified(id, expectedHash, created)
        }
    }

    internal fun deleteIfUnmodified(id: String, expectedHash: String, expectedUpdatedAt: Long): Boolean =
        synchronized(lock) {
            if (id.isBlank() || expectedHash.length != 64 || expectedUpdatedAt <= 0L ||
                _loadIssue.value != null || !flushPendingSaveLocked()
            ) return false
            val meta = _index.value.notes.singleOrNull { it.id == id } ?: return false
            if (meta.pinned || meta.createdAt != expectedUpdatedAt || meta.updatedAt != expectedUpdatedAt) return false
            val doc = store.readNote(id) ?: return false
            if (doc.updatedAt != expectedUpdatedAt || (_activeDoc.value.id == id && _activeDoc.value != doc)) return false
            if (computeContentHash(doc.title, doc.content) != expectedHash) return false
            deleteNote(id)
        }

    fun deleteNote(noteId: String): Boolean = synchronized(lock) {
        if (!flushPendingSaveLocked()) return false
        val cur = _index.value
        if (cur.notes.none { it.id == noteId }) return false
        val remaining = cur.notes.filterNot { it.id == noteId }
        val nextActive = when {
            remaining.isEmpty() -> createNoteLocked(DEFAULT_TITLE, WELCOME_CONTENT, remaining) ?: return false
            _activeDoc.value.id != noteId -> _activeDoc.value
            else -> store.readNote(remaining.first().id) ?: return false
        }
        if (remaining.isNotEmpty() && !commitIndexLocked(cur.copy(activeNoteId = nextActive.id, notes = remaining))) {
            return false
        }
        val deleted = store.delete(shardName(noteId))
        if (!deleted && commitIndexLocked(cur)) {
            if (remaining.isEmpty()) store.delete(shardName(nextActive.id))
            return false
        }
        undoStacks.remove(noteId)
        redoStacks.remove(noteId)
        _activeDoc.value = nextActive
        lastEditUndoAtMs = 0
        refreshUndoFlagsLocked(nextActive.id)
        deleted
    }

    fun search(query: String): List<NoteMeta> {
        val q = query.trim()
        val all = _index.value.notes
        if (q.isEmpty()) return all
        return all.filter { it.title.contains(q, ignoreCase = true) || it.preview.contains(q, ignoreCase = true) }
    }

    private fun pushUndoLocked(noteId: String, snapshot: Snapshot) {
        val stack = undoStacks.getOrPut(noteId) { ArrayDeque() }
        if (stack.lastOrNull() == snapshot) return
        if (stack.size >= MAX_UNDO) stack.removeFirst()
        stack.addLast(snapshot)
    }

    private fun refreshUndoFlagsLocked(noteId: String) {
        _canUndo.value = undoStacks[noteId]?.isNotEmpty() == true
        _canRedo.value = redoStacks[noteId]?.isNotEmpty() == true
    }

    fun retryLoad(): Boolean = synchronized(lock) {
        if (_loadIssue.value == null) return true
        when (val result = store.openNotebook()) {
            is NoteOpenResult.Ready -> {
                _index.value = result.index
                _activeDoc.value = result.document
                _loadIssue.value = null
                true
            }
            is NoteOpenResult.Unavailable -> {
                _loadIssue.value = result.issue
                false
            }
            NoteOpenResult.New -> false // Never initialize over a temporarily missing original.
        }
    }

    private fun loadInitialActiveDoc(): NoteDocument = synchronized(lock) {
        when (val result = store.openNotebook()) {
            is NoteOpenResult.Ready -> {
                _index.value = result.index
                return result.document
            }
            is NoteOpenResult.Unavailable -> {
                _loadIssue.value = result.issue
                return NoteDocument("", "", "", updatedAt = 0)
            }
            NoteOpenResult.New -> Unit
        }
        createNoteLocked(WELCOME_TITLE, WELCOME_CONTENT)?.let { return it }
        val doc = NoteDocument(UUID.randomUUID().toString(), WELCOME_TITLE, WELCOME_CONTENT)
        val entry = NoteMeta(doc.id, doc.title)
        _index.value = NoteIndex(activeNoteId = doc.id, notes = listOf(entry))
        pendingDocToSave = doc
        _saveState.value = NoteSaveState.FAILED
        return doc
    }

    private fun createNoteLocked(title: String, content: String, existing: List<NoteMeta> = _index.value.notes): NoteDocument? {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val doc = NoteDocument(id = id, title = normalizeTitle(title), content = content, updatedAt = now)
        if (!store.write(shardName(id), NoteDocument.serializer(), doc)) return null
        val meta = NoteMeta(
            id = id,
            title = doc.title,
            preview = previewOf(content),
            createdAt = now,
            updatedAt = now
        )
        val cur = _index.value
        if (!commitIndexLocked(cur.copy(activeNoteId = id, notes = listOf(meta) + existing))) {
            store.delete(shardName(id))
            return null
        }
        return doc
    }

    private fun flushPendingSaveLocked(cancelJob: Boolean = true): Boolean {
        if (_loadIssue.value != null) return false
        if (cancelJob) pendingSaveJob?.cancel()
        pendingSaveJob = null
        val doc = pendingDocToSave ?: return true
        val written = store.write(shardName(doc.id), NoteDocument.serializer(), doc) &&
            store.write(INDEX_STORE, NoteIndex.serializer(), _index.value)
        if (written) pendingDocToSave = null
        _saveState.value = if (written) NoteSaveState.SAVED else NoteSaveState.FAILED
        return written
    }

    private fun normalizeTitle(raw: String): String =
        raw.take(64).dropLastWhile(Char::isHighSurrogate).ifBlank { DEFAULT_TITLE }

    private fun previewOf(content: String): String {
        val flat = content.replace('\n', ' ').trim()
        var needsClean = false
        var i = 0
        while (i < flat.length) {
            val c = flat[i]
            if (c.isHighSurrogate()) {
                if (i + 1 < flat.length && flat[i + 1].isLowSurrogate()) i += 2
                else { needsClean = true; break }
            } else if (c.isLowSurrogate()) {
                needsClean = true
                break
            } else {
                i++
            }
        }
        val clean = if (needsClean) {
            buildString(flat.length) {
                var j = 0
                while (j < flat.length) {
                    val c = flat[j]
                    if (c.isHighSurrogate() && j + 1 < flat.length && flat[j + 1].isLowSurrogate()) {
                        append(c).append(flat[j + 1])
                        j += 2
                    } else if (c.isHighSurrogate() || c.isLowSurrogate()) {
                        j++
                    } else {
                        append(c)
                        j++
                    }
                }
            }
        } else {
            flat
        }
        return clean.take(64).dropLastWhile(Char::isHighSurrogate)
    }

    private fun nextUpdatedAt(previous: Long, now: Long = System.currentTimeMillis()): Long =
        if (previous == Long.MAX_VALUE) Long.MAX_VALUE else maxOf(previous + 1, now)

    private fun indexForLocked(doc: NoteDocument): NoteIndex {
        val cur = _index.value
        val preview = previewOf(doc.content)
        val updated = cur.notes.map { meta ->
            if (meta.id == doc.id) {
                meta.copy(
                    title = doc.title.ifBlank { DEFAULT_TITLE },
                    preview = preview,
                    updatedAt = doc.updatedAt
                )
            } else {
                meta
            }
        }
        return cur.copy(notes = sortNotes(updated))
    }

    private fun saveRevisionLocked(doc: NoteDocument): Boolean {
        val next = indexForLocked(doc)
        // Existing-note changes only touch titles and previews in the index. Keep the previous
        // body intact if either write fails and only publish a committed revision to observers.
        if (!store.write(INDEX_STORE, NoteIndex.serializer(), next)) return false
        if (!store.write(shardName(doc.id), NoteDocument.serializer(), doc)) {
            if (!store.write(INDEX_STORE, NoteIndex.serializer(), _index.value)) {
                pendingDocToSave = _activeDoc.value
                _saveState.value = NoteSaveState.FAILED
            }
            return false
        }
        _index.value = next
        return true
    }

    private fun commitIndexLocked(next: NoteIndex): Boolean {
        val sorted = next.copy(notes = sortNotes(next.notes))
        if (!store.write(INDEX_STORE, NoteIndex.serializer(), sorted)) return false
        _index.value = sorted
        return true
    }

    companion object {
        private const val DEFAULT_TITLE = "未命名随记"
        private const val WELCOME_TITLE = "欢迎使用 Sunaro 笔记本"
        private const val MAX_UNDO = 30
        private const val SAVE_DEBOUNCE_MS = 450L
        private const val UNDO_COALESCE_MS = 1200L

        internal fun computeContentHash(title: String, body: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            fun feed(value: String) {
                val bytes = value.toByteArray(Charsets.UTF_8)
                val len = bytes.size
                digest.update(
                    byteArrayOf(
                        ((len ushr 24) and 0xFF).toByte(),
                        ((len ushr 16) and 0xFF).toByte(),
                        ((len ushr 8) and 0xFF).toByte(),
                        (len and 0xFF).toByte()
                    )
                )
                digest.update(bytes)
            }
            feed("sunaro.note.content.v1")
            feed(title)
            feed(body)
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        private const val WELCOME_CONTENT = """# 欢迎来到 Sunaro 笔记本

这里是一个安静的多篇写作空间。你可以自由记录灵感、待办或草稿。

- 点击右上角「预览」随时查看 Markdown 排版效果
- 在下方对话框让 Sunaro 帮你**润色**、**排版**、**改写**或**续写**
- 所有修改都会先生成安全预览卡片，确认后再写入正文，并支持多步撤销"""
    }
}
