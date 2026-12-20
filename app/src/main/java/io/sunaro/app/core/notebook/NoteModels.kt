// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.notebook

import kotlinx.serialization.Serializable

@Serializable
data class NoteMeta(
    val id: String,
    val title: String,
    val pinned: Boolean = false,
    val preview: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
data class NoteIndex(
    val activeNoteId: String? = null,
    val notes: List<NoteMeta> = emptyList()
)

@Serializable
data class NoteDocument(
    val id: String,
    val title: String,
    val content: String,
    val updatedAt: Long = System.currentTimeMillis()
)

data class NoteEditProposal(
    val id: String,
    val actionLabel: String,
    val suggestedText: String,
    val targetNoteId: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val targetUpdatedAt: Long = -1L,
    val local: Boolean = false
) {
    internal fun matches(doc: NoteDocument) = targetNoteId.isNotBlank() &&
        targetNoteId == doc.id && targetUpdatedAt == doc.updatedAt
}
