// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.notebook

import io.sunaro.app.core.store.JsonStore
import java.nio.file.Files
import java.util.Locale

enum class NoteLoadIssue { INDEX, DOCUMENT }

internal sealed interface NoteOpenResult {
    data object New : NoteOpenResult
    data class Ready(val index: NoteIndex, val document: NoteDocument) : NoteOpenResult
    data class Unavailable(val issue: NoteLoadIssue) : NoteOpenResult
}

internal const val INDEX_STORE = "notes_index"
internal fun shardName(id: String): String = "note_$id"

/** Reject ids that could escape the notebook directory, collide with another shard on
 * case-insensitive filesystems, or be interpreted as an explicit `.json` store name.
 */
private fun isValidNoteId(id: String): Boolean {
    if (id.isBlank() || id.length > 195) return false
    if (id.endsWith(".json", ignoreCase = true)) return false
    if (id.endsWith('.') || id.endsWith(' ')) return false
    var i = 0
    while (i < id.length) {
        val c = id[i]
        if (c == '/' || c == '\\' || c == '\u0000' || c == ':' || c == '<' || c == '>' ||
            c == '"' || c == '|' || c == '?' || c == '*' || c.code < 0x20 || c.code == 0x7F
        ) return false
        if (Character.isHighSurrogate(c)) {
            if (i + 1 >= id.length || !Character.isLowSurrogate(id[i + 1])) return false
            i += 2
        } else if (Character.isLowSurrogate(c)) {
            return false
        } else {
            i++
        }
    }
    return true
}

internal fun JsonStore.readNote(id: String): NoteDocument? =
    if (!isValidNoteId(id)) null
    else read(shardName(id), NoteDocument.serializer())?.takeIf { it.id == id }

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
    val folded = index.notes.map { it.id.lowercase(Locale.ROOT) }.toSet()
    if (ids.isEmpty() || ids.size != index.notes.size || folded.size != index.notes.size ||
        index.notes.any { !isValidNoteId(it.id) }
    ) return NoteOpenResult.Unavailable(NoteLoadIssue.INDEX)
    val sorted = sortNotes(index.notes)
    val active = index.activeNoteId ?: sorted.first().id
    if (active !in ids) return NoteOpenResult.Unavailable(NoteLoadIssue.INDEX)
    val document = readNote(active) ?: return NoteOpenResult.Unavailable(NoteLoadIssue.DOCUMENT)
    return NoteOpenResult.Ready(index.copy(activeNoteId = active, notes = sorted), document)
}

internal fun sortNotes(list: List<NoteMeta>): List<NoteMeta> =
    list.sortedWith(compareByDescending<NoteMeta> { it.pinned }.thenByDescending { it.updatedAt })
