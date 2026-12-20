// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.notebook

import io.sunaro.app.core.store.JsonStore
import java.nio.file.Files

enum class NoteLoadIssue { INDEX, DOCUMENT }

internal sealed interface NoteOpenResult {
    data object New : NoteOpenResult
    data class Ready(val index: NoteIndex, val document: NoteDocument) : NoteOpenResult
    data class Unavailable(val issue: NoteLoadIssue) : NoteOpenResult
}

internal const val INDEX_STORE = "notes_index"
internal fun shardName(id: String): String = "note_$id"

internal fun JsonStore.readNote(id: String): NoteDocument? =
    read(shardName(id), NoteDocument.serializer())?.takeIf { it.id == id }

/** A failed read can mean unusable data, a legacy backup, or temporarily unavailable storage.
 * Only start a fresh notebook if both index files are positively known to be absent.
 */
internal fun JsonStore.openNotebook(): NoteOpenResult {
    val file = fileFor(INDEX_STORE).toPath()
    val backup = file.resolveSibling("${file.fileName}.bak")
    val index = read(INDEX_STORE, NoteIndex.serializer())
    if (index == null) {
        return if (Files.notExists(file) && Files.notExists(backup)) NoteOpenResult.New
        else NoteOpenResult.Unavailable(NoteLoadIssue.INDEX)
    }
    val ids = index.notes.mapTo(mutableSetOf()) { it.id }
    if (ids.isEmpty() || ids.size != index.notes.size || ids.any {
            it.isBlank() || '/' in it || '\\' in it || '\u0000' in it
        }) return NoteOpenResult.Unavailable(NoteLoadIssue.INDEX)
    val sorted = sortNotes(index.notes)
    val active = index.activeNoteId ?: sorted.first().id
    if (active !in ids) return NoteOpenResult.Unavailable(NoteLoadIssue.INDEX)
    val document = readNote(active) ?: return NoteOpenResult.Unavailable(NoteLoadIssue.DOCUMENT)
    return NoteOpenResult.Ready(index.copy(activeNoteId = active, notes = sorted), document)
}

internal fun sortNotes(list: List<NoteMeta>): List<NoteMeta> =
    list.sortedWith(compareByDescending<NoteMeta> { it.pinned }.thenByDescending { it.updatedAt })
